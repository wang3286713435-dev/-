#!/usr/bin/env node
// Private, bounded GPU acceptance probe. No source conversion, rekey or runtime mutation.
// --derive-fixture true explicitly permits an isolated public-Editor derived fixture/save.
// Scope: CONTROLLED_MULTIGT_SHADER_MAPPING. This is not the natural radial planner,
// neutral producer mapping, multi-localId source correspondence or Worker release acceptance.
const fs = require('node:fs/promises');
const path = require('node:path');
const http = require('node:http');
const crypto = require('node:crypto');
const { createRequire } = require('node:module');
const { execFile } = require('node:child_process');
const { promisify } = require('node:util');
const repo = path.resolve(__dirname, '../../..');
const runtimeRequire = createRequire(path.join(repo, 'packages/bim-viewer-runtime/package.json'));
const sha = value => crypto.createHash('sha256').update(value).digest('hex');
const args = Object.fromEntries(process.argv.slice(2).reduce((pairs, arg, i, all) => {
  if (arg.startsWith('--')) pairs.push([arg.slice(2), all[i + 1]]); return pairs;
}, []));
const expectedFragmentSha = '51718cf092188215e8a0db8f2eba6da5bb1da6569fc433ba5c436e8aa8ee67e8';

async function browserProbe() {
  const THREE = await import('three');
  const { FragmentsModels, EditRequestType, LodMode } = await import('@thatopen/fragments');
  const { createSemanticExplosionAnimation } = await import('/animation.mjs');
  const assert = (condition, message) => { if (!condition) throw new Error(message); };
  const stage = async (name, details = {}) => window.recordStage({ name, atMs: performance.now(), ...details });
  const width = 1400, height = 560;
  const canvas = document.querySelector('canvas');
  const renderer = new THREE.WebGLRenderer({ canvas, preserveDrawingBuffer: true, antialias: false });
  renderer.setPixelRatio(1); renderer.setSize(width, height, false);
  renderer.setClearColor(0xffffff, 1);
  const gl = renderer.getContext(), debug = gl.getExtension('WEBGL_debug_renderer_info');
  const gpu = { renderer: gl.getParameter(debug ? debug.UNMASKED_RENDERER_WEBGL : gl.RENDERER),
    vendor: gl.getParameter(debug ? debug.UNMASKED_VENDOR_WEBGL : gl.VENDOR), version: gl.getParameter(gl.VERSION) };
  await stage('gpu', gpu);
  assert(/M4/.test(gpu.renderer) && /Metal/i.test(gpu.renderer) && !/swiftshader|llvmpipe|software/i.test(gpu.renderer), 'Requires actual Apple M4 Metal renderer');
  renderer.debug.checkShaderErrors = true;
  renderer.debug.onShaderError = (context, program, vs, fs) => {
    throw new Error(`SHADER_ERROR ${context.getProgramInfoLog(program)} ${context.getShaderInfoLog(vs)} ${context.getShaderInfoLog(fs)}`);
  };
  const scene = new THREE.Scene(); scene.add(new THREE.AmbientLight(0xffffff, 2));
  const camera = new THREE.OrthographicCamera(-58, 58, 23.2, -23.2, 0.01, 1000);
  // Fixed world XY view: all three separated boxes, including the two parts of owner 16.
  camera.position.set(50, 7, 100); camera.lookAt(50, 7, 0); camera.updateProjectionMatrix(); camera.updateMatrixWorld(true);
  const cameraState = () => ({ world: camera.matrixWorld.toArray(), projection: camera.projectionMatrix.toArray(), inverse: camera.matrixWorldInverse.toArray() });
  const frozenCamera = JSON.stringify(cameraState());
  const render = () => { renderer.render(scene, camera); assert(gl.getError() === gl.NO_ERROR, 'WebGL error after actual render'); };
  const originalSource = new Uint8Array(await (await fetch('/model.frag')).arrayBuffer());
  let source = originalSource, derived = false, fixtureDerivation;
  let core, base, activeAnimation;
  let disposal = { renderer: false, core: false, completed: false };
  let round = 0;
  async function loadFresh() {
    if (core) {
      for (const model of core.models.list.values()) scene.remove(model.object);
      await core.dispose(); await stage('immutable-source-reload-previous-core-disposed');
    }
    core = new FragmentsModels('/worker.mjs', { maxWorkers: 2 }); core.settings.maxUpdateRate = 0;
    base = await core.load(source.slice(), { modelId: `controlled-multigt-${round++}`, camera });
    scene.add(base.object);
    if (window.__deriveFixture && !derived) {
      const original = await publicMetadata(base, false);
      assert(original.owner16GTs.length === 1, 'Derived-fixture path expects the audited original shared-GT source');
      const sourceGTId = original.owner16GTs[0], sourceGT = original.transforms.get(sourceGTId);
      const ownedSamples = [...original.samples].filter(([, sample]) => sample.item === sourceGTId);
      assert(ownedSamples.length === 2, 'Expected two existing Product16 public samples before isolated derivation');
      const [replacedSampleId, replacedSample] = ownedSamples[1];
      const deriveOperations = [];
      async function editRecorded(actions, name) {
        const requests = structuredClone(actions);
        const returnedIds = await core.editor.edit(base.modelId, actions, { removeRedo: true });
        const details = { name, requests, returnedIds: Array.from(returnedIds), requestsAfterPublicEditorAssignment: structuredClone(actions) };
        deriveOperations.push(details); await stage('fixture-public-editor-operation', details); return returnedIds;
      }
      const createdGTIds = await editRecorded([{ type: EditRequestType.CREATE_GLOBAL_TRANSFORM, data: { ...sourceGT } }], 'CREATE_GLOBAL_TRANSFORM_FOR_EXISTING_ITEM16');
      assert(createdGTIds.length === 1 && Number.isSafeInteger(createdGTIds[0]) && !original.gtIds.includes(createdGTIds[0]), 'Expected exactly one public new GT id returned by Editor');
      const createdGTId = createdGTIds[0];
      const createdSampleIds = await editRecorded([{ type: EditRequestType.CREATE_SAMPLE, data: { ...replacedSample, item: createdGTId } }], 'CREATE_SAMPLE_BOUND_TO_RETURNED_GT_ID');
      assert(createdSampleIds.length === 1 && Number.isSafeInteger(createdSampleIds[0]), 'Expected exactly one public new sample id returned by Editor');
      await editRecorded([{ type: EditRequestType.DELETE_SAMPLE, localId: replacedSampleId }], 'DELETE_REPLACED_ORIGINAL_SAMPLE_WITHOUT_DUPLICATING_GEOMETRY');
      const requestsBeforeSave = await core.editor.getModelRequests(base.modelId);
      const saveResult = await core.editor.save(base.modelId);
      base = core.models.list.get(base.modelId);
      assert(base, 'Public Editor save must return the committed replacement under the same model identity');
      source = new Uint8Array(await base.getBuffer()); derived = true;
      const verified = await publicMetadata(base);
      for (const gtId of verified.owner16GTs) assert([...verified.samples.values()].some(sample => sample.item === gtId), 'Each actual owner16 GT must have a public geometry sample');
      assert(verified.owner16GTs.includes(sourceGTId) && verified.owner16GTs.includes(createdGTId), 'Derived public GT identities must match source and Editor returned ids');
      assert(verified.samples.has(createdSampleIds[0]) && !verified.samples.has(replacedSampleId), 'Derived public sample graph does not match exact create/delete operations');
      fixtureDerivation = { scope: 'DERIVED_PUBLIC_EDITOR_MULTIGT_FIXTURE', originalOwner16GTs: original.owner16GTs,
        sourceGTId, createdGTId, replacedSampleId, createdSampleId: createdSampleIds[0], deriveOperations, requestsBeforeSave, saveResult,
        derivedKeyedGlobalTransforms: verified.keyed, derivedKeyedSamples: [...verified.samples].map(([sampleId, record]) => ({ sampleId, ...record })),
        originalIfContainsMultiGT: false, neutralProducerMappingProved: false, sourceIfcWasConvertedAgain: false, sourceRekeyed: false, fixtureSaveCalledOnce: true };
      let binary = ''; for (const byte of source) binary += String.fromCharCode(byte);
      await window.recordDerivedFixture({ ...fixtureDerivation, bytesBase64: btoa(binary) });
      await stage('derived-fixture-public-graph-verified', { sourceGTId, createdGTId, owner16GTs: verified.owner16GTs, derivedBytes: source.length });
    }
    await base.setLodMode(LodMode.ALL_VISIBLE);
    await base.setColor([16], new THREE.Color('#c33618'));
    await base.setColor([27], new THREE.Color('#168334'));
    for (let i = 0; i < 4; i++) { await core.update(true); await new Promise(resolve => setTimeout(resolve, 30)); }
    base.object.updateWorldMatrix(true, true); render();
    return base;
  }
  const pointPixel = vector => { const projected = vector.clone().project(camera); return [(projected.x + 1) * width / 2, (1 - projected.y) * height / 2]; };
  async function publicMetadata(model, strict = true) {
    const items = Array.from(await model.getItemsIdsWithGeometry());
    const gtIds = Array.from(await model.getGlobalTransformsIds());
    const transforms = await model.getGlobalTransforms(gtIds);
    const sampleIds = Array.from(await model.getSamplesIds());
    const samples = await model.getSamples(sampleIds);
    await stage('public-gt-metadata-read', { modelId: model.modelId, items, gtIds, keyed: transforms instanceof Map ? [...transforms].map(([globalTransformId, record]) => ({ globalTransformId, ...record })) : transforms,
      sampleIds, keyedSamples: samples instanceof Map ? [...samples].map(([sampleId, record]) => ({ sampleId, ...record })) : samples });
    assert(transforms instanceof Map && transforms.size === gtIds.length, 'Incomplete keyed public GT metadata');
    assert(gtIds.every(id => transforms.has(id)), 'GT keys do not cover requested identities');
    const owned = gtIds.filter(id => transforms.get(id).itemId === 16);
    assert(new Set(items).size === 2 && items.includes(16) && items.includes(27), 'Unexpected real Product identities');
    if (strict) assert(owned.length >= 2, `INPUT_NOT_MULTIGT: Real Product 16 owns ${owned.length} actual GT(s); at least two are required. Multiple representations do not establish multiple GT ownership.`);
    assert(gtIds.some(id => transforms.get(id).itemId === 27), 'Independent reference Product 27 missing');
    return { items, gtIds, transforms, samples, owner16GTs: owned, keyed: gtIds.map(id => ({ globalTransformId: id, ...transforms.get(id) })) };
  }
  async function independentParts(model) {
    const lists = await model.getItemsGeometry([16, 27], 0);
    const parts = [];
    for (const list of lists) for (const part of list) {
      assert(part.localId === 16 || part.localId === 27, 'Unbound public geometry owner');
      assert(part.positions.length >= 9 && part.transform.elements.length === 16, 'Expected actual public triangulated geometry');
      const box = new THREE.Box3(); const vertices = [];
      for (let i = 0; i < part.positions.length; i += 3) {
        const point = new THREE.Vector3().fromArray(part.positions, i).applyMatrix4(part.transform).applyMatrix4(model.object.matrixWorld);
        box.expandByPoint(point); vertices.push(point.toArray());
      }
      parts.push({ owner: part.localId, representationId: part.representationId, worldBox: { min: box.min.toArray(), max: box.max.toArray() },
        center: box.getCenter(new THREE.Vector3()).toArray(), vertices });
    }
    parts.sort((a, b) => a.owner - b.owner || a.center[0] - b.center[0]);
    assert(parts.length === 3 && parts.filter(x => x.owner === 16).length === 2 && parts.filter(x => x.owner === 27).length === 1, 'Expected two actual parts for Product 16 plus reference 27');
    assert(Math.abs(parts[1].center[0] - parts[0].center[0] - 100) < 0.01, 'Owner 16 public representation separation is not 100 units');
    return parts;
  }
  function projectedParts(parts, progress) {
    return parts.map(part => {
      const pixels = part.vertices.map(v => pointPixel(new THREE.Vector3().fromArray(v).add(new THREE.Vector3(0, part.owner === 16 ? 8 * progress : 0, 0))));
      const xs = pixels.map(p => p[0]), ys = pixels.map(p => p[1]);
      const bounds = [Math.min(...xs), Math.min(...ys), Math.max(...xs), Math.max(...ys)];
      return { owner: part.owner, representationId: part.representationId, bounds, center: [(bounds[0] + bounds[2]) / 2, (bounds[1] + bounds[3]) / 2] };
    });
  }
  function actualPixelClusters() {
    const rgba = new Uint8Array(width * height * 4); gl.readPixels(0, 0, width, height, gl.RGBA, gl.UNSIGNED_BYTE, rgba);
    const mask = new Uint8Array(width * height), queue = new Int32Array(width * height);
    for (let y = 0; y < height; y++) for (let x = 0; x < width; x++) {
      const offset = ((height - 1 - y) * width + x) * 4;
      mask[y * width + x] = rgba[offset] < 235 || rgba[offset + 1] < 235 || rgba[offset + 2] < 235 ? 1 : 0;
    }
    const clusters = [];
    for (let first = 0; first < mask.length; first++) {
      if (mask[first] !== 1) continue;
      let read = 0, write = 1, minX = width, minY = height, maxX = 0, maxY = 0, sumX = 0, sumY = 0;
      queue[0] = first; mask[first] = 2;
      while (read < write) {
        const current = queue[read++], x = current % width, y = Math.floor(current / width);
        minX = Math.min(minX, x); maxX = Math.max(maxX, x); minY = Math.min(minY, y); maxY = Math.max(maxY, y); sumX += x + .5; sumY += y + .5;
        for (const next of [x > 0 ? current - 1 : -1, x < width - 1 ? current + 1 : -1, y > 0 ? current - width : -1, y < height - 1 ? current + width : -1]) {
          if (next >= 0 && mask[next] === 1) { mask[next] = 2; queue[write++] = next; }
        }
      }
      if (write >= 8) clusters.push({ pixelCount: write, bounds: [minX, minY, maxX + 1, maxY + 1], center: [sumX / write, sumY / write] });
    }
    return clusters;
  }
  function capture(name, parts, progress, details = {}) {
    assert(JSON.stringify(cameraState()) === frozenCamera, 'Camera matrices changed');
    const predicted = projectedParts(parts, progress), clusters = actualPixelClusters();
    assert(clusters.length === 3, `${name}: expected 3 real framebuffer pixel clusters, got ${clusters.length}`);
    const available = new Set(clusters);
    const matched = predicted.map(expected => {
      const actual = [...available].sort((a, b) => Math.hypot(a.center[0] - expected.center[0], a.center[1] - expected.center[1]) - Math.hypot(b.center[0] - expected.center[0], b.center[1] - expected.center[1]))[0];
      available.delete(actual);
      const errorPx = Math.hypot(actual.center[0] - expected.center[0], actual.center[1] - expected.center[1]);
      assert(errorPx <= 1.5, `${name}: owner ${expected.owner} actual framebuffer projection error ${errorPx}px`);
      return { owner: expected.owner, representationId: expected.representationId, actual, expected, errorPx };
    });
    const separation = Math.hypot(matched[1].actual.center[0] - matched[0].actual.center[0], matched[1].actual.center[1] - matched[0].actual.center[1]);
    const expectedSeparation = Math.hypot(predicted[1].center[0] - predicted[0].center[0], predicted[1].center[1] - predicted[0].center[1]);
    assert(Math.abs(separation - expectedSeparation) <= 1, `${name}: actual part relative distance changed`);
    const record = { name, progress, readback: 'REAL_WEBGL_READ_PIXELS_CONNECTED_COMPONENTS', matched, separationPx: separation, expectedSeparationPx: expectedSeparation, cameraFixed: true, ...details };
    frames.push({ ...record, png: canvas.toDataURL('image/png') });
    return record;
  }
  async function pickPixels(model, frame, expectedOwner, key) {
    const selected = frame.matched.filter(part => part.owner === expectedOwner);
    const hits = [];
    for (const part of selected) {
      const [x, y] = part.actual.center;
      const hit = await model.raycast({ camera, dom: canvas, mouse: new THREE.Vector2(x, y) });
      const safe = hit ? { localId: hit.localId, point: hit.point?.toArray(), distance: hit.distance } : null;
      assert(hit?.localId === expectedOwner, `${key}: actual cluster center raycast must hit ${expectedOwner}, got ${hit?.localId}`);
      hits.push({ pixel: [x, y], hit: safe });
    }
    if (hits.length === 2) assert(new THREE.Vector3().fromArray(hits[0].hit.point).distanceTo(new THREE.Vector3().fromArray(hits[1].hit.point)) > 99, `${key}: distinct real parts must have distinct hit points`);
    return hits;
  }
  const frames = [];
  const firstProgress = window.__fullSequence ? .5 : .6;
  let finalProgress = firstProgress;
  try {
    await loadFresh();
    const metadata = await publicMetadata(base), parts = await independentParts(base);
    await stage('verified-real-public-multigt', { geometryItems: metadata.items, gtIds: metadata.gtIds, keyedGlobalTransforms: metadata.keyed,
      owner16GTs: metadata.owner16GTs, parts: parts.map(({ vertices, ...rest }) => rest), modelPlacement: base.object.matrixWorld.toArray(), lod: 'PRIVATE_FIXTURE_ALL_VISIBLE' });
    const baseline = capture('baseline-zero', parts, 0);
    const baselinePicks = await pickPixels(base, baseline, 16, 'baseline');
    const worldOffsets = new Map([[16, [0, 8, 0]], [27, [0, 0, 0]]]);
    const inverse = new THREE.Matrix3().setFromMatrix4(base.object.matrixWorld).invert();
    const actions = metadata.gtIds.map(localId => {
      const data = metadata.transforms.get(localId);
      const displacement = new THREE.Vector3().fromArray(worldOffsets.get(data.itemId)).multiplyScalar(firstProgress).applyMatrix3(inverse);
      return { type: EditRequestType.UPDATE_GLOBAL_TRANSFORM, localId, data: { ...data, position: data.position.map((v, i) => v + displacement.getComponent(i)) } };
    });
    const targetRequests = structuredClone(actions);
    const targetReturnedIds = await core.editor.edit(base.modelId, actions, { removeRedo: true });
    const target = [...core.models.list.values()].find(model => model.parentModelId === base.modelId);
    assert(target, 'Public editor did not produce real target delta');
    if (!target.object.parent) scene.add(target.object);
    await target.setLodMode(LodMode.ALL_VISIBLE);
    await target.setColor([16], new THREE.Color('#c33618')); await target.setColor([27], new THREE.Color('#168334'));
    for (let i = 0; i < 4; i++) { await core.update(true); await new Promise(resolve => setTimeout(resolve, 30)); }
    const targetMetadata = await publicMetadata(target);
    await stage('official-target-committed', { actionCount: actions.length, targetProgress: firstProgress, requests: targetRequests, returnedIds: Array.from(targetReturnedIds), keyedGlobalTransforms: targetMetadata.keyed, owner16GTs: targetMetadata.owner16GTs,
      target: target.modelId, models: [...core.models.list.keys()], targetPlacement: target.object.matrixWorld.toArray() });
    async function animate(model, fromProgress, targetProgress, label) {
      const states = [...model.tiles.values()].map(mesh => ({ mesh, material: mesh.material, visible: mesh.visible, frustumCulled: mesh.frustumCulled }));
      const frozen = model.frozen, stageFrames = []; let nextThreshold = 0;
      const thresholds = [65, 155, 245, 335];
      activeAnimation = await createSemanticExplosionAnimation({ model, worldOffsets, settle: () => core.update(true), requestRender: render, durationMs: 450,
        styleFor: id => ({ color: id === 16 ? '#c33618' : '#168334', opacity: 1 }), isVisible: () => true,
        onFrame: tick => {
          if (nextThreshold < thresholds.length && tick.elapsedMs >= thresholds[nextThreshold] && tick.elapsedMs < 430) {
            const progress = targetProgress + tick.coefficient;
            stageFrames.push(capture(`${label}-intermediate-${nextThreshold + 1}`, parts, progress, { tick })); nextThreshold++;
          }
        } });
      const stats = { ...activeAnimation.stats };
      assert(stats.shellTiles > 0, 'Private ALL_VISIBLE must exercise real Shell shader');
      const receipt = await activeAnimation.play({ fromProgress, targetProgress, onStart: () => stageFrames.push(capture(`${label}-onStart`, parts, fromProgress, { pickingSuspended: true })) });
      assert(receipt.status === 'COMPLETED', `${label}: animation not completed`);
      const final = capture(`${label}-official-final`, parts, targetProgress, { pickingSuspended: false });
      assert(stageFrames.length >= 4, `${label}: missing at least three actual distinct middle framebuffer captures`);
      const middle = stageFrames.filter(frame => frame.name.includes('intermediate'));
      assert(middle.length >= 3 && new Set(middle.map(frame => frame.matched[0].actual.center[1].toFixed(2))).size >= 3, `${label}: fewer than 3 distinct actual intermediate positions`);
      for (const frame of stageFrames.concat(final)) {
        const reference = frame.matched.find(part => part.owner === 27).actual.center;
        const baselineReference = baseline.matched.find(part => part.owner === 27).actual.center;
        assert(Math.hypot(reference[0] - baselineReference[0], reference[1] - baselineReference[1]) <= .01, `${label}: stationary Product 27 moved`);
        const moved = frame.matched.filter(part => part.owner === 16).map((part, i) => part.actual.center.map((value, axis) => value - baseline.matched[i].actual.center[axis]));
        assert(Math.hypot(moved[0][0] - moved[1][0], moved[0][1] - moved[1][1]) <= 1, `${label}: two parts did not share displacement`);
      }
      const cleanup = { materials: states.every(s => s.mesh.material === s.material), visible: states.every(s => s.mesh.visible === s.visible),
        frustum: states.every(s => s.mesh.frustumCulled === s.frustumCulled), frozen: model.frozen === frozen,
        overlayAbsent: !model.object.children.some(child => child.name === 'semantic-explosion-public-wire-overlay') };
      assert(Object.values(cleanup).every(Boolean) && receipt.restored, `${label}: animation resources/state not restored`);
      const disposed = activeAnimation.dispose(); activeAnimation = undefined;
      await stage(`${label}-animation-complete`, { receipt, stats, cleanup, middleFrameCount: middle.length, disposalIdempotent: disposed.status === 'COMPLETED' });
      return { stats, receipt, cleanup, final, intermediateFrameNames: middle.map(frame => frame.name) };
    }
    const forward = await animate(target, 0, firstProgress, `forward-0-to-${firstProgress}`);
    const forwardPicks = await pickPixels(target, forward.final, 16, 'forward-final');
    const oldLocations = [];
    for (const part of baseline.matched.filter(part => part.owner === 16)) {
      const [x, y] = part.actual.center; const hit = await target.raycast({ camera, dom: canvas, mouse: new THREE.Vector2(x, y) });
      assert(!hit, `Old owner16 location still hit ${hit?.localId}`); oldLocations.push({ pixel: [x, y], hit: null });
    }
    await stage('forward-public-final-picks', { forwardPicks, oldLocations, pickingPolicy: 'SUSPENDED_DURING_ANIMATION_PUBLIC_CPU_RAYCAST_ONLY_AFTER_SETTLEMENT' });
    const additionalAnimations = [];
    if (window.__fullSequence) {
      await loadFresh();
      const currentMetadata = await publicMetadata(base);
      const currentInverse = new THREE.Matrix3().setFromMatrix4(base.object.matrixWorld).invert();
      const fullActions = currentMetadata.gtIds.map(localId => {
        const data = currentMetadata.transforms.get(localId);
        const displacement = new THREE.Vector3().fromArray(worldOffsets.get(data.itemId)).applyMatrix3(currentInverse);
        return { type: EditRequestType.UPDATE_GLOBAL_TRANSFORM, localId, data: { ...data, position: data.position.map((value, i) => value + displacement.getComponent(i)) } };
      });
      const fullRequests = structuredClone(fullActions);
      const returnedIds = await core.editor.edit(base.modelId, fullActions, { removeRedo: true });
      const fullTarget = [...core.models.list.values()].find(model => model.parentModelId === base.modelId);
      assert(fullTarget, 'Public Editor full target delta missing');
      if (!fullTarget.object.parent) scene.add(fullTarget.object);
      await fullTarget.setLodMode(LodMode.ALL_VISIBLE);
      await fullTarget.setColor([16], new THREE.Color('#c33618')); await fullTarget.setColor([27], new THREE.Color('#168334'));
      for (let i = 0; i < 4; i++) { await core.update(true); await new Promise(resolve => setTimeout(resolve, 30)); }
      const fullMetadata = await publicMetadata(fullTarget);
      await stage('official-full-target-committed', { targetProgress: 1, requests: fullRequests, returnedIds: Array.from(returnedIds), keyedGlobalTransforms: fullMetadata.keyed });
      const animation = await animate(fullTarget, .5, 1, 'forward-0.5-to-1');
      const picks = await pickPixels(fullTarget, animation.final, 16, 'full-final');
      const previousLocations = [];
      for (const part of forward.final.matched.filter(part => part.owner === 16)) {
        const [x, y] = part.actual.center; const hit = await fullTarget.raycast({ camera, dom: canvas, mouse: new THREE.Vector2(x, y) });
        assert(!hit, `Previous half-progress owner16 location still hit ${hit?.localId}`); previousLocations.push({ pixel: [x, y], hit: null });
      }
      await stage('full-public-final-picks', { picks, previousLocations });
      additionalAnimations.push({ ...animation, final: undefined, picks, previousLocations }); finalProgress = 1;
    }
    await loadFresh();
    await publicMetadata(base);
    const backward = await animate(base, finalProgress, 0, `return-${finalProgress}-to-0`);
    const restoredPicks = await pickPixels(base, backward.final, 16, 'return-zero');
    for (let i = 0; i < 3; i++) {
      assert(JSON.stringify(baseline.matched[i].actual) === JSON.stringify(backward.final.matched[i].actual), 'Return-zero real framebuffer cluster differs from baseline');
    }
    await stage('return-zero-verified', { restoredPicks, fromProgress: finalProgress, resetStrategy: 'DISPOSE_PREVIOUS_CORE_AND_RELOAD_SAME_IMMUTABLE_FIXTURE_BYTES_THEN_ANIMATE_BACK_TO_0', framebufferClustersExactlyRestored: true });
    await window.recordFrames(frames);
    return { scope: derived ? 'DERIVED_PUBLIC_EDITOR_MULTIGT_FIXTURE' : 'CONTROLLED_MULTIGT_SHADER_MAPPING', fixtureDerivation, progressSequence: window.__fullSequence ? [0, .5, 1, 0] : [0, .6, 0], gpu, camera: cameraState(), metadata: { geometryItems: metadata.items, gtIds: metadata.gtIds, keyedGlobalTransforms: metadata.keyed, owner16GTs: metadata.owner16GTs },
      baselinePicks, forward: { ...forward, final: undefined }, forwardPicks, oldLocations, additionalAnimations, backward: { ...backward, final: undefined }, restoredPicks,
      sourceParts: parts.map(({ vertices, ...rest }) => rest), pickingSuspendedDuringIntermediateFrames: true, coefficientUsedOnlyForIndependentPredictionAndSynchronization: true,
      resetStrategy: derived ? 'IMMUTABLE_DERIVED_FIXTURE_BYTES_RELOAD' : 'IMMUTABLE_SOURCE_BYTES_RELOAD', modelSaveCalled: derived, animationModelSaveCalled: false, perFrameEditorCalls: 0, naturalRadialPlannerProved: false, neutralProducerMappingProved: false,
      multiLocalIdSourceMappingProved: false, formalWorkerCompatibilityProved: false };
  } finally {
    try { activeAnimation?.dispose(); } finally {
      try { await core?.dispose(); disposal.core = true; } finally {
        renderer.dispose(); renderer.forceContextLoss(); disposal.renderer = true; disposal.completed = true;
        await window.recordFrames(frames); await stage('dispose-complete', disposal);
      }
    }
  }
}

(async () => {
  if (!args.artifacts || !args.output) throw new Error('Required --artifacts FROZEN_DIR --output NEW_PRIVATE_DIR');
  const artifacts = await fs.realpath(path.resolve(args.artifacts));
  await fs.mkdir(path.resolve(args.output), { recursive: false, mode: 0o700 });
  const output = await fs.realpath(path.resolve(args.output));
  const sdk = path.join(path.dirname(runtimeRequire.resolve('@thatopen/fragments')), 'index.mjs');
  const worker = path.join(path.dirname(sdk), 'Worker/worker.mjs');
  const threeRoot = path.dirname(path.dirname(runtimeRequire.resolve('three')));
  const webIfc = path.join(path.dirname(runtimeRequire.resolve('web-ifc')), 'web-ifc-api.js');
  const animation = path.join(repo, 'packages/bim-viewer-runtime/src/viewer-semantic-explosion-animation.mjs');
  const sources = new Map([['model.frag', path.join(artifacts, 'model.frag')], ['source.ifc', path.join(artifacts, 'source.ifc')],
    ['manifest.json', path.join(artifacts, 'manifest.json')], ['component-index.json', path.join(artifacts, 'component-index.json')],
    ['animation.mjs', animation], ['sdk.mjs', sdk], ['worker.mjs', worker], ['three.module.js', path.join(threeRoot, 'build/three.module.js')],
    ['three.core.js', path.join(threeRoot, 'build/three.core.js')], ['probe.cjs', __filename]]);
  const report = { status: 'RUNNING', scope: args['derive-fixture'] === 'true' ? 'DERIVED_PUBLIC_EDITOR_MULTIGT_FIXTURE' : 'CONTROLLED_MULTIGT_SHADER_MAPPING', startedAt: new Date().toISOString(), artifacts, output, stages: [], frames: [], errors: [],
    parameters: { camera: 'FIXED_ORTHOGRAPHIC', worldDisplacement: [0, 8, 0], progress: args.sequence === 'full' ? [0, .5, 1, 0] : [0, .6, 0], lod: 'PRIVATE_FIXTURE_PUBLIC_ALL_VISIBLE', softwareRendererAllowed: false, workerCount: 2,
      deriveFixture: args['derive-fixture'] === 'true', resetStrategy: args['derive-fixture'] === 'true' ? 'IMMUTABLE_DERIVED_FIXTURE_RELOAD' : 'IMMUTABLE_SOURCE_RELOAD', perFrameEditorCalls: false, fixtureSavePermitted: args['derive-fixture'] === 'true', animationSaveCalled: false, browserOwnership: 'LAUNCH_NEW_CHROME_FOR_TESTING_NO_EXTERNAL_CDP_ATTACH' }, sourceHashes: {} };
  for (const [name, filename] of sources) { const bytes = await fs.readFile(filename); report.sourceHashes[name] = { path: filename, sizeBytes: bytes.length, sha256: sha(bytes) }; }
  if (report.sourceHashes['model.frag'].sha256 !== expectedFragmentSha || report.sourceHashes['model.frag'].sizeBytes !== 1060) throw new Error('Unexpected frozen fixture');
  const { stdout: gitHead } = await promisify(execFile)('git', ['rev-parse', 'HEAD'], { cwd: repo }); report.runtimeGitHead = gitHead.trim();
  report.runtimePackageVersion = JSON.parse(await fs.readFile(path.join(repo, 'packages/bim-viewer-runtime/package.json'))).version;
  report.runtimePackageVersionIsContextOnly = true;
  const exact = new Map([['/animation.mjs', animation], ['/sdk.mjs', sdk], ['/worker.mjs', worker], ['/model.frag', sources.get('model.frag')], ['/web-ifc.js', webIfc]]);
  const html = `<!doctype html><meta charset="utf-8"><style>html,body{margin:0}canvas{display:block;width:1400px;height:560px}</style><canvas width="1400" height="560"></canvas><script type="importmap">{"imports":{"three":"/three/build/three.module.js","three/":"/three/","@thatopen/fragments":"/sdk.mjs","web-ifc":"/web-ifc.js"}}</script><script type="module">window.__deriveFixture=${args['derive-fixture'] === 'true'};window.__fullSequence=${args.sequence === 'full'};window.probe=(${browserProbe.toString()})();</script>`;
  const server = http.createServer(async (request, response) => {
    try {
      const pathname = new URL(request.url, 'http://127.0.0.1').pathname;
      if (pathname === '/') { response.setHeader('content-type', 'text/html'); response.end(html); return; }
      if (pathname === '/favicon.ico') { response.writeHead(204); response.end(); return; }
      let filename = exact.get(pathname);
      if (!filename && pathname.startsWith('/three/')) { const candidate = path.resolve(threeRoot, pathname.slice(7)); if (candidate.startsWith(threeRoot + path.sep)) filename = candidate; }
      if (!filename) { response.writeHead(404); response.end(); return; }
      response.setHeader('content-type', /\.(mjs|js)$/.test(filename) ? 'text/javascript' : 'application/octet-stream'); response.end(await fs.readFile(filename));
    } catch (error) { report.errors.push({ kind: 'HTTP', message: error.message }); response.writeHead(500); response.end(); }
  });
  let browser, context, timer;
  try {
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    const playwright = require(args['playwright-module'] || 'playwright');
    const executablePath = args['chrome-path'] || '/Users/vc/Library/Caches/ms-playwright/chromium-1234/chrome-mac-arm64/Google Chrome for Testing.app/Contents/MacOS/Google Chrome for Testing';
    report.browser = { executablePath, executableSha256: sha(await fs.readFile(executablePath)), owned: true, attachedToUserBrowser: false, launchArgs: ['--use-angle=metal', '--renderer-process-limit=1', '--js-flags=--max-old-space-size=1536'] };
    browser = await playwright.chromium.launch({ executablePath, headless: true, args: report.browser.launchArgs }); report.browser.version = browser.version();
    const cdp = await browser.newBrowserCDPSession();
    report.browser.processes = (await cdp.send('SystemInfo.getProcessInfo')).processInfo;
    report.browser.systemInfo = await cdp.send('SystemInfo.getInfo');
    context = await browser.newContext({ viewport: { width: 1400, height: 560 }, deviceScaleFactor: 1 });
    const url = `http://127.0.0.1:${server.address().port}/`;
    await context.route('**/*', route => new URL(route.request().url()).origin === new URL(url).origin ? route.continue() : route.abort());
    const page = await context.newPage();
    page.on('pageerror', error => report.errors.push({ kind: 'PAGE', message: error.message }));
    page.on('console', message => { if (message.type() === 'error') report.errors.push({ kind: 'CONSOLE', message: message.text() }); });
    await page.exposeFunction('recordStage', async event => { report.stages.push(event); await fs.writeFile(path.join(output, 'progress.json'), JSON.stringify(report, null, 2) + '\n'); process.stdout.write(JSON.stringify({ stage: event.name }) + '\n'); });
    await page.exposeFunction('recordFrames', async frames => {
      report.frames = [];
      for (let i = 0; i < frames.length; i++) { const { png, ...details } = frames[i]; const filename = `frame-${String(i).padStart(2, '0')}-${details.name}.png`; const bytes = Buffer.from(png.split(',')[1], 'base64'); await fs.writeFile(path.join(output, filename), bytes); report.frames.push({ ...details, filename, sha256: sha(bytes) }); }
    });
    await page.exposeFunction('recordDerivedFixture', async payload => {
      const { bytesBase64, ...details } = payload; const bytes = Buffer.from(bytesBase64, 'base64');
      const filename = 'derived-public-editor-multigt.frag'; await fs.writeFile(path.join(output, filename), bytes, { flag: 'wx' });
      report.derivedFixture = { ...details, filename, sizeBytes: bytes.length, sha256: sha(bytes),
        sourceLineage: { originalFragment: report.sourceHashes['model.frag'], originalIfc: report.sourceHashes['source.ifc'] } };
      await fs.writeFile(path.join(output, 'fixture-derivation.json'), JSON.stringify(report.derivedFixture, null, 2) + '\n', { flag: 'wx' });
    });
    report.result = await Promise.race([(async () => { await page.goto(url, { waitUntil: 'domcontentloaded' }); return page.evaluate(() => window.probe); })(),
      new Promise((_, reject) => { timer = setTimeout(() => reject(new Error('CONTROLLED_MULTIGT_DEADLINE_60000MS')), 60000); })]);
    if (report.errors.length) throw new Error('Page/console/shader errors present');
    if (!report.stages.some(stage => stage.name === 'dispose-complete' && stage.completed)) throw new Error('Missing explicit dispose completion');
    report.status = report.scope === 'DERIVED_PUBLIC_EDITOR_MULTIGT_FIXTURE' ? 'PASSED_DERIVED_PUBLIC_EDITOR_MULTIGT_FIXTURE' : 'PASSED_CONTROLLED_MULTIGT_SHADER_MAPPING';
  } catch (error) { report.status = 'FAILED_CONTROLLED_MULTIGT_SHADER_MAPPING'; report.failure = { name: error.name, message: error.message, stack: error.stack }; }
  finally {
    clearTimeout(timer); await context?.close(); await browser?.close(); report.browserClosed = true;
    await new Promise(resolve => server.close(resolve));
    report.sourceUnchanged = {};
    for (const [name, filename] of sources) report.sourceUnchanged[name] = sha(await fs.readFile(filename)) === report.sourceHashes[name].sha256;
    if (Object.values(report.sourceUnchanged).some(value => !value)) report.status = 'FAILED_SOURCE_CHANGED';
    report.finishedAt = new Date().toISOString();
    await fs.writeFile(path.join(output, 'report.json'), JSON.stringify(report, null, 2) + '\n', { flag: 'wx' });
    process.stdout.write(JSON.stringify({ status: report.status, output, failure: report.failure, frames: report.frames.length, errors: report.errors }) + '\n');
    process.exitCode = report.status.startsWith('PASSED_') ? 0 : 1;
  }
})().catch(error => { console.error(error); process.exitCode = 1; });

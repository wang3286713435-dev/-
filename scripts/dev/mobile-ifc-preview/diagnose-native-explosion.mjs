#!/usr/bin/env node
// Isolated diagnostic only. Does not modify the viewer or any model artifact.
import fs from 'node:fs/promises';
import path from 'node:path';
import http from 'node:http';
import crypto from 'node:crypto';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const repo = fileURLToPath(new URL('../../../', import.meta.url));
const runtimeRequire = createRequire(path.join(repo, 'packages/bim-viewer-runtime/package.json'));
const require = createRequire(import.meta.url);
const args = Object.fromEntries(process.argv.slice(2).reduce((all, value, i, values) => {
  if (value.startsWith('--')) all.push([value.slice(2), values[i + 1]]);
  return all;
}, []));
if (!args.artifacts || !args.output) throw new Error('Required: --artifacts DIR --output NEWDIR');
const artifacts = path.resolve(args.artifacts), output = path.resolve(args.output);
const timeoutMs = Number(args['timeout-ms'] || 60000);
if (!Number.isFinite(timeoutMs) || timeoutMs < 1000 || timeoutMs > 60000) throw new Error('Timeout must be 1000..60000ms');
await fs.mkdir(output, { recursive: false, mode: 0o700 });
const sha = data => crypto.createHash('sha256').update(data).digest('hex');
const fragmentPath = path.join(artifacts, 'model.frag');
const originalBytes = await fs.readFile(fragmentPath);
const manifestBytes = await fs.readFile(path.join(artifacts, 'manifest.json'));
const manifest = JSON.parse(manifestBytes);
const indexBytes = await fs.readFile(path.join(artifacts, 'component-index.json'));
const fragmentDescriptor = manifest.artifacts.find(x => x.path === 'model.frag');
if (!fragmentDescriptor || sha(originalBytes) !== fragmentDescriptor.checksum) throw new Error('Source fragment hash mismatch');
const sdk = path.join(path.dirname(runtimeRequire.resolve('@thatopen/fragments')), 'index.mjs');
const sdkRoot = path.dirname(sdk);
const threeRoot = path.dirname(path.dirname(runtimeRequire.resolve('three')));
const webIfc = path.join(path.dirname(runtimeRequire.resolve('web-ifc')), 'web-ifc-api.js');
const playwright = args['playwright-module'] ? require(path.resolve(args['playwright-module'])) : require('playwright');
const report = { status: 'RUNNING_ISOLATED_NATIVE_EDITOR_DIAGNOSTIC', startedAt: new Date().toISOString(),
  sourceSha256: manifest.source.checksum, fragmentSha256: sha(originalBytes), sourceSizeBytes: manifest.source.sizeBytes,
  manifestSha256: sha(manifestBytes), sdkSha256: sha(await fs.readFile(sdk)),
  parameters: { progress: 0.125, displacementFactor: 0.14, deadlineMs: timeoutMs, maxWorkers: 2,
    browserJsHeapLimitMiB: 1536, perFrameEdits: false, saveCalled: false, lodMode: 'DEFAULT' }, stages: [], consoleErrors: [] };

async function browserProbe() {
  const THREE = await import('three');
  const { FragmentsModels, EditRequestType } = await import('@thatopen/fragments');
  const stage = async (name, data = {}) => {
    window.__stage = name;
    await window.recordStage({ name, atMs: performance.now(), heap: performance.memory ? {
      usedJSHeapSize: performance.memory.usedJSHeapSize, totalJSHeapSize: performance.memory.totalJSHeapSize,
      jsHeapSizeLimit: performance.memory.jsHeapSizeLimit } : null, ...data });
  };
  const timed = async (name, action) => { const start = performance.now(); const result = await action();
    await stage(name, { elapsedMs: performance.now() - start }); return result; };
  let core;
  try {
    const source = new Uint8Array(await (await fetch('/model.frag')).arrayBuffer());
    const index = (await (await fetch('/component-index.json')).json()).components;
    const ids = index.map(x => x.localId);
    const camera = new THREE.PerspectiveCamera(60, 1, 0.01, 100000);
    core = new FragmentsModels('/worker.mjs', { maxWorkers: 2 });
    const model = await timed('source-loaded', () => core.load(source, { modelId: 'isolated-native-explosion-probe', camera }));
    const box = model.box, center = box.getCenter(new THREE.Vector3()), diagonal = box.getSize(new THREE.Vector3()).length();
    camera.position.copy(center).add(new THREE.Vector3(diagonal, diagonal, diagonal)); camera.lookAt(center);
    camera.updateMatrixWorld(true); await core.update(true);
    const [transforms, boxes] = await timed('base-metadata', () => Promise.all([model.getGlobalTransforms(), model.getBoxes(ids)]));
    if (boxes.length !== ids.length) throw new Error('Box identity alignment mismatch');
    const offsets = new Map(ids.map((id, i) => {
      const direction = boxes[i].getCenter(new THREE.Vector3()).sub(center);
      if (direction.lengthSq() > 1e-20) direction.normalize();
      return [id, direction.multiplyScalar(diagonal * 0.14 * 0.125)];
    }));
    const inverseLinear = new THREE.Matrix3().setFromMatrix4(model.object.matrixWorld).invert();
    const actions = [...transforms].map(([localId, data]) => {
      const world = offsets.get(data.itemId); if (!world) throw new Error('Unbound semantic transform');
      const delta = world.clone().applyMatrix3(inverseLinear);
      return { type: EditRequestType.UPDATE_GLOBAL_TRANSFORM, localId,
        data: { ...data, position: data.position.map((value, i) => value + delta.getComponent(i)) } };
    });
    const testIds = [ids[0], ids[Math.floor(ids.length / 2)], ids.at(-1)];
    const originalVisibility = await model.getVisible(testIds);
    await stage('before-edit', { actionCount: actions.length, semanticCount: ids.length, testIds, originalVisibility,
      box: { min: box.min.toArray(), max: box.max.toArray() }, modelCount: core.models.list.size });
    await timed('editor-batch-complete', () => core.editor.edit(model.modelId, actions, { removeRedo: true }));
    const deltaModels = [...core.models.list.values()].filter(x => x.parentModelId === model.modelId);
    if (deltaModels.length !== 1) throw new Error('Expected exactly one public delta model');
    const delta = deltaModels[0];
    const deltaGeometryIds = await delta.getItemsIdsWithGeometry();
    const deltaBoxes = await delta.getBoxes(testIds);
    const bboxChecks = testIds.map((localId, i) => {
      const base = boxes[ids.indexOf(localId)]; const moved = deltaBoxes[i];
      const displacement = moved.getCenter(new THREE.Vector3()).sub(base.getCenter(new THREE.Vector3()));
      return { localId, expectedOffset: offsets.get(localId).toArray(), observedOffset: displacement.toArray(),
        error: displacement.distanceTo(offsets.get(localId)), baseSize: base.getSize(new THREE.Vector3()).toArray(),
        deltaSize: moved.getSize(new THREE.Vector3()).toArray() };
    });
    const rawBuffer = await timed('delta-buffer-measured', () => delta.getBuffer(true));
    const deltaRawBytes = rawBuffer.byteLength;
    const chosen = index.find(x => x.ifcClass !== 'IfcSpace').localId;
    const geometry = (await delta.getItemsGeometry([chosen]))[0]?.[0];
    let raycast = null;
    if (geometry?.indices.length >= 3) {
      const points = [0, 1, 2].map(i => new THREE.Vector3().fromArray(geometry.positions, geometry.indices[i] * 3)
        .applyMatrix4(geometry.transform).applyMatrix4(delta.object.matrixWorld));
      const hitPoint = points.reduce((sum, p) => sum.add(p), new THREE.Vector3()).divideScalar(3);
      const normal = new THREE.Vector3().subVectors(points[1], points[0]).cross(new THREE.Vector3().subVectors(points[2], points[0])).normalize();
      const pickCamera = new THREE.PerspectiveCamera(40, 1, 0.0001, 1000);
      pickCamera.position.copy(hitPoint).addScaledVector(normal, 0.2); pickCamera.up.set(0, 0, 1);
      if (Math.abs(normal.z) > 0.95) pickCamera.up.set(0, 1, 0);
      pickCamera.lookAt(hitPoint); pickCamera.updateMatrixWorld(true);
      const dom = document.querySelector('canvas'), mouse = new THREE.Vector2(300, 300);
      const summarize = hit => hit ? { localId: hit.localId, modelId: hit.fragments.modelId,
        publicDelta: hit.fragments.parentModelId === model.modelId, point: hit.point.toArray(), distance: hit.distance } : null;
      raycast = { targetLocalId: chosen, delta: summarize(await delta.raycast({ camera: pickCamera, dom, mouse })),
        original: summarize(await model.raycast({ camera: pickCamera, dom, mouse })) };
    }
    await stage('delta-verified', { deltaModelId: delta.modelId, deltaRawBytes, deltaGeometryCount: deltaGeometryIds.length,
      bboxChecks, raycast, modelCount: core.models.list.size,
      requests: (await core.editor.getModelRequests(model.modelId)).requests.length });
    // Replace the pending target from immutable base transforms. Public history
    // selection keeps the currently displayed delta alive until its replacement
    // has loaded; removeRedo ensures requests do not accumulate each drag.
    const secondActions = [...transforms].map(([localId, data]) => {
      const offset = offsets.get(data.itemId).clone().multiplyScalar(2).applyMatrix3(inverseLinear);
      return { type: EditRequestType.UPDATE_GLOBAL_TRANSFORM, localId,
        data: { ...data, position: data.position.map((value, i) => value + offset.getComponent(i)) } };
    });
    await timed('second-target-history-rewound', () => core.editor.selectRequest(model.modelId, -1));
    await timed('second-target-editor-complete', () => core.editor.edit(model.modelId, secondActions, { removeRedo: true }));
    const secondDeltaModels = [...core.models.list.values()].filter(x => x.parentModelId === model.modelId);
    const secondDelta = secondDeltaModels[0];
    const secondBoxes = await secondDelta.getBoxes(testIds);
    const secondTarget = { progress: 0.25, modelCount: core.models.list.size, deltaCount: secondDeltaModels.length,
      oldDeltaRegistered: core.models.list.has(delta.modelId), newDeltaModelId: secondDelta.modelId,
      requestCount: (await core.editor.getModelRequests(model.modelId)).requests.length,
      redoCount: (await core.editor.getModelRequests(model.modelId)).undoneRequests.length,
      bboxErrors: secondBoxes.map((b, i) => b.getCenter(new THREE.Vector3())
        .sub(boxes[ids.indexOf(testIds[i])].getCenter(new THREE.Vector3()))
        .distanceTo(offsets.get(testIds[i]).clone().multiplyScalar(2))) };
    await stage('second-target-verified', secondTarget);
    await timed('official-reset-complete', () => core.editor.reset(model.modelId));
    await core.update(true);
    const resetState = { modelCount: core.models.list.size, requests: (await core.editor.getModelRequests(model.modelId)).requests.length,
      undoneRequests: (await core.editor.getModelRequests(model.modelId)).undoneRequests.length,
      visible: await model.getVisible(testIds), testIds, deltaRegistryIds: [...core.models.list.keys()].filter(x => x !== model.modelId),
      deltaChildCount: model.object.children.filter(x => x === secondDelta.object).length, deltaModelIdProperty: model.deltaModelId };
    await stage('reset-verified', resetState);
    // The pinned SDK reset leaves hidden-for-edit visibility behind. Validate a
    // clean public disposal/reload instead of mutating internal worker state.
    const restoreStart = performance.now();
    await core.disposeModel(model.modelId);
    const restored = await core.load(new Uint8Array(await (await fetch('/model.frag')).arrayBuffer()),
      { modelId: model.modelId, camera });
    await core.update(true);
    const restoredBoxes = await restored.getBoxes(testIds);
    const restoredVisibility = await restored.getVisible(ids);
    const restoreState = { elapsedMs: performance.now() - restoreStart, modelCount: core.models.list.size,
      geometryCount: (await restored.getItemsIdsWithGeometry()).length,
      visibilityCount: restoredVisibility.length, everyGeometryVisible: restoredVisibility.every(x => x === true),
      requests: (await core.editor.getModelRequests(restored.modelId)).requests.length,
      deltaModelId: restored.deltaModelId,
      bboxCenterErrors: restoredBoxes.map((b, i) => b.getCenter(new THREE.Vector3())
        .distanceTo(boxes[ids.indexOf(testIds[i])].getCenter(new THREE.Vector3()))) };
    await stage('public-dispose-reload-restored', restoreState);
    await stage('complete', { deltaRawBytes, bboxChecks, raycast, secondTarget, resetState, restoreState });
    return { status: 'NATIVE_EDITOR_DIAGNOSTIC_COMPLETE', actionCount: actions.length, deltaRawBytes,
      deltaGeometryCount: deltaGeometryIds.length, bboxChecks, raycast, secondTarget, resetState, restoreState };
  } finally { if (core) await core.dispose(); }
}

const html = `<!doctype html><meta charset="utf-8"><canvas width="600" height="600" style="width:600px;height:600px"></canvas>
<script type="importmap">{"imports":{"three":"/three/build/three.module.js","three/":"/three/","@thatopen/fragments":"/sdk.mjs","web-ifc":"/web-ifc.js"}}</script>
<script type="module">window.probe = (${browserProbe.toString()})();</script>`;
const server = http.createServer(async (request, response) => {
  try {
    const pathname = new URL(request.url, 'http://127.0.0.1').pathname;
    if (pathname === '/') { response.setHeader('content-type', 'text/html'); response.end(html); return; }
    const exact = new Map([['/sdk.mjs', sdk], ['/worker.mjs', path.join(sdkRoot, 'Worker/worker.mjs')],
      ['/web-ifc.js', webIfc], ['/model.frag', fragmentPath], ['/component-index.json', path.join(artifacts, 'component-index.json')]]);
    let target = exact.get(pathname);
    if (!target && pathname.startsWith('/three/')) { target = path.resolve(threeRoot, pathname.slice(7));
      if (!target.startsWith(threeRoot + path.sep)) target = undefined; }
    if (!target) { response.writeHead(404); response.end(); return; }
    response.setHeader('content-type', /\.(mjs|js)$/.test(target) ? 'text/javascript' : 'application/octet-stream');
    response.end(await fs.readFile(target));
  } catch { response.writeHead(500); response.end(); }
});
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
const url = `http://127.0.0.1:${server.address().port}/`;
let browser;
let deadlineTimer;
let memoryTimer;
let memorySampling = false;
report.browserProcessMemory = { method: 'CURRENT_LAUNCHED_BROWSER_CDP_SystemInfo_getProcessInfo_then_exact_PID_ps_RSS',
  includesOtherSystemBrowsers: false, samples: 0, peakSumRssBytes: 0, observations: [] };
try {
  browser = await playwright.chromium.launch({ headless: true,
    args: ['--disable-gpu', '--renderer-process-limit=1', '--js-flags=--max-old-space-size=1536'] });
  const cdp = await browser.newBrowserCDPSession();
  const sampleMemory = async () => {
    if (memorySampling) return;
    memorySampling = true;
    try {
      const { processInfo } = await cdp.send('SystemInfo.getProcessInfo');
      const pids = processInfo.map(x => Number(x.id)).filter(x => Number.isInteger(x) && x > 0);
      const { stdout } = await promisify(execFile)('ps', ['-o', 'pid=,rss=', '-p', pids.join(',')]);
      const rss = stdout.trim().split('\n').map(line => Number(line.trim().split(/\s+/)[1]) * 1024).filter(Number.isFinite);
      const sumRssBytes = rss.reduce((a, b) => a + b, 0);
      report.browserProcessMemory.samples++;
      report.browserProcessMemory.peakSumRssBytes = Math.max(report.browserProcessMemory.peakSumRssBytes, sumRssBytes);
      report.browserProcessMemory.observations.push({ at: new Date().toISOString(),
        afterStage: report.stages.at(-1)?.name ?? 'browser-starting', pids, sumRssBytes });
    } catch (error) { report.browserProcessMemory.measurementError = error.message; }
    finally { memorySampling = false; }
  };
  await sampleMemory();
  memoryTimer = setInterval(sampleMemory, 100);
  const context = await browser.newContext({ viewport: { width: 600, height: 600 } });
  await context.route('**/*', route => new URL(route.request().url()).origin === new URL(url).origin ? route.continue() : route.abort());
  const page = await context.newPage();
  page.on('pageerror', error => report.consoleErrors.push(error.message));
  await page.exposeFunction('recordStage', async event => { report.stages.push(event);
    await fs.writeFile(path.join(output, 'progress.json'), JSON.stringify(report, null, 2) + '\n');
    console.log(JSON.stringify({ stage: event.name, elapsedMs: event.elapsedMs, heap: event.heap })); });
  const deadline = new Promise((_, reject) => { deadlineTimer = setTimeout(() => reject(new Error('DIAGNOSTIC_DEADLINE_60000MS')), timeoutMs); });
  report.result = await Promise.race([(async () => { await page.goto(url, { waitUntil: 'domcontentloaded', timeout: timeoutMs });
    return page.evaluate(() => window.probe); })(), deadline]);
  report.status = 'COMPLETED';
} catch (error) { report.status = 'FAILED_OR_TIMED_OUT'; report.error = { name: error.name, message: error.message }; }
finally {
  clearTimeout(deadlineTimer);
  clearInterval(memoryTimer);
  await browser?.close(); await new Promise(resolve => server.close(resolve));
  report.fragmentUnchanged = sha(await fs.readFile(fragmentPath)) === sha(originalBytes);
  report.finishedAt = new Date().toISOString();
  await fs.writeFile(path.join(output, 'report.json'), JSON.stringify(report, null, 2) + '\n', { flag: 'wx' });
  console.log(JSON.stringify({ status: report.status, output, fragmentUnchanged: report.fragmentUnchanged, error: report.error }));
}
process.exitCode = report.status === 'COMPLETED' ? 0 : 1;

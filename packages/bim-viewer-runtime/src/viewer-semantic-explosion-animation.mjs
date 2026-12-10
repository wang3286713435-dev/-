import { DataTexture, FloatType, RGBAFormat, NearestFilter, InstancedBufferGeometry, InstancedBufferAttribute, Float32BufferAttribute, Mesh, Vector3, Matrix3, Vector2, Color, SRGBColorSpace, ShaderMaterial } from 'three';

const MAX_INTERNAL_ITEMS = 1_000_000;
const METADATA_BATCH_SIZE = 16_384;
const pendingMetadataReads = new WeakMap();
const activeAnimations = new WeakSet();
const abortError = () => new DOMException('Semantic animation cancelled', 'AbortError');
function checkAbort(signal) { if (signal?.aborted) throw abortError(); }
function abortable(promise, signal) {
  const pending = Promise.resolve(promise);
  if (!signal) return pending;
  if (signal.aborted) { pending.catch(() => {}); return Promise.reject(abortError()); }
  return new Promise((resolve, reject) => {
    let done = false;
    const finish = (callback, value) => {
      if (done) return; done = true;
      signal.removeEventListener('abort', cancel); callback(value);
    };
    const cancel = () => finish(reject, abortError());
    signal.addEventListener('abort', cancel, { once: true });
    pending.then(value => finish(resolve, value), error => finish(reject, error));
  });
}
function readMetadata(model, read, signal) {
  checkAbort(signal);
  // Public RPCs cannot be cancelled. Keep an outstanding read registered until
  // its actual completion, so repeated cancelled preparations cannot pile up RPCs.
  if (pendingMetadataReads.has(model)) throw new Error('Semantic metadata read already in flight');
  const pending = Promise.resolve().then(() => { checkAbort(signal); return read(); });
  pendingMetadataReads.set(model, pending);
  const release = () => { if (pendingMetadataReads.get(model) === pending) pendingMetadataReads.delete(model); };
  pending.then(release, release);
  return abortable(pending, signal);
}
function checkedTransformIds(value) {
  if ((!Array.isArray(value) && !ArrayBuffer.isView(value)) || !value.length || value.length > MAX_INTERNAL_ITEMS) {
    throw new Error('Invalid semantic offset count');
  }
  const ids = Array.from(value);
  if (ids.some(id => !Number.isSafeInteger(id) || id < 0) || new Set(ids).size !== ids.length) {
    throw new Error('Invalid or duplicate global transform identity');
  }
  return ids;
}

// Pinned 3.4.7 Shell ids encode global-transform ordinal + 1. The public GT-id
// vector has that ordinal order; metadata Map keys explicitly bind each GT id
// to its public localId. Repeated owners use equal texels, never a deduped zip.
export async function buildSemanticOffsetTexture(model, worldOffsets, { signal } = {}) {
  checkAbort(signal);
  const ids = checkedTransformIds(await readMetadata(model, () => model.getGlobalTransformsIds(), signal));
  const count = ids.length, internalLocalIds = new Array(count), localIds = [], texelIndexByLocalId = new Map();
  const width = Math.min(count, 2048), height = Math.ceil(count / width);
  const data = new Float32Array(width * height * 4);
  let metadataBatches = 0;
  for (let start = 0; start < count; start += METADATA_BATCH_SIZE) {
    checkAbort(signal);
    const batch = ids.slice(start, start + METADATA_BATCH_SIZE);
    const requested = new Set(batch);
    const records = await readMetadata(model, () => model.getGlobalTransforms(batch), signal);
    checkAbort(signal); metadataBatches++;
    if (!(records instanceof Map) || records.size !== batch.length || [...records.keys()].some(id => !requested.has(id))) {
      throw new Error('Incomplete global transform identity mapping');
    }
    for (let offsetIndex = 0; offsetIndex < batch.length; offsetIndex++) {
      const ordinal = start + offsetIndex, record = records.get(batch[offsetIndex]);
      const localId = record?.itemId;
      if (!Number.isSafeInteger(localId) || localId <= 0) throw new Error('Unknown semantic geometry owner');
      if (!worldOffsets.has(localId)) throw new Error('Missing finite world offset');
      const offset = worldOffsets.get(localId), xyz = Array.isArray(offset) ? offset : offset?.toArray?.();
      if (!xyz || xyz.length !== 3 || !xyz.every(value => Number.isFinite(value) && Number.isFinite(Math.fround(value)))) {
        throw new Error('Missing finite world offset');
      }
      internalLocalIds[ordinal] = localId;
      if (!texelIndexByLocalId.has(localId)) { texelIndexByLocalId.set(localId, ordinal); localIds.push(localId); }
      data.set([...xyz, 1], ordinal * 4);
    }
  }
  if (texelIndexByLocalId.size !== worldOffsets.size) throw new Error('Incomplete semantic world offset coverage');
  const after = checkedTransformIds(await readMetadata(model, () => model.getGlobalTransformsIds(), signal));
  checkAbort(signal);
  if (after.length !== ids.length || after.some((id, index) => id !== ids[index])) throw new Error('Global transform identities changed during animation preparation');
  const texture = new DataTexture(data, width, height, RGBAFormat, FloatType);
  texture.minFilter = NearestFilter; texture.magFilter = NearestFilter;
  texture.generateMipmaps = false; texture.needsUpdate = true;
  return { texture, localIds, internalLocalIds, texelIndexByLocalId, metadataBatches };
}

const lookupShader = `
uniform sampler2D semanticOffsets;
uniform vec2 semanticTextureSize;
uniform float semanticCoefficient;
uniform mat3 semanticWorldToLocal;
vec3 semanticOffset(float itemIndex) {
  vec2 uv = vec2(mod(itemIndex, semanticTextureSize.x) + 0.5,
    floor(itemIndex / semanticTextureSize.x) + 0.5) / semanticTextureSize;
  vec3 semanticOffsetWorld = texture2D(semanticOffsets, uv).xyz;
  return semanticWorldToLocal * semanticOffsetWorld * semanticCoefficient;
}
`;

export function patchSemanticExplosionShader(shader, uniforms, kind = 'shell') {
  Object.assign(shader.uniforms, uniforms);
  if (kind !== 'shell' || !shader.vertexShader.includes('#include <project_vertex>')) throw new Error('Unsupported Shell shader');
  shader.vertexShader = `attribute vec4 id;\n${lookupShader}\n${shader.vertexShader}`.replace('#include <project_vertex>', `
  float semanticItem = dot(id, vec4(16777216.0, 65536.0, 256.0, 1.0)) - 1.0;
  transformed += semanticOffset(semanticItem);
  #include <project_vertex>`);
}

function wireColor(value, fallback) {
  if (value?.isColor) return value.clone();
  if (value && [value.r, value.g, value.b].every(Number.isFinite)) {
    return new Color().setRGB(value.r, value.g, value.b, SRGBColorSpace);
  }
  if (value !== undefined && value !== null) return new Color(value);
  return fallback.clone();
}

/** Public WIRES returns two endpoints per representation part, with localId and
 * sample transform. This temporary lower LOD covers all semantic items; it does
 * not pretend to identify the original native Wire instances. No SHELL vertex
 * buffer is read or cloned, and no highlight/visibility API is mutated. */
export async function buildSemanticWireOverlay(model, localIds, template, {
  styleFor, isVisible, texelIndexFor, signal, maxWireSegments = 200_000,
} = {}) {
  checkAbort(signal);
  if (!Array.isArray(localIds) || !localIds.length || localIds.length > maxWireSegments || new Set(localIds).size !== localIds.length) {
    throw new Error('Invalid or excessive public Wire identities');
  }
  const parts = await readMetadata(model, () => model.getItemsGeometry(localIds, 1), signal);
  const visible = isVisible ? await abortable(Promise.all(localIds.map(id => isVisible(id))), signal)
    : await readMetadata(model, () => model.getVisible(localIds), signal);
  const highlights = styleFor ? null : await readMetadata(model, () => model.getHighlight(localIds), signal);
  checkAbort(signal);
  if (!Array.isArray(parts) || parts.length !== localIds.length || visible.length !== localIds.length
    || (highlights && highlights.length !== localIds.length)) throw new Error('Incomplete public Wire identity or appearance');
  const fallbackColor = template.uniforms.lodColor?.value ?? new Color(0xcccccc);
  const fallbackOpacity = template.uniforms.lodOpacity?.value ?? 1;
  const records = [], covered = new Set();
  let sourceBytes = 0;
  const first = new Vector3(), last = new Vector3();
  for (let index = 0; index < localIds.length; index++) {
    checkAbort(signal);
    const localId = localIds[index];
    const rawStyle = styleFor ? styleFor(localId, template) : highlights[index] ?? {};
    const style = rawStyle?.then ? await abortable(rawStyle, signal) : rawStyle;
    checkAbort(signal);
    const semanticIndex = texelIndexFor ? texelIndexFor(localId) : index;
    if (!Number.isSafeInteger(semanticIndex) || semanticIndex < 0 || semanticIndex >= MAX_INTERNAL_ITEMS) throw new Error('Invalid Wire semantic texel');
    const color = wireColor(style?.color, fallbackColor);
    const opacity = style?.opacity ?? fallbackOpacity;
    if (![color.r, color.g, color.b, opacity].every(Number.isFinite) || opacity < 0 || opacity > 1) throw new Error('Invalid Wire presentation style');
    for (const part of parts[index]) {
      if (part.localId !== localId || !part.positions || part.positions.length !== 6
        || !part.transform?.elements?.every(Number.isFinite) || ![...part.positions].every(Number.isFinite)) {
        throw new Error('Public WIRES must be identity-bound endpoint pairs');
      }
      first.fromArray(part.positions, 0).applyMatrix4(part.transform);
      last.fromArray(part.positions, 3).applyMatrix4(part.transform);
      records.push({ first: first.toArray(), last: last.toArray(), index: semanticIndex, color, opacity, visible: Boolean(visible[index]) });
      covered.add(localId); sourceBytes += part.positions.byteLength;
      if (records.length > maxWireSegments) throw new Error('Wire overlay segment budget exceeded');
    }
  }
  checkAbort(signal);
  const geometry = new InstancedBufferGeometry();
  // Eight shared billboard corners. Endpoint buffers are new lightweight public
  // copies, not copies of any uploaded native geometry arrays.
  geometry.setAttribute('position', new Float32BufferAttribute([-1,2,0,1,2,0,-1,1,0,1,1,0,-1,0,0,1,0,0,-1,-1,0,1,-1,0], 3));
  geometry.setIndex([0,2,1,2,3,1,2,4,3,4,5,3,4,6,5,6,7,5]);
  geometry.instanceCount = records.length;
  const attribute = (name, size, values) => geometry.setAttribute(name, new InstancedBufferAttribute(new Float32Array(values), size));
  attribute('itemFirst', 3, records.flatMap(x => x.first));
  attribute('itemLast', 3, records.flatMap(x => x.last));
  attribute('itemFilter', 1, records.map(x => x.visible && x.opacity > 0 ? 2 : 0));
  attribute('itemHighlightColor', 3, records.flatMap(x => x.color.toArray()));
  attribute('semanticIndex', 1, records.map(x => x.index));
  attribute('semanticAlpha', 1, records.map(x => x.opacity));
  const material = new ShaderMaterial().copy(template);
  material.transparent = records.some(x => x.opacity < 1);
  material.depthWrite = !material.transparent;
  const mesh = new Mesh(geometry, material);
  mesh.name = 'semantic-explosion-public-wire-overlay'; mesh.frustumCulled = false;
  mesh.onBeforeRender = renderer => { if (material.uniforms.lodSize) renderer.getSize(material.uniforms.lodSize.value); };
  return { mesh, stats: { wireSegments: records.length, wireSemanticCount: covered.size, wireSourceBytes: sourceBytes,
    wireOverlayBytes: Object.values(geometry.attributes).reduce((sum, attr) => sum + attr.array.byteLength, 0),
    wirePresentation: 'ALL_SEMANTIC_PUBLIC_ENDPOINTS_TEMPORARY_LOWER_LOD' } };
}

function patchWireShader(shader, uniforms) {
  const first = 'vec4 rawFirst = vec4(itemFirst, 1.0);', last = 'vec4 rawLast = vec4(itemLast, 1.0);';
  const alpha = 'float alpha = mix(lodOpacity, highlightOpacity, vHighlight);';
  if (!shader.vertexShader.includes(first) || !shader.vertexShader.includes(last) || !shader.fragmentShader.includes(alpha)) {
    throw new Error('Unsupported public Wire material shader');
  }
  Object.assign(shader.uniforms, uniforms);
  shader.vertexShader = `attribute float semanticIndex;\nattribute float semanticAlpha;\nvarying float vSemanticAlpha;\n${lookupShader}\n${shader.vertexShader}`
    .replace(first, 'vSemanticAlpha = semanticAlpha;\nvec4 rawFirst = vec4(itemFirst + semanticOffset(semanticIndex), 1.0);')
    .replace(last, 'vec4 rawLast = vec4(itemLast + semanticOffset(semanticIndex), 1.0);');
  shader.fragmentShader = `varying float vSemanticAlpha;\n${shader.fragmentShader}`.replace(alpha, 'float alpha = vSemanticAlpha;');
}

/** Prepare against an already committed official target model. The caller must
 * keep camera/picking suspended until play settles, and may cover preparation
 * with its previous real frame. Only a scalar shader uniform changes per frame.
 * The official target remains the authority for bounds/raycast and after cleanup.
 * Native worker culling is not changed: SHELL coverage is loaded tiles only;
 * temporary Wire endpoints cover the public semantic collection at lower LOD. */
export async function createSemanticExplosionAnimation({
  model, worldOffsets, settle, requestRender = () => {}, styleFor, isVisible,
  durationMs = 420, requestFrame = callback => requestAnimationFrame(callback),
  cancelFrame = id => cancelAnimationFrame(id), now = () => performance.now(),
  onFrame = () => {}, signal,
}) {
  checkAbort(signal);
  if (typeof settle !== 'function') throw new TypeError('A public pending-update drain is required');
  if (!Number.isFinite(durationMs) || durationMs < 300 || durationMs > 450) throw new RangeError('Semantic animation duration must be 300..450ms');
  if (!model || typeof model !== 'object') throw new TypeError('An active target model is required');
  if (activeAnimations.has(model)) throw new Error('Semantic animation already active for this model');
  const preparedAt = now(), previousFrozen = model.frozen;
  const lifetime = new AbortController();
  activeAnimations.add(model);
  let lookup, overlay, handle, resolvePlay, finished, playing = false;
  let startedAt = 0, frameCount = 0, lastFrameAt = 0, clockStarted = false;
  const states = [], clones = new Set(), coefficient = { value: 0 };
  const stats = { shellTiles: 0, nativeWireTiles: 0, semanticCount: 0, wireSegments: 0,
    perFrameEditorCalls: 0, copiedShellVertexBytes: 0, requestedDurationMs: durationMs };

  function receipt(status) {
    return { ...stats, status, frameCount, actualDurationMs: clockStarted ? Math.max(0, Math.max(lastFrameAt, now()) - startedAt) : 0,
      timelineElapsedMs: clockStarted ? Math.max(0, lastFrameAt - startedAt) : 0,
      finalCoefficient: coefficient.value, restored: states.every(s => s.mesh.material === s.material
        && s.mesh.frustumCulled === s.frustumCulled && (!s.wire || s.mesh.visible === s.visible))
        && model.frozen === previousFrozen, restoredFrozen: previousFrozen };
  }
  function cleanup(status) {
    if (finished) return finished;
    if (handle !== undefined) cancelFrame(handle);
    coefficient.value = 0;
    for (const state of states) {
      if (state.installed && state.mesh.material === state.installed) state.mesh.material = state.material;
      state.mesh.frustumCulled = state.frustumCulled;
      if (state.wire) state.mesh.visible = state.visible;
    }
    overlay?.mesh.removeFromParent();
    overlay?.mesh.geometry.dispose(); overlay?.mesh.material.dispose();
    for (const clone of clones) clone.dispose();
    lookup?.texture.dispose();
    model.frozen = previousFrozen;
    try { requestRender(); } catch { stats.cleanupRenderFailed = true; }
    finished = receipt(status);
    signal?.removeEventListener('abort', onAbort);
    activeAnimations.delete(model);
    lifetime.abort();
    if (status === 'CANCELLED' || status === 'DISPOSED') resolvePlay?.(finished);
    return finished;
  }
  function onAbort() { cleanup('CANCELLED'); }
  signal?.addEventListener('abort', onAbort, { once: true });
  function makeUniforms(mesh) {
    mesh.updateWorldMatrix(true, false);
    return { semanticOffsets: { value: lookup.texture },
      semanticTextureSize: { value: new Vector2(lookup.texture.image.width, lookup.texture.image.height) },
      semanticCoefficient: coefficient,
      semanticWorldToLocal: { value: new Matrix3().setFromMatrix4(mesh.matrixWorld).invert() } };
  }
  try {
    // Frozen would prevent public force-update refreshes. Drain before freezing;
    // no color/highlight/visibility calls are made during preparation or playback.
    await abortable(Promise.resolve().then(() => { checkAbort(lifetime.signal); return settle(); }), lifetime.signal);
    await abortable(Promise.resolve().then(() => { checkAbort(lifetime.signal); return settle(); }), lifetime.signal);
    checkAbort(lifetime.signal);
    model.frozen = true;
    const preparedLookup = await buildSemanticOffsetTexture(model, worldOffsets, { signal: lifetime.signal });
    if (finished || lifetime.signal.aborted) { preparedLookup.texture.dispose(); throw abortError(); }
    lookup = preparedLookup;
    stats.semanticCount = lookup.localIds.length;
    stats.internalItemCount = lookup.internalLocalIds.length;
    stats.metadataBatches = lookup.metadataBatches;
    stats.semanticOffsetBytes = lookup.texture.image.data.byteLength;
    model.object.updateWorldMatrix(true, true);
    for (const mesh of model.tiles.values()) {
      const geometry = mesh.geometry;
      const shell = Boolean(geometry?.getAttribute('id'));
      const wire = Boolean(geometry?.getAttribute('itemFirst'));
      if (!shell && !wire) continue;
      const state = { mesh, geometry, material: mesh.material, frustumCulled: mesh.frustumCulled, visible: mesh.visible, wire };
      states.push(state);
      mesh.frustumCulled = false;
      if (wire) { stats.nativeWireTiles++; continue; }
      stats.shellTiles++;
      const uniforms = makeUniforms(mesh);
      const originals = Array.isArray(mesh.material) ? mesh.material : [mesh.material];
      const materials = originals.map(original => {
        const clone = original.clone(), originalHook = original.onBeforeCompile;
        clone.onBeforeCompile = function(shader, renderer) {
          originalHook?.call(this, shader, renderer);
          patchSemanticExplosionShader(shader, uniforms);
        };
        clone.customProgramCacheKey = () => `${original.customProgramCacheKey()}|semantic-shell-v1`;
        clone.needsUpdate = true; clones.add(clone); return clone;
      });
      state.installed = Array.isArray(mesh.material) ? materials : materials[0];
      mesh.material = state.installed;
    }
    const nativeWire = states.find(x => x.wire);
    if (nativeWire) {
      const template = Array.isArray(nativeWire.material) ? nativeWire.material[0] : nativeWire.material;
      const preparedOverlay = await buildSemanticWireOverlay(model, lookup.localIds, template, { styleFor, isVisible,
        texelIndexFor: id => lookup.texelIndexByLocalId.get(id), signal: lifetime.signal });
      if (finished || lifetime.signal.aborted) {
        preparedOverlay.mesh.geometry.dispose(); preparedOverlay.mesh.material.dispose(); throw abortError();
      }
      overlay = preparedOverlay;
      model.object.add(overlay.mesh);
      const uniforms = makeUniforms(overlay.mesh);
      const originalHook = template.onBeforeCompile;
      overlay.mesh.material.onBeforeCompile = function(shader, renderer) {
        originalHook?.call(this, shader, renderer); patchWireShader(shader, uniforms);
      };
      overlay.mesh.material.customProgramCacheKey = () => `${template.customProgramCacheKey()}|semantic-wire-v1`;
      overlay.mesh.material.needsUpdate = true;
      for (const state of states) if (state.wire) state.mesh.visible = false;
      Object.assign(stats, overlay.stats);
    }
    stats.preparationMs = now() - preparedAt;
  } catch (error) { cleanup('PREPARATION_FAILED'); throw error; }

  return {
    stats: { ...stats },
    async play({ fromProgress, targetProgress, onStart = () => {} } = {}) {
      if (finished || playing) throw new Error('Semantic animation can only play once');
      if (![fromProgress, targetProgress].every(x => Number.isFinite(x) && x >= 0 && x <= 1)) throw new RangeError('Animation progress must be 0..1');
      playing = true; coefficient.value = fromProgress - targetProgress;
      try {
        await abortable(Promise.resolve().then(() => { checkAbort(lifetime.signal); return requestRender(); }), lifetime.signal);
        if (finished) return finished;
        await abortable(Promise.resolve().then(() => { checkAbort(lifetime.signal); return onStart(); }), lifetime.signal);
        if (finished) return finished;
        startedAt = now(); lastFrameAt = startedAt; clockStarted = true;
        return await new Promise((resolve, reject) => {
          resolvePlay = resolve;
          const tick = timestamp => {
            try {
              if (finished) return;
              if (states.some(s => s.mesh.geometry !== s.geometry || (s.installed && s.mesh.material !== s.installed))) {
                throw new Error('Native geometry changed during frozen semantic animation');
              }
              lastFrameAt = timestamp; frameCount++;
              const progress = Math.min(1, Math.max(0, (timestamp - startedAt) / durationMs));
              const eased = progress * progress * (3 - 2 * progress);
              coefficient.value = (fromProgress - targetProgress) * (1 - eased);
              requestRender();
              if (finished) return;
              onFrame({ frameCount, elapsedMs: timestamp - startedAt, coefficient: coefficient.value });
              if (finished) return;
              if (progress === 1) resolve(cleanup('COMPLETED'));
              else handle = requestFrame(tick);
            } catch (error) { cleanup('FAILED'); reject(error); }
          };
          handle = requestFrame(tick);
        });
      } catch (error) { if (finished) return finished; cleanup('FAILED'); throw error; }
    },
    cancel() { const result = cleanup('CANCELLED'); resolvePlay?.(result); return result; },
    dispose() { const result = cleanup('DISPOSED'); resolvePlay?.(result); return result; },
    getCoefficient: () => coefficient.value,
  };
}

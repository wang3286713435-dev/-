import {displayOpacityById} from './viewer-display-opacity.mjs';
/** Shared display policy, independent of IFC/Fragments source material bytes. */
export const DEFAULT_MODEL_MATERIAL_STYLE = Object.freeze({ preset: 'USER_OPACITY', opacityCeiling: 1, overrideSourceOpacity: true });

export function buildMaterialOpacityPlan(sourceOpacityGroups, geometryIds, style = DEFAULT_MODEL_MATERIAL_STYLE,
  skippedMixedIds = []) {
  if (!Number.isFinite(style?.opacityCeiling) || style.opacityCeiling < 0 || style.opacityCeiling > 1) fail('MATERIAL_STYLE_INVALID');
  if (!geometryIds || typeof geometryIds[Symbol.iterator] !== 'function'
    || !Array.isArray(sourceOpacityGroups) || sourceOpacityGroups.length > 256) fail('MATERIAL_OPACITY_SOURCE_INVALID');
  const ids = [...new Set(geometryIds)].sort((a, b) => a - b);
  if (ids.length > 500_000 || ids.some(id => !Number.isSafeInteger(id) || id <= 0)) fail('MATERIAL_OPACITY_SOURCE_INVALID');
  const expected = new Set(ids);
  const display = displayOpacityById(style.displayOpacityGroups ?? [], expected);
  if (!Array.isArray(skippedMixedIds)) fail('MATERIAL_OPACITY_MIXED_INVALID');
  const mixed = new Set(skippedMixedIds);
  if (mixed.size !== skippedMixedIds.length || [...mixed].some(id => !expected.has(id))) fail('MATERIAL_OPACITY_MIXED_INVALID');
  const original = new Map();
  for (const group of sourceOpacityGroups) {
    if (!Number.isFinite(group.opacity) || group.opacity < 0 || group.opacity > 1
      || !Array.isArray(group.localIds)) fail('MATERIAL_OPACITY_SOURCE_INVALID');
    for (const localId of group.localIds) {
      if (!expected.has(localId)) fail('MATERIAL_OPACITY_SOURCE_INVALID');
      if (mixed.has(localId)) fail('MATERIAL_OPACITY_MIXED_INVALID');
      if (original.has(localId) && original.get(localId) !== group.opacity) fail('MATERIAL_OPACITY_MIXED_INVALID');
      original.set(localId, group.opacity);
    }
  }
  if (original.size + mixed.size !== ids.length) fail('MATERIAL_OPACITY_COVERAGE_INVALID');
  const grouped = new Map();
  for (const id of ids) {
    if (mixed.has(id) && !style.overrideSourceOpacity) continue;
    const ceiling = Math.min(style.opacityCeiling, display.get(id) ?? 1);
    const opacity = style.overrideSourceOpacity ? ceiling : Math.min(original.get(id), ceiling);
    if (!grouped.has(opacity)) grouped.set(opacity, []);
    grouped.get(opacity).push(id);
  }
  return Object.freeze({ itemCount: ids.length, supportedItemCount: style.overrideSourceOpacity ? ids.length : original.size, mixedMaterialItemCount: mixed.size,
    skippedMixedIds: Object.freeze(style.overrideSourceOpacity ? [] : [...mixed].sort((a, b) => a - b)), opacityCeiling: style.opacityCeiling, groups: Object.freeze([...grouped]
    .sort(([a], [b]) => a - b).map(([opacity, localIds]) => Object.freeze({ opacity, localIds: Object.freeze(localIds) }))) });
}

/** Read only public raw metadata, never the convenience getter or vertex buffers. */
export async function readModelMaterialOpacitySource({ model, geometryIds, signal }) {
  for (const method of ['getSamples', 'getGlobalTransforms', 'getMaterials']) {
    if (typeof model?.[method] !== 'function') fail('MATERIAL_OPACITY_SOURCE_INVALID');
  }
  if (!geometryIds || typeof geometryIds[Symbol.iterator] !== 'function') fail('MATERIAL_OPACITY_SOURCE_INVALID');
  const ids = [...new Set(geometryIds)].sort((a, b) => a - b);
  if (ids.length > 500_000 || ids.some(id => !Number.isSafeInteger(id) || id <= 0)) fail('MATERIAL_OPACITY_SOURCE_INVALID');
  checkAborted(signal);
  const [samples, transforms, materials] = await Promise.all([
    model.getSamples(), model.getGlobalTransforms(), model.getMaterials(),
  ]);
  checkAborted(signal);
  if (!(samples instanceof Map) || !(transforms instanceof Map) || !(materials instanceof Map)) fail('MATERIAL_OPACITY_SOURCE_INVALID');
  const expected = new Set(ids);
  const alphas = new Map();
  for (const sample of samples.values()) {
    if (!Number.isSafeInteger(sample?.item) || sample.item < 0
      || !Number.isSafeInteger(sample.material) || sample.material < 0) fail('MATERIAL_OPACITY_SOURCE_INVALID');
    const transform = transforms.get(sample.item);
    const material = materials.get(sample.material);
    if (!Number.isSafeInteger(transform?.itemId) || !expected.has(transform.itemId)
      || !Number.isInteger(material?.a) || material.a < 0 || material.a > 255) fail('MATERIAL_OPACITY_SOURCE_INVALID');
    if (!alphas.has(transform.itemId)) alphas.set(transform.itemId, new Set());
    alphas.get(transform.itemId).add(material.a);
  }
  if (alphas.size !== expected.size) fail('MATERIAL_OPACITY_COVERAGE_INVALID');
  const groups = new Map(), minimumGroups = new Map();
  const supportedIds = [], skippedMixedIds = [];
  for (const id of ids) {
    const alphaValues = alphas.get(id);
    const minimum = Math.min(...alphaValues) / 255;
    if (!minimumGroups.has(minimum)) minimumGroups.set(minimum, []);
    minimumGroups.get(minimum).push(id);
    if (alphaValues.size !== 1) { skippedMixedIds.push(id); continue; }
    const opacity = alphaValues.values().next().value / 255;
    if (!groups.has(opacity)) groups.set(opacity, []);
    groups.get(opacity).push(id);
    supportedIds.push(id);
  }
  const sourceOpacityGroups = Object.freeze([...groups].sort(([a], [b]) => a - b)
    .map(([opacity, localIds]) => Object.freeze({ opacity, localIds: Object.freeze(localIds) })));
  const sourceMinimumOpacityGroups = Object.freeze([...minimumGroups].sort(([a], [b]) => a - b)
    .map(([opacity, localIds]) => Object.freeze({ opacity, localIds: Object.freeze(localIds) })));
  return Object.freeze({ sourceOpacityGroups, sourceMinimumOpacityGroups, supportedIds: Object.freeze(supportedIds),
    skippedMixedIds: Object.freeze(skippedMixedIds), itemCount: ids.length, supportedItemCount: supportedIds.length,
    mixedMaterialItemCount: skippedMixedIds.length, sampleCount: samples.size, materialCount: materials.size });
}

/** Accept a measured source snapshot, never the pinned SDK's known-wrong item getter. */
export function validateMaterialOpacityEvidence(evidence, expected) {
  if (evidence?.schemaVersion !== 'bim-lw-fragments-material-class-crosscheck/1'
    || evidence.method !== 'READ_ONLY_SDK_3_4_7_RAW_SAMPLE_GLOBAL_TRANSFORM_MATERIAL_CROSSCHECK'
    || evidence.artifactUnchanged !== true || evidence.geometryConversionExecuted !== false
    || evidence.mixedMaterialItemCount !== 0 || !Array.isArray(evidence.sourceOpacityGroups)) {
    fail('MATERIAL_OPACITY_SOURCE_INVALID');
  }
  for (const field of ['sourceSha256', 'fragmentSha256', 'componentIndexSha256', 'baseArtifactManifestSha256']) {
    if (!/^[a-f0-9]{64}$/.test(expected?.[field] ?? '') || evidence[field] !== expected[field]) {
      fail('MATERIAL_OPACITY_BINDING_INVALID');
    }
  }
  const seen = new Set();
  for (const group of evidence.sourceOpacityGroups) {
    if (!Number.isInteger(group.rawAlpha) || group.rawAlpha < 0 || group.rawAlpha > 255
      || group.opacity !== group.rawAlpha / 255 || !Array.isArray(group.localIds)) fail('MATERIAL_OPACITY_SOURCE_INVALID');
    for (const id of group.localIds) {
      if (seen.has(id)) fail('MATERIAL_OPACITY_SOURCE_INVALID');
      seen.add(id);
    }
  }
  const original = buildMaterialOpacityPlan(evidence.sourceOpacityGroups, expected.geometryIds, { opacityCeiling: 1 });
  if (evidence.itemCount !== original.itemCount) fail('MATERIAL_OPACITY_COVERAGE_INVALID');
  return Object.freeze({ sourceOpacityGroups: original.groups, itemCount: original.itemCount, skippedMixedIds: Object.freeze([]) });
}

/** Apply only display overrides via the public SDK; source material bytes stay intact. */
export function createModelMaterialStyleController({ model, sourceOpacityGroups, geometryIds,
  style = DEFAULT_MODEL_MATERIAL_STYLE, skippedMixedIds = [] }) {
  if (typeof model?.setOpacity !== 'function') throw new TypeError('public setOpacity is required');
  let plan = buildMaterialOpacityPlan(sourceOpacityGroups, geometryIds, style, skippedMixedIds);
  let generation = 0;
  let disposed = false;
  let queue = Promise.resolve();
  let state = 'PENDING';
  const snapshot = () => Object.freeze({ state, itemCount: plan.itemCount, supportedItemCount: plan.supportedItemCount,
    mixedMaterialItemCount: plan.mixedMaterialItemCount, opacityCeiling: plan.opacityCeiling,
    groups: Object.freeze(plan.groups.map(group => Object.freeze({ opacity: group.opacity, count: group.localIds.length }))) });
  const configure = nextStyle => {
    if (disposed) return snapshot();
    plan = buildMaterialOpacityPlan(sourceOpacityGroups, geometryIds, nextStyle, skippedMixedIds);
    generation++;state = 'PENDING';return snapshot();
  };
  return Object.freeze({
    configure,
    apply(nextStyle) {
      if (disposed) return Promise.resolve(Object.freeze({ applied: false }));
      if (nextStyle !== undefined) configure(nextStyle);
      const version = generation, selectedPlan = plan;
      const current = () => !disposed && version === generation;
      const applying = queue.catch(() => {}).then(async () => {
        if (!current()) return Object.freeze({ applied: false });
        state = 'APPLYING';
        try {
          for (const group of selectedPlan.groups) {
            if (!current()) return Object.freeze({ applied: false });
            await model.setOpacity([...group.localIds], group.opacity);
          }
          if (!current()) return Object.freeze({ applied: false });
          state = 'READY';
          return Object.freeze({ applied: true, ...snapshot() });
        } catch (error) {
          if (current()) state = 'FAILED';
          throw error;
        }
      });
      queue = applying;
      return applying;
    },
    snapshot,
    dispose() { disposed = true; state = 'DISPOSED'; },
  });
}

function fail(code) { throw Object.assign(new Error(code), { code }); }
function checkAborted(signal) {
  if (signal?.aborted) throw signal.reason ?? new DOMException('The operation was aborted', 'AbortError');
}

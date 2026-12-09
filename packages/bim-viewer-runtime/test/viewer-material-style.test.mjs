import test from 'node:test';
import assert from 'node:assert/strict';
import { buildMaterialOpacityPlan, createModelMaterialStyleController, DEFAULT_MODEL_MATERIAL_STYLE,
  validateMaterialOpacityEvidence, readModelMaterialOpacitySource } from '../src/viewer-material-style.mjs';

test('the shared default displays both opaque and translucent source items at 100% without changing facts', () => {
  const source = [{ opacity: 1, localIds: [11, 12] }, { opacity: 127 / 255, localIds: [13] }];
  const snapshot = JSON.stringify(source);
  const plan = buildMaterialOpacityPlan(source, [11, 12, 13]);
  assert.equal(DEFAULT_MODEL_MATERIAL_STYLE.opacityCeiling, 1);
  assert.deepEqual(plan.groups, [{ opacity: 1, localIds: [11, 12, 13] }]);
  assert.equal(plan.itemCount, 3);
  assert.equal(JSON.stringify(source), snapshot, 'source opacity facts are not edited');
  assert(Object.isFrozen(plan.groups[0].localIds));
});

test('unknown, non-finite or cross-model opacity facts cannot be silently treated as opaque', () => {
  assert.throws(() => buildMaterialOpacityPlan([{ opacity: 1, localIds: [11] }], [11, 12]), /MATERIAL_OPACITY_COVERAGE_INVALID/);
  for (const opacity of [NaN, Infinity, -0.1, 1.01, undefined]) {
    assert.throws(() => buildMaterialOpacityPlan([{ opacity, localIds: [11] }], [11]), /MATERIAL_OPACITY_SOURCE_INVALID/);
  }
  assert.throws(() => buildMaterialOpacityPlan([{ opacity: 1, localIds: [99] }], [11]), /MATERIAL_OPACITY_SOURCE_INVALID/);
  assert.throws(() => buildMaterialOpacityPlan([{ opacity: 1, localIds: [11] }], [11], { opacityCeiling: -0.1 }), /MATERIAL_STYLE_INVALID/);
});

test('an explicit source-preserving controller reapplies its two opacity groups after restore without repainting RGB or querying the broken SDK getter', async () => {
  const calls = [];
  const state = new Map([[11, 1], [12, 1], [13, 127 / 255]]);
  const model = {
    getItemsMaterialDefinition() { assert.fail('the pinned getter is not a reliable original-opacity source'); },
    setColor() { assert.fail('display opacity must not repaint component colors'); },
    setOpacity: async (ids, opacity) => { calls.push([ids, opacity]); ids.forEach(id => state.set(id, opacity)); },
  };
  const controller = createModelMaterialStyleController({ model, geometryIds: [11, 12, 13],
    sourceOpacityGroups: [{ opacity: 1, localIds: [11, 12] }, { opacity: 127 / 255, localIds: [13] }], style:{opacityCeiling:.72,overrideSourceOpacity:false} });
  await controller.apply();
  assert.deepEqual(calls, [[[13], 127 / 255], [[11, 12], 0.72]]);
  state.set(13, 1); // A covering or restore path changed effective display state.
  await controller.apply();
  assert.equal(state.get(13), 127 / 255, 'reapply uses verified native facts rather than the temporarily opaque display');
  assert.equal(state.get(11), 0.72);
  assert.equal(calls.length, 4, 'two RPC groups per application, never one per item');
  controller.dispose();
  const result = await controller.apply();
  assert.equal(result.applied, false);
  assert.equal(calls.length, 4);
});

test('native opacity sidecars must match the same source, fragment, index and immutable base manifest', () => {
  const expected = { sourceSha256: 'a'.repeat(64), fragmentSha256: 'b'.repeat(64),
    componentIndexSha256: 'c'.repeat(64), baseArtifactManifestSha256: 'd'.repeat(64), geometryIds: [11, 12] };
  const payload = { schemaVersion: 'bim-lw-fragments-material-class-crosscheck/1',
    sourceSha256: expected.sourceSha256, fragmentSha256: expected.fragmentSha256,
    componentIndexSha256: expected.componentIndexSha256, baseArtifactManifestSha256: expected.baseArtifactManifestSha256,
    method: 'READ_ONLY_SDK_3_4_7_RAW_SAMPLE_GLOBAL_TRANSFORM_MATERIAL_CROSSCHECK',
    itemCount: 2, mixedMaterialItemCount: 0, artifactUnchanged: true, geometryConversionExecuted: false,
    sourceOpacityGroups: [{ rawAlpha: 255, opacity: 1, localIds: [11] }, { rawAlpha: 127, opacity: 127 / 255, localIds: [12] }] };
  const verified = validateMaterialOpacityEvidence(payload, expected);
  assert.deepEqual(verified.sourceOpacityGroups, [{ opacity: 127 / 255, localIds: [12] }, { opacity: 1, localIds: [11] }]);
  assert.throws(() => validateMaterialOpacityEvidence({ ...payload, fragmentSha256: 'e'.repeat(64) }, expected), /MATERIAL_OPACITY_BINDING_INVALID/);
  assert.throws(() => validateMaterialOpacityEvidence({ ...payload,
    sourceOpacityGroups: [{ rawAlpha: 127, opacity: 1, localIds: [11, 12] }] }, expected), /MATERIAL_OPACITY_SOURCE_INVALID/);
});

const metadataModel = () => ({
  async getSamples() { return new Map([[80, { item: 5, material: 4 }], [81, { item: 5, material: 8 }],
    [82, { item: 9, material: 4 }], [83, { item: 12, material: 4 }], [84, { item: 12, material: 2 }]]); },
  async getGlobalTransforms() { return new Map([[5, { itemId: 11 }], [9, { itemId: 22 }], [12, { itemId: 33 }]]); },
  async getMaterials() { return new Map([[4, { a: 255 }], [8, { a: 255 }], [2, { a: 127 }]]); },
  getItemsGeometry() { assert.fail('source opacity reads no vertex data'); },
  getItemsMaterialDefinition() { assert.fail('the pinned convenience getter has a known sample-index bug'); },
});

test('the public metadata reader joins unrelated sample, transform, material and local identities without guessing alpha', async () => {
  const source = await readModelMaterialOpacitySource({ model: metadataModel(), geometryIds: [11, 22, 33] });
  assert.deepEqual(source.sourceOpacityGroups, [{ opacity: 1, localIds: [11, 22] }]);
  assert.deepEqual(source.supportedIds, [11, 22]);
  assert.deepEqual(source.skippedMixedIds, [33]);
  assert.equal(source.itemCount, 3);
  assert.equal(source.mixedMaterialItemCount, 1);
  assert.equal(source.sampleCount, 5);
  assert(Object.isFrozen(source.sourceOpacityGroups[0].localIds));
});

test('the metadata reader fails closed for missing joins, missing geometry coverage and invalid raw alpha', async () => {
  const missingTransform = metadataModel();
  missingTransform.getGlobalTransforms = async () => new Map([[5, { itemId: 11 }]]);
  await assert.rejects(readModelMaterialOpacitySource({ model: missingTransform, geometryIds: [11, 22, 33] }), /MATERIAL_OPACITY_SOURCE_INVALID/);
  const missingMaterial = metadataModel(); missingMaterial.getMaterials = async () => new Map();
  await assert.rejects(readModelMaterialOpacitySource({ model: missingMaterial, geometryIds: [11, 22, 33] }), /MATERIAL_OPACITY_SOURCE_INVALID/);
  const invalidAlpha = metadataModel(); invalidAlpha.getMaterials = async () => new Map([[4, { a: 256 }]]);
  await assert.rejects(readModelMaterialOpacitySource({ model: invalidAlpha, geometryIds: [11, 22, 33] }), /MATERIAL_OPACITY_SOURCE_INVALID/);
  await assert.rejects(readModelMaterialOpacitySource({ model: metadataModel(), geometryIds: [11, 22, 33, 44] }), /MATERIAL_OPACITY_COVERAGE_INVALID/);
});

test('an explicit source-preserving policy caps supported items and does not flatten mixed materials', async () => {
  const source = await readModelMaterialOpacitySource({ model: metadataModel(), geometryIds: [11, 22, 33] });
  const calls = [];
  const controller = createModelMaterialStyleController({ model: { setOpacity: async (...args) => calls.push(args) },
    geometryIds: [11, 22, 33], sourceOpacityGroups: source.sourceOpacityGroups, skippedMixedIds: source.skippedMixedIds, style:{opacityCeiling:.72,overrideSourceOpacity:false} });
  await controller.apply();
  assert.deepEqual(calls, [[[11, 22], 0.72]]);
  assert.equal(controller.snapshot().itemCount, 3);
  assert.equal(controller.snapshot().supportedItemCount, 2);
  assert.equal(controller.snapshot().mixedMaterialItemCount, 1);
  assert.throws(() => createModelMaterialStyleController({ model: { setOpacity() {} }, geometryIds: [11, 22, 33],
    sourceOpacityGroups: [{ opacity: 1, localIds: [11] }], skippedMixedIds: [33] }), /MATERIAL_OPACITY_COVERAGE_INVALID/);
  assert.throws(() => createModelMaterialStyleController({ model: { setOpacity() {} }, geometryIds: [11, 22],
    sourceOpacityGroups: [{ opacity: 1, localIds: [11, 22] }], skippedMixedIds: [22] }), /MATERIAL_OPACITY_MIXED_INVALID/);
  assert.throws(() => buildMaterialOpacityPlan([{ opacity: 1, localIds: [11] }, { opacity: 127 / 255, localIds: [11] }], [11]),
    /MATERIAL_OPACITY_MIXED_INVALID/, 'conflicting native alphas must not be silently collapsed into one item override');
});

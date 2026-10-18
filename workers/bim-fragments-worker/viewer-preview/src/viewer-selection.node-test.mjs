import test from 'node:test';
import assert from 'node:assert/strict';

import {
  buildSemanticComponentIndex,
  resolveSemanticSelection,
} from './viewer-selection.mjs';

function component(localId, sourceStableId, ifcClass = 'IFCWALL') {
  return { localId, sourceStableId, ifcClass };
}

function componentIndex(components) {
  return {
    schemaVersion: 'bim-lw-component-index/1',
    sourceSystem: 'IFC_GLOBAL_ID',
    components,
  };
}

test('builds a bidirectional semantic index and groups every geometry fragment', () => {
  const index = buildSemanticComponentIndex(
    componentIndex([
      component(11, 'ifc-guid-a'),
      component(12, 'ifc-guid-a'),
      component(21, 'ifc-guid-b'),
    ]),
    new Set([11, 12, 21]),
  );

  assert.equal(index.state, 'READY');
  assert.equal(index.localIdToStableId.get(11), 'ifc-guid-a');
  assert.deepEqual(index.stableIdToLocalIds.get('ifc-guid-a'), [11, 12]);
  assert.deepEqual(resolveSemanticSelection(index, 12), {
    stableId: 'ifc-guid-a',
    pickedLocalId: 12,
    localIds: [11, 12],
    mode: 'SEMANTIC_GROUP',
  });
});

test('falls back to the picked geometry when identity data is unavailable', () => {
  const index = buildSemanticComponentIndex(
    componentIndex([component(11, 'ifc-guid-a')]),
    new Set([11, 99]),
  );

  assert.deepEqual(resolveSemanticSelection(index, 99), {
    stableId: null,
    pickedLocalId: 99,
    localIds: [99],
    mode: 'LOCAL_ID_FALLBACK',
  });
});

test('fails closed for an unknown component-index schema', () => {
  const index = buildSemanticComponentIndex({
    schemaVersion: 'unknown/9',
    components: [component(11, 'ifc-guid-a')],
  }, new Set([11]));

  assert.equal(index.state, 'FALLBACK');
  assert.equal(index.localIdToStableId.size, 0);
  assert.equal(index.stableIdToLocalIds.size, 0);
  assert.match(index.diagnostics[0], /schema/i);
});

test('drops invalid and ambiguous records without poisoning valid identities', () => {
  const index = buildSemanticComponentIndex(
    componentIndex([
      component(11, 'ifc-guid-a'),
      component(11, 'ifc-guid-conflict'),
      component(12, ''),
      component(13.5, 'ifc-guid-fraction'),
      component(14, 'ifc-guid-not-geometry'),
      component(21, 'ifc-guid-b'),
      component(21, 'ifc-guid-b'),
    ]),
    new Set([11, 12, 13, 21]),
  );

  assert.equal(index.state, 'READY');
  assert.equal(index.localIdToStableId.has(11), false);
  assert.equal(index.localIdToStableId.has(12), false);
  assert.equal(index.localIdToStableId.has(14), false);
  assert.equal(index.localIdToStableId.get(21), 'ifc-guid-b');
  assert.deepEqual(index.stableIdToLocalIds.get('ifc-guid-b'), [21]);
  assert.ok(index.diagnostics.some((entry) => /ambiguous localId 11/.test(entry)));
});

test('does not widen a one-to-one identity to adjacent items of the same category', () => {
  const index = buildSemanticComponentIndex(
    componentIndex([
      component(101, 'ifc-guid-101', 'IFCDUCTSEGMENT'),
      component(102, 'ifc-guid-102', 'IFCDUCTSEGMENT'),
    ]),
    new Set([101, 102]),
  );

  assert.deepEqual(resolveSemanticSelection(index, 101)?.localIds, [101]);
  assert.deepEqual(resolveSemanticSelection(index, 102)?.localIds, [102]);
});

test('rejects invalid picked IDs instead of constructing an unsafe selection', () => {
  const index = buildSemanticComponentIndex(componentIndex([]), new Set());

  assert.equal(resolveSemanticSelection(index, 0), null);
  assert.equal(resolveSemanticSelection(index, 1.5), null);
  assert.equal(resolveSemanticSelection(index, Number.NaN), null);
});

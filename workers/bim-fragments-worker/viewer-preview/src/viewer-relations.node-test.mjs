import assert from 'node:assert/strict';
import test from 'node:test';

import { buildViewerRelationIndex } from './viewer-relations.mjs';

test('indexes an IfcCovering only when decomposition is bidirectional', () => {
  const componentIndex = {
    schemaVersion: 'bim-lw-component-index/1',
    components: [
      { localId: 38052, ifcClass: 'IfcCovering' },
      { localId: 4878, ifcClass: 'IfcDuctSegment' },
    ],
  };
  const relations = {
    schemaVersion: 'bim-lw-relations/1',
    relations: [
      { type: 'DECOMPOSES', fromLocalId: 38052, toLocalIds: [4878] },
      { type: 'IS_DECOMPOSED_BY', fromLocalId: 4878, toLocalIds: [38052] },
    ],
  };

  const index = buildViewerRelationIndex(
    relations,
    componentIndex,
    new Set([38052, 4878]),
  );

  assert.deepEqual([...index.prioritizedCoveringIds], [38052]);
  assert.deepEqual(index.coveredByCovering.get(38052), [4878]);
});

test('rejects an ambiguous component identity instead of guessing a covering', () => {
  const componentIndex = {
    schemaVersion: 'bim-lw-component-index/1',
    components: [
      { localId: 38052, ifcClass: 'IfcCovering' },
      { localId: 38052, ifcClass: 'IfcWall' },
      { localId: 4878, ifcClass: 'IfcDuctSegment' },
    ],
  };
  const relations = {
    schemaVersion: 'bim-lw-relations/1',
    relations: [
      { type: 'DECOMPOSES', fromLocalId: 38052, toLocalIds: [4878] },
      { type: 'IS_DECOMPOSED_BY', fromLocalId: 4878, toLocalIds: [38052] },
    ],
  };

  const index = buildViewerRelationIndex(
    relations,
    componentIndex,
    new Set([38052, 4878]),
  );

  assert.deepEqual([...index.prioritizedCoveringIds], []);
  assert.match(index.diagnostics.join('\n'), /ambiguous component 38052/);
});

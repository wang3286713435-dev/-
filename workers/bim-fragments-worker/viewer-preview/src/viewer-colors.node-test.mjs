import test from 'node:test';
import assert from 'node:assert/strict';

import {
  DEFAULT_PALETTE,
  DEFAULT_SELECTION_COLOR,
  buildCategoryIndex,
  classifyIfcCategory,
  createLatestSelectionGuard,
  resolveStoredViewerStyle,
  resolvePalette,
  resolveViewerStyle,
} from './viewer-colors.mjs';

function deferred() {
  let resolve;
  const promise = new Promise((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

test('maps known IFC categories to stable user-facing palette groups', () => {
  assert.equal(classifyIfcCategory('IFCDUCTSEGMENT'), 'DUCT');
  assert.equal(classifyIfcCategory('IfcPipeFitting'), 'PIPE');
  assert.equal(classifyIfcCategory('IFCCABLECARRIERSEGMENT'), 'ELECTRICAL');
  assert.equal(classifyIfcCategory('IFCCOVERING'), 'COVERING');
  assert.equal(classifyIfcCategory('IFCBUILDINGELEMENTPROXY'), 'PROXY');
  assert.equal(classifyIfcCategory('IFCUNKNOWNCUSTOMELEMENT'), 'OTHER');
});

test('accepts only known groups with valid six-digit hex colors', () => {
  const palette = resolvePalette({
    PIPE: '#123abc',
    DUCT: 'white',
    UNKNOWN: '#000000',
  });

  assert.equal(palette.PIPE, '#123ABC');
  assert.equal(palette.DUCT, DEFAULT_PALETTE.DUCT);
  assert.equal('UNKNOWN' in palette, false);
});

test('defaults selection to vivid yellow and accepts only valid overrides', () => {
  assert.equal(DEFAULT_SELECTION_COLOR, '#FFD400');
  assert.equal(resolveViewerStyle().selectionColor, '#FFD400');
  assert.equal(
    resolveViewerStyle({ selectionColor: '#12abef' }).selectionColor,
    '#12ABEF',
  );
  assert.equal(
    resolveViewerStyle({ selectionColor: 'yellow' }).selectionColor,
    '#FFD400',
  );
});

test('migrates legacy category colors without losing the yellow default', () => {
  const style = resolveStoredViewerStyle(null, {
    PIPE: '#123456',
    DUCT: 'invalid',
  });

  assert.equal(style.palette.PIPE, '#123456');
  assert.equal(style.palette.DUCT, DEFAULT_PALETTE.DUCT);
  assert.equal(style.selectionColor, '#FFD400');
});

test('accepts only the most recent asynchronous selection result', async () => {
  const guard = createLatestSelectionGuard();
  const first = deferred();
  const second = deferred();

  const firstRun = guard.run(() => first.promise);
  const secondRun = guard.run(() => second.promise);

  second.resolve(202);
  assert.deepEqual(await secondRun, { accepted: true, value: 202 });

  first.resolve(101);
  assert.deepEqual(await firstRun, { accepted: false, value: 101 });
});

test('builds a deduplicated item-to-group index once at model load', () => {
  const index = buildCategoryIndex({
    IFCDUCTSEGMENT: [1, 2],
    IFCDUCTFITTING: [2, 3],
    IFCWALL: [4],
    IFCUNKNOWNCUSTOMELEMENT: [5],
  });

  assert.deepEqual(index.groups.get('DUCT'), [1, 2, 3]);
  assert.deepEqual(index.groups.get('ARCHITECTURE'), [4]);
  assert.deepEqual(index.groups.get('OTHER'), [5]);
  assert.equal(index.itemToGroup.get(3), 'DUCT');
});

test('excludes IFC records that do not have geometry', () => {
  const index = buildCategoryIndex(
    { IFCDUCTSEGMENT: [1, 2], IFCWALL: [3] },
    new Set([1, 3]),
  );

  assert.deepEqual(index.groups.get('DUCT'), [1]);
  assert.equal(index.itemToGroup.has(2), false);
});

test('does not expose empty groups after geometry filtering', () => {
  const index = buildCategoryIndex(
    { IFCPROPERTYSET: [99], IFCDUCTSEGMENT: [1] },
    new Set([1]),
  );

  assert.equal(index.groups.has('OTHER'), false);
  assert.deepEqual([...index.groups.keys()], ['DUCT']);
});

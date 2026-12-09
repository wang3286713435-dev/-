import test from 'node:test';
import assert from 'node:assert/strict';
import { partitionIsolation } from '../src/viewer-visibility.mjs';

test('isolation keeps the complete selected IFC component and hides only other geometry IDs', () => {
  assert.deepEqual(partitionIsolation(new Set([10, 11, 12, 13]), [11, 12]), { visible: [11, 12], hidden: [10, 13] });
  assert.throws(() => partitionIsolation(new Set([10, 11]), [99]), /构件几何/);
});

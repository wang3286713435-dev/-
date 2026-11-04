import assert from 'node:assert/strict';
import test from 'node:test';
import { averageProjectProgress, projectProgressValue, projectProgressLabel } from './projectManagementProgress';

test('project progress uses entered values and excludes unknown values from its average', () => {
  for (const unknown of [undefined, null, '', '42', NaN, Infinity, -1, 101]) {
    assert.equal(projectProgressValue(unknown), null);
    assert.equal(projectProgressLabel(unknown), '未设置');
  }
  assert.equal(projectProgressValue(0), 0);
  assert.equal(projectProgressLabel(42.5), '42.5%');
  assert.equal(averageProjectProgress([null, 0, 50, undefined]), 25);
  assert.equal(averageProjectProgress([null, undefined]), null);
  assert.equal(averageProjectProgress([]), null);
});

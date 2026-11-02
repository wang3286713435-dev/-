import assert from 'node:assert/strict';
import test from 'node:test';
import { hasUnfinishedContentScan } from './content-safety';

test('only an explicit NOT_SCANNED server state displays the reminder', () => {
  for (const scanState of ['SAFE', 'REJECTED', 'UNKNOWN', '', null, undefined]) {
    assert.equal(hasUnfinishedContentScan({ contentSafety: { scanState } }), false);
    assert.equal(hasUnfinishedContentScan({ access: { contentSafety: { scanState } } }), false);
  }
  assert.equal(hasUnfinishedContentScan({ contentSafety: { scanState: 'NOT_SCANNED' } }), true);
  assert.equal(hasUnfinishedContentScan({ access: { contentSafety: { scanState: 'NOT_SCANNED' } } }), true);
  for (const input of [null, undefined, {}, { contentSafety: null }, 'NOT_SCANNED']) {
    assert.equal(hasUnfinishedContentScan(input), false);
  }
});

test('unified access is authoritative and reading safety does not alter file actions', () => {
  const allowedActions = Object.freeze(['PREVIEW', 'PARSE', 'DOWNLOAD']);
  const access = Object.freeze({
    allowedActions,
    contentSafety: Object.freeze({ scanState: 'NOT_SCANNED' })
  });
  const file = Object.freeze({ access });
  assert.equal(hasUnfinishedContentScan(file), true);
  assert.equal(access.allowedActions, allowedActions);
  assert.deepEqual(access.allowedActions, ['PREVIEW', 'PARSE', 'DOWNLOAD']);
  assert.equal(hasUnfinishedContentScan({
    access: { contentSafety: null },
    contentSafety: { scanState: 'NOT_SCANNED' }
  }), false);
});

test('directories never display a file scan reminder', () => {
  assert.equal(hasUnfinishedContentScan({
    access: { resourceType: 'DIRECTORY', contentSafety: { scanState: 'NOT_SCANNED' } }
  }), false);
});

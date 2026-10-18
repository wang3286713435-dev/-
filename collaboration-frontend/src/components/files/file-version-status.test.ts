import assert from 'node:assert/strict';
import test from 'node:test';

import { isReadableFileVersion } from './file-version-status';

test('current backend READY revisions are readable and legacy AVAILABLE remains compatible', () => {
  assert.equal(isReadableFileVersion('READY'), true);
  assert.equal(isReadableFileVersion('AVAILABLE'), true);
});

test('unfinished or rejected revisions never expose preview download or switch controls', () => {
  for (const state of ['PROCESSING', 'SCANNING', 'FAILED', 'REJECTED', '']) {
    assert.equal(isReadableFileVersion(state), false);
  }
});

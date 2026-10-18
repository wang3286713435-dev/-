import assert from 'node:assert/strict';
import test from 'node:test';

import { FileActionRequestGate } from './file-action-request-gate';

test('a file action may finish only inside its original project and action slot', () => {
  const gate = new FileActionRequestGate();
  const preview = gate.begin(503, 'preview:file-a');

  assert.equal(gate.isCurrent(preview, 503, 'preview:file-a'), true);
  assert.equal(gate.isCurrent(preview, 504, 'preview:file-a'), false);
  assert.equal(gate.isCurrent(preview, 503, 'download:file-a'), false);
});

test('project replacement invalidates an unfinished file action', () => {
  const gate = new FileActionRequestGate();
  const download = gate.begin(503, 'download:file-a');

  gate.invalidate();

  assert.equal(gate.isCurrent(download, 503, 'download:file-a'), false);
});

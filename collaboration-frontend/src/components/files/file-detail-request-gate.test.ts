import assert from 'node:assert/strict';
import test from 'node:test';

import { FileDetailRequestGate } from './file-detail-request-gate';

test('only the newest matching project and file detail request may update the panel', () => {
  const gate = new FileDetailRequestGate();
  const first = gate.begin(503, 'file-a');
  const second = gate.begin(503, 'file-b');

  assert.equal(gate.isCurrent(first, 503, 'file-a'), false);
  assert.equal(gate.isCurrent(second, 503, 'file-b'), true);
  assert.equal(gate.isCurrent(second, 504, 'file-b'), false);
  assert.equal(gate.isCurrent(second, 503, 'file-a'), false);
});

test('closing the detail panel invalidates both late success and late failure', () => {
  const gate = new FileDetailRequestGate();
  const request = gate.begin(503, 'file-a');

  gate.invalidate();

  assert.equal(gate.isCurrent(request, 503, 'file-a'), false);
});

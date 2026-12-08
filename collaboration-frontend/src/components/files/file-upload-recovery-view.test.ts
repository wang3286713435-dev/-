import assert from 'node:assert/strict';
import test from 'node:test';
import { createUploadRecoverySelectionModel, type RecoveryEntryView } from './file-upload-recovery-view';

function entry(entryOrdinal = 7): RecoveryEntryView {
  return {
    entryOrdinal,
    originalName: '现场模型.ifc',
    relativePath: '模型/现场模型.ifc',
    sizeBytes: 12,
    receivedParts: 2,
    partCount: 3,
    verifiable: true
  };
}

test('selected original File is preserved with its explicit entry ordinal for verification', () => {
  const model = createUploadRecoverySelectionModel('original-session', [entry()]);
  const file = new File(['model-source'], '现场模型.ifc');
  assert.equal(model.snapshot().canContinue, false);
  assert.equal(model.select(7, file), true);
  assert.equal(model.snapshot().canContinue, true);
  assert.deepEqual(model.snapshot().selections.map(value => value.entryOrdinal), [7]);
  assert.strictEqual(model.snapshot().selections[0]?.file, file);
});

test('a busy verification disables continuing without dropping the selected File', () => {
  const model = createUploadRecoverySelectionModel('original-session', [entry()]);
  const file = new File(['model-source'], '现场模型.ifc');
  model.select(7, file);
  assert.equal(model.snapshot(true).canContinue, false);
  assert.strictEqual(model.snapshot(true).selections[0]?.file, file);
  assert.equal(model.snapshot(false).canContinue, true);
});

test('a refreshed same-session ledger preserves selection while a different session clears it', () => {
  const model = createUploadRecoverySelectionModel('original-session', [entry()]);
  const file = new File(['model-source'], '现场模型.ifc');
  model.select(7, file);
  model.replace('original-session', [{ ...entry(), receivedParts: 3 }]);
  assert.strictEqual(model.snapshot().selections[0]?.file, file);
  model.replace('another-session', [entry()]);
  assert.equal(model.snapshot().canContinue, false);
  assert.equal(model.snapshot().missingFileCount, 1);
  assert.deepEqual(model.snapshot().selections, []);
});

test('missing source fingerprint never enables continuing or records a purported verified selection', () => {
  const model = createUploadRecoverySelectionModel('original-session', [{ ...entry(), verifiable: false }]);
  const file = new File(['model-source'], '现场模型.ifc');
  assert.equal(model.select(7, file), false);
  assert.equal(model.snapshot().canContinue, false);
  assert.equal(model.snapshot().blockedReason, 'UNVERIFIABLE_SOURCE');
  assert.deepEqual(model.snapshot().selections, []);
});

test('duplicate entry ordinals are an invalid recovery scope rather than two selections of one File', () => {
  const model = createUploadRecoverySelectionModel('original-session', [entry(), { ...entry(), originalName: '另一个模型.ifc' }]);
  assert.equal(model.select(7, new File(['model-source'], '现场模型.ifc')), false);
  assert.equal(model.snapshot().blockedReason, 'INVALID_SCOPE');
  assert.equal(model.snapshot().canContinue, false);
  assert.deepEqual(model.snapshot().selections, []);
});

test('empty or malformed recovery display scopes cannot enable file selection', () => {
  const cases = [
    { sessionId: '', entries: [entry()] },
    { sessionId: 'original-session', entries: [] },
    { sessionId: 'original-session', entries: [{ ...entry(), entryOrdinal: 0 }] },
    { sessionId: 'original-session', entries: [{ ...entry(), sizeBytes: -1 }] },
    { sessionId: 'original-session', entries: [{ ...entry(), receivedParts: 4 }] }
  ];
  for (const value of cases) {
    const model = createUploadRecoverySelectionModel(value.sessionId, value.entries);
    assert.equal(model.select(7, new File(['model-source'], '现场模型.ifc')), false);
    assert.equal(model.snapshot().blockedReason, 'INVALID_SCOPE');
    assert.equal(model.snapshot().canContinue, false);
  }
});

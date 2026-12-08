import assert from 'node:assert/strict';
import test from 'node:test';

import { parseUploadRecoverySessionId, uploadRecoveryPanelRecord } from './upload-recovery-navigation';

function session() {
  return {
    sessionId: 'ufs_fixture', projectId: '503', state: 'UPLOADING', expiresAt: '2099-01-01T00:00:00Z',
    entries: [{ entryOrdinal: 1, originalName: '现场模型.ifc', requestedRelativePath: '模型/现场模型.ifc',
      contentType: null, state: 'UPLOADING', sizeBytes: 8, chunkSizeBytes: 4, partCount: 2,
      receivedPartNumbers: [1], targetDirectoryId: 'ldh_root', declaredChecksum: 'a'.repeat(64),
      receivedParts: [{ partNumber: 1, sizeBytes: 4, checksum: 'b'.repeat(64) }] }]
  };
}

test('an upload recovery route accepts one opaque session identifier without authorizing it', () => {
  const sessionId = '79af9930-173e-438a-b5d7-f81213da8328';
  assert.equal(parseUploadRecoverySessionId(sessionId), sessionId);
});

test('the recovery panel uses owner-authorized metadata without treating it as verified file bytes', () => {
  const source = session();
  assert.deepEqual(uploadRecoveryPanelRecord(source, 503, 'ufs_fixture'), {
    ok: true, complete: false, processing: false,
    entries: [{ entryOrdinal: 1, originalName: '现场模型.ifc', relativePath: '模型/现场模型.ifc',
      sizeBytes: 8, receivedParts: 1, partCount: 2, verifiable: true }]
  });
});

test('a RETRYING entry may need its original File but a RETRYING parent is not a resumable session', () => {
  const source = session();
  source.entries[0]!.state = 'RETRYING';
  const record = uploadRecoveryPanelRecord(source, 503, source.sessionId);
  assert.equal(record.ok, true);
  if (record.ok) {
    assert.equal(record.entries.length, 1);
    assert.equal(record.processing, false);
  }
  source.state = 'RETRYING';
  assert.equal(uploadRecoveryPanelRecord(source, 503, source.sessionId).ok, false);
});

test('processing and completed records are display-only and do not ask the user to select files', () => {
  for (const state of ['VERIFYING', 'SCANNING', 'COMMITTING', 'AVAILABLE']) {
    const source = session();
    source.state = state;
    source.entries[0]!.state = state;
    const record = uploadRecoveryPanelRecord(source, 503, source.sessionId);
    assert.deepEqual(record, {
      ok: true, entries: [], complete: state === 'AVAILABLE', processing: state !== 'AVAILABLE'
    }, state);
  }
});

test('foreign projects, mismatched IDs, expired sessions and malformed bounded layouts are rejected', () => {
  const variants = [
    { ...session(), projectId: '505' },
    { ...session(), sessionId: 'ufs_other' },
    { ...session(), expiresAt: '2000-01-01T00:00:00Z' },
    { ...session(), expiresAt: null },
    { ...session(), expiresAt: 'invalid' },
    { ...session(), state: 'CANCELLED' },
    { ...session(), entries: [] }
  ];
  for (const value of variants) assert.equal(uploadRecoveryPanelRecord(value, 503, 'ufs_fixture').ok, false);
  for (const ordinal of [0, -1, 1.5, 5001, Number.MAX_SAFE_INTEGER]) {
    const value = session();
    value.entries[0]!.entryOrdinal = ordinal;
    assert.equal(uploadRecoveryPanelRecord(value, 503, value.sessionId).ok, false);
  }
  const duplicate = session();
  duplicate.entries.push({ ...duplicate.entries[0]! });
  assert.equal(uploadRecoveryPanelRecord(duplicate, 503, duplicate.sessionId).ok, false);
  for (const receivedPartNumbers of [[1, 1], [3], [0], [1.5]]) {
    const value = session();
    value.entries[0]!.receivedPartNumbers = receivedPartNumbers;
    assert.equal(uploadRecoveryPanelRecord(value, 503, value.sessionId).ok, false);
  }
  const badLayout = session();
  badLayout.entries[0]!.partCount = 3;
  assert.equal(uploadRecoveryPanelRecord(badLayout, 503, badLayout.sessionId).ok, false);
});

test('legacy records without fingerprints stay visible but never claim to be verifiable', () => {
  for (const field of ['declaredChecksum', 'receivedParts'] as const) {
    const value = session();
    Reflect.deleteProperty(value.entries[0]!, field);
    const record = uploadRecoveryPanelRecord(value, 503, value.sessionId);
    assert.equal(record.ok, true);
    if (record.ok) {
      assert.equal(record.entries[0]!.verifiable, false);
      assert.equal(record.entries[0]!.receivedParts, 1);
    }
  }
});

test('route values reject collections, whitespace, paths, control characters and oversized identifiers', () => {
  for (const value of [null, undefined, 1, {}, [], ['ufs_one'], ' ufs_one', 'ufs_one ', '../ufs', '/ufs',
    'ufs?token=secret', 'ufs#token', 'ufs\n', 'a'.repeat(201), '_ufs']) {
    assert.equal(parseUploadRecoverySessionId(value), null);
  }
});

test('fingerprint metadata must describe the exact stored-part layout, not merely contain a checksum', () => {
  const value = session();
  value.entries[0]!.receivedParts = [{ partNumber: 2, sizeBytes: 4, checksum: 'b'.repeat(64) }];
  assert.equal(uploadRecoveryPanelRecord(value, 503, value.sessionId).ok, false);
});

test('only bound relative user paths are displayed and unrelated storage or credential fields are never projected', () => {
  for (const path of ['/Volumes/zyzn/现场模型.ifc', '../现场模型.ifc', '目录\\现场模型.ifc', '目录/other.ifc', '目录/\u0000现场模型.ifc']) {
    const value = session();
    value.entries[0]!.requestedRelativePath = path;
    assert.equal(uploadRecoveryPanelRecord(value, 503, value.sessionId).ok, false, path);
  }
  const value = session();
  Object.assign(value.entries[0]!, { storagePath: '/secret/storage', token: 'credential-value' });
  const projection = JSON.stringify(uploadRecoveryPanelRecord(value, 503, value.sessionId));
  assert.doesNotMatch(projection, /storagePath|secret\/storage|token|credential-value|targetDirectoryId|ufs_fixture/);
});

import assert from 'node:assert/strict';
import test from 'node:test';

import * as recovery from './file-upload-recovery';

test('upload recovery receipts round-trip only scoped non-credential metadata', () => {
  const source = {
    sessionId: 'ufs_existing', projectId: '503', state: 'UPLOADING', expiresAt: '2099-01-01T00:00:00Z',
    csrfToken: 'DO_NOT_STORE', cookie: 'DO_NOT_STORE',
    entries: [{
      entryOrdinal: 1, originalName: '不可持久化的文件名.ifc', requestedRelativePath: '私有目录/不可持久化的文件名.ifc',
      contentType: 'application/ifc', state: 'UPLOADING', sizeBytes: 8, chunkSizeBytes: 4,
      partCount: 2, receivedPartNumbers: [1], targetDirectoryId: 'DO_NOT_STORE',
      declaredChecksum: 'a'.repeat(64),
      receivedParts: [{ partNumber: 1, sizeBytes: 4, checksum: 'b'.repeat(64) }]
    }]
  };
  const receipt = recovery.createUploadRecoveryReceipt(source);
  assert.deepEqual(receipt, {
    schemaVersion: 'collab-upload-recovery/1', projectId: 503, sessionId: 'ufs_existing',
    expiresAt: '2099-01-01T00:00:00Z',
    entries: [{ entryOrdinal: 1, sizeBytes: 8, declaredChecksum: 'a'.repeat(64) }]
  });
  assert.ok(receipt);
  const values = new Map<string, string>();
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => { values.set(key, value); },
    removeItem: (key: string) => { values.delete(key); }
  };
  assert.equal(recovery.saveUploadRecoveryReceipt(storage, receipt), true);
  const encoded = [...values.values()][0]!;
  assert.doesNotMatch(encoded, /DO_NOT_STORE|cookie|csrf|File|私有目录|文件名|targetDirectory/);
  assert.deepEqual(recovery.readUploadRecoveryReceipt(storage, 503), receipt);
  assert.equal(recovery.readUploadRecoveryReceipt(storage, 504), null);
  assert.equal(recovery.clearUploadRecoveryReceipt(storage, 503), true);
  assert.equal(recovery.readUploadRecoveryReceipt(storage, 503), null);
});

test('a malformed recovery receipt is removed without touching another project hint', () => {
  const values = new Map([
    ['zhuoyu:collaboration:upload-recovery:503', '{broken-json'],
    ['zhuoyu:collaboration:upload-recovery:504', 'other-project-receipt']
  ]);
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    removeItem: (key: string) => { values.delete(key); }
  };

  assert.equal(recovery.readUploadRecoveryReceipt(storage, 503), null);
  assert.equal(values.has('zhuoyu:collaboration:upload-recovery:503'), false);
  assert.equal(values.get('zhuoyu:collaboration:upload-recovery:504'), 'other-project-receipt');
});

test('receipt storage rejects stale, foreign, oversized and credential-bearing hints without throwing', () => {
  const valid: recovery.UploadRecoveryReceipt = {
    schemaVersion: 'collab-upload-recovery/1', projectId: 503, sessionId: 'ufs_existing',
    expiresAt: '2099-01-01T00:00:00Z', entries: [{ entryOrdinal: 1, sizeBytes: 8, declaredChecksum: null }]
  };
  const invalid = [
    { ...valid, expiresAt: '2000-01-01T00:00:00Z' },
    { ...valid, expiresAt: 'not-a-date' },
    { ...valid, projectId: 504 },
    { ...valid, cookie: 'NEVER_STORE' },
    { ...valid, entries: [...valid.entries, ...valid.entries] },
    { ...valid, entries: [{ ...valid.entries[0]!, declaredChecksum: 'invalid-hash' }] }
  ];
  for (const value of invalid) {
    let removed = 0;
    assert.equal(recovery.readUploadRecoveryReceipt({ getItem: () => JSON.stringify(value), removeItem: () => { removed += 1; } }, 503), null);
    assert.equal(removed, 1);
  }
  assert.equal(recovery.readUploadRecoveryReceipt({ getItem: () => 'x'.repeat(1024 * 1024 + 1), removeItem: () => {} }, 503), null);
  const unavailable = {
    getItem: () => { throw new DOMException('disabled'); },
    setItem: () => { throw new DOMException('quota'); },
    removeItem: () => { throw new DOMException('disabled'); }
  };
  assert.equal(recovery.readUploadRecoveryReceipt(unavailable, 503), null);
  assert.equal(recovery.saveUploadRecoveryReceipt(unavailable, valid), false);
  assert.equal(recovery.clearUploadRecoveryReceipt(unavailable, 503), false);
  assert.equal(recovery.saveUploadRecoveryReceipt({ setItem: () => { throw new Error('must not write'); } }, { ...valid, password: 'NEVER_STORE' } as recovery.UploadRecoveryReceipt), false);
});

import assert from 'node:assert/strict';
import test from 'node:test';
import type { UnifiedFileUploadSession } from '@zhuoyu/platform-contracts';
import type { UploadRecoveryReceipt } from './file-upload-recovery';
import { isExpiredOrCancelledUploadSession, isTerminalUploadReceipt } from './project-transfer-receipt';

test('retiring a local receipt requires an authoritative terminal read for each exact original item', () => {
  const receipt: UploadRecoveryReceipt = {
    schemaVersion: 'collab-upload-recovery/1', projectId: 9, sessionId: 'local_session',
    expiresAt: '2099-01-01T00:00:00Z', entries: [
      { entryOrdinal: 1, sizeBytes: 24, declaredChecksum: 'a'.repeat(64) },
      { entryOrdinal: 2, sizeBytes: 51, declaredChecksum: 'b'.repeat(64) }
    ]
  };
  const entries = receipt.entries.map((entry, index) => ({ ...entry, state: index ? 'FAILED' : 'AVAILABLE' }));
  const session = { sessionId: receipt.sessionId, projectId: '9', state: 'UPLOADING', expiresAt: '2099-01-01T00:00:00Z', entries } as unknown as UnifiedFileUploadSession;
  assert.equal(isTerminalUploadReceipt(session, receipt), true);
  for (const invalid of [
    { ...session, projectId: '10' },
    { ...session, sessionId: 'unrelated_original' },
    { ...session, entries: [session.entries[0]!, { ...session.entries[1]!, state: 'UPLOADING' }] },
    { ...session, entries: [session.entries[0]!, session.entries[0]!] },
    { ...session, entries: [session.entries[0]!, { ...session.entries[1]!, sizeBytes: 52 }] }
  ]) assert.equal(isTerminalUploadReceipt(invalid, receipt), false);
});

test('expired or cancelled upload sessions are treated as terminal recovery receipts', () => {
  const receipt: UploadRecoveryReceipt = {
    schemaVersion: 'collab-upload-recovery/1', projectId: 9, sessionId: 'local_session',
    expiresAt: '2099-01-01T00:00:00Z', entries: [
      { entryOrdinal: 1, sizeBytes: 24, declaredChecksum: 'a'.repeat(64) }
    ]
  };
  const uploadingEntry = [{ entryOrdinal: 1, sizeBytes: 24, declaredChecksum: 'a'.repeat(64), state: 'UPLOADING' }];
  const cancelledSession = {
    sessionId: 'local_session', projectId: '9', state: 'CANCELLED', expiresAt: '2099-01-01T00:00:00Z', entries: uploadingEntry
  } as unknown as UnifiedFileUploadSession;
  const expiredEntrySession = {
    sessionId: 'local_session', projectId: '9', state: 'UPLOADING', expiresAt: '2099-01-01T00:00:00Z',
    entries: [{ entryOrdinal: 1, sizeBytes: 24, declaredChecksum: 'a'.repeat(64), state: 'EXPIRED' }]
  } as unknown as UnifiedFileUploadSession;
  const expiredTimeSession = {
    sessionId: 'local_session', projectId: '9', state: 'UPLOADING', expiresAt: '2000-01-01T00:00:00Z', entries: uploadingEntry
  } as unknown as UnifiedFileUploadSession;

  assert.equal(isExpiredOrCancelledUploadSession(cancelledSession), true);
  assert.equal(isTerminalUploadReceipt(cancelledSession, receipt), true);
  assert.equal(isExpiredOrCancelledUploadSession(expiredEntrySession), true);
  assert.equal(isTerminalUploadReceipt(expiredEntrySession, receipt), true);
  assert.equal(isExpiredOrCancelledUploadSession(expiredTimeSession), true);
  assert.equal(isTerminalUploadReceipt(expiredTimeSession, receipt), true);
});

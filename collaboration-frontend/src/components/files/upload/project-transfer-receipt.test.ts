import assert from 'node:assert/strict';
import test from 'node:test';
import type { UnifiedFileUploadSession } from '@zhuoyu/platform-contracts';
import type { UploadRecoveryReceipt } from './file-upload-recovery';
import { isTerminalUploadReceipt } from './project-transfer-receipt';

test('retiring a local receipt requires an authoritative terminal read for each exact original item', () => {
  const receipt: UploadRecoveryReceipt = {
    schemaVersion: 'collab-upload-recovery/1', projectId: 9, sessionId: 'local_session',
    expiresAt: '2099-01-01T00:00:00Z', entries: [
      { entryOrdinal: 1, sizeBytes: 24, declaredChecksum: 'a'.repeat(64) },
      { entryOrdinal: 2, sizeBytes: 51, declaredChecksum: 'b'.repeat(64) }
    ]
  };
  const entries = receipt.entries.map((entry, index) => ({ ...entry, state: index ? 'FAILED' : 'AVAILABLE' }));
  const session = { sessionId: receipt.sessionId, projectId: '9', entries } as unknown as UnifiedFileUploadSession;
  assert.equal(isTerminalUploadReceipt(session, receipt), true);
  for (const invalid of [
    { ...session, projectId: '10' },
    { ...session, sessionId: 'unrelated_original' },
    { ...session, entries: [session.entries[0]!, { ...session.entries[1]!, state: 'UPLOADING' }] },
    { ...session, entries: [session.entries[0]!, session.entries[0]!] },
    { ...session, entries: [session.entries[0]!, { ...session.entries[1]!, sizeBytes: 52 }] }
  ]) assert.equal(isTerminalUploadReceipt(invalid, receipt), false);
});

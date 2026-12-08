import type { UnifiedFileUploadSession } from '@zhuoyu/platform-contracts';
import type { UploadRecoveryReceipt } from './file-upload-recovery';

const TERMINAL = new Set(['AVAILABLE', 'SKIPPED', 'FAILED', 'CANCELLED']);

/** Only an authoritative read for the exact receipt can retire a mixed batch. */
export function isTerminalUploadReceipt(session: UnifiedFileUploadSession, receipt: UploadRecoveryReceipt): boolean {
  if (session.sessionId !== receipt.sessionId || session.projectId !== String(receipt.projectId)
    || !session.entries.length || session.entries.length !== receipt.entries.length) return false;
  const expected = new Map(receipt.entries.map(entry => [entry.entryOrdinal, entry]));
  const seen = new Set<number>();
  return session.entries.every((entry) => {
    const source = expected.get(entry.entryOrdinal);
    const observedSha = 'declaredChecksum' in entry ? entry.declaredChecksum : null;
    if (!source || seen.has(entry.entryOrdinal) || !TERMINAL.has(entry.state)
      || entry.sizeBytes !== source.sizeBytes || observedSha !== source.declaredChecksum) return false;
    seen.add(entry.entryOrdinal);
    return true;
  });
}

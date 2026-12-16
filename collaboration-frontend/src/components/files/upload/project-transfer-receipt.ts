import type { UnifiedFileUploadSession } from '@zhuoyu/platform-contracts';
import type { UploadRecoveryReceipt } from './file-upload-recovery';

const TERMINAL = new Set(['AVAILABLE', 'SKIPPED', 'FAILED', 'CANCELLED', 'EXPIRED']);
const EXPIRY_OR_CANCEL = new Set(['CANCELLED', 'EXPIRED']);

export function isExpiredOrCancelledUploadSession(session: UnifiedFileUploadSession): boolean {
  if (session.state === 'CANCELLED' || session.state === 'EXPIRED' || session.state === 'FAILED') {
    return true;
  }
  if (session.expiresAt !== null) {
    const expiresAt = Date.parse(session.expiresAt);
    if (Number.isFinite(expiresAt) && expiresAt <= Date.now()) {
      return true;
    }
  }
  return session.entries.length > 0 && session.entries.every((entry) => EXPIRY_OR_CANCEL.has(entry.state));
}

/** Only an authoritative read for the exact receipt can retire a mixed batch. */
export function isTerminalUploadReceipt(session: UnifiedFileUploadSession, receipt: UploadRecoveryReceipt): boolean {
  if (session.sessionId !== receipt.sessionId || session.projectId !== String(receipt.projectId)) return false;
  if (isExpiredOrCancelledUploadSession(session)) return true;
  if (!session.entries.length || session.entries.length !== receipt.entries.length) return false;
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

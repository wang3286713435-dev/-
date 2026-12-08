import type { RecoveryEntryView } from '@/components/files/file-upload-recovery-view';
import { z } from 'zod';

const checksum = z.string().regex(/^[0-9a-f]{64}$/);
const part = z.object({
  partNumber: z.number().int().positive().max(640),
  sizeBytes: z.number().int().positive().max(32 * 1024 * 1024),
  checksum
});
const entry = z.object({
  entryOrdinal: z.number().int().positive().max(5000),
  requestedRelativePath: z.string().max(4096),
  originalName: z.string().min(1).max(4096),
  contentType: z.string().nullable(),
  state: z.string(),
  sizeBytes: z.number().int().positive().max(20 * 1024 * 1024 * 1024),
  chunkSizeBytes: z.number().int().positive().max(32 * 1024 * 1024),
  partCount: z.number().int().positive().max(640),
  receivedPartNumbers: z.array(z.number().int().positive().max(640)).max(640),
  targetDirectoryId: z.string().min(1).max(2048),
  declaredChecksum: z.unknown().optional(),
  receivedParts: z.unknown().optional()
});
const session = z.object({
  sessionId: z.string().min(1).max(200),
  projectId: z.string().regex(/^[1-9][0-9]*$/),
  state: z.string(),
  expiresAt: z.string().min(1).max(64),
  entries: z.array(entry).min(1).max(5000)
});
const transferStates = new Set(['PREPARED', 'UPLOADING', 'PAUSED']);
const entryTransferStates = new Set([...transferStates, 'RETRYING']);
const processingStates = new Set(['VERIFYING', 'SCANNING', 'COMMITTING']);
const completedStates = new Set(['AVAILABLE', 'SKIPPED']);

function isBoundDisplayPath(path: string, originalName: string): boolean {
  if (originalName.trim() === '' || /[/\\\u0000-\u001f\u007f]/.test(originalName)
    || originalName === '.' || originalName === '..') return false;
  if (path === '') return true;
  if (/[\\\u0000-\u001f\u007f]/.test(path)) return false;
  const segments = path.split('/');
  return segments.every(segment => segment !== '' && segment !== '.' && segment !== '..')
    && segments.at(-1) === originalName;
}

/** An upload identifier is only a route hint, never an authorization grant. */
export function parseUploadRecoverySessionId(value: unknown): string | null {
  return typeof value === 'string' && /^[A-Za-z0-9][A-Za-z0-9_-]{0,199}$/.test(value)
    ? value : null;
}

export type UploadRecoveryPanelRecord =
  | { ok: true; entries: RecoveryEntryView[]; complete: boolean; processing: boolean }
  | { ok: false; message: string };

/** Display-only projection; exact byte verification belongs to the controller. */
export function uploadRecoveryPanelRecord(
  value: unknown,
  projectId: number,
  sessionId: string,
  now = Date.now()
): UploadRecoveryPanelRecord {
  const invalid: UploadRecoveryPanelRecord = { ok: false, message: '原上传记录不完整或与当前项目不一致，暂不能恢复。' };
  const parsed = session.safeParse(value);
  if (!parsed.success || !Number.isSafeInteger(projectId) || projectId <= 0
    || !parseUploadRecoverySessionId(sessionId)
    || parsed.data.projectId !== String(projectId) || parsed.data.sessionId !== sessionId) return invalid;
  const record = parsed.data;
  if (!Number.isFinite(now) || !Number.isFinite(Date.parse(record.expiresAt))
    || Date.parse(record.expiresAt) <= now) {
    return { ok: false, message: '原上传会话已过期，已接收记录仍保留。' };
  }
  if (!transferStates.has(record.state) && !processingStates.has(record.state) && record.state !== 'AVAILABLE') return invalid;
  if (new Set(record.entries.map(item => item.entryOrdinal)).size !== record.entries.length) return invalid;
  const entries: RecoveryEntryView[] = [];
  for (const item of record.entries) {
    if ((!entryTransferStates.has(item.state) && !processingStates.has(item.state) && !completedStates.has(item.state))
      || !isBoundDisplayPath(item.requestedRelativePath, item.originalName)
      || item.partCount !== Math.ceil(item.sizeBytes / item.chunkSizeBytes)
      || new Set(item.receivedPartNumbers).size !== item.receivedPartNumbers.length
      || item.receivedPartNumbers.some(number => number > item.partCount)) return invalid;
    if (!entryTransferStates.has(item.state)) continue;
    const fingerprints = z.array(part).max(640).safeParse(item.receivedParts);
    if (item.receivedParts !== undefined && item.receivedParts !== null) {
      if (!fingerprints.success
        || fingerprints.data.length !== item.receivedPartNumbers.length
        || new Set(fingerprints.data.map(value => value.partNumber)).size !== fingerprints.data.length
        || fingerprints.data.some(value => !item.receivedPartNumbers.includes(value.partNumber)
          || value.partNumber > item.partCount
          || value.sizeBytes !== Math.min(item.chunkSizeBytes, item.sizeBytes - (value.partNumber - 1) * item.chunkSizeBytes))) return invalid;
    }
    entries.push({
      entryOrdinal: item.entryOrdinal,
      originalName: item.originalName,
      relativePath: item.requestedRelativePath || item.originalName,
      sizeBytes: item.sizeBytes,
      receivedParts: item.receivedPartNumbers.length,
      partCount: item.partCount,
      verifiable: checksum.safeParse(item.declaredChecksum).success && fingerprints.success
    });
  }
  const complete = record.entries.every(item => completedStates.has(item.state));
  if (record.state === 'AVAILABLE' && !complete) return invalid;
  if (processingStates.has(record.state) && entries.length > 0) return invalid;
  return { ok: true, entries, complete, processing: !complete && record.entries.some(item => processingStates.has(item.state)) };
}

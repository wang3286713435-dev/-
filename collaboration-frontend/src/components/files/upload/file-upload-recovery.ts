import { z } from 'zod';

import type { UnifiedFileUploadEntry } from '@zhuoyu/platform-contracts';

const checksum = z.string().regex(/^[0-9a-f]{64}$/);
const partSchema = z.object({
  partNumber: z.number().int().positive().max(640),
  sizeBytes: z.number().int().positive().max(32 * 1024 * 1024),
  checksum
});
const entryCoreSchema = z.object({
  entryOrdinal: z.number().int().positive().max(5000),
  requestedRelativePath: z.string().max(4096),
  originalName: z.string().min(1).max(4096),
  contentType: z.string().nullable(),
  state: z.string(),
  sizeBytes: z.number().int().positive().max(20 * 1024 * 1024 * 1024),
  chunkSizeBytes: z.number().int().positive().max(32 * 1024 * 1024),
  partCount: z.number().int().positive().max(640),
  receivedPartNumbers: z.array(z.number().int().positive().max(640)).max(640),
  targetDirectoryId: z.string().min(1).max(2048)
});
const entrySchema = entryCoreSchema.extend({
  declaredChecksum: checksum.nullable(),
  receivedParts: z.array(partSchema).max(640)
});
const sessionSchema = z.object({
  sessionId: z.string().min(1).max(200),
  projectId: z.string().regex(/^[1-9][0-9]*$/),
  state: z.string(),
  expiresAt: z.string().nullable(),
  entries: z.array(entryCoreSchema).min(1).max(5000)
});

/** Local projection of Main's frozen read-only fields, not a generated wire DTO. */
export type VerifiedRecoveryEntry = UnifiedFileUploadEntry & {
  declaredChecksum: string | null;
  receivedParts: Array<{ partNumber: number; sizeBytes: number; checksum: string }>;
};
export type UploadRecoverySelection = { entryOrdinal: number; file: File };
export type UploadRecoveryCode =
  | 'UPLOAD_RECOVERY_BUSY'
  | 'UPLOAD_RECOVERY_INVALID'
  | 'UPLOAD_RECOVERY_UNVERIFIABLE'
  | 'UPLOAD_RECOVERY_FILE_MISMATCH'
  | 'UPLOAD_RECOVERY_PART_MISMATCH'
  | 'UPLOAD_RECOVERY_EXPIRED'
  | 'UPLOAD_RECOVERY_NOT_RESUMABLE'
  | 'UPLOAD_RECOVERY_CANCELLED'
  | 'UPLOAD_RECOVERY_READ_FAILED';
export type UploadRecoveryFailure = {
  ok: false;
  error: { code: UploadRecoveryCode; message: string };
};
export type UploadRecoveryResult =
  | { ok: true; state: 'ATTACHED' | 'AVAILABLE' }
  | UploadRecoveryFailure;
export type VerifiedUploadRecoveryPlan = {
  // Only this parsed local projection is promised here. The original raw wire
  // fingerprint is independently verified below, never fabricated for legacy data.
  session: z.infer<typeof sessionSchema>;
  entries: Array<{ entry: VerifiedRecoveryEntry; file: File }>;
};

const resumable = new Set(['PREPARED', 'UPLOADING', 'PAUSED']);
// RETRYING is an entry whose compose attempt failed before an object was
// accepted. The parent session still must be PREPARED/UPLOADING/PAUSED.
const resumableEntries = new Set([...resumable, 'RETRYING']);
const receiptSchema = z.object({
  schemaVersion: z.literal('collab-upload-recovery/1'),
  projectId: z.number().int().positive().safe(),
  sessionId: z.string().regex(/^[A-Za-z0-9_-]{1,200}$/),
  expiresAt: z.string().min(1).max(64),
  entries: z.array(z.object({
    entryOrdinal: z.number().int().positive().max(5000),
    sizeBytes: z.number().int().positive().max(20 * 1024 * 1024 * 1024),
    declaredChecksum: checksum.nullable()
  }).strict()).min(1).max(5000)
}).strict();

export type UploadRecoveryReceipt = z.infer<typeof receiptSchema>;
const RECEIPT_LIMIT = 1024 * 1024;

function receiptKey(projectId: number): string | null {
  return Number.isSafeInteger(projectId) && projectId > 0
    ? `zhuoyu:collaboration:upload-recovery:${projectId}` : null;
}

function parseReceipt(value: unknown): UploadRecoveryReceipt | null {
  const parsed = receiptSchema.safeParse(value);
  if (!parsed.success || !Number.isFinite(Date.parse(parsed.data.expiresAt))
    || Date.parse(parsed.data.expiresAt) <= Date.now()
    || new Set(parsed.data.entries.map((entry) => entry.entryOrdinal)).size !== parsed.data.entries.length) return null;
  return parsed.data;
}

/** This cache is a discovery hint only; it never grants upload or source access. */
export function createUploadRecoveryReceipt(value: unknown): UploadRecoveryReceipt | null {
  try {
    const parsed = sessionSchema.safeParse(value);
    if (!parsed.success || !resumable.has(parsed.data.state) || !parsed.data.expiresAt
      || parsed.data.entries.every((entry) => entry.state === 'AVAILABLE' || entry.state === 'SKIPPED')) return null;
    const rawEntries = (value as { entries: Array<{ entryOrdinal: number; declaredChecksum?: unknown }> }).entries;
    return parseReceipt({
      schemaVersion: 'collab-upload-recovery/1',
      projectId: Number(parsed.data.projectId),
      sessionId: parsed.data.sessionId,
      expiresAt: parsed.data.expiresAt,
      entries: parsed.data.entries.map((entry) => {
        const declared = checksum.safeParse(rawEntries.find((raw) => raw.entryOrdinal === entry.entryOrdinal)?.declaredChecksum);
        return { entryOrdinal: entry.entryOrdinal, sizeBytes: entry.sizeBytes, declaredChecksum: declared.success ? declared.data : null };
      })
    });
  } catch {
    return null;
  }
}

export function saveUploadRecoveryReceipt(
  storage: Pick<Storage, 'setItem'>,
  receipt: UploadRecoveryReceipt
): boolean {
  try {
    const safe = parseReceipt(receipt);
    if (!safe) return false;
    const encoded = JSON.stringify(safe);
    if (encoded.length > RECEIPT_LIMIT) return false;
    storage.setItem(receiptKey(safe.projectId)!, encoded);
    return true;
  } catch {
    return false;
  }
}

export function readUploadRecoveryReceipt(
  storage: Pick<Storage, 'getItem' | 'removeItem'>,
  projectId: number
): UploadRecoveryReceipt | null {
  const key = receiptKey(projectId);
  if (!key) return null;
  try {
    const encoded = storage.getItem(key);
    if (encoded === null) return null;
    const receipt = encoded.length <= RECEIPT_LIMIT ? parseReceipt(JSON.parse(encoded)) : null;
    if (receipt && receipt.projectId === projectId) return receipt;
    storage.removeItem(key);
    return null;
  } catch {
    try { storage.removeItem(key); } catch { /* Storage may be disabled. */ }
    return null;
  }
}

export function clearUploadRecoveryReceipt(storage: Pick<Storage, 'removeItem'>, projectId: number): boolean {
  const key = receiptKey(projectId);
  if (!key) return false;
  try {
    storage.removeItem(key);
    return true;
  } catch {
    return false;
  }
}

function safeBoundRelativePath(path: string, originalName: string): boolean {
  if (!originalName || originalName.includes('/') || originalName.includes('\\') || originalName === '.' || originalName === '..') return false;
  if (path === '') return true;
  if (path.includes('\\')) return false;
  const segments = path.split('/');
  return segments.every((segment) => segment !== '' && segment !== '.' && segment !== '..')
    && segments.at(-1) === originalName;
}

export function recoveryFailure(code: UploadRecoveryCode): UploadRecoveryFailure {
  const messages: Record<UploadRecoveryCode, string> = {
    UPLOAD_RECOVERY_BUSY: '请先结束或关闭当前上传，再恢复原上传。',
    UPLOAD_RECOVERY_INVALID: '原上传记录不完整或与当前项目不一致，未发送任何文件。',
    UPLOAD_RECOVERY_UNVERIFIABLE: '原上传缺少有效文件校验记录，无法证明所选文件是原文件。',
    UPLOAD_RECOVERY_FILE_MISMATCH: '所选文件与原上传不一致，请重新选择精确的原文件。',
    UPLOAD_RECOVERY_PART_MISMATCH: '所选文件与已接收分片校验不一致，未继续上传。',
    UPLOAD_RECOVERY_EXPIRED: '原上传会话已过期，已接收记录仍保留。',
    UPLOAD_RECOVERY_NOT_RESUMABLE: '原上传当前不可续传，请查看其处理结果。',
    UPLOAD_RECOVERY_CANCELLED: '已停止本次恢复检查，未继续上传。',
    UPLOAD_RECOVERY_READ_FAILED: '无法读取原上传，请确认登录和项目权限后重试。'
  };
  return { ok: false, error: { code, message: messages[code] } };
}

/** Parses an owner-authorized GET result and verifies bytes; never performs writes. */
export async function verifyUploadRecovery(input: {
  session: unknown;
  projectId: number;
  sessionId: string;
  selections: UploadRecoverySelection[];
  hashBlob: (blob: Blob) => Promise<string>;
  isCurrent: () => boolean;
  now: () => number;
}): Promise<{ ok: true; plan: VerifiedUploadRecoveryPlan } | UploadRecoveryFailure> {
  try {
    if (!input.isCurrent()) return recoveryFailure('UPLOAD_RECOVERY_CANCELLED');
    const parsed = sessionSchema.safeParse(input.session);
    if (!parsed.success) return recoveryFailure('UPLOAD_RECOVERY_INVALID');
    const session = parsed.data;
    if (!Number.isSafeInteger(input.projectId) || input.projectId <= 0
      || session.projectId !== String(input.projectId) || session.sessionId !== input.sessionId) {
      return recoveryFailure('UPLOAD_RECOVERY_INVALID');
    }
    if (!session.expiresAt || !Number.isFinite(Date.parse(session.expiresAt))
      || Date.parse(session.expiresAt) <= input.now()) return recoveryFailure('UPLOAD_RECOVERY_EXPIRED');
    if (!resumable.has(session.state) && session.state !== 'AVAILABLE') {
      return recoveryFailure('UPLOAD_RECOVERY_NOT_RESUMABLE');
    }
    if (new Set(session.entries.map((entry) => entry.entryOrdinal)).size !== session.entries.length) {
      return recoveryFailure('UPLOAD_RECOVERY_INVALID');
    }
    const entries = session.entries.filter((entry) => entry.state !== 'AVAILABLE' && entry.state !== 'SKIPPED');
    if (entries.some((entry) => !resumableEntries.has(entry.state))) return recoveryFailure('UPLOAD_RECOVERY_NOT_RESUMABLE');
    if (session.state === 'AVAILABLE' && entries.length !== 0) return recoveryFailure('UPLOAD_RECOVERY_INVALID');
    if (!Array.isArray(input.selections) || input.selections.length !== entries.length
      || new Set(input.selections.map((selection) => selection.entryOrdinal)).size !== input.selections.length
      || new Set(input.selections.map((selection) => selection.file)).size !== input.selections.length) {
      return recoveryFailure('UPLOAD_RECOVERY_FILE_MISMATCH');
    }
    const selected = new Map(input.selections.map((selection) => [selection.entryOrdinal, selection.file]));
    const result: VerifiedUploadRecoveryPlan['entries'] = [];
    const raw = input.session as { entries: Array<{ entryOrdinal: number; declaredChecksum?: unknown; receivedParts?: unknown }> };
    for (const core of entries) {
      const rawEntry = raw.entries.find((entry) => entry.entryOrdinal === core.entryOrdinal);
      if (!rawEntry || !checksum.safeParse(rawEntry.declaredChecksum).success || !Array.isArray(rawEntry.receivedParts)) {
        return recoveryFailure('UPLOAD_RECOVERY_UNVERIFIABLE');
      }
      const fingerprint = entrySchema.safeParse(rawEntry);
      if (!fingerprint.success) return recoveryFailure('UPLOAD_RECOVERY_INVALID');
      const entry = fingerprint.data;
      const file = selected.get(entry.entryOrdinal);
      const path = file instanceof File ? (file.webkitRelativePath?.trim().replaceAll('\\', '/') || '') : null;
      // A normal file picker has no folder path. The server's path remains
      // bound to this entry; content SHA and explicit ordinal prove the File.
      if (!(file instanceof File) || file.name !== entry.originalName
        || !safeBoundRelativePath(entry.requestedRelativePath, entry.originalName)
        || (path !== '' && path !== entry.requestedRelativePath)
        || file.size !== entry.sizeBytes) return recoveryFailure('UPLOAD_RECOVERY_FILE_MISMATCH');
      if (entry.partCount !== Math.ceil(entry.sizeBytes / entry.chunkSizeBytes)
        || new Set(entry.receivedPartNumbers).size !== entry.receivedPartNumbers.length
        || new Set(entry.receivedParts.map((part) => part.partNumber)).size !== entry.receivedParts.length
        || entry.receivedParts.length !== entry.receivedPartNumbers.length
        || entry.receivedPartNumbers.some((number) => number > entry.partCount)
        || entry.receivedParts.some((part) => !entry.receivedPartNumbers.includes(part.partNumber)
          || part.partNumber > entry.partCount
          || part.sizeBytes !== Math.min(entry.chunkSizeBytes, entry.sizeBytes - (part.partNumber - 1) * entry.chunkSizeBytes))) {
        return recoveryFailure('UPLOAD_RECOVERY_INVALID');
      }
      const fileChecksum = await input.hashBlob(file);
      if (!input.isCurrent()) return recoveryFailure('UPLOAD_RECOVERY_CANCELLED');
      if (Date.parse(session.expiresAt) <= input.now()) return recoveryFailure('UPLOAD_RECOVERY_EXPIRED');
      if (fileChecksum !== entry.declaredChecksum) return recoveryFailure('UPLOAD_RECOVERY_FILE_MISMATCH');
      for (const part of entry.receivedParts) {
        const start = (part.partNumber - 1) * entry.chunkSizeBytes;
        const partChecksum = await input.hashBlob(file.slice(start, start + part.sizeBytes));
        if (!input.isCurrent()) return recoveryFailure('UPLOAD_RECOVERY_CANCELLED');
        if (Date.parse(session.expiresAt) <= input.now()) return recoveryFailure('UPLOAD_RECOVERY_EXPIRED');
        if (partChecksum !== part.checksum) return recoveryFailure('UPLOAD_RECOVERY_PART_MISMATCH');
      }
      result.push({ entry, file });
    }
    return { ok: true, plan: { session, entries: result } };
  } catch {
    return recoveryFailure('UPLOAD_RECOVERY_INVALID');
  }
}

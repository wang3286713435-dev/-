// Generated from the backend OpenAPI document. Do not edit by hand.

export const RESUMABLE_UPLOAD_STATES = ['PREPARED', 'UPLOADING', 'RETRYING', 'PAUSED', 'VERIFYING', 'SCANNING', 'COMMITTING', 'WAITING_FOR_CONFLICT', 'AVAILABLE', 'SKIPPED', 'FAILED', 'CANCELLED', 'EXPIRED'] as const;
export type ResumableUploadState = (typeof RESUMABLE_UPLOAD_STATES)[number];

export const RESUMABLE_UPLOAD_CONFLICT_ACTIONS = ['OVERWRITE', 'SKIP'] as const;
export type ResumableUploadConflictAction = (typeof RESUMABLE_UPLOAD_CONFLICT_ACTIONS)[number];

export const RESUMABLE_UPLOAD_ERROR_CODES = ['FILE_UPLOAD_PERMISSION_REVOKED', 'UPLOAD_SESSION_EXPIRED', 'UPLOAD_SOURCE_CHANGED', 'UPLOAD_CONFLICT_REQUIRES_DECISION', 'UPLOAD_PART_CHECKSUM_MISMATCH', 'UPLOAD_FINAL_VERIFICATION_FAILED', 'UPLOAD_DESTINATION_UNAVAILABLE', 'UPLOAD_SCAN_UNAVAILABLE', 'UPLOAD_SCAN_REJECTED', 'UPLOAD_BATCH_LIMIT_EXCEEDED', 'UPLOAD_DIRECTORY_INVALID'] as const;
export type ResumableUploadErrorCode = (typeof RESUMABLE_UPLOAD_ERROR_CODES)[number];

export interface ResumableUploadPrepareEntry {
  targetDirectoryId: string;
  requestedRelativePath: string | null;
  originalName: string;
  contentType: string | null;
  declaredSizeBytes: number;
  declaredChecksum: string | null;
}

export interface ResumableUploadPrepareRequest {
  idempotencyKey: string;
  entries: ResumableUploadPrepareEntry[];
}

export interface ResumableUploadEntry {
  entryOrdinal: number;
  targetDirectoryId: string;
  requestedRelativePath: string | null;
  originalName: string;
  contentType: string | null;
  sizeBytes: number;
  chunkSizeBytes: number;
  partCount: number;
  receivedPartNumbers: number[];
  declaredChecksum: string | null;
  receivedParts: ResumableUploadReceivedPart[];
  state: ResumableUploadState;
}

export interface ResumableUploadReceivedPart {
  partNumber: number;
  sizeBytes: number;
  checksum: string;
}

export interface ResumableUploadSession {
  sessionId: string;
  projectId: string;
  state: ResumableUploadState;
  expiresAt: string;
  entries: ResumableUploadEntry[];
}

export interface ResumableUploadPartReceipt {
  partNumber: number;
  receivedBytes: number;
  idempotent: boolean;
  state: ResumableUploadState;
}

export interface ResumableUploadTarget {
  targetDirectoryId: string;
}

export interface ResumableUploadConflictDecision {
  action: ResumableUploadConflictAction;
}

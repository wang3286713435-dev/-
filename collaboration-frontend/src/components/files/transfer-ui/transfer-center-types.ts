export type TransferUploadStatus =
  | 'QUEUED'
  | 'PREPARING'
  | 'UPLOADING'
  | 'VERIFYING'
  | 'AWAITING_CONFIRMATION'
  | 'TARGET_REQUIRES_CONFIRMATION'
  | 'AVAILABLE'
  | 'FAILED'
  | 'SKIPPED'
  | 'CANCELLED'
  | 'PAUSED'
  | 'WAITING_FOR_CONFLICT'
  | 'VERIFY_PENDING';

export interface TransferUploadRow {
  id: string;
  name: string;
  status: TransferUploadStatus;
  progress?: number | null;
  detail?: string | null;
  sizeBytes?: number;
  relativePath?: string;
  canRetry?: boolean;
  canCancel?: boolean;
  canDismiss?: boolean;
  skipOnly?: boolean;
  fileId?: string;
  conflictFileId?: string | null;
  conflictFileName?: string | null;
  canResolveConflict?: boolean;
  targetDirectoryId?: string;
  canReconfirm?: boolean;
}

export interface TransferDownloadRow {
  id: string;
  name: string;
  status: 'PREPARING' | 'HANDED_OFF' | 'FAILED';
  detail?: string | null;
}

export interface TransferNotice {
  id: string;
  title: string;
  summary: string;
  unread: boolean;
  targetDirectoryId?: string;
}

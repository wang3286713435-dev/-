// Generated from the backend OpenAPI document. Do not edit by hand.

export const FILE_DELIVERY_DOWNLOAD_MODES = ['DIRECT', 'DIRECT_AND_WARMING', 'CACHE_READY'] as const;
export type FileDeliveryDownloadMode = (typeof FILE_DELIVERY_DOWNLOAD_MODES)[number];

export const FILE_DELIVERY_PREPARATION_STATES = ['NOT_CACHED', 'QUEUED', 'UPLOADING', 'VERIFYING', 'READY', 'QUOTA_WAITING', 'FAILED', 'CANCELLED'] as const;
export type FileDeliveryPreparationState = (typeof FILE_DELIVERY_PREPARATION_STATES)[number];

export const FILE_DELIVERY_CACHE_STATES = ['NOT_CACHED', 'QUEUED', 'UPLOADING', 'VERIFYING', 'READY', 'EVICTABLE', 'EVICTING', 'DELETED', 'FAILED'] as const;
export type FileDeliveryCacheState = (typeof FILE_DELIVERY_CACHE_STATES)[number];

export const FILE_DELIVERY_SHARE_STATES = ['PENDING_CACHE', 'PREPARATION_FAILED', 'ACTIVE', 'REVOKED', 'EXPIRED', 'EXHAUSTED', 'SOURCE_INVALID'] as const;
export type FileDeliveryShareState = (typeof FILE_DELIVERY_SHARE_STATES)[number];

export const FILE_DELIVERY_ERROR_CODES = ['SOURCE_NOT_OBJECTIFIED', 'SOURCE_VERSION_CHANGED', 'PROJECT_ACCESS_REVOKED', 'FILE_ACTION_FORBIDDEN', 'SOURCE_RECYCLED', 'CACHE_QUOTA_WAITING', 'CACHE_UPLOAD_FAILED', 'CACHE_CHECKSUM_MISMATCH', 'SHARE_CODE_INVALID', 'SHARE_RATE_LIMITED', 'SHARE_EXPIRED', 'SHARE_REVOKED', 'SHARE_DOWNLOADS_EXHAUSTED', 'SHARE_SOURCE_INVALID', 'SHARE_ACCESS_SESSION_INVALID', 'SHARE_DOWNLOAD_SESSION_INVALID', 'FILE_DELIVERY_IDEMPOTENCY_KEY_INVALID', 'FILE_DELIVERY_CACHE_NOT_READY', 'FILE_DELIVERY_PREPARATION_RETRY_FORBIDDEN', 'FILE_DELIVERY_DOWNLOAD_SESSION_INVALID', 'FILE_SHARE_CONFIGURATION_ERROR', 'COS_TEMPORARILY_UNAVAILABLE'] as const;
export type FileDeliveryErrorCode = (typeof FILE_DELIVERY_ERROR_CODES)[number];

export interface FileDeliveryPreparation {
  preparationId: string;
  projectId: string;
  fileId: string;
  revisionId: string;
  checksum: string;
  state: FileDeliveryPreparationState;
  cacheHit: boolean;
  uploadedBytes: number;
  totalBytes: number;
  progressPercent: number | null;
  errorCode: FileDeliveryErrorCode | null;
  createdAt: string;
  updatedAt: string;
}

export interface FileDeliveryShareCreateRequest {
  revisionId: string;
  checksum: string;
  expiresInDays: number;
  maxDownloads: number;
}

export interface FileDeliveryShareRenewRequest {
  expiresInDays: number;
  maxDownloads: number;
}

export interface FileDeliveryShareCreateResult {
  grant: FileDeliveryShareGrant;
  publicUrl: string;
  extractCode: string;
}

export interface FileDeliveryShareResolveResult {
  grant: FileDeliveryShareGrant;
  publicUrl: string;
  extractCode: string;
  reused: boolean;
}

export interface FileDeliveryShareGrant {
  shareId: string;
  projectId: string;
  fileId: string;
  revisionId: string;
  checksum: string;
  fileName: string;
  sizeBytes: number;
  mimeType: string | null;
  expiresAt: string | null;
  maxDownloads: number;
  usedDownloads: number;
  state: FileDeliveryShareState;
  cacheState: FileDeliveryCacheState;
  createdAt: string;
}

export interface FileDeliveryShareAccessRequest {
  extractCode: string;
}

export interface FileDeliveryPublicShareSummary {
  shareId: string;
  fileName: string;
  sizeBytes: number;
  mimeType: string | null;
  expiresAt: string;
  remainingDownloads: number;
  state: FileDeliveryShareState;
  codeRequired: boolean;
  cacheState: FileDeliveryCacheState;
  uploadedBytes: number;
  totalBytes: number;
  progressPercent: number | null;
  lastProgressAt: string | null;
  activatedAt: string | null;
}

export interface FileDeliveryShareAccessSession {
  accessSessionId: string;
  shareId: string;
  fileName: string;
  sizeBytes: number;
  mimeType: string | null;
  expiresAt: string | null;
}

export interface FileDeliveryShareDownloadSession {
  downloadSessionId: string;
  shareId: string;
  downloadUrl: string;
  expiresAt: string;
  rangeSupported: boolean;
  countedDownload: boolean;
  remainingDownloads: number;
}

export interface FileDeliveryShareDownloadReceiptRequest {
  successfulBytes: number;
}

export interface FileDeliveryShareDownloadReceipt {
  newlyCounted: boolean;
  remainingDownloads: number;
}

export interface FileDeliveryAuthenticatedDownloadSession {
  downloadSessionId: string;
  projectId: string;
  fileId: string;
  revisionId: string;
  checksum: string;
  downloadUrl: string;
  expiresAt: string;
  rangeSupported: boolean;
  cacheHit: boolean;
  sourceClient: string;
  newlyIssued: boolean;
}

export interface FileDeliveryUnifiedDownloadDecision {
  projectId: string;
  fileId: string;
  revisionId: string;
  checksum: string;
  mode: FileDeliveryDownloadMode;
  downloadUrl: string;
  expiresAt: string;
  rangeSupported: boolean;
  cachePreparationId: string | null;
  cacheState: FileDeliveryCacheState | null;
  message: string;
}

export interface FileDeliveryCacheUsageSummary {
  hardLimitBytes: number;
  cleanupTriggerBytes: number;
  cleanupTargetBytes: number;
  usedBytes: number;
  protectedBytes: number;
  evictableBytes: number;
  queuedBytes: number;
}

export interface FileDeliveryNotification {
  notificationId: string;
  preparationId: string;
  shareId: string | null;
  state: FileDeliveryPreparationState;
  errorCode: FileDeliveryErrorCode | null;
  read: boolean;
  createdAt: string;
}

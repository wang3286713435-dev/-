// Generated from the backend OpenAPI document. Do not edit by hand.

export const FILE_ACTIONS = ['VIEW', 'PREVIEW', 'DOWNLOAD', 'CREATE_DIR', 'UPLOAD', 'UPLOAD_VERSION', 'COPY', 'MOVE', 'RENAME', 'SWITCH_CURRENT', 'TRASH', 'RESTORE', 'SHARE', 'ZIP'] as const;
export type FileAction = (typeof FILE_ACTIONS)[number];

export const FILE_AVAILABILITY_REASONS = ['AVAILABLE', 'SOURCE_MISSING_CONFIRMED', 'NOT_OBJECTIFIED', 'PROCESSING', 'RECYCLED', 'ACCESS_REVOKED', 'UNSUPPORTED_PREVIEW'] as const;
export type FileAvailabilityReason = (typeof FILE_AVAILABILITY_REASONS)[number];

export const UNIFIED_FILE_STORAGE_STATES = ['OBJECT_STORED', 'NAS_ONLY', 'NAS_READ_ONLY', 'OBJECT_REPAIR_REQUIRED', 'NOT_APPLICABLE'] as const;
export type UnifiedFileStorageState = (typeof UNIFIED_FILE_STORAGE_STATES)[number];

export const UNIFIED_FILE_ERROR_CODES = ['FILE_RESOURCE_NOT_FOUND', 'FILE_ACCESS_CONTEXT_INVALID', 'FILE_ACTION_FORBIDDEN', 'FILE_DIRECTORY_BINDING_MISSING', 'FILE_TARGET_NAME_CONFLICT', 'FILE_DIRECTORY_CYCLE', 'FILE_REVISION_CONFLICT', 'FILE_TASK_QUOTA_EXCEEDED', 'FILE_SCAN_REJECTED', 'FILE_RESOURCE_TRASHED', 'FILE_REVISION_NOT_SWITCHABLE', 'FILE_NOT_OBJECTIFIED', 'FILE_OBJECT_REPAIR_REQUIRED', 'FILE_ACCESS_TICKET_EXPIRED', 'FILE_ACCESS_TARGET_CHANGED', 'FILE_CONCURRENT_MODIFICATION', 'FILE_IDEMPOTENCY_CONFLICT', 'FILE_UPLOAD_SESSION_NOT_FOUND', 'FILE_UPLOAD_SESSION_STATE_INVALID', 'FILE_UPLOAD_PART_INVALID', 'FILE_UPLOAD_CONFLICT_DECISION_INVALID', 'FILE_MODEL_UPLOAD_REQUIRES_MODEL_CONTEXT', 'FILE_TRASH_ENTRY_NOT_FOUND', 'FILE_VERSION_UPLOAD_TARGET_CHANGED', 'FILE_TASK_NOT_FOUND', 'FILE_TASK_STATE_INVALID', 'FILE_ZIP_SOURCE_INVALID', 'FILE_ZIP_NOT_READY', 'FILE_THUMBNAIL_NOT_READY', 'FILE_THUMBNAIL_NOT_AVAILABLE', 'FILE_THUMBNAIL_VERSION_CHANGED', 'FILE_THUMBNAIL_TICKET_INVALID'] as const;
export type UnifiedFileErrorCode = (typeof UNIFIED_FILE_ERROR_CODES)[number];

export interface UnifiedFileResourceIdentity {
  directoryId: string | null;
  parentId: string | null;
  fileId: string | null;
  revisionId: string | null;
  trashEntryId: string | null;
  copyTaskId: string | null;
  zipTaskId: string | null;
  uploadSessionId: string | null;
}

export interface UnifiedFileResourceAccess {
  projectId: string;
  identity: UnifiedFileResourceIdentity;
  resourceType: 'DIRECTORY' | 'FILE';
  lifecycleState: string;
  storageState: UnifiedFileStorageState;
  availabilityReason: FileAvailabilityReason;
  allowedActions: FileAction[];
  rowVersion: number | null;
  contentSafety?: UnifiedFileContentSafety | null;
}

export interface UnifiedFileContentSafety {
  integrityState: 'VERIFIED' | 'UNKNOWN';
  scanState: 'SAFE' | 'NOT_SCANNED' | 'REJECTED' | 'UNKNOWN';
  scannedAt: string | null;
}

export const FILE_SEARCH_SCOPES = ['CURRENT_DIRECTORY', 'DESCENDANTS', 'PROJECT'] as const;
export type FileSearchScope = (typeof FILE_SEARCH_SCOPES)[number];

export const FILE_SEARCH_MATCH_TYPES = ['NAME', 'FILE_ID', 'ASSET_UUID', 'OPAQUE_FILE_ID', 'PLATFORM_ASSET_CODE'] as const;
export type FileSearchMatchType = (typeof FILE_SEARCH_MATCH_TYPES)[number];

export const FILE_DIRECTORY_IDENTITY_MODES = ['CANONICAL', 'LEGACY_HYBRID'] as const;
export type FileDirectoryIdentityMode = (typeof FILE_DIRECTORY_IDENTITY_MODES)[number];

export const FILE_THUMBNAIL_SOURCES = ['BIM_LIGHTWEIGHT', 'FILE_PREVIEW'] as const;
export type FileThumbnailSource = (typeof FILE_THUMBNAIL_SOURCES)[number];

export interface UnifiedFileBreadcrumb {
  directoryId: string;
  name: string;
}

export interface UnifiedFileBrowserEntry {
  access: UnifiedFileResourceAccess;
  name: string;
  extension: string | null;
  mimeType: string | null;
  sizeBytes: number | null;
  revisionNumber: number | null;
  modifiedAt: string | null;
  hasChildren: boolean;
  locationLabel: string | null;
  platformAssetCode: string | null;
  matchType: FileSearchMatchType | null;
  matchedValue: string | null;
  breadcrumbs: UnifiedFileBreadcrumb[] | null;
  bimPreviewReady?: boolean | null;
}

export interface UnifiedFileBrowserPage {
  projectId: string;
  directoryId: string;
  currentDirectoryAccess: UnifiedFileResourceAccess;
  identityMode: FileDirectoryIdentityMode;
  breadcrumbs: UnifiedFileBreadcrumb[];
  items: UnifiedFileBrowserEntry[];
  nextCursor: string | null;
  hasMore: boolean;
  total: number;
}

export interface UnifiedFileDetail {
  access: UnifiedFileResourceAccess;
  name: string;
  extension: string | null;
  mimeType: string | null;
  fileKind: string | null;
  sizeBytes: number | null;
  revisionNumber: number | null;
  versionLabel: string | null;
  disciplineCode: string | null;
  businessCategory: string | null;
  createdAt: string | null;
  modifiedAt: string | null;
  createdByName: string | null;
  modifiedByName: string | null;
  locationLabel: string | null;
  previewState: string;
  modelState: string | null;
  thumbnail: UnifiedFileThumbnail | null;
}

export interface UnifiedFileAccessTicket {
  projectId: string;
  fileId: string;
  revisionId: string | null;
  action: FileAction;
  contentPath: string;
  expiresAt: string;
  rangeSupported: boolean;
}

export interface UnifiedFileThumbnail {
  source: FileThumbnailSource;
  revisionId: string;
  contentType: string;
  width: number | null;
  height: number | null;
  updatedAt: string | null;
}

export interface UnifiedFileThumbnailAccessTicket {
  projectId: string;
  fileId: string;
  revisionId: string;
  contentType: string;
  contentPath: string;
  expiresAt: string;
}

export interface UnifiedFileCreateDirectoryRequest {
  parentDirectoryId: string;
  name: string;
  expectedParentRowVersion: number;
}

export interface UnifiedFileRenameRequest {
  name: string;
  expectedRowVersion: number;
}

export interface UnifiedFileMoveRequest {
  targetDirectoryId: string;
  expectedRowVersion: number;
  expectedTargetRowVersion: number;
}

export interface UnifiedFileCopyFileRequest {
  targetDirectoryId: string;
  targetName: string | null;
  expectedSourceRowVersion: number;
  expectedTargetRowVersion: number;
}

export interface UnifiedFileTrashRequest {
  reason: string | null;
  expectedRowVersion: number;
}

export interface UnifiedFileRestoreRequest {
  expectedRowVersion: number;
}

export interface UnifiedFileCommandResult {
  projectId: string;
  action: FileAction;
  resource: UnifiedFileResourceAccess;
  name: string;
  state: string;
}

export interface UnifiedFileTrashEntry {
  trashEntryId: string;
  targetType: 'FILE' | 'DIRECTORY';
  displayName: string;
  state: string;
  reason: string | null;
  expiresAt: string | null;
  createdAt: string | null;
  rowVersion: number;
}

export interface UnifiedFileTrashPage {
  items: UnifiedFileTrashEntry[];
  nextCursor: string | null;
  hasMore: boolean;
}

export interface UnifiedFilePrepareUploadEntry {
  targetDirectoryId: string;
  expectedTargetRowVersion: number;
  requestedRelativePath: string;
  originalName: string;
  contentType: string | null;
  declaredSizeBytes: number;
  declaredChecksum: string;
}

export interface UnifiedFilePrepareUploadRequest {
  entries: UnifiedFilePrepareUploadEntry[];
}

export interface UnifiedFileUploadEntry {
  entryOrdinal: number;
  requestedRelativePath: string;
  originalName: string;
  contentType: string | null;
  state: string;
  sizeBytes: number;
  chunkSizeBytes: number;
  partCount: number;
  receivedPartNumbers: number[];
  targetDirectoryId: string;
  declaredChecksum: string | null;
  receivedParts: UnifiedFileUploadReceivedPart[];
}

export interface UnifiedFileUploadReceivedPart {
  partNumber: number;
  sizeBytes: number;
  checksum: string;
}

export interface UnifiedFileUploadSession {
  sessionId: string;
  projectId: string;
  state: string;
  expiresAt: string | null;
  entries: UnifiedFileUploadEntry[];
}

export interface UnifiedFileUploadPart {
  partNumber: number;
  receivedBytes: number;
  idempotent: boolean;
  state: string;
}

export interface UnifiedFileProjectChange {
  cursor: string;
  eventType: string;
  resourceType: string;
  occurredAt: string;
}

export interface UnifiedFileProjectChanges {
  items: UnifiedFileProjectChange[];
  nextCursor: string;
  cursorExpiresAt: string;
  hasMore: boolean;
  requiresFullRefresh: boolean;
}

export interface UnifiedFileFileVersion {
  revisionId: string;
  revisionNumber: number;
  versionLabel: string | null;
  originalName: string;
  contentType: string | null;
  sizeBytes: number;
  checksum: string;
  status: string;
  uploadedAt: string | null;
  processedAt: string | null;
  current: boolean;
}

export interface UnifiedFileFileVersionPage {
  projectId: string;
  fileId: string;
  currentRevisionId: string | null;
  fileRowVersion: number | null;
  items: UnifiedFileFileVersion[];
}

export interface UnifiedFilePrepareVersionUploadRequest {
  expectedFileRowVersion: number;
  contentType: string | null;
  declaredSizeBytes: number;
  declaredChecksum: string;
}

export interface UnifiedFileSwitchCurrentVersionRequest {
  expectedFileRowVersion: number;
}

export interface UnifiedFileDirectoryCopyRequest {
  targetDirectoryId: string;
  targetName: string | null;
  expectedSourceRowVersion: number;
  expectedTargetRowVersion: number;
}

export interface UnifiedFileBatchCommandItem {
  resourceType: 'FILE' | 'DIRECTORY';
  resourceId: string;
  targetName: string | null;
  expectedRowVersion: number;
}

export interface UnifiedFileBatchCommandRequest {
  action: 'MOVE' | 'COPY' | 'TRASH';
  targetDirectoryId: string | null;
  expectedTargetRowVersion: number | null;
  items: UnifiedFileBatchCommandItem[];
}

export interface UnifiedFileBatchCommandItemResult {
  itemOrdinal: number;
  resourceType: string;
  resourceId: string;
  state: string;
  errorCode: string | null;
  message: string | null;
  result: UnifiedFileCommandResult;
}

export interface UnifiedFileBatchCommandResult {
  projectId: string;
  taskId: string;
  action: string;
  items: UnifiedFileBatchCommandItemResult[];
}

export interface UnifiedFileZipSelection {
  resourceType: 'FILE' | 'DIRECTORY';
  resourceId: string;
  revisionId: string | null;
  expectedRowVersion: number;
}

export interface UnifiedFileZipPrepareRequest {
  selections: UnifiedFileZipSelection[];
}

export interface UnifiedFileCancelTaskRequest {
  expectedRowVersion: number;
}

export interface UnifiedFileFileTaskFailure {
  itemOrdinal: number;
  resourceType: string;
  resourceId: string;
  errorCode: string;
  message: string;
}

export interface UnifiedFileFileTask {
  projectId: string;
  taskId: string;
  taskType: 'DIRECTORY_COPY' | 'BATCH' | 'ZIP';
  state: string;
  totalItems: number;
  completedItems: number;
  failedItems: number;
  totalBytes: number;
  completedBytes: number;
  cancellable: boolean;
  expiresAt: string | null;
  rowVersion: number;
  action: string | null;
  items: UnifiedFileBatchCommandItemResult[];
  failures: UnifiedFileFileTaskFailure[];
}

export interface UnifiedFileZipDownloadTicket {
  projectId: string;
  zipTaskId: string;
  contentPath: string;
  expiresAt: string;
  rangeSupported: boolean;
}

export interface CollaborationFileNotificationItem {
  id: string;
  title: string;
  message: string;
  createdAt: string;
  readAt: string | null;
}

export interface CollaborationFileNotificationPage {
  items: CollaborationFileNotificationItem[];
  unreadCount: number;
}

export interface CollaborationFileNotificationUnreadCount {
  unreadCount: number;
}

export interface OfficeUploadGrant {
  grant: string;
  expiresAt: string;
}

export interface RelatedFileLink {
  fileId: string;
  name: string;
  locationLabel: string | null;
}

export interface RelatedFilesPage {
  editable: boolean;
  files: RelatedFileLink[];
  nextCursor: string | null;
}

// Generated from the backend OpenAPI document. Do not edit by hand.

export const FILE_ACTIONS = ['VIEW', 'PREVIEW', 'DOWNLOAD', 'CREATE_DIR', 'UPLOAD', 'UPLOAD_VERSION', 'COPY', 'MOVE', 'RENAME', 'SWITCH_CURRENT', 'TRASH', 'RESTORE', 'ZIP'] as const;
export type FileAction = (typeof FILE_ACTIONS)[number];

export const UNIFIED_FILE_ERROR_CODES = ['FILE_RESOURCE_NOT_FOUND', 'FILE_ACCESS_CONTEXT_INVALID', 'FILE_ACTION_FORBIDDEN', 'FILE_DIRECTORY_BINDING_MISSING', 'FILE_TARGET_NAME_CONFLICT', 'FILE_DIRECTORY_CYCLE', 'FILE_REVISION_CONFLICT', 'FILE_TASK_QUOTA_EXCEEDED', 'FILE_SCAN_REJECTED', 'FILE_RESOURCE_TRASHED', 'FILE_REVISION_NOT_SWITCHABLE', 'FILE_NOT_OBJECTIFIED', 'FILE_OBJECT_REPAIR_REQUIRED', 'FILE_ACCESS_TICKET_EXPIRED', 'FILE_ACCESS_TARGET_CHANGED'] as const;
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
  storageState: string;
  allowedActions: FileAction[];
}

export const FILE_SEARCH_SCOPES = ['CURRENT_DIRECTORY', 'DESCENDANTS', 'PROJECT'] as const;
export type FileSearchScope = (typeof FILE_SEARCH_SCOPES)[number];

export const FILE_DIRECTORY_IDENTITY_MODES = ['CANONICAL', 'LEGACY_HYBRID'] as const;
export type FileDirectoryIdentityMode = (typeof FILE_DIRECTORY_IDENTITY_MODES)[number];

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
}

export interface UnifiedFileBrowserPage {
  projectId: string;
  directoryId: string;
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

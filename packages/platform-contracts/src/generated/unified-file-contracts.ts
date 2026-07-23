// Generated from the backend OpenAPI document. Do not edit by hand.

export const FILE_ACTIONS = ['VIEW', 'PREVIEW', 'DOWNLOAD', 'CREATE_DIR', 'UPLOAD', 'UPLOAD_VERSION', 'COPY', 'MOVE', 'RENAME', 'SWITCH_CURRENT', 'TRASH', 'RESTORE', 'ZIP'] as const;
export type FileAction = (typeof FILE_ACTIONS)[number];

export const UNIFIED_FILE_ERROR_CODES = ['FILE_RESOURCE_NOT_FOUND', 'FILE_ACCESS_CONTEXT_INVALID', 'FILE_ACTION_FORBIDDEN', 'FILE_DIRECTORY_BINDING_MISSING', 'FILE_TARGET_NAME_CONFLICT', 'FILE_DIRECTORY_CYCLE', 'FILE_REVISION_CONFLICT', 'FILE_TASK_QUOTA_EXCEEDED', 'FILE_SCAN_REJECTED', 'FILE_RESOURCE_TRASHED', 'FILE_REVISION_NOT_SWITCHABLE'] as const;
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

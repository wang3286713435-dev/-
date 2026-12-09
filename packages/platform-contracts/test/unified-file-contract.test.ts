import assert from 'node:assert/strict';
import test from 'node:test';

import {
  FILE_DIRECTORY_IDENTITY_MODES,
  FILE_ACTIONS,
  FILE_SEARCH_MATCH_TYPES,
  FILE_SEARCH_SCOPES,
  UNIFIED_FILE_STORAGE_STATES,
  MOBILE_FILE_CONTENT_PATH_PREFIX,
  MOBILE_UNIFIED_FILE_ACCESS_OPERATIONS,
  UNIFIED_FILE_THUMBNAIL_OPERATIONS,
  COLLABORATION_FILE_SUPPLEMENTAL_OPERATIONS,
  UNIFIED_FILE_ERROR_CODES,
  collaborationCurrentNasDownloadPath,
  collaborationCurrentNasPreviewPath,
  collaborationFileManagerDirectoryPath,
  collaborationFileManagerDirectoryCopyPath,
  collaborationFileManagerBatchPath,
  collaborationFileManagerFileCommandPath,
  collaborationFileManagerFileVersionsPath,
  collaborationFileManagerSwitchVersionPath,
  collaborationFileManagerTaskCancelPath,
  collaborationFileManagerTaskPath,
  collaborationFileManagerUploadPartPath,
  collaborationFileManagerVersionUploadPath,
  collaborationFileManagerZipDownloadTicketPath,
  collaborationFileManagerZipTasksPath,
  collaborationFileNotificationReadPath,
  collaborationFileNotificationsPath,
  collaborationFileNotificationsUnreadCountPath,
  collaborationOfficeUploadGrantPath,
  collaborationRelatedFileActionPath,
  collaborationRelatedFilesPath,
  collaborationRevisionOfficePreviewRetryPath,
  officeUploadPartPath,
  mobileCurrentDownloadTicketPath,
  mobileCurrentPreviewTicketPath,
  mobileCurrentThumbnailContentPath,
  mobileCurrentThumbnailTicketPath,
  collaborationCurrentThumbnailContentPath,
  collaborationCurrentThumbnailTicketPath,
  mobileRevisionDownloadTicketPath,
  mobileRevisionPreviewTicketPath,
  type CollaborationFileNotificationPage,
  type CollaborationFileNotificationUnreadCount,
  type OfficeUploadGrant,
  type RelatedFilesPage,
  type UnifiedFileAccessTicket,
  type UnifiedFileBrowserPage,
  type UnifiedFileDetail,
  type UnifiedFileResourceIdentity
} from '../src/index.js';
import {
  renderUnifiedFileContracts,
  assertCollaborationFileManagerM1Operations,
  assertCollaborationFileManagerM2Operations,
  assertCollaborationFileSupplementalOperations,
  assertMobileUnifiedFileAccessOperations,
  type OpenApiSchema,
  type OpenApiDocument
} from '../scripts/openapi-generator.js';

function m1CommandSchemas(nullableString: OpenApiSchema): Record<string, OpenApiSchema> {
  const ref = (name: string): OpenApiSchema => ({ $ref: `#/components/schemas/${name}` });
  const int64: OpenApiSchema = { type: 'integer' };
  const integer: OpenApiSchema = { type: 'integer' };
  const array = (items: OpenApiSchema): OpenApiSchema => ({ type: 'array', items });
  const object = (
    required: string[],
    properties: Record<string, OpenApiSchema>
  ): OpenApiSchema => ({ type: 'object', required, properties });
  return {
    UnifiedFileCreateDirectoryRequest: object(
      ['parentDirectoryId', 'name', 'expectedParentRowVersion'],
      { parentDirectoryId: { type: 'string' }, name: { type: 'string' }, expectedParentRowVersion: int64 }
    ),
    UnifiedFileRenameRequest: object(
      ['name', 'expectedRowVersion'],
      { name: { type: 'string' }, expectedRowVersion: int64 }
    ),
    UnifiedFileMoveRequest: object(
      ['targetDirectoryId', 'expectedRowVersion', 'expectedTargetRowVersion'],
      { targetDirectoryId: { type: 'string' }, expectedRowVersion: int64, expectedTargetRowVersion: int64 }
    ),
    UnifiedFileCopyFileRequest: object(
      ['targetDirectoryId', 'targetName', 'expectedSourceRowVersion', 'expectedTargetRowVersion'],
      {
        targetDirectoryId: { type: 'string' }, targetName: nullableString,
        expectedSourceRowVersion: int64, expectedTargetRowVersion: int64
      }
    ),
    UnifiedFileTrashRequest: object(
      ['reason', 'expectedRowVersion'],
      { reason: nullableString, expectedRowVersion: int64 }
    ),
    UnifiedFileRestoreRequest: object(['expectedRowVersion'], { expectedRowVersion: int64 }),
    UnifiedFileCommandResult: object(
      ['projectId', 'action', 'resource', 'name', 'state'],
      {
        projectId: { type: 'string' }, action: ref('FileAction'),
        resource: ref('UnifiedFileResourceAccess'), name: { type: 'string' }, state: { type: 'string' }
      }
    ),
    UnifiedFileTrashEntry: object(
      ['trashEntryId', 'targetType', 'displayName', 'state', 'reason', 'expiresAt', 'createdAt', 'rowVersion'],
      {
        trashEntryId: { type: 'string' }, targetType: { type: 'string' },
        displayName: { type: 'string' }, state: { type: 'string' }, reason: nullableString,
        expiresAt: nullableString, createdAt: nullableString, rowVersion: int64
      }
    ),
    UnifiedFileTrashPage: object(
      ['items', 'nextCursor', 'hasMore'],
      { items: array(ref('UnifiedFileTrashEntry')), nextCursor: nullableString, hasMore: { type: 'boolean' } }
    ),
    UnifiedFilePrepareUploadEntry: object(
      ['targetDirectoryId', 'expectedTargetRowVersion', 'requestedRelativePath', 'originalName', 'contentType', 'declaredSizeBytes', 'declaredChecksum'],
      {
        targetDirectoryId: { type: 'string' }, expectedTargetRowVersion: int64,
        requestedRelativePath: { type: 'string' }, originalName: { type: 'string' },
        contentType: nullableString, declaredSizeBytes: int64, declaredChecksum: { type: 'string' }
      }
    ),
    UnifiedFilePrepareUploadRequest: object(
      ['entries'], { entries: array(ref('UnifiedFilePrepareUploadEntry')) }
    ),
    UnifiedFileUploadEntry: object(
      ['entryOrdinal', 'requestedRelativePath', 'originalName', 'contentType', 'state', 'sizeBytes', 'chunkSizeBytes', 'partCount', 'receivedPartNumbers', 'targetDirectoryId', 'declaredChecksum', 'receivedParts'],
      {
        entryOrdinal: integer, requestedRelativePath: { type: 'string' }, originalName: { type: 'string' },
        contentType: nullableString, state: { type: 'string' }, sizeBytes: int64, chunkSizeBytes: int64,
        partCount: integer, receivedPartNumbers: array(integer), targetDirectoryId: { type: 'string' },
        declaredChecksum: nullableString, receivedParts: array(ref('UnifiedFileUploadReceivedPart'))
      }
    ),
    UnifiedFileUploadReceivedPart: object(
      ['partNumber', 'sizeBytes', 'checksum'],
      { partNumber: integer, sizeBytes: int64, checksum: { type: 'string' } }
    ),
    UnifiedFileUploadSession: object(
      ['sessionId', 'projectId', 'state', 'expiresAt', 'entries'],
      {
        sessionId: { type: 'string' }, projectId: { type: 'string' }, state: { type: 'string' },
        expiresAt: { type: 'string' }, entries: array(ref('UnifiedFileUploadEntry'))
      }
    ),
    UnifiedFileUploadPart: object(
      ['partNumber', 'receivedBytes', 'idempotent', 'state'],
      { partNumber: integer, receivedBytes: int64, idempotent: { type: 'boolean' }, state: { type: 'string' } }
    ),
    UnifiedFileProjectChange: object(
      ['cursor', 'eventType', 'resourceType', 'occurredAt'],
      {
        cursor: { type: 'string' }, eventType: { type: 'string' },
        resourceType: { type: 'string' }, occurredAt: { type: 'string' }
      }
    ),
    UnifiedFileProjectChanges: object(
      ['items', 'nextCursor', 'cursorExpiresAt', 'hasMore', 'requiresFullRefresh'],
      {
        items: array(ref('UnifiedFileProjectChange')), nextCursor: { type: 'string' },
        cursorExpiresAt: { type: 'string' }, hasMore: { type: 'boolean' },
        requiresFullRefresh: { type: 'boolean' }
      }
    )
  };
}

function m2CommandSchemas(nullableString: OpenApiSchema): Record<string, OpenApiSchema> {
  const ref = (name: string): OpenApiSchema => ({ $ref: `#/components/schemas/${name}` });
  const integer: OpenApiSchema = { type: 'integer' };
  const array = (items: OpenApiSchema): OpenApiSchema => ({ type: 'array', items });
  const object = (
    required: string[],
    properties: Record<string, OpenApiSchema>
  ): OpenApiSchema => ({ type: 'object', required, properties });
  return {
    UnifiedFileFileVersion: object(
      ['revisionId', 'revisionNumber', 'versionLabel', 'originalName', 'contentType', 'sizeBytes', 'checksum', 'status', 'uploadedAt', 'processedAt', 'current'],
      {
        revisionId: { type: 'string' }, revisionNumber: integer, versionLabel: nullableString,
        originalName: { type: 'string' }, contentType: nullableString, sizeBytes: integer,
        checksum: { type: 'string' }, status: { type: 'string' }, uploadedAt: nullableString,
        processedAt: nullableString, current: { type: 'boolean' }
      }
    ),
    UnifiedFileFileVersionPage: object(
      ['projectId', 'fileId', 'currentRevisionId', 'fileRowVersion', 'items'],
      {
        projectId: { type: 'string' }, fileId: { type: 'string' }, currentRevisionId: nullableString,
        fileRowVersion: { type: ['integer', 'null'] }, items: array(ref('UnifiedFileFileVersion'))
      }
    ),
    UnifiedFilePrepareVersionUploadRequest: object(
      ['expectedFileRowVersion', 'contentType', 'declaredSizeBytes', 'declaredChecksum'],
      {
        expectedFileRowVersion: integer, contentType: nullableString,
        declaredSizeBytes: integer, declaredChecksum: { type: 'string' }
      }
    ),
    UnifiedFileSwitchCurrentVersionRequest: object(
      ['expectedFileRowVersion'], { expectedFileRowVersion: integer }
    ),
    UnifiedFileDirectoryCopyRequest: object(
      ['targetDirectoryId', 'targetName', 'expectedSourceRowVersion', 'expectedTargetRowVersion'],
      {
        targetDirectoryId: { type: 'string' }, targetName: nullableString,
        expectedSourceRowVersion: integer, expectedTargetRowVersion: integer
      }
    ),
    UnifiedFileBatchCommandItem: object(
      ['resourceType', 'resourceId', 'targetName', 'expectedRowVersion'],
      {
        resourceType: { type: 'string' }, resourceId: { type: 'string' },
        targetName: nullableString, expectedRowVersion: integer
      }
    ),
    UnifiedFileBatchCommandRequest: object(
      ['action', 'targetDirectoryId', 'expectedTargetRowVersion', 'items'],
      {
        action: { type: 'string' }, targetDirectoryId: nullableString,
        expectedTargetRowVersion: { type: ['integer', 'null'] },
        items: array(ref('UnifiedFileBatchCommandItem'))
      }
    ),
    UnifiedFileBatchCommandItemResult: object(
      ['itemOrdinal', 'resourceType', 'resourceId', 'state', 'errorCode', 'message', 'result'],
      {
        itemOrdinal: integer, resourceType: { type: 'string' }, resourceId: { type: 'string' },
        state: { type: 'string' }, errorCode: nullableString, message: nullableString,
        result: { $ref: '#/components/schemas/UnifiedFileCommandResult', nullable: true }
      }
    ),
    UnifiedFileBatchCommandResult: object(
      ['projectId', 'taskId', 'action', 'items'],
      {
        projectId: { type: 'string' }, taskId: { type: 'string' }, action: { type: 'string' },
        items: array(ref('UnifiedFileBatchCommandItemResult'))
      }
    ),
    UnifiedFileZipSelection: object(
      ['resourceType', 'resourceId', 'revisionId', 'expectedRowVersion'],
      {
        resourceType: { type: 'string' }, resourceId: { type: 'string' },
        revisionId: nullableString, expectedRowVersion: integer
      }
    ),
    UnifiedFileZipPrepareRequest: object(
      ['selections'], { selections: array(ref('UnifiedFileZipSelection')) }
    ),
    UnifiedFileCancelTaskRequest: object(
      ['expectedRowVersion'], { expectedRowVersion: integer }
    ),
    UnifiedFileFileTaskFailure: object(
      ['itemOrdinal', 'resourceType', 'resourceId', 'errorCode', 'message'],
      {
        itemOrdinal: integer, resourceType: { type: 'string' }, resourceId: { type: 'string' },
        errorCode: { type: 'string' }, message: { type: 'string' }
      }
    ),
    UnifiedFileFileTask: object(
      ['projectId', 'taskId', 'taskType', 'state', 'totalItems', 'completedItems', 'failedItems', 'totalBytes', 'completedBytes', 'cancellable', 'expiresAt', 'rowVersion', 'action', 'items', 'failures'],
      {
        projectId: { type: 'string' }, taskId: { type: 'string' }, taskType: { type: 'string' },
        state: { type: 'string' }, totalItems: integer, completedItems: integer,
        failedItems: integer, totalBytes: integer, completedBytes: integer,
        cancellable: { type: 'boolean' }, expiresAt: nullableString, rowVersion: integer,
        action: nullableString, items: array(ref('UnifiedFileBatchCommandItemResult')),
        failures: array(ref('UnifiedFileFileTaskFailure'))
      }
    ),
    UnifiedFileZipDownloadTicket: object(
      ['projectId', 'zipTaskId', 'contentPath', 'expiresAt', 'rangeSupported'],
      {
        projectId: { type: 'string' }, zipTaskId: { type: 'string' },
        contentPath: { type: 'string' }, expiresAt: { type: 'string' },
        rangeSupported: { type: 'boolean' }
      }
    )
  };
}

test('exports the canonical file actions and opaque identity shape', () => {
  assert.deepEqual(FILE_ACTIONS, [
    'VIEW',
    'PREVIEW',
    'DOWNLOAD',
    'CREATE_DIR',
    'UPLOAD',
    'UPLOAD_VERSION',
    'COPY',
    'MOVE',
    'RENAME',
    'SWITCH_CURRENT',
    'TRASH',
    'RESTORE',
    'SHARE',
    'ZIP'
  ]);
  assert.equal(UNIFIED_FILE_ERROR_CODES[0], 'FILE_RESOURCE_NOT_FOUND');

  const identity: UnifiedFileResourceIdentity = {
    directoryId: 'dir_opaque',
    parentId: null,
    fileId: null,
    revisionId: null,
    trashEntryId: null,
    copyTaskId: null,
    zipTaskId: null,
    uploadSessionId: null
  };
  assert.equal(identity.directoryId, 'dir_opaque');
});

test('exports the cursor-paged file browser query contract', () => {
  assert.deepEqual(FILE_SEARCH_SCOPES, [
    'CURRENT_DIRECTORY',
    'DESCENDANTS',
    'PROJECT'
  ]);
  assert.deepEqual(FILE_SEARCH_MATCH_TYPES, [
    'NAME',
    'FILE_ID',
    'ASSET_UUID',
    'OPAQUE_FILE_ID',
    'PLATFORM_ASSET_CODE'
  ]);
  assert.deepEqual(FILE_DIRECTORY_IDENTITY_MODES, [
    'CANONICAL',
    'LEGACY_HYBRID'
  ]);

  const page: UnifiedFileBrowserPage = {
    projectId: '503',
    directoryId: 'ldh_opaque',
    currentDirectoryAccess: {
      projectId: '503',
      identity: {
        directoryId: 'ldh_opaque',
        parentId: null,
        fileId: null,
        revisionId: null,
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      },
      resourceType: 'DIRECTORY',
      lifecycleState: 'ACTIVE',
      storageState: 'NOT_APPLICABLE',
      availabilityReason: 'AVAILABLE',
      allowedActions: ['VIEW', 'CREATE_DIR', 'UPLOAD'],
      rowVersion: 7
    },
    identityMode: 'LEGACY_HYBRID',
    breadcrumbs: [{ directoryId: 'ldh_opaque', name: '项目根目录' }],
    items: [],
    nextCursor: null,
    hasMore: false,
    total: 0
  };
  assert.equal(page.identityMode, 'LEGACY_HYBRID');
  assert.equal(page.currentDirectoryAccess.rowVersion, 7);
});

test('exports the safe file detail contract', () => {
  const detail = {
    access: {
      projectId: '503',
      identity: {
        directoryId: 'ldh_directory',
        parentId: null,
        fileId: 'lfh_file',
        revisionId: 'rev_1',
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      },
      resourceType: 'FILE',
      lifecycleState: 'ACTIVE',
      storageState: 'OBJECT_STORED',
      availabilityReason: 'AVAILABLE',
      allowedActions: ['VIEW', 'PREVIEW', 'DOWNLOAD'],
      rowVersion: 3
    },
    name: '建筑模型.ifc',
    extension: 'ifc',
    mimeType: 'application/octet-stream',
    fileKind: 'MODEL',
    sizeBytes: 1024,
    revisionNumber: 2,
    versionLabel: 'V2',
    disciplineCode: 'ARCH',
    businessCategory: 'MODEL',
    createdAt: '2026-07-23T00:00:00Z',
    modifiedAt: '2026-07-23T01:00:00Z',
    createdByName: '员工',
    modifiedByName: '员工',
    locationLabel: '模型/建筑',
    previewState: 'READY',
    modelState: 'READY',
    thumbnail: {
      source: 'BIM_LIGHTWEIGHT',
      revisionId: 'rev_1',
      contentType: 'image/png',
      width: 512,
      height: 512,
      updatedAt: '2026-07-23T01:00:00Z'
    }
  } satisfies UnifiedFileDetail;

  assert.equal(detail.access.identity.fileId, 'lfh_file');
  assert.equal('objectKey' in detail, false);
});

test('exports the opaque short-lived file access ticket contract', () => {
  const ticket = {
    projectId: '503',
    fileId: 'lfh_file',
    revisionId: 'lrh_revision',
    action: 'PREVIEW',
    contentPath: '/api/collaboration/asset-content/opaque',
    expiresAt: '2026-07-24T10:05:00Z',
    rangeSupported: true
  } satisfies UnifiedFileAccessTicket;

  assert.equal(ticket.action, 'PREVIEW');
  assert.equal(ticket.rangeSupported, true);
  assert.equal('objectKey' in ticket, false);
});

test('exports encoded mobile access paths and the only allowed content prefix', () => {
  assert.equal(
    mobileCurrentPreviewTicketPath('项目/503', 'lfh/a+b'),
    '/api/mobile/v1/projects/%E9%A1%B9%E7%9B%AE%2F503/files-v2/files/lfh%2Fa%2Bb/preview-tickets'
  );
  assert.equal(
    mobileCurrentDownloadTicketPath('503', 'lfh_file'),
    '/api/mobile/v1/projects/503/files-v2/files/lfh_file/download-tickets'
  );
  assert.equal(
    mobileRevisionPreviewTicketPath('503', 'lfh_file', 'lrh/v1'),
    '/api/mobile/v1/projects/503/files-v2/files/lfh_file/revisions/lrh%2Fv1/preview-tickets'
  );
  assert.equal(
    mobileRevisionDownloadTicketPath('503', 'lfh_file', 'lrh_v1'),
    '/api/mobile/v1/projects/503/files-v2/files/lfh_file/revisions/lrh_v1/download-tickets'
  );
  assert.equal(MOBILE_FILE_CONTENT_PATH_PREFIX, '/api/mobile/v1/file-content/');
  assert.deepEqual(MOBILE_UNIFIED_FILE_ACCESS_OPERATIONS, {
    currentPreview: 'createMobileCurrentFilePreviewTicket',
    currentDownload: 'createMobileCurrentFileDownloadTicket',
    revisionPreview: 'createMobileRevisionFilePreviewTicket',
    revisionDownload: 'createMobileRevisionFileDownloadTicket',
    content: 'readMobileFileAccessTicketContent'
  });
});

test('exports opaque project-scoped thumbnail ticket paths for both consumers', () => {
  assert.equal(
    mobileCurrentThumbnailTicketPath('503', 'lfh/a+b'),
    '/api/mobile/v1/projects/503/files-v2/files/lfh%2Fa%2Bb/thumbnail-tickets'
  );
  assert.equal(
    mobileCurrentThumbnailContentPath('503', 'lfh_file', 'opaque/token'),
    '/api/mobile/v1/projects/503/files-v2/files/lfh_file/thumbnail-content/opaque%2Ftoken'
  );
  assert.equal(
    collaborationCurrentThumbnailTicketPath('项目/503', 'lfh_file'),
    '/api/collaboration/projects/%E9%A1%B9%E7%9B%AE%2F503/files-v2/files/lfh_file/thumbnail-tickets'
  );
  assert.equal(
    collaborationCurrentThumbnailContentPath('503', 'lfh_file', 'opaque'),
    '/api/collaboration/projects/503/files-v2/files/lfh_file/thumbnail-content/opaque'
  );
  assert.deepEqual(UNIFIED_FILE_THUMBNAIL_OPERATIONS, {
    mobileTicket: 'createMobileCurrentFileThumbnailTicket',
    mobileContent: 'readMobileCurrentFileThumbnailContent',
    collaborationTicket: 'createCollaborationCurrentFileThumbnailTicket',
    collaborationContent: 'readCollaborationCurrentFileThumbnailContent'
  });
});

test('rejects an OpenAPI document whose mobile access operation ids drift', () => {
  const paths: NonNullable<OpenApiDocument['paths']> = {
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/preview-tickets': {
      post: { operationId: 'createMobileCurrentFilePreviewTicket' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/download-tickets': {
      post: { operationId: 'createMobileCurrentFileDownloadTicket' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tickets': {
      post: { operationId: 'createMobileRevisionFilePreviewTicket' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-tickets': {
      post: { operationId: 'createMobileRevisionFileDownloadTicket' }
    },
    '/api/mobile/v1/file-content/{ticket}': {
      get: { operationId: 'readMobileFileAccessTicketContent' }
    }
  };

  assert.doesNotThrow(() => assertMobileUnifiedFileAccessOperations({ paths }));
  paths['/api/mobile/v1/file-content/{ticket}']!.get!.operationId = 'unsafeOperation';
  assert.throws(
    () => assertMobileUnifiedFileAccessOperations({ paths }),
    /mobile unified file operation drift/
  );
});

test('freezes collaboration M1 command paths and operation ids', () => {
  assert.equal(
    collaborationFileManagerDirectoryPath('项目/503'),
    '/api/collaboration/projects/%E9%A1%B9%E7%9B%AE%2F503/files-v2/directories'
  );
  assert.equal(
    collaborationFileManagerFileCommandPath('503', 'cfh/a+b', 'copy'),
    '/api/collaboration/projects/503/files-v2/files/cfh%2Fa%2Bb:copy'
  );
  assert.equal(
    collaborationFileManagerUploadPartPath('503', 'upload/a', 2, 3),
    '/api/collaboration/projects/503/files-v2/uploads/upload%2Fa/entries/2/parts/3'
  );

  const base = '/api/collaboration/projects/{projectId}/files-v2';
  const paths: NonNullable<OpenApiDocument['paths']> = {
    [`${base}/directories`]: { post: { operationId: 'createCollaborationDirectory' } },
    [`${base}/directories/{directoryId}/name`]: { patch: { operationId: 'renameCollaborationDirectory' } },
    [`${base}/directories/{directoryId}:move`]: { post: { operationId: 'moveCollaborationDirectory' } },
    [`${base}/directories/{directoryId}:trash`]: { post: { operationId: 'trashCollaborationDirectory' } },
    [`${base}/files/{fileId}/name`]: { patch: { operationId: 'renameCollaborationFile' } },
    [`${base}/files/{fileId}:move`]: { post: { operationId: 'moveCollaborationFile' } },
    [`${base}/files/{fileId}:copy`]: { post: { operationId: 'copyCollaborationFile' } },
    [`${base}/files/{fileId}:trash`]: { post: { operationId: 'trashCollaborationFile' } },
    [`${base}/trash`]: { get: { operationId: 'listCollaborationTrash' } },
    [`${base}/trash/{trashEntryId}:restore`]: { post: { operationId: 'restoreCollaborationResource' } },
    [`${base}/uploads`]: { post: { operationId: 'prepareCollaborationUpload' } },
    [`${base}/uploads/{sessionId}`]: { get: { operationId: 'readCollaborationUploadSession' } },
    [`${base}/uploads/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}`]: {
      put: { operationId: 'storeCollaborationUploadPart' }
    },
    [`${base}/uploads/{sessionId}/entries/{entryOrdinal}:finalize`]: {
      post: { operationId: 'finalizeCollaborationUploadEntry' }
    },
    [`${base}/uploads/{sessionId}/entries/{entryOrdinal}:conflict`]: {
      post: { operationId: 'resolveCollaborationUploadConflict' }
    },
    [`${base}/uploads/{sessionId}:{action}`]: {
      post: { operationId: 'changeCollaborationUploadState' }
    },
    [`${base}/changes`]: { get: { operationId: 'readCollaborationProjectChanges' } }
  };

  assert.doesNotThrow(() => assertCollaborationFileManagerM1Operations({ paths }));
  paths[`${base}/uploads/{sessionId}:{action}`]!.post!.operationId = 'unsafeOperation';
  assert.throws(
    () => assertCollaborationFileManagerM1Operations({ paths }),
    /collaboration file manager M1 operation drift/
  );
});

test('freezes collaboration M2 command paths and operation ids', () => {
  assert.equal(
    collaborationFileManagerFileVersionsPath('503', 'file/a+b'),
    '/api/collaboration/projects/503/files-v2/files/file%2Fa%2Bb/versions'
  );
  assert.equal(
    collaborationFileManagerVersionUploadPath('503', 'file/a+b'),
    '/api/collaboration/projects/503/files-v2/files/file%2Fa%2Bb/versions/uploads'
  );
  assert.equal(
    collaborationFileManagerSwitchVersionPath('503', 'file/a', 'rev/2'),
    '/api/collaboration/projects/503/files-v2/files/file%2Fa/revisions/rev%2F2:switch-current'
  );
  assert.equal(
    collaborationFileManagerDirectoryCopyPath('503', 'dir/a'),
    '/api/collaboration/projects/503/files-v2/directories/dir%2Fa:copy'
  );
  assert.equal(collaborationFileManagerBatchPath('503'), '/api/collaboration/projects/503/files-v2/batch');
  assert.equal(collaborationFileManagerZipTasksPath('503'), '/api/collaboration/projects/503/files-v2/zip-tasks');
  assert.equal(collaborationFileManagerTaskPath('503', 'task/a'), '/api/collaboration/projects/503/files-v2/tasks/task%2Fa');
  assert.equal(collaborationFileManagerTaskCancelPath('503', 'task/a'), '/api/collaboration/projects/503/files-v2/tasks/task%2Fa:cancel');
  assert.equal(
    collaborationFileManagerZipDownloadTicketPath('503', 'task/a'),
    '/api/collaboration/projects/503/files-v2/zip-tasks/task%2Fa/download-tickets'
  );
  const base = '/api/collaboration/projects/{projectId}/files-v2';
  const paths: NonNullable<OpenApiDocument['paths']> = {
    [`${base}/files/{fileId}/versions`]: { get: { operationId: 'listCollaborationFileVersions' } },
    [`${base}/files/{fileId}/versions/uploads`]: { post: { operationId: 'prepareCollaborationFileVersionUpload' } },
    [`${base}/files/{fileId}/revisions/{revisionId}:switch-current`]: { post: { operationId: 'switchCollaborationCurrentFileVersion' } },
    [`${base}/directories/{directoryId}:copy`]: { post: { operationId: 'copyCollaborationDirectory' } },
    [`${base}/batch`]: { post: { operationId: 'createCollaborationBatchFileTask' } },
    [`${base}/zip-tasks`]: { post: { operationId: 'prepareCollaborationZipTask' } },
    [`${base}/tasks/{taskId}`]: { get: { operationId: 'readCollaborationFileTask' } },
    [`${base}/tasks/{taskId}:cancel`]: { post: { operationId: 'cancelCollaborationFileTask' } },
    [`${base}/zip-tasks/{taskId}/download-tickets`]: { post: { operationId: 'createCollaborationZipDownloadTicket' } },
    [`${base}/zip-content/{ticket}`]: { get: { operationId: 'readCollaborationZipContent' } }
  };

  assert.doesNotThrow(() => assertCollaborationFileManagerM2Operations({ paths }));
  paths[`${base}/zip-content/{ticket}`]!.get!.operationId = 'unsafeOperation';
  assert.throws(
    () => assertCollaborationFileManagerM2Operations({ paths }),
    /collaboration file manager M2 operation drift/
  );
});

test('freezes collaboration supplemental file paths, dtos, and operation ids', () => {
  assert.equal(
    collaborationFileNotificationsPath('项目/503'),
    '/api/collaboration/projects/%E9%A1%B9%E7%9B%AE%2F503/files-v2/notifications'
  );
  assert.equal(
    collaborationFileNotificationsUnreadCountPath('503'),
    '/api/collaboration/projects/503/files-v2/notifications/unread-count'
  );
  assert.equal(
    collaborationFileNotificationReadPath('503', '9/1'),
    '/api/collaboration/projects/503/files-v2/notifications/9%2F1:read'
  );
  assert.equal(
    collaborationOfficeUploadGrantPath('503', 'sess/1'),
    '/api/collaboration/projects/503/files-v2/uploads/sess%2F1/office-grants'
  );
  assert.equal(
    officeUploadPartPath('503', 'sess/1', 2, 4),
    '/api/office-upload/v1/projects/503/uploads/sess%2F1/entries/2/parts/4'
  );
  assert.equal(
    collaborationCurrentNasPreviewPath('503', 'cfh/a'),
    '/api/collaboration/projects/503/files-v2/files/cfh%2Fa/nas-preview'
  );
  assert.equal(
    collaborationCurrentNasDownloadPath('503', 'cfh/a'),
    '/api/collaboration/projects/503/files-v2/files/cfh%2Fa/nas-download'
  );
  assert.equal(
    collaborationRevisionOfficePreviewRetryPath('503', 'cfh_a', 'rev/2'),
    '/api/collaboration/projects/503/files-v2/files/cfh_a/revisions/rev%2F2/preview-tasks:retry'
  );
  assert.equal(
    collaborationRelatedFilesPath('503', 'cfh/a'),
    '/api/collaboration/projects/503/files-v2/files/cfh%2Fa/related-files'
  );
  assert.equal(
    collaborationRelatedFileActionPath('503', 'cfh_a', 'cfh/b', 'add'),
    '/api/collaboration/projects/503/files-v2/files/cfh_a/related-files/cfh%2Fb/add'
  );
  assert.equal(
    collaborationRelatedFileActionPath('503', 'cfh_a', 'cfh_b', 'remove'),
    '/api/collaboration/projects/503/files-v2/files/cfh_a/related-files/cfh_b/remove'
  );
  assert.equal(COLLABORATION_FILE_SUPPLEMENTAL_OPERATIONS.listRelatedFiles, 'listCollaborationRelatedFiles');
  assert.deepEqual(UNIFIED_FILE_STORAGE_STATES, [
    'OBJECT_STORED',
    'NAS_ONLY',
    'NAS_READ_ONLY',
    'OBJECT_REPAIR_REQUIRED',
    'NOT_APPLICABLE'
  ]);

  const notificationPage: CollaborationFileNotificationPage = {
    items: [{
      id: '101',
      title: '文件已入库',
      message: '上传的文件已入库',
      createdAt: '2026-12-08T10:00:00Z',
      readAt: null
    }],
    unreadCount: 1
  };
  const unread: CollaborationFileNotificationUnreadCount = { unreadCount: 1 };
  const grant: OfficeUploadGrant = { grant: 'opaque-grant', expiresAt: '2026-12-08T10:10:00Z' };
  const related: RelatedFilesPage = {
    editable: true,
    files: [{ fileId: 'cfh_2', name: 'spec.pdf', locationLabel: '根目录' }],
    nextCursor: null
  };
  assert.equal(notificationPage.unreadCount, unread.unreadCount);
  assert.equal(grant.grant, 'opaque-grant');
  assert.equal(related.files[0].fileId, 'cfh_2');

  const base = '/api/collaboration/projects/{projectId}/files-v2';
  const paths: NonNullable<OpenApiDocument['paths']> = {
    [`${base}/notifications`]: { get: { operationId: 'listCollaborationFileNotifications' } },
    [`${base}/notifications/unread-count`]: { get: { operationId: 'countCollaborationUnreadFileNotifications' } },
    [`${base}/notifications/{notificationId}:read`]: { patch: { operationId: 'markCollaborationFileNotificationRead' } },
    [`${base}/uploads/{sessionId}/office-grants`]: { post: { operationId: 'issueCollaborationOfficeUploadGrant' } },
    '/api/office-upload/v1/projects/{projectId}/uploads/{sessionId}/entries/{ordinal}/parts/{number}': {
      put: { operationId: 'storeOfficeUploadPart' }
    },
    [`${base}/files/{fileId}/nas-preview`]: { get: { operationId: 'previewCollaborationCurrentNasFile' } },
    [`${base}/files/{fileId}/nas-download`]: { get: { operationId: 'downloadCollaborationCurrentNasFile' } },
    [`${base}/files/{fileId}/revisions/{revisionId}/preview-tasks:retry`]: {
      post: { operationId: 'retryCollaborationRevisionOfficePreview' }
    },
    [`${base}/files/{fileId}/related-files`]: { get: { operationId: 'listCollaborationRelatedFiles' } },
    [`${base}/files/{fileId}/related-files/{relatedFileId}/add`]: { post: { operationId: 'addCollaborationRelatedFile' } },
    [`${base}/files/{fileId}/related-files/{relatedFileId}/remove`]: { post: { operationId: 'removeCollaborationRelatedFile' } }
  };

  assert.doesNotThrow(() => assertCollaborationFileSupplementalOperations({ paths }));
  paths[`${base}/files/{fileId}/related-files`]!.get!.operationId = 'drift';
  assert.throws(
    () => assertCollaborationFileSupplementalOperations({ paths }),
    /collaboration file supplemental operation drift/
  );
});

test('generates the TypeScript contract from OpenAPI components', () => {
  const nullableString = { type: 'string', nullable: true };
  const document: OpenApiDocument = {
    components: {
      schemas: {
        FileAction: { type: 'string', enum: [...FILE_ACTIONS] },
        FileAvailabilityReason: {
          type: 'string',
          enum: ['AVAILABLE', 'SOURCE_MISSING_CONFIRMED', 'NOT_OBJECTIFIED', 'PROCESSING', 'RECYCLED', 'ACCESS_REVOKED', 'UNSUPPORTED_PREVIEW']
        },
        UnifiedFileStorageState: {
          type: 'string',
          enum: [...UNIFIED_FILE_STORAGE_STATES]
        },
        UnifiedFileErrorCode: {
          type: 'string',
          enum: [...UNIFIED_FILE_ERROR_CODES]
        },
        UnifiedFileResourceIdentity: {
          type: 'object',
          required: [
            'directoryId',
            'parentId',
            'fileId',
            'revisionId',
            'trashEntryId',
            'copyTaskId',
            'zipTaskId',
            'uploadSessionId'
          ],
          properties: {
            directoryId: nullableString,
            parentId: nullableString,
            fileId: nullableString,
            revisionId: nullableString,
            trashEntryId: nullableString,
            copyTaskId: nullableString,
            zipTaskId: nullableString,
            uploadSessionId: nullableString
          }
        },
        UnifiedFileResourceAccess: {
          type: 'object',
          required: [
            'projectId',
            'identity',
            'resourceType',
            'lifecycleState',
            'storageState',
            'availabilityReason',
            'allowedActions'
          ],
          properties: {
            contentSafety: { allOf: [{ $ref: '#/components/schemas/UnifiedFileContentSafety' }], nullable: true },
            projectId: { type: 'string' },
            identity: { $ref: '#/components/schemas/UnifiedFileResourceIdentity' },
            resourceType: { type: 'string', enum: ['DIRECTORY', 'FILE'] },
            lifecycleState: { type: 'string' },
            storageState: { $ref: '#/components/schemas/UnifiedFileStorageState' },
            availabilityReason: { $ref: '#/components/schemas/FileAvailabilityReason' },
            allowedActions: {
              type: 'array',
              items: { $ref: '#/components/schemas/FileAction' }
            }
          }
        },
        UnifiedFileContentSafety: {
          type: 'object', required: ['integrityState', 'scanState', 'scannedAt'],
          properties: {
            integrityState: { type: 'string', enum: ['VERIFIED', 'UNKNOWN'] },
            scanState: { type: 'string', enum: ['SAFE', 'NOT_SCANNED', 'REJECTED', 'UNKNOWN'] },
            scannedAt: nullableString
          }
        },
        FileSearchScope: {
          type: 'string',
          enum: ['CURRENT_DIRECTORY', 'DESCENDANTS', 'PROJECT']
        },
        FileSearchMatchType: {
          type: 'string',
          enum: [
            'NAME',
            'FILE_ID',
            'ASSET_UUID',
            'OPAQUE_FILE_ID',
            'PLATFORM_ASSET_CODE'
          ]
        },
        FileDirectoryIdentityMode: {
          type: 'string',
          enum: ['CANONICAL', 'LEGACY_HYBRID']
        },
        UnifiedFileBreadcrumb: {
          type: 'object',
          required: ['directoryId', 'name'],
          properties: {
            directoryId: { type: 'string' },
            name: { type: 'string' }
          }
        },
        UnifiedFileBrowserEntry: {
          type: 'object',
          required: [
            'access',
            'name',
            'extension',
            'mimeType',
            'sizeBytes',
            'revisionNumber',
            'modifiedAt',
            'hasChildren',
            'locationLabel',
            'platformAssetCode',
            'matchType',
            'matchedValue',
            'breadcrumbs'
          ],
          properties: {
            access: { $ref: '#/components/schemas/UnifiedFileResourceAccess' },
            name: { type: 'string' },
            extension: nullableString,
            mimeType: nullableString,
            sizeBytes: { type: ['integer', 'null'] },
            revisionNumber: { type: ['integer', 'null'] },
            modifiedAt: nullableString,
            hasChildren: { type: 'boolean' },
            locationLabel: nullableString,
            platformAssetCode: nullableString,
            matchType: {
              allOf: [{ $ref: '#/components/schemas/FileSearchMatchType' }],
              nullable: true
            },
            matchedValue: nullableString,
            breadcrumbs: {
              type: ['array', 'null'],
              items: { $ref: '#/components/schemas/UnifiedFileBreadcrumb' }
            },
            bimPreviewReady: { type: 'boolean', nullable: true }
          }
        },
        UnifiedFileBrowserPage: {
          type: 'object',
          required: [
            'projectId',
            'directoryId',
            'currentDirectoryAccess',
            'identityMode',
            'breadcrumbs',
            'items',
            'nextCursor',
            'hasMore',
            'total'
          ],
          properties: {
            projectId: { type: 'string' },
            directoryId: { type: 'string' },
            currentDirectoryAccess: {
              $ref: '#/components/schemas/UnifiedFileResourceAccess'
            },
            identityMode: {
              $ref: '#/components/schemas/FileDirectoryIdentityMode'
            },
            breadcrumbs: {
              type: 'array',
              items: { $ref: '#/components/schemas/UnifiedFileBreadcrumb' }
            },
            items: {
              type: 'array',
              items: { $ref: '#/components/schemas/UnifiedFileBrowserEntry' }
            },
            nextCursor: nullableString,
            hasMore: { type: 'boolean' },
            total: { type: 'integer' }
          }
        },
        UnifiedFileDetail: {
          type: 'object',
          required: [
            'access',
            'name',
            'extension',
            'mimeType',
            'fileKind',
            'sizeBytes',
            'revisionNumber',
            'versionLabel',
            'disciplineCode',
            'businessCategory',
            'createdAt',
            'modifiedAt',
            'createdByName',
            'modifiedByName',
            'locationLabel',
            'previewState',
            'modelState',
            'thumbnail'
          ],
          properties: {
            access: { $ref: '#/components/schemas/UnifiedFileResourceAccess' },
            name: { type: 'string' },
            extension: nullableString,
            mimeType: nullableString,
            fileKind: nullableString,
            sizeBytes: { type: ['integer', 'null'] },
            revisionNumber: { type: ['integer', 'null'] },
            versionLabel: nullableString,
            disciplineCode: nullableString,
            businessCategory: nullableString,
            createdAt: nullableString,
            modifiedAt: nullableString,
            createdByName: nullableString,
            modifiedByName: nullableString,
            locationLabel: nullableString,
            previewState: { type: 'string' },
            modelState: nullableString,
            thumbnail: {
              allOf: [{ $ref: '#/components/schemas/UnifiedFileThumbnail' }],
              nullable: true
            }
          }
        },
        FileThumbnailSource: {
          type: 'string',
          enum: ['BIM_LIGHTWEIGHT', 'FILE_PREVIEW']
        },
        UnifiedFileThumbnail: {
          type: 'object',
          required: ['source', 'revisionId', 'contentType', 'width', 'height', 'updatedAt'],
          properties: {
            source: { $ref: '#/components/schemas/FileThumbnailSource' },
            revisionId: { type: 'string' },
            contentType: { type: 'string' },
            width: { type: ['integer', 'null'] },
            height: { type: ['integer', 'null'] },
            updatedAt: nullableString
          }
        },
        UnifiedFileThumbnailAccessTicket: {
          type: 'object',
          required: ['projectId', 'fileId', 'revisionId', 'contentType', 'contentPath', 'expiresAt'],
          properties: {
            projectId: { type: 'string' },
            fileId: { type: 'string' },
            revisionId: { type: 'string' },
            contentType: { type: 'string' },
            contentPath: { type: 'string' },
            expiresAt: { type: 'string' }
          }
        },
        UnifiedFileAccessTicket: {
          type: 'object',
          required: [
            'projectId',
            'fileId',
            'revisionId',
            'action',
            'contentPath',
            'expiresAt',
            'rangeSupported'
          ],
          properties: {
            projectId: { type: 'string' },
            fileId: { type: 'string' },
            revisionId: nullableString,
            action: { $ref: '#/components/schemas/FileAction' },
            contentPath: { type: 'string' },
            expiresAt: { type: 'string' },
            rangeSupported: { type: 'boolean' }
          }
        },
        ...m1CommandSchemas(nullableString),
        ...m2CommandSchemas(nullableString),
        CollaborationFileNotificationItem: {
          type: 'object',
          required: ['id', 'title', 'message', 'createdAt', 'readAt'],
          properties: {
            id: { type: 'string' },
            title: { type: 'string' },
            message: { type: 'string' },
            createdAt: { type: 'string' },
            readAt: nullableString
          }
        },
        CollaborationFileNotificationPage: {
          type: 'object',
          required: ['items', 'unreadCount'],
          properties: {
            items: { type: 'array', items: { $ref: '#/components/schemas/CollaborationFileNotificationItem' } },
            unreadCount: { type: 'integer' }
          }
        },
        CollaborationFileNotificationUnreadCount: {
          type: 'object',
          required: ['unreadCount'],
          properties: {
            unreadCount: { type: 'integer' }
          }
        },
        OfficeUploadGrant: {
          type: 'object',
          required: ['grant', 'expiresAt'],
          properties: {
            grant: { type: 'string' },
            expiresAt: { type: 'string' }
          }
        },
        RelatedFileLink: {
          type: 'object',
          required: ['fileId', 'name', 'locationLabel'],
          properties: {
            fileId: { type: 'string' },
            name: { type: 'string' },
            locationLabel: nullableString
          }
        },
        RelatedFilesPage: {
          type: 'object',
          required: ['editable', 'files', 'nextCursor'],
          properties: {
            editable: { type: 'boolean' },
            files: { type: 'array', items: { $ref: '#/components/schemas/RelatedFileLink' } },
            nextCursor: nullableString
          }
        }
      }
    }
  };

  const generated = renderUnifiedFileContracts(document);
  assert.match(generated, /directoryId: string \| null;/);
  assert.match(generated, /allowedActions: FileAction\[\];/);
  assert.match(generated, /export interface UnifiedFileContentSafety/);
  assert.match(generated, /contentSafety\?: UnifiedFileContentSafety \| null;/);
  assert.match(generated, /identityMode: FileDirectoryIdentityMode;/);
  assert.match(generated, /currentDirectoryAccess: UnifiedFileResourceAccess;/);
  assert.match(generated, /items: UnifiedFileBrowserEntry\[\];/);
  assert.match(generated, /export interface UnifiedFileDetail/);
  assert.match(generated, /thumbnail: UnifiedFileThumbnail \| null;/);
  assert.match(generated, /export interface UnifiedFileThumbnailAccessTicket/);
  assert.match(generated, /export interface UnifiedFileAccessTicket/);
  assert.match(generated, /export interface UnifiedFileCreateDirectoryRequest/);
  assert.match(generated, /expectedParentRowVersion: number;/);
  assert.match(generated, /export interface UnifiedFileUploadSession/);
  assert.match(generated, /receivedPartNumbers: number\[\];/);
  assert.match(generated, /export interface UnifiedFileProjectChanges/);
  assert.match(generated, /export interface UnifiedFileFileVersionPage/);
  assert.match(generated, /export interface UnifiedFileFileTask/);
  assert.match(generated, /taskId: string;/);
  assert.match(generated, /export interface UnifiedFileZipDownloadTicket/);
  assert.match(generated, /contentPath: string;/);
  assert.doesNotMatch(generated, /objectKey:/);
  assert.match(generated, /export const FILE_ACTIONS =/);
  assert.match(generated, /export const UNIFIED_FILE_STORAGE_STATES =/);
  assert.match(generated, /storageState: UnifiedFileStorageState;/);
  assert.match(generated, /bimPreviewReady\?: boolean \| null;/);
  assert.match(generated, /export interface CollaborationFileNotificationItem/);
  assert.match(generated, /export interface CollaborationFileNotificationPage/);
  assert.match(generated, /export interface CollaborationFileNotificationUnreadCount/);
  assert.match(generated, /export interface OfficeUploadGrant/);
  assert.match(generated, /export interface RelatedFileLink/);
  assert.match(generated, /export interface RelatedFilesPage/);
});

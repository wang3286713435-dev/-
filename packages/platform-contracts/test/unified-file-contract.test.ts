import assert from 'node:assert/strict';
import test from 'node:test';

import {
  FILE_DIRECTORY_IDENTITY_MODES,
  FILE_ACTIONS,
  FILE_SEARCH_SCOPES,
  MOBILE_FILE_CONTENT_PATH_PREFIX,
  MOBILE_UNIFIED_FILE_ACCESS_OPERATIONS,
  UNIFIED_FILE_ERROR_CODES,
  mobileCurrentDownloadTicketPath,
  mobileCurrentPreviewTicketPath,
  mobileRevisionDownloadTicketPath,
  mobileRevisionPreviewTicketPath,
  type UnifiedFileAccessTicket,
  type UnifiedFileBrowserPage,
  type UnifiedFileDetail,
  type UnifiedFileResourceIdentity
} from '../src/index.js';
import {
  renderUnifiedFileContracts,
  assertMobileUnifiedFileAccessOperations,
  type OpenApiDocument
} from '../scripts/openapi-generator.js';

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
  assert.deepEqual(FILE_DIRECTORY_IDENTITY_MODES, [
    'CANONICAL',
    'LEGACY_HYBRID'
  ]);

  const page: UnifiedFileBrowserPage = {
    projectId: '503',
    directoryId: 'ldh_opaque',
    identityMode: 'LEGACY_HYBRID',
    breadcrumbs: [{ directoryId: 'ldh_opaque', name: '项目根目录' }],
    items: [],
    nextCursor: null,
    hasMore: false,
    total: 0
  };
  assert.equal(page.identityMode, 'LEGACY_HYBRID');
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
      allowedActions: ['VIEW', 'PREVIEW', 'DOWNLOAD']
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
    modelState: 'READY'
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

test('generates the TypeScript contract from OpenAPI components', () => {
  const nullableString = { type: 'string', nullable: true };
  const document: OpenApiDocument = {
    components: {
      schemas: {
        FileAction: { type: 'string', enum: [...FILE_ACTIONS] },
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
            'allowedActions'
          ],
          properties: {
            projectId: { type: 'string' },
            identity: { $ref: '#/components/schemas/UnifiedFileResourceIdentity' },
            resourceType: { type: 'string', enum: ['DIRECTORY', 'FILE'] },
            lifecycleState: { type: 'string' },
            storageState: { type: 'string' },
            allowedActions: {
              type: 'array',
              items: { $ref: '#/components/schemas/FileAction' }
            }
          }
        },
        FileSearchScope: {
          type: 'string',
          enum: ['CURRENT_DIRECTORY', 'DESCENDANTS', 'PROJECT']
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
            'locationLabel'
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
            locationLabel: nullableString
          }
        },
        UnifiedFileBrowserPage: {
          type: 'object',
          required: [
            'projectId',
            'directoryId',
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
            'modelState'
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
            modelState: nullableString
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
        }
      }
    }
  };

  const generated = renderUnifiedFileContracts(document);
  assert.match(generated, /directoryId: string \| null;/);
  assert.match(generated, /allowedActions: FileAction\[\];/);
  assert.match(generated, /identityMode: FileDirectoryIdentityMode;/);
  assert.match(generated, /items: UnifiedFileBrowserEntry\[\];/);
  assert.match(generated, /export interface UnifiedFileDetail/);
  assert.match(generated, /export interface UnifiedFileAccessTicket/);
  assert.match(generated, /contentPath: string;/);
  assert.doesNotMatch(generated, /objectKey:/);
  assert.match(generated, /export const FILE_ACTIONS =/);
});

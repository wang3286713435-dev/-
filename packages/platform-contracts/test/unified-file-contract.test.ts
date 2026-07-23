import assert from 'node:assert/strict';
import test from 'node:test';

import {
  FILE_ACTIONS,
  UNIFIED_FILE_ERROR_CODES,
  type UnifiedFileResourceIdentity
} from '../src/index.js';
import {
  renderUnifiedFileContracts,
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
        }
      }
    }
  };

  const generated = renderUnifiedFileContracts(document);
  assert.match(generated, /directoryId: string \| null;/);
  assert.match(generated, /allowedActions: FileAction\[\];/);
  assert.match(generated, /export const FILE_ACTIONS =/);
});

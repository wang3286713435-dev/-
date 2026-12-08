import assert from 'node:assert/strict';
import test from 'node:test';

import {
  DATAHUB_RESUMABLE_UPLOAD_OPERATIONS,
  RESUMABLE_UPLOAD_CONFLICT_ACTIONS,
  RESUMABLE_UPLOAD_ERROR_CODES,
  RESUMABLE_UPLOAD_STATES,
  dataHubResumableUploadConflictPath,
  dataHubResumableUploadPartPath,
  dataHubResumableUploadSessionActionPath,
  dataHubResumableUploadsPath,
  type ResumableUploadSession
} from '../src/index.js';
import {
  assertResumableUploadOperations,
  renderResumableUploadContracts,
  type OpenApiDocument
} from '../scripts/openapi-generator.js';

test('exports one opaque resumable upload contract for every client', () => {
  assert.equal(RESUMABLE_UPLOAD_STATES[0], 'PREPARED');
  assert.deepEqual(RESUMABLE_UPLOAD_CONFLICT_ACTIONS, ['OVERWRITE', 'SKIP']);
  assert.equal(RESUMABLE_UPLOAD_ERROR_CODES[0], 'FILE_UPLOAD_PERMISSION_REVOKED');

  const session = {
    sessionId: 'up_opaque',
    projectId: '503',
    state: 'UPLOADING',
    expiresAt: '2026-08-10T04:00:00Z',
    entries: []
  } satisfies ResumableUploadSession;
  assert.equal('objectKey' in session, false);
});

test('exports encoded datahub resumable upload paths and frozen operations', () => {
  assert.equal(dataHubResumableUploadsPath('项目/503'), '/api/data-steward/projects/%E9%A1%B9%E7%9B%AE%2F503/uploads');
  assert.equal(dataHubResumableUploadPartPath('503', 'up/a+b', 2, 8), '/api/data-steward/projects/503/uploads/up%2Fa%2Bb/entries/2/parts/8');
  assert.equal(dataHubResumableUploadConflictPath('503', 'up_1', 2), '/api/data-steward/projects/503/uploads/up_1/entries/2:conflict');
  assert.equal(dataHubResumableUploadSessionActionPath('503', 'up_1', 'pause'), '/api/data-steward/projects/503/uploads/up_1:pause');
  assert.equal(DATAHUB_RESUMABLE_UPLOAD_OPERATIONS.createSession, 'createResumableUploadSession');

  const paths: NonNullable<OpenApiDocument['paths']> = {
    '/api/data-steward/projects/{projectId}/uploads': { post: { operationId: 'createResumableUploadSession' } },
    '/api/data-steward/projects/{projectId}/uploads/{sessionId}': { get: { operationId: 'readResumableUploadSession' } },
    '/api/data-steward/projects/{projectId}/uploads/upload-targets:resolve': { post: { operationId: 'resolveResumableUploadTarget' } },
    '/api/data-steward/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}': { put: { operationId: 'uploadResumableUploadPart' } },
    '/api/data-steward/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}:finalize': { post: { operationId: 'finalizeResumableUploadEntry' } },
    '/api/data-steward/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}:conflict': { post: { operationId: 'resolveResumableUploadConflict' } },
    '/api/data-steward/projects/{projectId}/uploads/{sessionId}:pause': { post: { operationId: 'pauseResumableUploadSession' } },
    '/api/data-steward/projects/{projectId}/uploads/{sessionId}:resume': { post: { operationId: 'resumeResumableUploadSession' } },
    '/api/data-steward/projects/{projectId}/uploads/{sessionId}:cancel': { post: { operationId: 'cancelResumableUploadSession' } }
  };
  assert.doesNotThrow(() => assertResumableUploadOperations({ paths }));
  paths['/api/data-steward/projects/{projectId}/uploads']!.post!.operationId = 'drift';
  assert.throws(() => assertResumableUploadOperations({ paths }), /resumable upload operation drift/);
});

test('generates only opaque upload session fields from OpenAPI', () => {
  const document: OpenApiDocument = {
    components: {
      schemas: {
        ResumableUploadState: { type: 'string', enum: ['PREPARED'] },
        ResumableUploadReceivedPart: { type: 'object', required: ['partNumber', 'sizeBytes', 'checksum'], properties: {
          partNumber: { type: 'integer' }, sizeBytes: { type: 'integer' }, checksum: { type: 'string' }
        } },
        ResumableUploadConflictAction: { type: 'string', enum: ['OVERWRITE', 'SKIP'] },
        ResumableUploadErrorCode: { type: 'string', enum: ['UPLOAD_SESSION_EXPIRED'] },
        ResumableUploadPrepareEntry: { type: 'object', required: ['targetDirectoryId'], properties: { targetDirectoryId: { type: 'string' } } },
        ResumableUploadPrepareRequest: { type: 'object', required: ['idempotencyKey', 'entries'], properties: { idempotencyKey: { type: 'string' }, entries: { type: 'array', items: { $ref: '#/components/schemas/ResumableUploadPrepareEntry' } } } },
        ResumableUploadEntry: { type: 'object', required: ['entryOrdinal', 'targetDirectoryId', 'requestedRelativePath', 'originalName', 'contentType', 'sizeBytes', 'chunkSizeBytes', 'partCount', 'receivedPartNumbers', 'state'], properties: { entryOrdinal: { type: 'integer' }, targetDirectoryId: { type: 'string' }, requestedRelativePath: { type: 'string', nullable: true }, originalName: { type: 'string' }, contentType: { type: 'string', nullable: true }, sizeBytes: { type: 'integer' }, chunkSizeBytes: { type: 'integer' }, partCount: { type: 'integer' }, receivedPartNumbers: { type: 'array', items: { type: 'integer' } }, state: { $ref: '#/components/schemas/ResumableUploadState' } } },
        ResumableUploadSession: { type: 'object', required: ['sessionId', 'projectId', 'state', 'expiresAt', 'entries'], properties: { sessionId: { type: 'string' }, projectId: { type: 'string' }, state: { $ref: '#/components/schemas/ResumableUploadState' }, expiresAt: { type: 'string' }, entries: { type: 'array', items: { $ref: '#/components/schemas/ResumableUploadEntry' } } } },
        ResumableUploadPartReceipt: { type: 'object', required: ['partNumber', 'receivedBytes', 'idempotent', 'state'], properties: { partNumber: { type: 'integer' }, receivedBytes: { type: 'integer' }, idempotent: { type: 'boolean' }, state: { $ref: '#/components/schemas/ResumableUploadState' } } },
        ResumableUploadTarget: { type: 'object', required: ['targetDirectoryId'], properties: { targetDirectoryId: { type: 'string' } } },
        ResumableUploadConflictDecision: { type: 'object', required: ['action'], properties: { action: { $ref: '#/components/schemas/ResumableUploadConflictAction' } } }
      }
    }
  };
  const generated = renderResumableUploadContracts(document);
  assert.match(generated, /export interface ResumableUploadSession/);
  assert.match(generated, /targetDirectoryId: string;/);
  assert.doesNotMatch(generated, /objectKey:/);
});

import assert from 'node:assert/strict';
import test from 'node:test';

import {
  FILE_DELIVERY_CACHE_STATES,
  FILE_DELIVERY_ERROR_CODES,
  FILE_DELIVERY_OPERATIONS,
  FILE_DELIVERY_PREPARATION_STATES,
  collaborationCurrentFileDownloadDecisionPath,
  collaborationFileRevisionDownloadDecisionPath,
  dataHubCurrentFileDownloadDecisionPath,
  dataHubFileRevisionDownloadDecisionPath,
  dataHubFileDeliveryPreparationPath,
  dataHubFileDeliveryDownloadSessionPath,
  collaborationFileDeliveryDownloadSessionPath,
  mobileFileDeliveryPreparationPath,
  mobileFileDeliveryDownloadSessionPath,
  mobileCurrentFileDownloadDecisionPath,
  mobileFileRevisionDownloadDecisionPath,
  mobileFileShareResolvePath,
  mobileFileShareRetryPreparationPath,
  publicFileShareAccessPath,
  publicFileShareDownloadReceiptPath,
  type FileDeliveryPreparation
} from '../src/index.js';
import {
  assertFileDeliveryOperations,
  renderFileDeliveryContracts,
  type OpenApiDocument
} from '../scripts/openapi-generator.js';

test('exports fixed-revision delivery identities without storage locations', () => {
  assert.equal(FILE_DELIVERY_PREPARATION_STATES[0], 'NOT_CACHED');
  assert.equal(FILE_DELIVERY_CACHE_STATES[4], 'READY');
  assert.equal(FILE_DELIVERY_ERROR_CODES.at(-1), 'COS_TEMPORARILY_UNAVAILABLE');

  const preparation = {
    preparationId: 'prep_opaque',
    projectId: '503',
    fileId: 'lfh_opaque',
    revisionId: 'lrh_opaque',
    checksum: 'a'.repeat(64),
    state: 'UPLOADING',
    cacheHit: false,
    uploadedBytes: 1024,
    totalBytes: 4096,
    progressPercent: 25,
    errorCode: null,
    createdAt: '2026-08-11T00:00:00Z',
    updatedAt: '2026-08-11T00:01:00Z'
  } satisfies FileDeliveryPreparation;
  assert.equal('objectKey' in preparation, false);
});

test('exports separate encoded DataHub, mobile, and public paths', () => {
  assert.equal(
    dataHubFileDeliveryPreparationPath('项目/503', 'lfh/a+b'),
    '/api/data-steward/file-delivery/projects/%E9%A1%B9%E7%9B%AE%2F503/files/lfh%2Fa%2Bb/preparations'
  );
  assert.equal(
    mobileFileDeliveryPreparationPath('503', 'lfh_1'),
    '/api/mobile/v1/projects/503/files-v2/files/lfh_1/delivery-preparations'
  );
  assert.equal(
    publicFileShareAccessPath('opaque/token'),
    '/api/public/file-shares/opaque%2Ftoken/access-sessions'
  );
  assert.equal(FILE_DELIVERY_OPERATIONS.mobilePrepare, 'createMobileFileDeliveryPreparation');
  assert.equal(
    mobileFileShareResolvePath('503', 'lfh_1'),
    '/api/mobile/v1/projects/503/files-v2/files/lfh_1/shares:resolve'
  );
  assert.equal(
    mobileFileShareRetryPreparationPath('503', 'share/1'),
    '/api/mobile/v1/projects/503/files-v2/shares/share%2F1:retry-preparation'
  );
  assert.equal(
    dataHubFileDeliveryDownloadSessionPath('503', 'lfh_1'),
    '/api/data-steward/file-delivery/projects/503/files/lfh_1/download-sessions'
  );
  assert.equal(
    mobileFileDeliveryDownloadSessionPath('503', 'lfh_1'),
    '/api/mobile/v1/projects/503/files-v2/files/lfh_1/delivery-download-sessions'
  );
  assert.equal(
    collaborationFileDeliveryDownloadSessionPath('503', 'lfh_1'),
    '/api/collaboration/projects/503/files-v2/files/lfh_1/delivery-download-sessions'
  );
  assert.equal(
    dataHubCurrentFileDownloadDecisionPath('503', 'lfh/1'),
    '/api/data-steward/file-delivery/projects/503/files/lfh%2F1/download-decisions'
  );
  assert.equal(
    dataHubFileRevisionDownloadDecisionPath('503', 'lfh_1', 'lrh/2'),
    '/api/data-steward/file-delivery/projects/503/files/lfh_1/revisions/lrh%2F2/download-decisions'
  );
  assert.equal(
    mobileCurrentFileDownloadDecisionPath('503', 'lfh_1'),
    '/api/mobile/v1/projects/503/files-v2/files/lfh_1/download-decisions'
  );
  assert.equal(
    mobileFileRevisionDownloadDecisionPath('503', 'lfh_1', 'lrh_2'),
    '/api/mobile/v1/projects/503/files-v2/files/lfh_1/revisions/lrh_2/download-decisions'
  );
  assert.equal(
    collaborationCurrentFileDownloadDecisionPath('503', 'lfh_1'),
    '/api/collaboration/projects/503/files-v2/files/lfh_1/download-decisions'
  );
  assert.equal(
    collaborationFileRevisionDownloadDecisionPath('503', 'lfh_1', 'lrh_2'),
    '/api/collaboration/projects/503/files-v2/files/lfh_1/revisions/lrh_2/download-decisions'
  );
  assert.equal(
    publicFileShareDownloadReceiptPath('opaque/token', 'download/session'),
    '/api/public/file-shares/opaque%2Ftoken/download-sessions/download%2Fsession:record-success'
  );

  const paths: NonNullable<OpenApiDocument['paths']> = {
    '/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/download-decisions': {
      post: { operationId: 'decideDataHubFileDownload' }
    },
    '/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/revisions/{revisionId}/download-decisions': {
      post: { operationId: 'decideDataHubFileRevisionDownload' }
    },
    '/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/preparations': {
      post: { operationId: 'createDataHubFileDeliveryPreparation' }
    },
    '/api/data-steward/file-delivery/projects/{projectId}/preparations/{preparationId}': {
      get: { operationId: 'readDataHubFileDeliveryPreparation' }
    },
    '/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/download-sessions': {
      post: { operationId: 'createDataHubFileDeliveryDownloadSession' }
    },
    '/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/shares': {
      post: { operationId: 'createDataHubFileShare' },
      get: { operationId: 'listDataHubFileShares' }
    },
    '/api/data-steward/file-delivery/projects/{projectId}/shares/{shareId}': {
      get: { operationId: 'readDataHubFileShare' }
    },
    '/api/data-steward/file-delivery/projects/{projectId}/shares/{shareId}:revoke': {
      post: { operationId: 'revokeDataHubFileShare' }
    },
    '/api/data-steward/file-delivery/projects/{projectId}/shares/{shareId}:renew': {
      post: { operationId: 'renewDataHubFileShare' }
    },
    '/api/data-steward/file-delivery/cache-usage': {
      get: { operationId: 'readDataHubFileDeliveryCacheUsage' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/delivery-preparations': {
      post: { operationId: 'createMobileFileDeliveryPreparation' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/delivery-preparations/{preparationId}': {
      get: { operationId: 'readMobileFileDeliveryPreparation' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/delivery-download-sessions': {
      post: { operationId: 'createMobileFileDeliveryDownloadSession' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/download-decisions': {
      post: { operationId: 'decideMobileFileDownload' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-decisions': {
      post: { operationId: 'decideMobileFileRevisionDownload' }
    },
    '/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/delivery-download-sessions': {
      post: { operationId: 'createCollaborationFileDeliveryDownloadSession' }
    },
    '/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/download-decisions': {
      post: { operationId: 'decideCollaborationFileDownload' }
    },
    '/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-decisions': {
      post: { operationId: 'decideCollaborationFileRevisionDownload' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/shares': {
      post: { operationId: 'createMobileFileShare' },
      get: { operationId: 'listMobileFileShares' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/shares:resolve': {
      post: { operationId: 'resolveMobileFileShare' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/shares/{shareId}': {
      get: { operationId: 'readMobileFileShare' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/shares/{shareId}:revoke': {
      post: { operationId: 'revokeMobileFileShare' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/shares/{shareId}:renew': {
      post: { operationId: 'renewMobileFileShare' }
    },
    '/api/mobile/v1/projects/{projectId}/files-v2/shares/{shareId}:retry-preparation': {
      post: { operationId: 'retryMobileFileSharePreparation' }
    },
    '/api/public/file-shares/{shareToken}': {
      get: { operationId: 'readPublicFileShare' }
    },
    '/api/public/file-shares/{shareToken}/access-sessions': {
      post: { operationId: 'createPublicFileShareAccessSession' }
    },
    '/api/public/file-shares/{shareToken}/access-sessions/{accessSessionId}/download-sessions': {
      post: { operationId: 'createPublicFileShareDownloadSession' }
    },
    '/api/public/file-shares/{shareToken}/download-sessions/{downloadSessionId}:record-success': {
      post: { operationId: 'recordPublicFileShareDownloadSuccess' }
    }
  };
  assert.doesNotThrow(() => assertFileDeliveryOperations({ paths }));
  paths['/api/public/file-shares/{shareToken}']!.get!.operationId = 'drift';
  assert.throws(() => assertFileDeliveryOperations({ paths }), /file delivery operation drift/);
});

test('generates file delivery contracts from OpenAPI components', () => {
  const schemas: NonNullable<NonNullable<OpenApiDocument['components']>['schemas']> = {
    FileDeliveryDownloadMode: { type: 'string', enum: ['DIRECT', 'DIRECT_AND_WARMING', 'CACHE_READY'] },
    FileDeliveryPreparationState: { type: 'string', enum: ['NOT_CACHED', 'READY'] },
    FileDeliveryCacheState: { type: 'string', enum: ['NOT_CACHED', 'READY'] },
    FileDeliveryShareState: { type: 'string', enum: ['PENDING_CACHE', 'ACTIVE'] },
    FileDeliveryErrorCode: { type: 'string', enum: ['SOURCE_NOT_OBJECTIFIED'] },
    FileDeliveryPreparation: {
      type: 'object',
      required: ['preparationId', 'projectId', 'fileId', 'revisionId', 'checksum', 'state', 'cacheHit', 'uploadedBytes', 'totalBytes', 'progressPercent', 'errorCode', 'createdAt', 'updatedAt'],
      properties: {
        preparationId: { type: 'string' }, projectId: { type: 'string' }, fileId: { type: 'string' },
        revisionId: { type: 'string' }, checksum: { type: 'string' },
        state: { $ref: '#/components/schemas/FileDeliveryPreparationState' },
        cacheHit: { type: 'boolean' }, uploadedBytes: { type: 'integer' }, totalBytes: { type: 'integer' },
        progressPercent: { type: 'integer', nullable: true },
        errorCode: {
          nullable: true,
          oneOf: [{ $ref: '#/components/schemas/FileDeliveryErrorCode' }]
        },
        createdAt: { type: 'string' }, updatedAt: { type: 'string' }
      }
    },
    FileDeliveryShareCreateRequest: { type: 'object', properties: {} },
    FileDeliveryShareRenewRequest: { type: 'object', properties: {} },
    FileDeliveryShareCreateResult: { type: 'object', properties: {} },
    FileDeliveryShareResolveResult: { type: 'object', properties: {} },
    FileDeliveryShareGrant: { type: 'object', properties: {} },
    FileDeliveryShareAccessRequest: { type: 'object', properties: {} },
    FileDeliveryPublicShareSummary: { type: 'object', properties: {} },
    FileDeliveryShareAccessSession: { type: 'object', properties: {} },
    FileDeliveryShareDownloadSession: { type: 'object', properties: {} },
    FileDeliveryShareDownloadReceiptRequest: { type: 'object', properties: {} },
    FileDeliveryShareDownloadReceipt: { type: 'object', properties: {} },
    FileDeliveryAuthenticatedDownloadSession: { type: 'object', properties: {} },
    FileDeliveryUnifiedDownloadDecision: {
      type: 'object',
      properties: {
        mode: { $ref: '#/components/schemas/FileDeliveryDownloadMode' },
        downloadUrl: { type: 'string' }
      }
    },
    FileDeliveryCacheUsageSummary: { type: 'object', properties: {} },
    FileDeliveryNotification: { type: 'object', properties: {} }
  };
  const generated = renderFileDeliveryContracts({ components: { schemas } });
  assert.match(generated, /export interface FileDeliveryPreparation/);
  assert.match(generated, /export type FileDeliveryDownloadMode/);
  assert.match(generated, /export interface FileDeliveryUnifiedDownloadDecision/);
  assert.match(generated, /checksum: string;/);
  assert.match(generated, /errorCode: FileDeliveryErrorCode \| null;/);
  assert.doesNotMatch(generated, /objectKey:/);
});

test('rejects provider storage locators from file delivery DTOs', () => {
  const schemas = Object.fromEntries([
    'FileDeliveryPreparationState',
    'FileDeliveryDownloadMode',
    'FileDeliveryCacheState',
    'FileDeliveryShareState',
    'FileDeliveryErrorCode'
  ].map(name => [name, { type: 'string', enum: ['SAFE'] }])) as Record<string, object>;
  for (const name of [
    'FileDeliveryPreparation',
    'FileDeliveryShareCreateRequest',
    'FileDeliveryShareRenewRequest',
    'FileDeliveryShareCreateResult',
    'FileDeliveryShareResolveResult',
    'FileDeliveryShareGrant',
    'FileDeliveryShareAccessRequest',
    'FileDeliveryPublicShareSummary',
    'FileDeliveryShareAccessSession',
    'FileDeliveryShareDownloadSession',
    'FileDeliveryShareDownloadReceiptRequest',
    'FileDeliveryShareDownloadReceipt',
    'FileDeliveryAuthenticatedDownloadSession',
    'FileDeliveryUnifiedDownloadDecision',
    'FileDeliveryCacheUsageSummary',
    'FileDeliveryNotification'
  ]) {
    schemas[name] = { type: 'object', properties: {} };
  }
  schemas.FileDeliveryPreparation = {
    type: 'object',
    properties: { objectKey: { type: 'string' } }
  };

  assert.throws(
    () => renderFileDeliveryContracts({ components: { schemas } } as OpenApiDocument),
    /forbidden file delivery field objectKey/
  );
});

test('rejects extract-code encryption material from file delivery DTOs', () => {
  for (const fieldName of [
    'extractCodeCiphertext',
    'extractCodeNonce',
    'extractCodeKeyVersion'
  ]) {
    const schemas = Object.fromEntries([
      'FileDeliveryDownloadMode',
      'FileDeliveryPreparationState',
      'FileDeliveryCacheState',
      'FileDeliveryShareState',
      'FileDeliveryErrorCode'
    ].map(name => [name, { type: 'string', enum: ['SAFE'] }])) as Record<string, object>;
    for (const name of [
      'FileDeliveryPreparation',
      'FileDeliveryShareCreateRequest',
      'FileDeliveryShareRenewRequest',
      'FileDeliveryShareCreateResult',
      'FileDeliveryShareResolveResult',
      'FileDeliveryShareGrant',
      'FileDeliveryShareAccessRequest',
      'FileDeliveryPublicShareSummary',
      'FileDeliveryShareAccessSession',
      'FileDeliveryShareDownloadSession',
      'FileDeliveryShareDownloadReceiptRequest',
      'FileDeliveryShareDownloadReceipt',
      'FileDeliveryAuthenticatedDownloadSession',
      'FileDeliveryUnifiedDownloadDecision',
      'FileDeliveryCacheUsageSummary',
      'FileDeliveryNotification'
    ]) {
      schemas[name] = { type: 'object', properties: {} };
    }
    schemas.FileDeliveryShareGrant = {
      type: 'object',
      properties: { [fieldName]: { type: 'string' } }
    };

    assert.throws(
      () => renderFileDeliveryContracts({ components: { schemas } } as OpenApiDocument),
      new RegExp(`forbidden file delivery field ${fieldName}`)
    );
  }
});

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

import {
  BIM_LW_VIEWER_ARTIFACT_CODES,
  BIM_LW_VIEWER_ERROR_CODES,
  BIM_LW_VIEWER_OPERATIONS,
  BIM_LW_VIEWER_SESSION_HEADER,
  COLLABORATION_MODEL_ACTIVITY_STATUSES,
  PUBLIC_BIM_LW_PREVIEW_PATHS,
  collaborationBimLwActivityPath,
  collaborationBimLwModelTimelinePath,
  collaborationBimLwPreviewShareCollectionPath,
  collaborationBimLwPreviewShareExpiryPath,
  collaborationBimLwPreviewSharePath,
  collaborationBimLwViewerArtifactContentPath,
  collaborationBimLwViewerComponentsPath,
  collaborationBimLwViewerLaunchPath,
  collaborationBimLwReadyModelsPath,
  collaborationFileModelPreviewOpenPath,
  collaborationFileModelPreviewStatusPath,
  collaborationFileModelPreviewRetryPath,
  collaborationFileModelPreviewPrioritizePath,
  collaborationProjectBimLwAutomationPolicyPath,
  collaborationProjectBimLwDashboardPath,
  dataHubGlobalBimLwAutomationPolicyPath,
  dataHubBimLwViewerCatalogPath,
  mobileBimLwViewerExchangePath,
  publicBimLwPreviewComponentPropertiesPath,
  publicBimLwPreviewResourceContentPath,
  type CollaborationModelActivityPage,
  type ComponentPage,
  type FileModelPreviewResult,
  type ProjectBimLwDashboard,
  type ProjectBimLwExecutionCapability,
  type ReadyModelPage,
  type ViewerArtifactCatalog
} from '../src/index.js';
import {
  assertBimLwViewerOperations,
  renderBimLwViewerContracts,
  type OpenApiDocument
} from '../scripts/openapi-generator.js';

test('exports opaque provider-neutral BIM Viewer contracts', () => {
  assert.deepEqual(BIM_LW_VIEWER_ARTIFACT_CODES, [
    'FRAGMENTS_MODEL', 'PROPERTIES', 'RELATIONS', 'COMPONENT_INDEX',
    'MODEL_METADATA', 'QUALITY_REPORT', 'THUMBNAIL_IMAGE',
    'PREVIEW_IMAGE', 'MANIFEST'
  ]);
  assert.ok(BIM_LW_VIEWER_ERROR_CODES.includes('BIM_LW_VIEWER_SOURCE_CHANGED'));
  const catalog = {
    projectId: '505',
    modelId: '74',
    revisionId: '73341',
    artifactSetDigest: 'a'.repeat(64),
    artifacts: []
  } satisfies ViewerArtifactCatalog;
  assert.equal('objectKey' in catalog, false);
  assert.equal('storageObjectId' in catalog, false);
  const components = {
    projectId: '505', modelId: '74', revisionId: '73341',
    filePlatformCode: null, items: [], nextCursor: null, hasMore: false, total: 0
  } satisfies ComponentPage;
  assert.equal(components.filePlatformCode, null);
  const ready = {
    projectId: '505', items: [], nextCursor: null, hasMore: false, total: 0
  } satisfies ReadyModelPage;
  assert.equal('fileId' in ready, false);
});

test('exports encoded paths for all three surfaces', () => {
  assert.equal(
    collaborationBimLwReadyModelsPath('项目/505'),
    '/api/collaboration/projects/%E9%A1%B9%E7%9B%AE%2F505/bim-lw/ready-models'
  );
  assert.equal(
    collaborationBimLwViewerLaunchPath('项目/505', '74', '73341'),
    '/api/collaboration/projects/%E9%A1%B9%E7%9B%AE%2F505/bim-lw/models/74/revisions/73341/viewer-launches'
  );
  assert.equal(
    dataHubBimLwViewerCatalogPath('505'),
    '/api/data-steward/projects/505/bim-lw/viewer-session/artifacts'
  );
  assert.equal(
    mobileBimLwViewerExchangePath('505'),
    '/api/mobile/v1/projects/505/bim-lw/viewer-launches:exchange'
  );
  assert.equal(
    collaborationBimLwViewerArtifactContentPath('505', 'a/1'),
    '/api/collaboration/projects/505/bim-lw/viewer-session/artifacts/a%2F1/content'
  );
  assert.equal(
    collaborationBimLwViewerComponentsPath('505'),
    '/api/collaboration/projects/505/bim-lw/viewer-session/components'
  );
  assert.equal(BIM_LW_VIEWER_SESSION_HEADER, 'X-Zhuoyu-BIM-Viewer-Session');
  assert.equal(
    collaborationFileModelPreviewOpenPath('505', 'cfh_a/b'),
    '/api/collaboration/projects/505/files-v2/files/cfh_a%2Fb:open-model-preview'
  );
  assert.equal(
    collaborationFileModelPreviewStatusPath('505', 'cfh_a/b'),
    '/api/collaboration/projects/505/files-v2/files/cfh_a%2Fb/model-preview-status'
  );
  assert.equal(
    collaborationFileModelPreviewRetryPath('505', 'cfh_a/b'),
    '/api/collaboration/projects/505/files-v2/files/cfh_a%2Fb:retry-model-preview'
  );
  assert.equal(
    collaborationFileModelPreviewPrioritizePath('505', 'cfh_a/b'),
    '/api/collaboration/projects/505/files-v2/files/cfh_a%2Fb:prioritize-model-preview'
  );
  assert.equal(
    collaborationProjectBimLwDashboardPath('项目/505'),
    '/api/collaboration/projects/%E9%A1%B9%E7%9B%AE%2F505/bim-lw/dashboard'
  );
  assert.equal(
    collaborationProjectBimLwAutomationPolicyPath('项目/505'),
    '/api/collaboration/projects/%E9%A1%B9%E7%9B%AE%2F505/bim-lw/automation-policy'
  );
  assert.equal(
    collaborationBimLwActivityPath('项目/505'),
    '/api/collaboration/projects/%E9%A1%B9%E7%9B%AE%2F505/bim-lw/activity'
  );
  assert.equal(
    dataHubGlobalBimLwAutomationPolicyPath,
    '/api/core/admin/bim-lw/automation-policy'
  );
  assert.equal(
    collaborationBimLwModelTimelinePath('项目/505', 'm/74'),
    '/api/collaboration/projects/%E9%A1%B9%E7%9B%AE%2F505/bim-lw/models/m%2F74/versions'
  );
  assert.equal(
    collaborationBimLwPreviewShareCollectionPath('505', '74', 'v/1'),
    '/api/collaboration/projects/505/bim-lw/models/74/revisions/v%2F1/preview-shares'
  );
  assert.equal(
    collaborationBimLwPreviewShareExpiryPath('505', 'bmshare_a/b'),
    '/api/collaboration/projects/505/bim-lw/preview-shares/bmshare_a%2Fb/expiry'
  );
  assert.equal(
    collaborationBimLwPreviewSharePath('505', 'bmshare_a/b'),
    '/api/collaboration/projects/505/bim-lw/preview-shares/bmshare_a%2Fb'
  );
  assert.equal(
    PUBLIC_BIM_LW_PREVIEW_PATHS.exchange,
    '/api/public/bim-lw/model-preview/shares:exchange'
  );
  assert.equal(
    publicBimLwPreviewComponentPropertiesPath('bimcmp_a/b'),
    '/api/public/bim-lw/model-preview/session/components/bimcmp_a%2Fb/properties'
  );
  assert.equal(
    publicBimLwPreviewResourceContentPath('bimres_a/b'),
    '/api/public/bim-lw/model-preview/session/resources/bimres_a%2Fb/content'
  );
});

test('freezes all shared Viewer, preview and dashboard operation ids', () => {
  const surfaces = [
    ['/api/data-steward/projects/{projectId}/bim-lw', 'DataHub'],
    ['/api/collaboration/projects/{projectId}/bim-lw', 'Collaboration'],
    ['/api/mobile/v1/projects/{projectId}/bim-lw', 'Mobile']
  ] as const;
  const paths: NonNullable<OpenApiDocument['paths']> = {};
  for (const [root, name] of surfaces) {
    paths[`${root}/ready-models`] = {
      get: { operationId: `list${name}BimLwReadyModels` }
    };
    paths[`${root}/models/{modelId}/revisions/{revisionId}/viewer-launches`] = {
      post: { operationId: `create${name}BimLwViewerLaunch` }
    };
    paths[`${root}/viewer-launches:exchange`] = {
      post: { operationId: `exchange${name}BimLwViewerLaunch` }
    };
    paths[`${root}/viewer-session/artifacts`] = {
      get: { operationId: `list${name}BimLwViewerArtifacts` }
    };
    paths[`${root}/viewer-session/components`] = {
      get: { operationId: `list${name}BimLwViewerComponents` }
    };
    paths[`${root}/viewer-session/artifacts/{artifactHandle}/content`] = {
      get: { operationId: `read${name}BimLwViewerArtifactContent` },
      head: { operationId: `head${name}BimLwViewerArtifactContent` }
    };
    paths[`${root}/models/{modelId}/versions`] = {
      get: { operationId: `read${name}BimLwModelTimeline` }
    };
    paths[`${root}/models/{modelId}/revisions/{revisionId}/preview-shares`] = {
      post: { operationId: `create${name}BimLwPreviewShare` }
    };
    paths[`${root}/preview-shares/{shareId}/expiry`] = {
      patch: { operationId: `extend${name}BimLwPreviewShare` }
    };
    paths[`${root}/preview-shares/{shareId}`] = {
      delete: { operationId: `revoke${name}BimLwPreviewShare` }
    };
  }
  paths['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}:open-model-preview'] = {
    post: { operationId: 'openCollaborationFileModelPreview' }
  };
  paths['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/model-preview-status'] = {
    get: { operationId: 'readCollaborationFileModelPreviewStatus' }
  };
  paths['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}:retry-model-preview'] = {
    post: { operationId: 'retryCollaborationFileModelPreview' }
  };
  paths['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}:prioritize-model-preview'] = {
    post: { operationId: 'prioritizeCollaborationFileModelPreview' }
  };
  paths['/api/collaboration/projects/{projectId}/bim-lw/dashboard'] = {
    get: { operationId: 'readCollaborationProjectBimLwDashboard' }
  };
  paths['/api/collaboration/projects/{projectId}/bim-lw/automation-policy'] = {
    patch: { operationId: 'updateCollaborationProjectBimLwAutomationPolicy' }
  };
  paths['/api/collaboration/projects/{projectId}/bim-lw/activity'] = {
    get: { operationId: 'listCollaborationModelActivity' }
  };
  paths['/api/core/admin/bim-lw/automation-policy'] = {
    get: { operationId: 'readGlobalBimLwAutomationPolicy' },
    patch: { operationId: 'updateGlobalBimLwAutomationPolicy' }
  };
  paths['/api/public/bim-lw/model-preview/shares:exchange'] = {
    post: { operationId: 'exchangePublicBimLwPreviewShare' }
  };
  paths['/api/public/bim-lw/model-preview/session'] = {
    get: { operationId: 'readPublicBimLwPreviewContext' }
  };
  paths['/api/public/bim-lw/model-preview/session/resources'] = {
    get: { operationId: 'listPublicBimLwPreviewResources' }
  };
  paths['/api/public/bim-lw/model-preview/session/components'] = {
    get: { operationId: 'listPublicBimLwPreviewComponents' }
  };
  paths['/api/public/bim-lw/model-preview/session/components/{componentRef}/properties'] = {
    get: { operationId: 'readPublicBimLwPreviewComponentProperties' }
  };
  paths['/api/public/bim-lw/model-preview/session/resources/{resourceHandle}/content'] = {
    get: { operationId: 'readPublicBimLwPreviewResource' },
    head: { operationId: 'headPublicBimLwPreviewResource' }
  };
  assert.equal(BIM_LW_VIEWER_OPERATIONS.mobileCatalog, 'listMobileBimLwViewerArtifacts');
  assert.doesNotThrow(() => assertBimLwViewerOperations({ paths }));
  paths['/api/mobile/v1/projects/{projectId}/bim-lw/viewer-session/artifacts']!
    .get!.operationId = 'drift';
  assert.throws(
    () => assertBimLwViewerOperations({ paths }),
    /BIM-LW Viewer operation drift/
  );
});

test('freezes the project BIM-LW dashboard without storage coordinates', () => {
  const dashboard = {
    projectId: '505',
    summary: {
      ifcTotal: 1, rvtTotal: 0, ready: 0, queued: 0,
      running: 0, failed: 0, notLightweighted: 1, sourceNotReady: 0
    },
    items: [{
      fileId: 'cfh_opaque', fileName: 'model.ifc', sourceFormat: 'IFC',
      sourceRevisionId: 'crh_opaque', sourceChecksum: 'a'.repeat(64),
      sourceSizeBytes: 1024, state: 'NOT_LIGHTWEIGHTED',
      allowedActions: ['SUBMIT_LIGHTWEIGHT']
    }],
    hasMore: false,
    automation: {
      safetyEnabled: false, globalEnabled: false, projectEnabled: false,
      effectiveEnabled: false, globalRowVersion: 0, projectRowVersion: 0,
      modifiableScopes: []
    },
    workers: [],
    queue: {
      manualHighWaiting: 0,
      autoNormalWaiting: 0,
      nextManualQueuedAt: null,
      nextAutoQueuedAt: null
    }
  } satisfies ProjectBimLwDashboard;
  assert.equal('objectKey' in dashboard.items[0], false);
  assert.equal(dashboard.items[0].state, 'NOT_LIGHTWEIGHTED');
});

test('derives file preview state and action aliases from the generated result', () => {
  const source = readFileSync(
    new URL('../src/generated/bim-lw-viewer-contracts.ts', import.meta.url),
    'utf8'
  );
  assert.match(source, /export type ModelPreviewState = FileModelPreviewResult\['state'\]/);
  assert.match(source, /export type ModelPreviewAction = NonNullable<FileModelPreviewResult\['allowedActions'\]>\[number\]/);

  const active: FileModelPreviewResult = {
    state: 'RUNNING',
    projectId: '505',
    fileId: 'lfh_opaque',
    modelId: 'bmm_opaque',
    revisionId: 'bmr_opaque',
    jobId: 'job_opaque',
    pollAfterMs: 3000,
    phase: 'CONVERTING',
    progressUpdatedAt: '2026-08-20T10:15:30Z',
    progressStaleAfterMs: 120000,
    allowedActions: ['SUBMIT_LIGHTWEIGHT']
  };
  assert.equal(active.phase, 'CONVERTING');
  assert.equal(active.progressBasisPoints, undefined);
});

test('exports project executionCapability and collaboration model activity contracts', () => {
  assert.deepEqual(COLLABORATION_MODEL_ACTIVITY_STATUSES, [
    'QUEUED', 'RUNNING', 'READY', 'FAILED', 'CANCELLED'
  ]);
  const capability: ProjectBimLwExecutionCapability = {
    route: 'MAC_OCI',
    availability: 'AVAILABLE',
    maxConcurrent: 1
  };
  const dashboard: ProjectBimLwDashboard = {
    projectId: '505',
    summary: {
      ifcTotal: 1, rvtTotal: 0, ready: 1, queued: 0,
      running: 0, failed: 0, notLightweighted: 0, sourceNotReady: 0
    },
    items: [],
    hasMore: false,
    automation: {
      safetyEnabled: true, globalEnabled: true, projectEnabled: true,
      effectiveEnabled: true, globalRowVersion: 1, projectRowVersion: 1,
      modifiableScopes: ['PROJECT']
    },
    workers: [],
    queue: {
      manualHighWaiting: 0,
      autoNormalWaiting: 0,
      nextManualQueuedAt: null,
      nextAutoQueuedAt: null
    },
    executionCapability: capability
  };
  const activity: CollaborationModelActivityPage = {
    projectId: '505',
    items: [{
      id: 'bimact_opaque',
      status: 'RUNNING',
      title: '模型轻量化进行中',
      message: '系统正在处理本次提交的模型。',
      updatedAt: '2026-12-08T10:00:00Z',
      progressPercent: 45
    }]
  };
  assert.equal(dashboard.executionCapability?.route, 'MAC_OCI');
  assert.equal(activity.items[0].progressPercent, 45);

  const schemaNames = [
    'ViewerAction', 'FileModelPreviewResult', 'ProjectBimLwSummary', 'ProjectBimLwItem',
    'AutomationPolicyView', 'WorkerNodeView', 'ProjectBimLwQueueSummary', 'AutomationPolicyUpdateRequest',
    'PriorityUpdateResult', 'ViewerArtifactCode', 'ReadyModelSummary', 'ReadyModelPage', 'ViewerLaunch',
    'ViewerLaunchExchangeRequest', 'ViewerSession', 'ViewerArtifact', 'ViewerArtifactCatalog',
    'StandardMappingStatus', 'ComponentRow', 'ComponentPage', 'ReadinessLevel', 'ViewerCapability',
    'ModelTimeline', 'ModelVersion', 'CreatePreviewShareRequest', 'ExtendPreviewShareRequest',
    'PreviewShare', 'PublicExchangeRequest', 'PublicViewerContext', 'Vector3', 'ComponentBounds',
    'PreviewComponentSummary', 'PreviewComponentPage', 'PropertyItem', 'PropertyGroup',
    'PreviewComponentProperties', 'PublicViewerResource', 'PublicViewerResourceCatalog'
  ];
  const schemas: Record<string, Record<string, unknown>> = Object.fromEntries(
    schemaNames.map((name) => [name, { type: 'object', properties: {} }])
  );
  schemas.ProjectBimLwExecutionCapability = {
    type: 'object',
    required: ['route', 'availability', 'maxConcurrent'],
    properties: {
      route: { type: 'string' },
      availability: { type: 'string' },
      maxConcurrent: { type: 'integer', nullable: true }
    }
  };
  schemas.ProjectBimLwDashboard = {
    type: 'object',
    required: ['projectId', 'summary', 'items', 'hasMore', 'automation', 'workers', 'queue'],
    properties: {
      projectId: { type: 'string' },
      summary: { $ref: '#/components/schemas/ProjectBimLwSummary' },
      items: { type: 'array', items: { $ref: '#/components/schemas/ProjectBimLwItem' } },
      nextCursor: { type: 'string', nullable: true },
      hasMore: { type: 'boolean' },
      automation: { $ref: '#/components/schemas/AutomationPolicyView' },
      workers: { type: 'array', items: { $ref: '#/components/schemas/WorkerNodeView' } },
      queue: { $ref: '#/components/schemas/ProjectBimLwQueueSummary' },
      executionCapability: { allOf: [{ $ref: '#/components/schemas/ProjectBimLwExecutionCapability' }], nullable: true }
    }
  };
  schemas.CollaborationModelActivityStatus = {
    type: 'string',
    enum: [...COLLABORATION_MODEL_ACTIVITY_STATUSES]
  };
  schemas.CollaborationModelActivityItem = {
    type: 'object',
    required: ['id', 'status', 'title', 'message', 'updatedAt', 'progressPercent'],
    properties: {
      id: { type: 'string' },
      status: { $ref: '#/components/schemas/CollaborationModelActivityStatus' },
      title: { type: 'string' },
      message: { type: 'string' },
      updatedAt: { type: 'string' },
      progressPercent: { type: 'integer', nullable: true }
    }
  };
  schemas.CollaborationModelActivityPage = {
    type: 'object',
    required: ['projectId', 'items'],
    properties: {
      projectId: { type: 'string' },
      items: { type: 'array', items: { $ref: '#/components/schemas/CollaborationModelActivityItem' } }
    }
  };

  const generated = renderBimLwViewerContracts({ components: { schemas } } as OpenApiDocument);
  assert.match(generated, /export interface ProjectBimLwExecutionCapability/);
  assert.match(generated, /maxConcurrent: number \| null;/);
  assert.match(generated, /nextCursor\?: string \| null;/);
  assert.match(generated, /executionCapability\?: ProjectBimLwExecutionCapability \| null;/);
  assert.match(generated, /export const COLLABORATION_MODEL_ACTIVITY_STATUSES =/);
  assert.match(generated, /export interface CollaborationModelActivityItem/);
  assert.match(generated, /export interface CollaborationModelActivityPage/);

  const checkedIn = readFileSync(
    new URL('../src/generated/bim-lw-viewer-contracts.ts', import.meta.url),
    'utf8'
  );
  assert.match(checkedIn, /maxConcurrent: number \| null;/);
  assert.match(checkedIn, /nextCursor\?: string \| null;/);
});

import assert from 'node:assert/strict';
import test from 'node:test';

import {
  abortModelUpload,
  addModelRevisionNote,
  archiveProjectModel,
  bimLwV2ArtifactContentPath,
  createBimLwV2ViewerLaunch,
  exchangeBimLwV2ViewerLaunch,
  getBimLwV2ViewerCatalog,
  createModelDownloadTicket,
  createModelViewerTicket,
  getProjectModel,
  getModelUpload,
  listModelVersions,
  finalizeModelUpload,
  listProjectModels,
  prepareModelVersionUpload,
  prepareNewModelUpload,
  retryModelVersionProcessing,
  restoreProjectModel,
  updateModelEngineeringNode,
  uploadModelContent
} from './models';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace: ActiveCollaborationWorkspace = new Proxy({
  projectId: 503,
  projectName: 'C 塔项目',
  roleCode: 'PARTICIPANT',
  roleName: '项目员工',
  targetPath: '/p/503/models',
  expiresAt: '2099-07-20T00:00:00Z'
}, {
  get(target, property, receiver) {
    assert.notEqual(property, 'token');
    assert.notEqual(property, 'sessionToken');
    return Reflect.get(target, property, receiver);
  }
});

test('model list derives project scope from public workspace state and uses the Cookie session', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return apiResponse([{
      modelId: 301,
      modelName: 'B2 结构模型',
      sectionNodeId: null,
      currentReadyRevisionId: 1001,
      latestUploadedRevisionId: 1001,
      archived: false
    }]);
  };

  const models = await listProjectModels(workspace, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/models');
  assert.equal(capturedInit?.method ?? 'GET', 'GET');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(
    new Headers(capturedInit?.headers).get('X-Collaboration-Session'),
    null
  );
  assert.equal(models[0]?.modelId, 301);
});

test('model detail keeps modelId below the explicit workspace project', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const fetcher: typeof fetch = async (input) => {
    capturedInput = input;
    return apiResponse({
      modelId: 301,
      modelName: 'B2 结构模型',
      sectionNodeId: null,
      currentReadyRevisionId: 1001,
      latestUploadedRevisionId: 1001,
      archived: false
    });
  };

  await getProjectModel(workspace, 301, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/models/301'
  );
});

test('new model prepare posts declared upload evidence without repeating projectId in the body', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return apiResponse({
      uploadSessionId: 'upload-1',
      uploadTicket: 'one-time-ticket',
      uploadUrl: '/api/collaboration/projects/503/model-uploads/upload-1/content',
      expiresAt: '2026-07-20T00:10:00Z',
      maxBytes: 2147483648,
      allowedContentTypes: ['application/octet-stream']
    });
  };
  const request = {
    idempotencyKey: 'new-model-click-1',
    modelName: 'B2 结构模型',
    sectionNodeId: 51,
    remark: '首次上传',
    originalName: 'B2-structure.rvt',
    contentType: 'application/octet-stream',
    sizeBytes: 1024,
    checksum: 'sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef'
  };

  const prepared = await prepareNewModelUpload(workspace, request, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/models:prepare-upload'
  );
  assert.equal(capturedInit?.method, 'POST');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), request);
  assert.equal('projectId' in JSON.parse(String(capturedInit?.body)), false);
  assert.equal(prepared.uploadTicket, 'one-time-ticket');
});

test('new revision prepare is nested under one project model and does not resend inherited model fields', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return apiResponse({
      uploadSessionId: 'upload-2',
      uploadTicket: 'one-time-ticket-2',
      uploadUrl: '/api/collaboration/projects/503/model-uploads/upload-2/content',
      expiresAt: '2026-07-20T00:10:00Z',
      maxBytes: 2147483648,
      allowedContentTypes: ['application/octet-stream']
    });
  };
  const request = {
    idempotencyKey: 'model-301-v2',
    remark: '结构调整',
    originalName: 'B2-structure-v2.rvt',
    contentType: 'application/octet-stream',
    sizeBytes: 2048
  };

  await prepareModelVersionUpload(workspace, 301, request, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/models/301/versions:prepare-upload'
  );
  assert.equal(capturedInit?.method, 'POST');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), request);
});

test('upload status lookup is nested under the explicit workspace project', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const fetcher: typeof fetch = async (input) => {
    capturedInput = input;
    return apiResponse({
      uploadSessionId: 'upload-2',
      status: 'UPLOADED',
      modelId: 301,
      revisionId: null,
      expiresAt: '2026-07-20T00:10:00Z'
    });
  };

  const upload = await getModelUpload(workspace, 'upload-2', fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/model-uploads/upload-2'
  );
  assert.equal(upload.status, 'UPLOADED');
});

test('upload content uses the project-scoped raw endpoint with Cookie and only the upload ticket', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return apiResponse({
      uploadSessionId: 'upload-2',
      status: 'UPLOADED',
      modelId: 301,
      revisionId: null,
      expiresAt: '2026-07-20T00:10:00Z'
    });
  };
  const bytes = new Uint8Array([1, 2, 3]);

  await uploadModelContent(
    workspace,
    'upload-2',
    bytes,
    'one-time-ticket-2',
    'application/octet-stream',
    fetcher
  );

  const headers = new Headers(capturedInit?.headers);
  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/model-uploads/upload-2/content'
  );
  assert.equal(capturedInit?.body, bytes);
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(headers.get('X-Collaboration-Session'), null);
  assert.equal(headers.get('X-Collaboration-Upload-Ticket'), 'one-time-ticket-2');
});

test('finalize posts to the upload action and returns the immutable model revision identity', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return apiResponse({ modelId: 301, revisionId: 1002 });
  };

  const finalized = await finalizeModelUpload(workspace, 'upload-2', fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/model-uploads/upload-2:finalize'
  );
  assert.equal(capturedInit?.method, 'POST');
  assert.deepEqual(finalized, { modelId: 301, revisionId: 1002 });
});

test('abort deletes only the project-scoped upload session', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return apiResponse(null);
  };

  await abortModelUpload(workspace, 'upload-2', fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/model-uploads/upload-2'
  );
  assert.equal(capturedInit?.method, 'DELETE');
});

test('version history is nested under one model in the explicit project', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const fetcher: typeof fetch = async (input) => {
    capturedInput = input;
    return apiResponse([{
      revisionId: 1001,
      revisionNo: 1,
      versionLabel: 'V1',
      originalName: 'B2-structure.rvt',
      sizeBytes: 1024,
      remark: '首次上传',
      status: 'READY',
      failureCode: null,
      failureMessage: null,
      uploadedBy: 91,
      uploadedAt: '2026-07-20T00:00:00Z',
      processedAt: '2026-07-20T00:01:00Z'
    }]);
  };

  const revisions = await listModelVersions(workspace, 301, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/models/301/versions'
  );
  assert.deepEqual(
    [revisions[0]?.revisionId, revisions[0]?.versionLabel],
    [1001, 'V1']
  );
});

test('retry processing targets one immutable revision under its project model', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return apiResponse({
      revisionId: 1002,
      revisionNo: 2,
      versionLabel: 'V2',
      originalName: 'B2-structure-v2.rvt',
      sizeBytes: 2048,
      remark: null,
      status: 'PROCESSING',
      failureCode: null,
      failureMessage: null,
      uploadedBy: 91,
      uploadedAt: '2026-07-20T00:00:00Z',
      processedAt: null
    });
  };

  await retryModelVersionProcessing(workspace, 301, 1002, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/models/301/versions/1002:retry-processing'
  );
  assert.equal(capturedInit?.method, 'POST');
});

test('revision note appends below the immutable project model revision', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return apiResponse(null);
  };

  await addModelRevisionNote(
    workspace,
    301,
    1002,
    { content: '补充说明：已复核轴网。' },
    fetcher
  );

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/models/301/versions/1002/notes'
  );
  assert.equal(capturedInit?.method, 'POST');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    content: '补充说明：已复核轴网。'
  });
});

test('viewer ticket path binds one model revision instead of a mutable job-only identity', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const fetcher: typeof fetch = async (input) => {
    capturedInput = input;
    return apiResponse({
      handle: 'opaque-viewer-handle',
      revisionId: 1002,
      viewerTaskId: 712,
      expiresAt: '2026-07-20T00:05:00Z'
    });
  };

  const ticket = await createModelViewerTicket(workspace, 301, 1002, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/models/301/versions/1002/viewer-tickets'
  );
  assert.deepEqual(
    [ticket.revisionId, ticket.viewerTaskId],
    [1002, 712]
  );
});

test('model download ticket binds the explicitly selected immutable revision', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const fetcher: typeof fetch = async (input) => {
    capturedInput = input;
    return apiResponse({
      handle: 'opaque-model-download',
      expiresAt: '2026-07-20T00:05:00Z'
    });
  };

  await createModelDownloadTicket(workspace, 301, 1002, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/models/301/versions/1002/download-tickets'
  );
});

test('engineering node update patches one project model with a stable node id and reason', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return apiResponse({
      modelId: 301,
      modelName: 'B2 结构模型',
      sectionNodeId: 52,
      currentRevisionId: 1002,
      archived: false
    });
  };

  await updateModelEngineeringNode(
    workspace,
    301,
    { sectionNodeId: 52, reason: '工程树调整' },
    fetcher
  );

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/models/301/engineering-node'
  );
  assert.equal(capturedInit?.method, 'PATCH');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    sectionNodeId: 52,
    reason: '工程树调整'
  });
});

test('archive posts to one project-scoped model action without deleting revisions', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return apiResponse({
      modelId: 301,
      modelName: 'B2 结构模型',
      sectionNodeId: 52,
      currentRevisionId: 1002,
      archived: true
    });
  };

  await archiveProjectModel(workspace, 301, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/models/301:archive'
  );
  assert.equal(capturedInit?.method, 'POST');
});

test('V2 Viewer uses one exact revision launch and opaque artifact routes', async () => {
  const calls: string[] = [];
  const inits: Array<RequestInit | undefined> = [];
  const fetcher: typeof fetch = async (input, init) => {
    calls.push(String(input));
    inits.push(init);
    if (calls.length === 1) {
      return apiResponse({
        launchCode: 'bimlaunch_opaque',
        projectId: '503',
        modelId: '301',
        revisionId: '1002',
        artifactSetDigest: 'a'.repeat(64),
        expiresAt: '2099-07-20T00:00:00Z',
        allowedActions: ['VIEW_MODEL']
      });
    }
    if (calls.length === 2) {
      return apiResponse({
        sessionHandle: 'bimsession_opaque',
        projectId: '503',
        modelId: '301',
        revisionId: '1002',
        artifactSetDigest: 'a'.repeat(64),
        expiresAt: '2099-07-20T00:15:00Z',
        allowedActions: ['VIEW_MODEL']
      });
    }
    return apiResponse({
      projectId: '503',
      modelId: '301',
      revisionId: '1002',
      artifactSetDigest: 'a'.repeat(64),
      artifacts: []
    });
  };

  const launch = await createBimLwV2ViewerLaunch(workspace, 301, 1002, fetcher);
  const session = await exchangeBimLwV2ViewerLaunch(
    workspace, launch.launchCode, fetcher
  );
  await getBimLwV2ViewerCatalog(workspace, session.sessionHandle, fetcher);

  assert.deepEqual(calls, [
    '/api/collaboration/projects/503/bim-lw/models/301/revisions/1002/viewer-launches',
    '/api/collaboration/projects/503/bim-lw/viewer-launches:exchange',
    '/api/collaboration/projects/503/bim-lw/viewer-session/artifacts'
  ]);
  assert.deepEqual(JSON.parse(String(inits[1]?.body)), {
    launchCode: 'bimlaunch_opaque'
  });
  assert.equal(calls[1]?.includes('bimlaunch_opaque'), false);
  assert.equal(
    new Headers(inits[2]?.headers).get('X-Zhuoyu-BIM-Viewer-Session'),
    'bimsession_opaque'
  );
  assert.equal(calls[2]?.includes('bimsession_opaque'), false);
  assert.equal(
    bimLwV2ArtifactContentPath(workspace, 'bimart_opaque'),
    '/api/collaboration/projects/503/bim-lw/viewer-session/artifacts/bimart_opaque/content'
  );
});

test('restore posts to one project-scoped model action', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const fetcher: typeof fetch = async (input) => {
    capturedInput = input;
    return apiResponse({
      modelId: 301,
      modelName: 'B2 结构模型',
      sectionNodeId: 52,
      currentRevisionId: 1002,
      archived: false
    });
  };

  await restoreProjectModel(workspace, 301, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/models/301:restore'
  );
});

function apiResponse(data: unknown): Promise<Response> {
  return Promise.resolve(new Response(JSON.stringify({
    code: 'OK',
    message: 'success',
    data,
    traceId: 'trace-models',
    timestamp: '2026-07-20T00:00:00Z'
  }), { status: 200, headers: { 'Content-Type': 'application/json' } }));
}

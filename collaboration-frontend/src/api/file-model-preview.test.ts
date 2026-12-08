import assert from 'node:assert/strict';
import test from 'node:test';

import type { FileModelPreviewResult } from '@zhuoyu/platform-contracts';

import {
  openFileModelPreview,
  readFileModelPreviewStatus,
  retryFileModelPreview
} from './file-model-preview';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace: ActiveCollaborationWorkspace = {
  projectId: 503,
  projectName: '启航华居项目',
  roleCode: 'PROJECT_MANAGER',
  roleName: '项目负责人',
  targetPath: '/p/503/files',
  expiresAt: '2099-01-01T00:00:00Z'
};

test('opens one opaque IFC file through the frozen collaboration preview route', async () => {
  let input = '';
  let init: RequestInit | undefined;
  const fetcher: typeof fetch = async (requestedInput, requestedInit) => {
    input = String(requestedInput);
    init = requestedInit;
    return apiResponse(queuedResult('lfh_ifc/一层'));
  };

  const result = await openFileModelPreview(workspace, 'lfh_ifc/一层', fetcher);

  assert.equal(
    input,
    '/api/collaboration/projects/503/files-v2/files/lfh_ifc%2F%E4%B8%80%E5%B1%82:open-model-preview'
  );
  assert.equal(init?.method, 'POST');
  assert.equal(init?.credentials, 'include');
  assert.equal(init?.cache, 'no-store');
  assert.equal(result.state, 'QUEUED');
});

test('accepts a non-ready response with an explicitly null Viewer launch', async () => {
  const fetcher: typeof fetch = async () => apiResponse({
    ...queuedResult(),
    viewerLaunch: null
  } as unknown as FileModelPreviewResult);

  const result = await openFileModelPreview(workspace, 'lfh_ifc', fetcher);

  assert.equal(result.state, 'QUEUED');
  assert.equal(result.viewerLaunch, null);
});

test('reads status without using a write method', async () => {
  let input = '';
  let method = '';
  const fetcher: typeof fetch = async (requestedInput, requestedInit) => {
    input = String(requestedInput);
    method = requestedInit?.method ?? 'GET';
    return apiResponse(queuedResult());
  };

  await readFileModelPreviewStatus(workspace, 'lfh_ifc', fetcher);

  assert.equal(
    input,
    '/api/collaboration/projects/503/files-v2/files/lfh_ifc/model-preview-status'
  );
  assert.equal(method, 'GET');
});

test('retries only through the explicit retry route', async () => {
  let input = '';
  let method = '';
  const fetcher: typeof fetch = async (requestedInput, requestedInit) => {
    input = String(requestedInput);
    method = requestedInit?.method ?? 'GET';
    return apiResponse(queuedResult());
  };

  await retryFileModelPreview(workspace, 'lfh_ifc', fetcher);

  assert.equal(
    input,
    '/api/collaboration/projects/503/files-v2/files/lfh_ifc:retry-model-preview'
  );
  assert.equal(method, 'POST');
});

test('rejects a response for another opaque project or file', async () => {
  const fetcher: typeof fetch = async () => apiResponse({
    ...queuedResult(),
    fileId: 'lfh_other'
  });

  await assert.rejects(
    openFileModelPreview(workspace, 'lfh_ifc', fetcher),
    /目标资源不存在或已无权访问/
  );
});

test('rejects READY without a matching one-time Viewer launch', async () => {
  const fetcher: typeof fetch = async () => apiResponse({
    ...queuedResult(),
    state: 'READY',
    pollAfterMs: undefined,
    viewerLaunch: undefined
  });

  await assert.rejects(
    openFileModelPreview(workspace, 'lfh_ifc', fetcher),
    /模型预览响应无效/
  );
});

test('an explicit retry carries the selected source revision and the failed job identity', async () => {
  let url = '';
  const fetcher: typeof fetch = async (input) => {
    url = String(input);
    return apiResponse(queuedResult());
  };
  await retryFileModelPreview(workspace, 'lfh_ifc', fetcher, 'lfr_current', 'bmj_job');
  const params = new URL(url, 'https://collab.example').searchParams;
  assert.equal(params.get('expectedSourceRevisionId'), 'lfr_current');
  assert.equal(params.get('expectedJobId'), 'bmj_job');
});

function queuedResult(fileId = 'lfh_ifc'): FileModelPreviewResult {
  return {
    projectId: '503',
    fileId,
    sourceRevisionId: 'lfr_current',
    state: 'QUEUED',
    allowedActions: ['VIEW_MODEL', 'SUBMIT_LIGHTWEIGHT'],
    modelId: 'bmm_model',
    revisionId: 'bmr_revision',
    jobId: 'bmj_job',
    pollAfterMs: 2000
  };
}

function apiResponse(data: FileModelPreviewResult): Response {
  return new Response(JSON.stringify({ code: 'OK', message: 'ok', data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' }
  });
}

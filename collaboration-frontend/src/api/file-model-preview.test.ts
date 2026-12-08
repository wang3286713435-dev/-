import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import test from 'node:test';

import type { FileModelPreviewResult, ViewerLaunch } from '@zhuoyu/platform-contracts';

import {
  issueReadyFileModelViewerLaunch,
  openFileModelPreview,
  prioritizeFileModelPreview,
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

test('a selected file revision is sent as an encoded query and never as a JSON body', async () => {
  const expectedSourceRevisionId = 'lrv_test+version/1';
  let input = '';
  let init: RequestInit | undefined;
  const fetcher: typeof fetch = async (requestedInput, requestedInit) => {
    input = String(requestedInput);
    init = requestedInit;
    return apiResponse({ ...queuedResult(), sourceRevisionId: expectedSourceRevisionId });
  };
  await openFileModelPreview(workspace, 'lfh_ifc', fetcher, { expectedSourceRevisionId });
  assert.equal(input, '/api/collaboration/projects/503/files-v2/files/lfh_ifc:open-model-preview?expectedSourceRevisionId=lrv_test%2Bversion%2F1');
  assert.equal(init?.method, 'POST');
  assert.equal(init?.body, undefined);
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

test('accepts a truthful worker-unavailable state without pretending to poll', async () => {
  const fetcher: typeof fetch = async () => apiResponse({
    ...queuedResult(),
    state: 'WORKER_UNAVAILABLE',
    pollAfterMs: null
  } as unknown as FileModelPreviewResult);

  const result = await openFileModelPreview(workspace, 'lfh_ifc', fetcher);

  assert.equal(result.state, 'WORKER_UNAVAILABLE');
  assert.equal(result.viewerLaunch, undefined);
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

test('accepts READY from read-only status without a one-time Viewer launch', async () => {
  for (const viewerLaunch of [undefined, null]) {
    const fetcher: typeof fetch = async () => apiResponse({
      ...queuedResult(),
      state: 'READY',
      pollAfterMs: undefined,
      viewerLaunch
    } as unknown as FileModelPreviewResult);

    const result = await readFileModelPreviewStatus(workspace, 'lfh_ifc', fetcher);

    assert.equal(result.state, 'READY');
    assert.equal(result.viewerLaunch, viewerLaunch);
  }
});

test('issues a Viewer-only launch for the fixed READY model and verifies its numeric echoes', async () => {
  const opaque = (kind: string, id: string) => createHash('sha256').update(`${kind}:${id}`).digest('hex');
  const modelId = `bmm_${opaque('model', '301')}`;
  const revisionId = `bmr_${opaque('revision', '1002')}`;
  const target = await readFileModelPreviewStatus(workspace, 'lfh_ifc', async () => apiResponse({
    ...queuedResult(), state: 'READY', modelId, revisionId
  }));
  const issued = { ...validLaunch(), modelId: '301', revisionId: '1002' };
  let calls = 0;
  const received = await issueReadyFileModelViewerLaunch(workspace, target, async (input, init) => {
    calls += 1;
    assert.equal(String(input), `/api/collaboration/projects/503/bim-lw/models/${modelId}/revisions/${revisionId}/viewer-launches`);
    assert.equal(init?.method, 'POST');
    return new Response(JSON.stringify({ code: 'OK', message: 'ok', data: issued }), {
      status: 200, headers: { 'Content-Type': 'application/json' }
    });
  });
  assert.equal(calls, 1);
  assert.deepEqual(received, issued);
});

test('rejects an otherwise valid Viewer launch for the wrong fixed revision', async () => {
  const target = await readFileModelPreviewStatus(workspace, 'lfh_ifc', async () => apiResponse({
    ...queuedResult(), state: 'READY', modelId: '301', revisionId: '1002'
  }));
  const fetcher: typeof fetch = async () => new Response(JSON.stringify({
    code: 'OK', message: 'ok', data: { ...validLaunch(), modelId: '301', revisionId: '1003' }
  }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  await assert.rejects(issueReadyFileModelViewerLaunch(workspace, target, fetcher), {
    code: 'COLLAB_RESPONSE_INVALID'
  });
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

test('a retry conflict sends both pins exactly once and preserves the original 409 error', async () => {
  const requests: string[] = [];
  const expectedSourceRevisionId = 'lrh_selected';
  const expectedJobId = 'bmj_failed';
  const fetcher: typeof fetch = async (input, options) => {
    assert.equal(options?.method, 'POST');
    assert.equal(options?.body, undefined);
    requests.push(String(input));
    return new Response(JSON.stringify({ code: 'BIM_LW_RETRY_NOT_AVAILABLE', message: '原任务已变化' }), {
      status: 409, headers: { 'Content-Type': 'application/json' },
    });
  };
  await assert.rejects(retryFileModelPreview(workspace, 'lfh_ifc', fetcher, { expectedSourceRevisionId, expectedJobId }), {
    code: 'BIM_LW_RETRY_NOT_AVAILABLE', status: 409, message: '原任务已变化',
  });
  assert.deepEqual(requests, ['/api/collaboration/projects/503/files-v2/files/lfh_ifc:retry-model-preview?expectedSourceRevisionId=lrh_selected&expectedJobId=bmj_failed']);
});

test('accepts READY without a launch when an explicit retry observes a completed file', async () => {
  const fetcher: typeof fetch = async () => apiResponse({
    ...queuedResult(),
    state: 'READY',
    pollAfterMs: undefined,
    viewerLaunch: null
  } as unknown as FileModelPreviewResult);

  const result = await retryFileModelPreview(workspace, 'lfh_ifc', fetcher);

  assert.equal(result.state, 'READY');
  assert.equal(result.viewerLaunch, null);
});

test('promotes one queued IFC only through the dedicated priority route', async () => {
  let input = '';
  let init: RequestInit | undefined;
  const fetcher: typeof fetch = async (requestedInput, requestedInit) => {
    input = String(requestedInput);
    init = requestedInit;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'ok',
      data: {
        preview: queuedResult(),
        priorityClass: 'MANUAL_HIGH',
        promoted: true
      }
    }), {
      status: 200,
      headers: { 'Content-Type': 'application/json' }
    });
  };

  const result = await prioritizeFileModelPreview(
    workspace,
    'lfh_ifc',
    'priority-503-lfh_ifc',
    fetcher
  );

  assert.equal(
    input,
    '/api/collaboration/projects/503/files-v2/files/lfh_ifc:prioritize-model-preview'
  );
  assert.equal(init?.method, 'POST');
  assert.equal(
    new Headers(init?.headers).get('Idempotency-Key'),
    'priority-503-lfh_ifc'
  );
  assert.equal(result.priorityClass, 'MANUAL_HIGH');
  assert.equal(result.promoted, true);
});

test('keeps the launch requirement when priority delegates to an already-ready open', async () => {
  const fetcher: typeof fetch = async () => new Response(JSON.stringify({
    code: 'OK',
    message: 'ok',
    data: {
      preview: { ...queuedResult(), state: 'READY', pollAfterMs: undefined, viewerLaunch: null },
      priorityClass: 'MANUAL_HIGH',
      promoted: false
    }
  }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' }
  });

  await assert.rejects(
    prioritizeFileModelPreview(workspace, 'lfh_ifc', 'priority-503-lfh_ifc', fetcher),
    { code: 'COLLAB_RESPONSE_INVALID' }
  );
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

test('opens READY only when the supplied launch is bound to the same project, model and revision', async () => {
  const ready = { ...queuedResult(), state: 'READY', pollAfterMs: undefined } as const;
  const viewerLaunch = validLaunch();
  const result = await openFileModelPreview(workspace, 'lfh_ifc', async () => apiResponse({
    ...ready,
    viewerLaunch
  }));
  assert.deepEqual(result.viewerLaunch, viewerLaunch);

  for (const mismatch of [{ projectId: '504' }, { modelId: 'bmm_other' }, { revisionId: 'bmr_other' }]) {
    const fetcher: typeof fetch = async () => apiResponse({
      ...ready,
      viewerLaunch: { ...viewerLaunch, ...mismatch }
    });

    await assert.rejects(openFileModelPreview(workspace, 'lfh_ifc', fetcher), {
      code: 'COLLAB_RESPONSE_INVALID'
    });
  }
});

test('rejects malformed supplied launch capabilities even on READY status', async () => {
  for (const allowedActions of ['VIEW_MODEL', null, ['VIEW_MODEL', 'UNRECOGNIZED']]) {
    const fetcher: typeof fetch = async () => apiResponse({
      ...queuedResult(),
      state: 'READY',
      pollAfterMs: undefined,
      viewerLaunch: { ...validLaunch(), allowedActions }
    } as unknown as FileModelPreviewResult);

    await assert.rejects(
      readFileModelPreviewStatus(workspace, 'lfh_ifc', fetcher),
      { code: 'COLLAB_RESPONSE_INVALID' }
    );
  }
});

test('requires concrete READY model and revision IDs and actual launch string fields', async () => {
  for (const overrides of [
    { modelId: 1 },
    { revisionId: '   ' },
    { viewerLaunch: { ...validLaunch(), launchCode: true } },
    { viewerLaunch: { ...validLaunch(), artifactSetDigest: { value: 'digest' } } },
    { viewerLaunch: { ...validLaunch(), expiresAt: 2099 } }
  ]) {
    const fetcher: typeof fetch = async () => apiResponse({
      ...queuedResult(),
      state: 'READY',
      pollAfterMs: undefined,
      ...overrides
    } as unknown as FileModelPreviewResult);

    await assert.rejects(
      readFileModelPreviewStatus(workspace, 'lfh_ifc', fetcher),
      { code: 'COLLAB_RESPONSE_INVALID' }
    );
  }
});

function validLaunch(): ViewerLaunch {
  return {
    launchCode: 'bimlaunch_once',
    projectId: '503',
    modelId: 'bmm_model',
    revisionId: 'bmr_revision',
    artifactSetDigest: 'a'.repeat(64),
    expiresAt: '2099-01-01T00:00:00Z',
    allowedActions: ['VIEW_MODEL']
  };
}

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

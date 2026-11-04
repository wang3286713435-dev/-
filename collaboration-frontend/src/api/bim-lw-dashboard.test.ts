import assert from 'node:assert/strict';
import test from 'node:test';

import type { ProjectBimLwDashboard } from '@zhuoyu/platform-contracts';

import { readProjectBimLwDashboard } from './bim-lw-dashboard';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace: ActiveCollaborationWorkspace = {
  projectId: 505,
  projectName: '启航华居项目',
  roleCode: 'PROJECT_MANAGER',
  roleName: '项目负责人',
  targetPath: '/p/505/models',
  expiresAt: '2099-01-01T00:00:00Z'
};

test('reads one project dashboard page through the frozen opaque cursor route', async () => {
  let input = '';
  let init: RequestInit | undefined;
  const fetcher: typeof fetch = async (requestedInput, requestedInit) => {
    input = String(requestedInput);
    init = requestedInit;
    return apiResponse(page());
  };

  const result = await readProjectBimLwDashboard(
    workspace,
    { cursor: 'blw_cursor/下一页', pageSize: 50 },
    fetcher
  );

  assert.equal(
    input,
    '/api/collaboration/projects/505/bim-lw/dashboard?cursor=blw_cursor%2F%E4%B8%8B%E4%B8%80%E9%A1%B5&pageSize=50'
  );
  assert.equal(init?.method, 'GET');
  assert.equal(init?.credentials, 'include');
  assert.equal(result.projectId, '505');
  assert.equal(result.nextCursor, null);
});

test('rejects cross-project, malformed pagination and unknown action responses', async () => {
  for (const invalid of [
    { ...page(), projectId: '503' },
    { ...page(), hasMore: true, nextCursor: undefined },
    {
      ...page(),
      items: [{ ...page().items[0]!, allowedActions: ['DELETE_MODEL'] }]
    }
  ]) {
    const fetcher: typeof fetch = async () => apiResponse(
      invalid as unknown as ProjectBimLwDashboard
    );
    await assert.rejects(
      readProjectBimLwDashboard(workspace, { cursor: null, pageSize: 50 }, fetcher),
      /轻量化面板响应无效|目标资源不存在或已无权访问/
    );
  }
});

test('rejects invalid page sizes before issuing a request', async () => {
  let calls = 0;
  const fetcher: typeof fetch = async () => {
    calls += 1;
    return apiResponse(page());
  };

  await assert.rejects(
    readProjectBimLwDashboard(workspace, { cursor: null, pageSize: 0 }, fetcher),
    /轻量化面板查询参数无效/
  );
  assert.equal(calls, 0);
});

test('preserves nullable progress counters as unknown rather than zero or completed', async () => {
  const nullableCounters = [
    { completedUnits: null, totalUnits: null, loadedBytes: null, totalBytes: null },
    { completedUnits: 7, totalUnits: null, loadedBytes: 50, totalBytes: null },
    { completedUnits: null, totalUnits: 10, loadedBytes: null, totalBytes: 100 }
  ];
  for (const counters of nullableCounters) {
    const response = page();
    response.items[0] = { ...response.items[0]!, state: 'RUNNING', ...counters };
    const result = await readProjectBimLwDashboard(
      workspace,
      { cursor: null, pageSize: 50 },
      async () => apiResponse(response)
    );
    for (const [key, value] of Object.entries(counters)) {
      assert.equal(result.items[0]![key as keyof typeof counters], value);
    }
    assert.equal(result.items[0]!.state, 'RUNNING');
    assert.equal(result.items[0]!.progressBasisPoints, undefined);
  }
});

test('accepts nullable optional model metadata without inventing values', async () => {
  const response = page();
  const unknownFields = {
    sourceRevisionId: null,
    sourceChecksum: null,
    modelId: null,
    revisionId: null,
    jobId: null,
    phase: null,
    progressBasisPoints: null,
    progressUpdatedAt: null,
    progressStaleAfterMs: null,
    failureCode: null,
    failureSummary: null
  };
  response.items[0] = { ...response.items[0]!, ...unknownFields };
  const result = await readProjectBimLwDashboard(
    workspace,
    { cursor: null, pageSize: 50 },
    async () => apiResponse(response)
  );
  for (const key of Object.keys(unknownFields) as Array<keyof typeof unknownFields>) {
    assert.equal(result.items[0]![key], null);
  }
});

test('still rejects invalid known progress values and required fields', async () => {
  for (const fields of [
    { completedUnits: 11, totalUnits: 10 },
    { loadedBytes: 101, totalBytes: 100 },
    { completedUnits: -1, totalUnits: null },
    { loadedBytes: '50', totalBytes: null },
    { totalUnits: 0 },
    { totalBytes: 0 },
    { progressBasisPoints: 10_001 },
    { progressUpdatedAt: 'invalid-time' },
    { phase: '' },
    { fileId: null },
    { sourceSizeBytes: null },
    { allowedActions: null }
  ]) {
    const invalid = {
      ...page(),
      items: [{ ...page().items[0]!, ...fields }]
    } as unknown as ProjectBimLwDashboard;
    await assert.rejects(
      readProjectBimLwDashboard(
        workspace,
        { cursor: null, pageSize: 50 },
        async () => apiResponse(invalid)
      ),
      /轻量化面板响应无效/
    );
  }
});

function page(): ProjectBimLwDashboard {
  return {
    projectId: '505',
    summary: {
      ifcTotal: 1,
      rvtTotal: 0,
      ready: 0,
      queued: 0,
      running: 0,
      failed: 0,
      notLightweighted: 1,
      sourceNotReady: 0
    },
    automation: {
      safetyEnabled: false,
      globalEnabled: false,
      projectEnabled: false,
      effectiveEnabled: false,
      globalRowVersion: 0,
      projectRowVersion: 0,
      modifiableScopes: []
    },
    workers: [],
    queue: {
      manualHighWaiting: 0,
      autoNormalWaiting: 0,
      nextManualQueuedAt: null,
      nextAutoQueuedAt: null
    },
    items: [{
      fileId: 'lfh_ifc',
      fileName: '机电模型.ifc',
      sourceFormat: 'IFC',
      sourceSizeBytes: 1024,
      state: 'NOT_LIGHTWEIGHTED',
      allowedActions: ['SUBMIT_LIGHTWEIGHT']
    }],
    hasMore: false
  };
}

function apiResponse(data: ProjectBimLwDashboard): Response {
  return new Response(JSON.stringify({ code: 'OK', message: 'ok', data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' }
  });
}

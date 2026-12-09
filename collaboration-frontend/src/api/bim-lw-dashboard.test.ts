import assert from 'node:assert/strict';
import test from 'node:test';

import type { ProjectBimLwDashboard } from '@zhuoyu/platform-contracts';

import {
  readProjectBimLwDashboard,
  updateProjectBimLwAutomationPolicy
} from './bim-lw-dashboard';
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

test('normalizes nullable optional dashboard fields returned by the backend', async () => {
  const backendItem = {
    ...page().items[0],
    sourceRevisionId: null,
    sourceChecksum: null,
    modelId: null,
    revisionId: null,
    jobId: null,
    phase: null,
    progressBasisPoints: null,
    completedUnits: null,
    totalUnits: null,
    loadedBytes: null,
    totalBytes: null,
    progressUpdatedAt: null,
    progressStaleAfterMs: null,
    failureCode: null,
    failureSummary: null
  } as unknown as ProjectBimLwDashboard['items'][number];
  const backendPage: ProjectBimLwDashboard = {
    ...page(),
    items: [backendItem]
  };

  const result = await readProjectBimLwDashboard(
    workspace,
    { cursor: null, pageSize: 50 },
    async () => apiResponse(backendPage)
  );

  assert.deepEqual(result.items[0], page().items[0]);
});

test('keeps only the normalized Mac capability on a matching project response', async () => {
  const backendPage = {
    ...page(),
    executionCapability: { route: 'MAC_OCI', availability: 'BUSY', maxConcurrent: 1, internalHandle: 'unpublished' }
  };
  const result = await readProjectBimLwDashboard(
    workspace,
    { cursor: null, pageSize: 50 },
    async () => apiResponse(backendPage)
  );

  assert.deepEqual(result.executionCapability, { route: 'MAC_OCI', availability: 'BUSY', maxConcurrent: 1 });
  assert.deepEqual(result.workers, backendPage.workers);
  assert.deepEqual(result.items, backendPage.items);
});

test('preserves the explicit project Mac route even when its execution health cannot be confirmed', async () => {
  const healthyLooking = { route: 'MAC_OCI', maxConcurrent: 1, canSubmit: true };
  for (const capability of [healthyLooking, { ...healthyLooking, availability: 'NEW_SERVER_VALUE' }]) {
    const backendPage = { ...page(), executionCapability: capability };
    const result = await readProjectBimLwDashboard(
      workspace, { cursor: null, pageSize: 50 }, async () => apiResponse(backendPage as unknown as ProjectBimLwDashboard)
    );
    assert.deepEqual(result.executionCapability, { route: 'MAC_OCI', availability: 'UNKNOWN', maxConcurrent: null });
    assert.deepEqual(result.items, backendPage.items);
  }
});

test('preserves legacy behavior for absent, null and unknown routes without accepting a cross-project route', async () => {
  for (const fields of [
    {},
    { executionCapability: null },
    { executionCapability: { route: 'WINDOWS_ONE_STOP', availability: 'AVAILABLE', maxConcurrent: 1 } }
  ]) {
    const backendPage = { ...page(), ...fields };
    const result = await readProjectBimLwDashboard(
      workspace, { cursor: null, pageSize: 50 }, async () => apiResponse(backendPage)
    );
    assert.equal(result.executionCapability, null);
    assert.equal(result.workers[0]?.nodeHandle, 'bwn_windows_01');
  }
  await assert.rejects(
    readProjectBimLwDashboard(workspace, { cursor: null, pageSize: 50 }, async () => {
      const crossProjectPage = {
        ...page(), projectId: '503', executionCapability: { route: 'MAC_OCI', availability: 'AVAILABLE', maxConcurrent: 1 }
      };
      return apiResponse(crossProjectPage);
    }),
    /目标资源不存在或已无权访问/
  );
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

test('rejects an unknown worker state from the automation dashboard', async () => {
  const invalid = {
    ...page(),
    workers: [{
      ...page().workers[0]!,
      status: 'BUSY'
    }]
  } as unknown as ProjectBimLwDashboard;

  await assert.rejects(
    readProjectBimLwDashboard(
      workspace,
      { cursor: null, pageSize: 50 },
      async () => apiResponse(invalid)
    ),
    /轻量化面板响应无效/
  );
});

test('rejects a worker record without its required heartbeat timestamp', async () => {
  const worker = { ...page().workers[0] } as Partial<
    ProjectBimLwDashboard['workers'][number]
  >;
  delete worker.lastHeartbeatAt;
  const invalid = {
    ...page(),
    workers: [worker]
  } as unknown as ProjectBimLwDashboard;

  await assert.rejects(
    readProjectBimLwDashboard(
      workspace,
      { cursor: null, pageSize: 50 },
      async () => apiResponse(invalid)
    ),
    /轻量化面板响应无效/
  );
});

test('rejects duplicate positive queue positions', async () => {
  const queued = {
    ...page().items[0]!,
    state: 'QUEUED' as const,
    allowedActions: [],
    queuePosition: 1,
    priorityClass: 'AUTO_NORMAL' as const,
    requestOrigin: 'AUTO' as const,
    firstQueuedAt: '2099-01-01T00:00:00Z',
    queuedForSeconds: 10
  };
  const invalid: ProjectBimLwDashboard = {
    ...page(),
    summary: {
      ...page().summary,
      queued: 2,
      notLightweighted: 0
    },
    items: [queued, { ...queued, fileId: 'lfh_ifc_2' }]
  };

  await assert.rejects(
    readProjectBimLwDashboard(
      workspace,
      { cursor: null, pageSize: 50 },
      async () => apiResponse(invalid)
    ),
    /轻量化面板响应无效/
  );
});

test('rejects queue counts without matching oldest queued timestamps', async () => {
  const invalid: ProjectBimLwDashboard = {
    ...page(),
    queue: {
      ...page().queue,
      manualHighWaiting: 1,
      nextManualQueuedAt: null
    }
  };

  await assert.rejects(
    readProjectBimLwDashboard(
      workspace,
      { cursor: null, pageSize: 50 },
      async () => apiResponse(invalid)
    ),
    /轻量化面板响应无效/
  );
});

test('rejects a malformed project automation policy', async () => {
  const invalid = {
    ...page(),
    automation: {
      ...page().automation,
      projectRowVersion: -1
    }
  } as ProjectBimLwDashboard;

  await assert.rejects(
    readProjectBimLwDashboard(
      workspace,
      { cursor: null, pageSize: 50 },
      async () => apiResponse(invalid)
    ),
    /轻量化面板响应无效/
  );
});

test('rejects a queued row that invents conversion progress', async () => {
  const invalid: ProjectBimLwDashboard = {
    ...page(),
    items: [{
      ...page().items[0]!,
      state: 'QUEUED',
      allowedActions: [],
      queuePosition: 1,
      priorityClass: 'AUTO_NORMAL',
      requestOrigin: 'AUTO',
      progressBasisPoints: 4_000
    }]
  };

  await assert.rejects(
    readProjectBimLwDashboard(
      workspace,
      { cursor: null, pageSize: 50 },
      async () => apiResponse(invalid)
    ),
    /轻量化面板响应无效/
  );
});

test('updates only the current project policy with its exact row version', async () => {
  let input = '';
  let init: RequestInit | undefined;
  const fetcher: typeof fetch = async (requestedInput, requestedInit) => {
    input = String(requestedInput);
    init = requestedInit;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'ok',
      data: {
        ...page().automation,
        projectEnabled: true,
        effectiveEnabled: true,
        projectRowVersion: 3
      }
    }), {
      status: 200,
      headers: { 'Content-Type': 'application/json' }
    });
  };

  const result = await updateProjectBimLwAutomationPolicy(
    workspace,
    {
      enabled: true,
      expectedRowVersion: 2,
      reason: '项目负责人启用自动轻量化',
      idempotencyKey: 'policy-505-v2'
    },
    fetcher
  );

  assert.equal(input, '/api/collaboration/projects/505/bim-lw/automation-policy');
  assert.equal(init?.method, 'PATCH');
  assert.equal(new Headers(init?.headers).get('Idempotency-Key'), 'policy-505-v2');
  assert.deepEqual(JSON.parse(String(init?.body)), {
    enabled: true,
    expectedRowVersion: 2,
    reason: '项目负责人启用自动轻量化'
  });
  assert.equal(result.projectRowVersion, 3);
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
    items: [{
      fileId: 'lfh_ifc',
      fileName: '机电模型.ifc',
      sourceFormat: 'IFC',
      sourceSizeBytes: 1024,
      state: 'NOT_LIGHTWEIGHTED',
      allowedActions: ['SUBMIT_LIGHTWEIGHT']
    }],
    automation: {
      safetyEnabled: true,
      globalEnabled: true,
      projectEnabled: false,
      effectiveEnabled: false,
      globalRowVersion: 4,
      projectRowVersion: 2,
      modifiableScopes: ['PROJECT']
    },
    workers: [{
      nodeHandle: 'bwn_windows_01',
      displayName: 'Windows BIM 工作站',
      status: 'PAUSED',
      sourceFormats: ['IFC'],
      lastHeartbeatAt: '2099-01-01T00:00:00Z',
      maxConcurrency: 1,
      activeAttempts: 0,
      currentAttemptHandle: null
    }],
    queue: {
      manualHighWaiting: 0,
      autoNormalWaiting: 0,
      nextManualQueuedAt: null,
      nextAutoQueuedAt: null
    },
    hasMore: false
  };
}

function apiResponse(data: ProjectBimLwDashboard): Response {
  return new Response(JSON.stringify({ code: 'OK', message: 'ok', data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' }
  });
}

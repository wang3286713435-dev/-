import assert from 'node:assert/strict';
import test from 'node:test';

import { effectScope, nextTick, ref } from 'vue';

import { useProjectWorkspace } from './useProjectWorkspace';
import { ApiError } from '@/lib/api';
import { saveProjectSession } from '@/lib/session';
import { createProjectWorkspaceLifecycleStore } from '@/stores/useProjectWorkspaceLifecycleStore';
import { advanceCollaborationAuthEpoch } from '@/lib/collaboration-auth-epoch';
import type {
  CollaborationProjectContext,
  CollaborationProjectSession
} from '@/types/collaboration';

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((accept, decline) => {
    resolve = accept;
    reject = decline;
  });
  return { promise, resolve, reject };
}

function createStorage() {
  const values = new Map<string, string>();
  return {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key)
  };
}

function session(projectId: number): CollaborationProjectSession {
  return {
    projectId,
    projectName: `项目 ${projectId}`,
    roleCode: 'PARTICIPANT',
    roleName: '项目员工',
    targetPath: `/p/${projectId}/overview`,
    expiresAt: '2099-07-20T00:00:00Z'
  };
}

function context(projectId: number): CollaborationProjectContext {
  return {
    projectId,
    projectCode: `P-${projectId}`,
    projectName: `项目 ${projectId}`,
    roleCode: 'PARTICIPANT',
    roleName: '项目员工',
    permissions: ['FILE:VIEW'],
    readyModels: [],
    expiresAt: '2099-07-20T00:00:00Z'
  };
}

async function flushWorkspace(): Promise<void> {
  await Promise.resolve();
  await nextTick();
  await Promise.resolve();
}

test('a direct project URL restores from the server even without a local workspace cache', async () => {
  const storage = createStorage();
  const requestedProjects: number[] = [];
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage,
    fetchContext: async (projectId) => {
      requestedProjects.push(projectId);
      return context(projectId);
    }
  }));
  assert.ok(workspace);

  await flushWorkspace();

  assert.deepEqual(requestedProjects, [503]);
  assert.equal(workspace.pageState.value, 'ready');
  assert.equal(workspace.context.value?.projectId, 503);
  assert.deepEqual(workspace.workspaceSession.value, session(503));
  assert.doesNotMatch(
    String(storage.getItem('zhuoyu:collaboration:workspace:active')),
    /token|csrf|sid/i
  );
  scope.stop();
});

test('a public workspace cache never replaces server authorization', async () => {
  const storage = createStorage();
  saveProjectSession(storage, session(503));
  let requests = 0;
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage,
    fetchContext: async (projectId) => {
      requests += 1;
      return context(projectId);
    }
  }));
  assert.ok(workspace);

  await flushWorkspace();

  assert.equal(requests, 1);
  assert.equal(workspace.pageState.value, 'ready');
  scope.stop();
});

test('workspace reloads from the explicit route project when projectId changes', async () => {
  const projectParam = ref<string | undefined>('503');
  const storage = createStorage();
  const requestedProjects: number[] = [];
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: projectParam,
    storage,
    fetchContext: async (projectId) => {
      requestedProjects.push(projectId);
      return context(projectId);
    }
  }));
  assert.ok(workspace);

  await flushWorkspace();
  projectParam.value = '504';
  await flushWorkspace();

  assert.deepEqual(requestedProjects, [503, 504]);
  assert.equal(workspace.projectId.value, 504);
  assert.equal(workspace.workspaceSession.value?.projectId, 504);
  assert.equal(workspace.context.value?.projectId, 504);
  scope.stop();
});

test('workspace expires and clears public cache when the response project mismatches the route', async () => {
  const storage = createStorage();
  saveProjectSession(storage, session(503));
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage,
    fetchContext: async () => context(504)
  }));
  assert.ok(workspace);

  await flushWorkspace();

  assert.equal(workspace.pageState.value, 'expired');
  assert.equal(workspace.context.value, null);
  assert.equal(workspace.workspaceSession.value, null);
  assert.equal(storage.getItem('zhuoyu:collaboration:workspace:active'), null);
  scope.stop();
});

for (const code of [
  'COLLAB_SESSION_STALE',
  'COLLAB_SESSION_EXPIRED',
  'COLLABORATION_LOBBY_SESSION_INVALID',
  'COLLABORATION_WEB_SESSION_INVALID'
]) {
  test(`${code} clears public workspace metadata after server rejection`, async () => {
    const storage = createStorage();
    saveProjectSession(storage, session(503));
    const scope = effectScope();
    const workspace = scope.run(() => useProjectWorkspace({
      projectId: ref('503'),
      storage,
      enterProject: async () => { throw new ApiError(code, '服务端会话已失效'); },
      fetchContext: async () => {
        throw new ApiError(code, '服务端会话已失效');
      }
    }));
    assert.ok(workspace);

    for (let index = 0; index < 4; index += 1) await flushWorkspace();

    assert.equal(workspace.pageState.value, 'expired');
    assert.equal(workspace.workspaceSession.value, null);
    assert.equal(storage.getItem('zhuoyu:collaboration:workspace:active'), null);
    scope.stop();
  });
}

test('a stale error from an older project request cannot expire the newer project workspace', async () => {
  const projectParam = ref('503');
  const storage = createStorage();
  const first = deferred<CollaborationProjectContext>();
  const second = deferred<CollaborationProjectContext>();
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: projectParam,
    storage,
    fetchContext: (projectId) => projectId === 503 ? first.promise : second.promise
  }));
  assert.ok(workspace);
  await flushWorkspace();

  projectParam.value = '504';
  await flushWorkspace();
  second.resolve(context(504));
  await flushWorkspace();
  first.reject(new ApiError('COLLAB_SESSION_STALE', '旧项目权限已变化'));
  await flushWorkspace();

  assert.equal(workspace.pageState.value, 'ready');
  assert.equal(workspace.context.value?.projectId, 504);
  assert.equal(workspace.workspaceSession.value?.projectId, 504);
  assert.notEqual(storage.getItem('zhuoyu:collaboration:workspace:active'), null);
  scope.stop();
});

test('an older successful response cannot overwrite the newer route project context', async () => {
  const projectParam = ref('503');
  const storage = createStorage();
  const first = deferred<CollaborationProjectContext>();
  const second = deferred<CollaborationProjectContext>();
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: projectParam,
    storage,
    fetchContext: (projectId) => projectId === 503 ? first.promise : second.promise
  }));
  assert.ok(workspace);
  await flushWorkspace();

  projectParam.value = '504';
  await flushWorkspace();
  second.resolve(context(504));
  await flushWorkspace();
  first.resolve(context(503));
  await flushWorkspace();

  assert.equal(workspace.pageState.value, 'ready');
  assert.equal(workspace.projectId.value, 504);
  assert.equal(workspace.context.value?.projectId, 504);
  assert.equal(workspace.workspaceSession.value?.projectId, 504);
  scope.stop();
});

test('a disposed workspace request cannot mutate public cache used by the next page', async () => {
  const storage = createStorage();
  const pending = deferred<CollaborationProjectContext>();
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage,
    fetchContext: () => pending.promise
  }));
  assert.ok(workspace);
  await flushWorkspace();

  scope.stop();
  saveProjectSession(storage, session(504));
  pending.reject(new ApiError('COLLAB_SESSION_STALE', '已卸载页面的旧请求'));
  await flushWorkspace();

  const stored = JSON.parse(String(
    storage.getItem('zhuoyu:collaboration:workspace:active')
  )) as { projectId: number };
  assert.equal(stored.projectId, 504);
});

test('ready workspace publishes public lifecycle and clears it on project change and disposal', async () => {
  const projectParam = ref('503');
  const lifecycleStore = createProjectWorkspaceLifecycleStore();
  const nextProject = deferred<CollaborationProjectContext>();
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: projectParam,
    storage: createStorage(),
    lifecycleStore,
    fetchContext: async (projectId) => projectId === 504
      ? nextProject.promise
      : {
        ...context(projectId),
        permissions: ['COLLAB:ENTER:PROJECT', 'CHAT:VIEW:PROJECT']
      }
  }));
  assert.ok(workspace);
  await flushWorkspace();
  assert.equal(lifecycleStore.active.value?.projectId, 503);
  assert.deepEqual(
    lifecycleStore.active.value?.permissions,
    ['COLLAB:ENTER:PROJECT', 'CHAT:VIEW:PROJECT']
  );

  projectParam.value = '504';
  await nextTick();
  assert.equal(lifecycleStore.active.value, null);
  nextProject.resolve({
    ...context(504),
    permissions: ['COLLAB:ENTER:PROJECT', 'CHAT:VIEW:PROJECT']
  });
  await flushWorkspace();
  assert.equal(
    (lifecycleStore.active.value as { projectId: number } | null)?.projectId,
    504
  );

  scope.stop();
  assert.equal(lifecycleStore.active.value, null);
});

test('a same-scope renewal keeps the original workspace reference ready', async () => {
  let contextCalls = 0;
  let enterCalls = 0;
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage: createStorage(),
    enterProject: async () => {
      enterCalls += 1;
      return { ...session(503), expiresAt: '2099-07-20T00:30:00Z' };
    },
    fetchContext: async () => {
      contextCalls += 1;
      return { ...context(503), expiresAt: contextCalls === 1
        ? '2099-07-20T00:00:00Z' : '2099-07-20T00:30:00Z' };
    }
  }));
  assert.ok(workspace);
  await flushWorkspace();
  const original = workspace.workspaceSession.value;

  assert.equal(await workspace.renewWorkspace(), true);

  assert.strictEqual(workspace.workspaceSession.value, original);
  assert.equal(workspace.pageState.value, 'ready');
  assert.equal(workspace.workspaceSession.value?.expiresAt, '2099-07-20T00:30:00Z');
  assert.equal(enterCalls, 1);
  assert.equal(contextCalls, 2);
  scope.stop();
});

test('renewal waits for an in-flight operation and blocks later operations behind one revalidation', async () => {
  const firstOperation = deferred<void>();
  const entered = deferred<CollaborationProjectSession>();
  const calls: string[] = [];
  let contextCalls = 0;
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(),
    enterProject: async () => { calls.push('enter'); return entered.promise; },
    fetchContext: async () => ({ ...context(503), expiresAt: ++contextCalls === 1
      ? '2099-07-20T00:00:00Z' : '2099-07-20T00:30:00Z' })
  }));
  assert.ok(workspace);
  await flushWorkspace();
  const first = workspace.withWorkspaceOperation(async () => {
    calls.push('part-1');
    await firstOperation.promise;
    calls.push('part-1-done');
  });
  await flushWorkspace();
  const renewalA = workspace.renewWorkspace();
  const renewalB = workspace.renewWorkspace();
  const next = workspace.withWorkspaceOperation(async () => { calls.push('part-2'); });
  await flushWorkspace();
  assert.deepEqual(calls, ['part-1']);
  assert.equal(workspace.renewing.value, true);

  firstOperation.resolve();
  await first;
  await flushWorkspace();
  assert.deepEqual(calls, ['part-1', 'part-1-done', 'enter']);
  entered.resolve({ ...session(503), expiresAt: '2099-07-20T00:30:00Z' });
  assert.deepEqual(await Promise.all([renewalA, renewalB]), [true, true]);
  await next;
  assert.deepEqual(calls, ['part-1', 'part-1-done', 'enter', 'part-2']);
  scope.stop();
});

test('a renewed permission change expires the workspace and blocks queued writes', async () => {
  let contextCalls = 0;
  let writes = 0;
  const lifecycleStore = createProjectWorkspaceLifecycleStore();
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(), lifecycleStore,
    enterProject: async () => ({ ...session(503), expiresAt: '2099-07-20T00:30:00Z' }),
    fetchContext: async () => ++contextCalls === 1 ? context(503) : {
      ...context(503), permissions: [], expiresAt: '2099-07-20T00:30:00Z'
    }
  }));
  assert.ok(workspace);
  await flushWorkspace();

  assert.equal(await workspace.renewWorkspace(), false);
  assert.equal(workspace.pageState.value, 'expired');
  assert.equal(workspace.workspaceSession.value, null);
  assert.equal(lifecycleStore.active.value, null);
  await assert.rejects(workspace.withWorkspaceOperation(async () => { writes += 1; }),
    { code: 'COLLAB_SESSION_STALE' });
  assert.equal(writes, 0);
  scope.stop();
});

test('a non-advancing renewal expiry preserves files but cannot authorize another write', async () => {
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(),
    enterProject: async () => session(503),
    fetchContext: async () => context(503)
  }));
  assert.ok(workspace);
  await flushWorkspace();
  const original = workspace.workspaceSession.value;
  assert.equal(await workspace.renewWorkspace(), false);
  assert.strictEqual(workspace.workspaceSession.value, original);
  assert.equal(workspace.pageState.value, 'ready');
  assert.ok(workspace.renewalError.value);
  await assert.rejects(workspace.withWorkspaceOperation(async () => 'must-not-run'),
    { code: 'COLLAB_WORKSPACE_RENEWAL_INVALID' });
  scope.stop();
});

test('an explicit login epoch change cancels a pending renewal before it can republish', async () => {
  const entered = deferred<CollaborationProjectSession>();
  let contextCalls = 0;
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(),
    enterProject: async () => entered.promise,
    fetchContext: async () => { contextCalls += 1; return context(503); }
  }));
  assert.ok(workspace);
  await flushWorkspace();
  const renewal = workspace.renewWorkspace();
  await flushWorkspace();
  advanceCollaborationAuthEpoch();
  assert.equal(workspace.pageState.value, 'expired');
  assert.equal(workspace.workspaceSession.value, null);
  entered.resolve({ ...session(503), expiresAt: '2099-07-20T00:30:00Z' });
  assert.equal(await renewal, false);
  assert.equal(contextCalls, 1);
  assert.equal(workspace.workspaceSession.value, null);
  scope.stop();
});

test('a renewal request times out after twenty seconds without losing the mounted workspace', async () => {
  const scheduled: Array<{ callback: () => void; delay: number; cancelled: boolean }> = [];
  const entered = deferred<CollaborationProjectSession>();
  let enterSignal: AbortSignal | undefined;
  let contextCalls = 0;
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(),
    renewalScheduler: {
      schedule: (callback, delay) => {
        const handle = { callback, delay, cancelled: false };
        scheduled.push(handle); return handle;
      },
      cancel: (handle) => { (handle as typeof scheduled[number]).cancelled = true; }
    },
    enterProject: async (_projectId, request) => { enterSignal = request?.signal; return entered.promise; },
    fetchContext: async () => { contextCalls += 1; return context(503); }
  }));
  assert.ok(workspace);
  await flushWorkspace();
  const original = workspace.workspaceSession.value;
  const renewal = workspace.renewWorkspace();
  await flushWorkspace();
  const deadline = scheduled.find((handle) => handle.delay === 20_000 && !handle.cancelled);
  assert.ok(deadline);
  deadline.callback();
  assert.equal(await renewal, false);
  assert.equal(enterSignal?.aborted, true);
  assert.strictEqual(workspace.workspaceSession.value, original);
  assert.equal(workspace.pageState.value, 'ready');
  assert.ok(workspace.renewalError.value);
  entered.resolve({ ...session(503), expiresAt: '2099-07-20T00:30:00Z' });
  await flushWorkspace();
  assert.equal(contextCalls, 1);
  scope.stop();
});

test('automatic renewal is scheduled two minutes early and retains the ready workspace', async () => {
  const start = Date.parse('2026-11-12T06:00:00Z');
  let time = start;
  let contextCalls = 0;
  let enterCalls = 0;
  const scheduled: Array<{ callback: () => void; delay: number; cancelled: boolean }> = [];
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(), now: () => time,
    renewalScheduler: {
      schedule(callback, delay) { const handle = { callback, delay, cancelled: false }; scheduled.push(handle); return handle; },
      cancel(handle) { (handle as typeof scheduled[number]).cancelled = true; }
    },
    enterProject: async () => { enterCalls += 1; return { ...session(503), expiresAt: new Date(start + 60 * 60_000).toISOString() }; },
    fetchContext: async () => ({ ...context(503), expiresAt: new Date(start + (++contextCalls === 1 ? 30 : 60) * 60_000).toISOString() })
  }));
  assert.ok(workspace);
  await flushWorkspace();
  const original = workspace.workspaceSession.value;
  const timer = scheduled.find((handle) => handle.delay === 28 * 60_000 && !handle.cancelled);
  assert.equal(timer?.delay, 28 * 60_000);
  if (!timer) return;
  time = start + 28 * 60_000;
  timer.callback();
  assert.equal(await workspace.renewWorkspace(), true);
  assert.equal(enterCalls, 1);
  assert.strictEqual(workspace.workspaceSession.value, original);
  assert.equal(workspace.pageState.value, 'ready');
  scope.stop();
  assert.equal(scheduled.filter((handle) => !handle.cancelled).length, 1);
});

test('an expired direct project route re-enters once under the server root session', async () => {
  const storage = createStorage();
  saveProjectSession(storage, { ...session(503), expiresAt: '2020-01-01T00:00:00Z' });
  let contextCalls = 0;
  const enteredProjects: number[] = [];
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage,
    enterProject: async (projectId) => { enteredProjects.push(projectId); return session(projectId); },
    fetchContext: async () => {
      if (++contextCalls === 1) throw new ApiError('COLLAB_SESSION_EXPIRED', '项目会话已到期', '', undefined, 401);
      return context(503);
    }
  }));
  assert.ok(workspace);
  for (let index = 0; index < 4; index += 1) await flushWorkspace();
  assert.deepEqual(enteredProjects, [503]);
  assert.equal(contextCalls, 2);
  assert.equal(workspace.pageState.value, 'ready');
  assert.equal(workspace.workspaceSession.value?.projectId, 503);
  scope.stop();
});

test('initial expired-route recovery accepts the authoritative SUPER_ADMIN context after PROJECT_OWNER entry', async () => {
  let contextCalls = 0;
  let entryCalls = 0;
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(),
    enterProject: async () => { entryCalls += 1; return { ...session(503), roleCode: 'PROJECT_OWNER' }; },
    fetchContext: async () => {
      if (++contextCalls === 1) throw new ApiError('COLLAB_SESSION_EXPIRED', '项目会话已到期', '', undefined, 401);
      return { ...context(503), roleCode: 'SUPER_ADMIN' };
    }
  }));
  assert.ok(workspace);
  try {
    for (let index = 0; index < 4; index += 1) await flushWorkspace();
    assert.equal(workspace.pageState.value, 'ready');
    assert.equal(workspace.workspaceSession.value?.roleCode, 'SUPER_ADMIN');
    assert.equal(workspace.context.value?.roleCode, 'SUPER_ADMIN');
    assert.equal(entryCalls, 1);
    assert.equal(contextCalls, 2);
  } finally {
    scope.stop();
  }
});

test('backend 401, 403 and STALE entry refusals still terminate an otherwise unchanged SUPER_ADMIN renewal', async () => {
  for (const refusal of [
    new ApiError('HTTP_401', '登录已失效', '', undefined, 401),
    new ApiError('HTTP_403', '项目访问已撤销', '', undefined, 403),
    new ApiError('COLLAB_SESSION_STALE', '成员权限已变化')
  ]) {
    let contextCalls = 0;
    let writes = 0;
    const scope = effectScope();
    const workspace = scope.run(() => useProjectWorkspace({
      projectId: ref('503'), storage: createStorage(),
      enterProject: async () => { throw refusal; },
      fetchContext: async () => { contextCalls += 1; return { ...context(503), roleCode: 'SUPER_ADMIN' }; }
    }));
    assert.ok(workspace);
    try {
      await flushWorkspace();
      assert.equal(await workspace.renewWorkspace(), false);
      assert.equal(workspace.pageState.value, 'expired');
      assert.equal(workspace.workspaceSession.value, null);
      assert.equal(contextCalls, 1);
      await assert.rejects(workspace.withWorkspaceOperation(async () => { writes += 1; }));
      assert.equal(writes, 0);
    } finally {
      scope.stop();
    }
  }
});

test('context 401, 403 and STALE after successful PROJECT_OWNER entry stop queued operations', async () => {
  for (const refusal of [
    new ApiError('HTTP_401', '上下文登录已失效', '', undefined, 401),
    new ApiError('HTTP_403', '上下文访问已撤销', '', undefined, 403),
    new ApiError('COLLAB_SESSION_STALE', '上下文成员已变化')
  ]) {
    let contextCalls = 0;
    let entryCalls = 0;
    let writes = 0;
    const scope = effectScope();
    const workspace = scope.run(() => useProjectWorkspace({
      projectId: ref('503'), storage: createStorage(),
      enterProject: async () => {
        entryCalls += 1;
        return { ...session(503), roleCode: 'PROJECT_OWNER', expiresAt: '2099-07-20T00:30:00Z' };
      },
      fetchContext: async () => {
        if (++contextCalls > 1) throw refusal;
        return { ...context(503), roleCode: 'SUPER_ADMIN' };
      }
    }));
    assert.ok(workspace);
    try {
      await flushWorkspace();
      const renewal = workspace.renewWorkspace();
      const queuedOperation = assert.rejects(workspace.withWorkspaceOperation(async () => { writes += 1; }));
      assert.equal(await renewal, false);
      await queuedOperation;
      assert.equal(workspace.pageState.value, 'expired');
      assert.equal(workspace.workspaceSession.value, null);
      assert.equal(entryCalls, 1);
      assert.equal(contextCalls, 2);
      assert.equal(writes, 0);
    } finally {
      scope.stop();
    }
  }
});

test('initial PROJECT_OWNER entry never upgrades an authoritative PARTICIPANT context or employee permissions', async () => {
  let contextCalls = 0;
  const employeePermissions = ['FILE:VIEW', 'FILE:UPLOAD'];
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(),
    enterProject: async () => ({ ...session(503), roleCode: 'PROJECT_OWNER', roleName: '项目管理员' }),
    fetchContext: async () => {
      if (++contextCalls === 1) throw new ApiError('COLLAB_SESSION_EXPIRED', '项目会话已到期', '', undefined, 401);
      return { ...context(503), roleCode: 'PARTICIPANT', roleName: '项目员工', permissions: employeePermissions };
    }
  }));
  assert.ok(workspace);
  try {
    for (let index = 0; index < 4; index += 1) await flushWorkspace();
    assert.equal(workspace.pageState.value, 'ready');
    assert.equal(workspace.workspaceSession.value?.roleCode, 'PARTICIPANT');
    assert.equal(workspace.workspaceSession.value?.roleName, '项目员工');
    assert.equal(workspace.context.value?.roleCode, 'PARTICIPANT');
    assert.deepEqual(workspace.context.value?.permissions, employeePermissions);
    assert.equal(workspace.context.value?.permissions?.includes('PROJECT:MANAGE'), false);
    assert.equal(contextCalls, 2);
  } finally {
    scope.stop();
  }
});

test('foreground restoration queues one renewal and removes event listeners on disposal', async () => {
  const start = Date.parse('2026-11-12T06:00:00Z');
  let time = start;
  let contextCalls = 0;
  let enterCalls = 0;
  const page = new EventTarget();
  const document = Object.assign(new EventTarget(), { visibilityState: 'hidden' });
  const operation = deferred<void>();
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(), now: () => time,
    resumeEvents: { page, document },
    enterProject: async () => { enterCalls += 1; return { ...session(503), expiresAt: new Date(start + 60 * 60_000).toISOString() }; },
    fetchContext: async () => ({ ...context(503), expiresAt: new Date(start + (++contextCalls === 1 ? 30 : 60) * 60_000).toISOString() })
  }));
  assert.ok(workspace);
  await flushWorkspace();
  const inflight = workspace.withWorkspaceOperation(() => operation.promise);
  time = start + 29 * 60_000;
  document.dispatchEvent(new Event('visibilitychange'));
  assert.equal(workspace.renewing.value, false);
  document.visibilityState = 'visible';
  document.dispatchEvent(new Event('visibilitychange'));
  page.dispatchEvent(new Event('pageshow'));
  assert.equal(workspace.renewing.value, true);
  assert.equal(enterCalls, 0);
  operation.resolve();
  await inflight;
  assert.equal(await workspace.renewWorkspace(), true);
  assert.equal(enterCalls, 1);
  scope.stop();
  time = start + 59 * 60_000;
  page.dispatchEvent(new Event('pageshow'));
  document.dispatchEvent(new Event('visibilitychange'));
  await flushWorkspace();
  assert.equal(enterCalls, 1);
});

test('a read-only scope change invalidates old operations even when expiry did not advance', async () => {
  let contextCalls = 0;
  const lifecycleStore = createProjectWorkspaceLifecycleStore();
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(), lifecycleStore,
    enterProject: async () => session(503),
    fetchContext: async () => ({ ...context(503), readOnly: ++contextCalls > 1 })
  }));
  assert.ok(workspace);
  await flushWorkspace();
  assert.equal(await workspace.renewWorkspace(), false);
  assert.equal(workspace.pageState.value, 'expired');
  assert.equal(lifecycleStore.active.value, null);
  assert.equal(workspace.workspaceSession.value, null);
  scope.stop();
});

for (const changed of [
  { roleCode: 'PROJECT_ADMIN' },
  { archived: true },
  { permissions: null }
]) {
  test(`renewal fails closed for changed authority ${JSON.stringify(changed)}`, async () => {
    let calls = 0;
    const lifecycleStore = createProjectWorkspaceLifecycleStore();
    const scope = effectScope();
    const workspace = scope.run(() => useProjectWorkspace({
      projectId: ref('503'), storage: createStorage(), lifecycleStore,
      enterProject: async () => ({ ...session(503), expiresAt: '2099-07-20T00:30:00Z' }),
      fetchContext: async () => (++calls === 1 ? context(503) : {
        ...context(503), expiresAt: '2099-07-20T00:30:00Z', ...changed
      } as CollaborationProjectContext)
    }));
    assert.ok(workspace);
    await flushWorkspace();
    assert.equal(await workspace.renewWorkspace(), false);
    assert.equal(workspace.pageState.value, 'expired');
    assert.equal(lifecycleStore.active.value, null);
    await assert.rejects(workspace.withWorkspaceOperation(async () => 'forbidden'));
    scope.stop();
  });
}

test('project changes abort a pending renewal and prevent its late result from replacing the new project', async () => {
  const projectId = ref('503');
  const entered = deferred<CollaborationProjectSession>();
  let signal: AbortSignal | undefined;
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId, storage: createStorage(),
    enterProject: async (_projectId, request) => { signal = request?.signal; return entered.promise; },
    fetchContext: async (requested) => context(requested)
  }));
  assert.ok(workspace);
  await flushWorkspace();
  const renewal = workspace.renewWorkspace();
  projectId.value = '504';
  await flushWorkspace();
  assert.equal(signal?.aborted, true);
  assert.equal(await renewal, false);
  entered.resolve({ ...session(503), expiresAt: '2099-07-20T00:30:00Z' });
  await flushWorkspace();
  assert.equal(workspace.workspaceSession.value?.projectId, 504);
  assert.equal(workspace.pageState.value, 'ready');
  scope.stop();
});

test('the old operation runner refuses writes immediately when the route changes before its watcher flushes', async () => {
  const projectParam = ref('503');
  let writes = 0;
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: projectParam, storage: createStorage(), fetchContext: async (id) => context(id)
  }));
  assert.ok(workspace);
  await flushWorkspace();
  projectParam.value = '504';
  const oldOperation = workspace.withWorkspaceOperation(async () => { writes += 1; });
  try {
    await assert.rejects(oldOperation, { code: 'COLLAB_SESSION_STALE' });
    assert.equal(writes, 0);
  } finally {
    scope.stop();
  }
});

test('a direct expired route recognizes the formal legacy workspace-invalid code before server re-entry', async () => {
  const scope = effectScope();
  let reads = 0;
  let enters = 0;
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(),
    fetchContext: async () => {
      if (++reads === 1) throw new ApiError('COLLABORATION_SESSION_INVALID', '协同工作区会话无效或已过期', '', undefined, 401);
      return context(503);
    },
    enterProject: async () => { enters += 1; return session(503); }
  }))!;
  for (let step = 0; step < 8; step += 1) await flushWorkspace();
  assert.equal(enters, 1);
  assert.equal(workspace.pageState.value, 'ready');
  assert.equal(reads, 2);
  scope.stop();
});

test('root refusal during initial expired-route recovery is not retried or bypassed', async () => {
  let enters = 0;
  let contexts = 0;
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(),
    enterProject: async () => {
      enters += 1;
      throw new ApiError('COLLABORATION_LOBBY_SESSION_INVALID', '请重新登录', '', undefined, 403);
    },
    fetchContext: async () => {
      contexts += 1;
      throw new ApiError('COLLAB_SESSION_EXPIRED', '项目会话已到期');
    }
  }));
  assert.ok(workspace);
  for (let index = 0; index < 4; index += 1) await flushWorkspace();
  assert.equal(enters, 1);
  assert.equal(contexts, 1);
  assert.equal(workspace.pageState.value, 'expired');
  assert.equal(workspace.workspaceSession.value, null);
  scope.stop();
});

test('renewed context has its own twenty-second deadline and ignores a late response', async () => {
  const scheduled: Array<{ callback: () => void; delay: number; cancelled: boolean }> = [];
  const pending = deferred<CollaborationProjectContext>();
  let contextCalls = 0;
  let signal: AbortSignal | undefined;
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'), storage: createStorage(),
    renewalScheduler: {
      schedule(callback, delay) { const handle = { callback, delay, cancelled: false }; scheduled.push(handle); return handle; },
      cancel(handle) { (handle as typeof scheduled[number]).cancelled = true; }
    },
    enterProject: async () => ({ ...session(503), expiresAt: '2099-07-20T00:30:00Z' }),
    fetchContext: async (_projectId, request) => {
      if (++contextCalls === 1) return context(503);
      signal = request?.signal;
      return pending.promise;
    }
  }));
  assert.ok(workspace);
  await flushWorkspace();
  const original = workspace.workspaceSession.value;
  const renewal = workspace.renewWorkspace();
  await flushWorkspace();
  const deadline = scheduled.find((handle) => handle.delay === 20_000 && !handle.cancelled);
  assert.equal(deadline?.delay, 20_000);
  deadline?.callback();
  assert.equal(await renewal, false);
  assert.equal(signal?.aborted, true);
  assert.strictEqual(workspace.workspaceSession.value, original);
  pending.resolve({ ...context(503), expiresAt: '2099-07-20T00:30:00Z' });
  await flushWorkspace();
  assert.equal(workspace.workspaceSession.value?.expiresAt, '2099-07-20T00:00:00Z');
  assert.equal(workspace.pageState.value, 'ready');
  scope.stop();
});

test('recoverWorkspaceSession silently restores recoverable workspace expiry without dropping ready state', async () => {
  let enterCalls = 0;
  let contextCalls = 0;
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage: createStorage(),
    enterProject: async () => {
      enterCalls += 1;
      return { ...session(503), expiresAt: '2099-07-20T00:30:00Z' };
    },
    fetchContext: async () => ({
      ...context(503),
      expiresAt: ++contextCalls === 1 ? '2099-07-20T00:00:00Z' : '2099-07-20T00:30:00Z'
    })
  }));
  assert.ok(workspace);
  await flushWorkspace();

  const recovered = await workspace.recoverWorkspaceSession(
    new ApiError('COLLAB_SESSION_EXPIRED', '工作区会话已过期', '', undefined, 401)
  );
  assert.equal(recovered, true);
  assert.equal(enterCalls, 1);
  assert.equal(workspace.pageState.value, 'ready');
  assert.equal(workspace.requiresLogin.value, false);
  scope.stop();
});

test('recoverWorkspaceSession flags requiresLogin for lobby/root invalidity and falls back when :enter rejects login', async () => {
  let enters = 0;
  const scopeA = effectScope();
  const wsA = scopeA.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage: createStorage(),
    enterProject: async () => { enters += 1; return session(503); },
    fetchContext: async () => context(503)
  }))!;
  await flushWorkspace();
  assert.equal(await wsA.recoverWorkspaceSession(
    new ApiError('COLLABORATION_LOBBY_SESSION_INVALID', '登录已失效', '', undefined, 401)
  ), false);
  assert.equal(enters, 0);
  assert.equal(wsA.pageState.value, 'expired');
  assert.equal(wsA.requiresLogin.value, true);
  scopeA.stop();

  const scopeB = effectScope();
  const wsB = scopeB.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage: createStorage(),
    enterProject: async () => {
      throw new ApiError('COLLABORATION_LOBBY_SESSION_INVALID', '登录已失效', '', undefined, 401);
    },
    fetchContext: async () => context(503)
  }))!;
  await flushWorkspace();
  assert.equal(await wsB.recoverWorkspaceSession(
    new ApiError('COLLAB_SESSION_EXPIRED', '工作区已过期', '', undefined, 401)
  ), false);
  assert.equal(wsB.pageState.value, 'expired');
  assert.equal(wsB.requiresLogin.value, true);
  scopeB.stop();

  const scopeC = effectScope();
  const wsC = scopeC.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage: createStorage(),
    fetchContext: async () => context(503)
  }))!;
  await flushWorkspace();
  assert.equal(await wsC.recoverWorkspaceSession(
    new ApiError('COLLAB_SESSION_STALE', '权限变化', '', undefined, 401)
  ), false);
  assert.equal(wsC.pageState.value, 'expired');
  assert.equal(wsC.requiresLogin.value, false);
  scopeC.stop();
});

test('post-sleep transient renewal failure recovers automatically on online/visibility events and bounded retry timer', async () => {
  const start = Date.parse('2026-11-12T06:00:00Z');
  let time = start;
  let enterCalls = 0;
  let contextCalls = 0;
  const scheduled: Array<{ callback: () => void; delay: number; cancelled: boolean }> = [];
  const page = new EventTarget();
  const document = Object.assign(new EventTarget(), { visibilityState: 'visible' });
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage: createStorage(),
    now: () => time,
    resumeEvents: { page, document },
    renewalScheduler: {
      schedule(callback, delay) {
        const handle = { callback, delay, cancelled: false };
        scheduled.push(handle);
        return handle;
      },
      cancel(handle) { (handle as typeof scheduled[number]).cancelled = true; }
    },
    enterProject: async () => {
      enterCalls += 1;
      if (enterCalls === 1) throw new TypeError('network offline after sleep');
      return { ...session(503), expiresAt: new Date(start + 60 * 60_000).toISOString() };
    },
    fetchContext: async () => ({
      ...context(503),
      expiresAt: new Date(start + (++contextCalls === 1 ? 30 : 60) * 60_000).toISOString()
    })
  }))!;
  await flushWorkspace();
  time = start + 28 * 60_000 + 1_000;
  assert.equal(await workspace.renewWorkspace(), false);
  assert.ok(workspace.renewalError.value);
  assert.equal(workspace.pageState.value, 'ready');
  const retryTimer = scheduled.find((handle) => handle.delay === 5_000 && !handle.cancelled);
  assert.ok(retryTimer);

  page.dispatchEvent(new Event('online'));
  await flushWorkspace();
  assert.equal(enterCalls, 2);
  assert.equal(workspace.renewalError.value, null);
  assert.equal(workspace.pageState.value, 'ready');
  assert.equal(workspace.workspaceSession.value?.expiresAt, new Date(start + 60 * 60_000).toISOString());
  scope.stop();
});

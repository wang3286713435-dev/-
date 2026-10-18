import assert from 'node:assert/strict';
import test from 'node:test';

import { effectScope, nextTick, ref } from 'vue';

import { useProjectWorkspace } from './useProjectWorkspace';
import { ApiError } from '@/lib/api';
import { saveProjectSession } from '@/lib/session';
import { createProjectWorkspaceLifecycleStore } from '@/stores/useProjectWorkspaceLifecycleStore';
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
      fetchContext: async () => {
        throw new ApiError(code, '服务端会话已失效');
      }
    }));
    assert.ok(workspace);

    await flushWorkspace();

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

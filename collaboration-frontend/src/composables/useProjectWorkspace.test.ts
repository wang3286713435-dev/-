import assert from 'node:assert/strict';
import test from 'node:test';

import { effectScope, nextTick, ref } from 'vue';

import { useProjectWorkspace } from './useProjectWorkspace';
import { ApiError } from '@/lib/api';
import { saveProjectSession } from '@/lib/session';
import type { CollaborationProjectSession } from '@/types/collaboration';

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
    expiresAt: '2099-07-20T00:00:00Z',
    token: `workspace-${projectId}`,
    sessionToken: `workspace-${projectId}`
  };
}

async function flushWorkspace(): Promise<void> {
  await Promise.resolve();
  await nextTick();
  await Promise.resolve();
}

test('workspace reloads from the explicit route project when projectId changes', async () => {
  const projectParam = ref<string | undefined>('503');
  const storage = createStorage();
  saveProjectSession(storage, session(503));
  const requestedProjects: number[] = [];
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: projectParam,
    storage,
    fetchContext: async (activeSession) => {
      requestedProjects.push(activeSession.projectId);
      return {
        projectId: activeSession.projectId,
        projectName: activeSession.projectName,
        permissions: ['FILE:VIEW']
      };
    }
  }));
  assert.ok(workspace);

  await flushWorkspace();
  assert.equal(workspace.context.value?.projectId, 503);

  saveProjectSession(storage, session(504));
  projectParam.value = '504';
  await flushWorkspace();

  assert.deepEqual(requestedProjects, [503, 504]);
  assert.equal(workspace.projectId.value, 504);
  assert.equal(workspace.workspaceSession.value?.token, 'workspace-504');
  assert.equal(workspace.context.value?.projectId, 504);
  scope.stop();
});

test('workspace expires and clears the active session when the response project mismatches the route', async () => {
  const storage = createStorage();
  saveProjectSession(storage, session(503));
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage,
    fetchContext: async () => ({
      projectId: 504,
      projectName: '错误项目'
    })
  }));
  assert.ok(workspace);

  await flushWorkspace();

  assert.equal(workspace.pageState.value, 'expired');
  assert.equal(workspace.context.value, null);
  assert.equal(workspace.workspaceSession.value, null);
  assert.equal(storage.getItem('zhuoyu:collaboration:workspace:active'), null);
  scope.stop();
});

test('workspace clears a stale session after the member authorization version changes', async () => {
  const storage = createStorage();
  saveProjectSession(storage, session(503));
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage,
    fetchContext: async () => {
      throw new ApiError('COLLAB_SESSION_STALE', '成员权限已变化');
    }
  }));
  assert.ok(workspace);

  await flushWorkspace();

  assert.equal(workspace.pageState.value, 'expired');
  assert.equal(workspace.workspaceSession.value, null);
  assert.equal(storage.getItem('zhuoyu:collaboration:workspace:active'), null);
  assert.match(workspace.errorMessage.value, /权限已变化/);
  scope.stop();
});

test('workspace clears a server-expired session instead of retaining the rejected secret', async () => {
  const storage = createStorage();
  saveProjectSession(storage, session(503));
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage,
    fetchContext: async () => {
      throw new ApiError('COLLAB_SESSION_EXPIRED', '工作区会话已过期');
    }
  }));
  assert.ok(workspace);

  await flushWorkspace();

  assert.equal(workspace.pageState.value, 'expired');
  assert.equal(workspace.workspaceSession.value, null);
  assert.equal(storage.getItem('zhuoyu:collaboration:workspace:active'), null);
  scope.stop();
});

test('a stale response for an older token cannot clear a replacement token for the same project', async () => {
  const storage = createStorage();
  saveProjectSession(storage, session(503));
  const pending = deferred<{ projectId: number; projectName: string }>();
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage,
    fetchContext: (activeSession) => activeSession.token === 'workspace-503'
      ? pending.promise
      : Promise.resolve({ projectId: 503, projectName: '项目 503' })
  }));
  assert.ok(workspace);
  await flushWorkspace();

  saveProjectSession(storage, {
    ...session(503),
    token: 'fresh-workspace-503',
    sessionToken: 'fresh-workspace-503'
  });
  pending.reject(new ApiError('COLLAB_SESSION_STALE', '旧会话权限已变化'));
  await flushWorkspace();

  const stored = JSON.parse(String(
    storage.getItem('zhuoyu:collaboration:workspace:active')
  )) as { token: string };
  assert.equal(stored.token, 'fresh-workspace-503');
  assert.equal(workspace.pageState.value, 'ready');
  assert.equal(workspace.workspaceSession.value?.token, 'fresh-workspace-503');
  scope.stop();
});

test('a successful response for an older token reloads the replacement session before becoming ready', async () => {
  const storage = createStorage();
  saveProjectSession(storage, session(503));
  const pending = deferred<{ projectId: number; projectName: string }>();
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage,
    fetchContext: (activeSession) => activeSession.token === 'workspace-503'
      ? pending.promise
      : Promise.resolve({ projectId: 503, projectName: '项目 503（新会话）' })
  }));
  assert.ok(workspace);
  await flushWorkspace();

  saveProjectSession(storage, {
    ...session(503),
    token: 'fresh-success-workspace-503',
    sessionToken: 'fresh-success-workspace-503'
  });
  pending.resolve({ projectId: 503, projectName: '项目 503（旧会话）' });
  await flushWorkspace();

  assert.equal(workspace.pageState.value, 'ready');
  assert.equal(workspace.workspaceSession.value?.token, 'fresh-success-workspace-503');
  assert.equal(workspace.context.value?.projectName, '项目 503（新会话）');
  scope.stop();
});

test('a disposed workspace request cannot clear the replacement token used by the next page', async () => {
  const storage = createStorage();
  saveProjectSession(storage, session(503));
  const pending = deferred<{ projectId: number; projectName: string }>();
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: ref('503'),
    storage,
    fetchContext: () => pending.promise
  }));
  assert.ok(workspace);
  await flushWorkspace();

  scope.stop();
  saveProjectSession(storage, {
    ...session(503),
    token: 'next-page-workspace-503',
    sessionToken: 'next-page-workspace-503'
  });
  pending.reject(new ApiError('COLLAB_SESSION_STALE', '已卸载页面的旧会话失效'));
  await flushWorkspace();

  const stored = JSON.parse(String(
    storage.getItem('zhuoyu:collaboration:workspace:active')
  )) as { token: string };
  assert.equal(stored.token, 'next-page-workspace-503');
});

test('a stale error from an older project request cannot expire the newer project workspace', async () => {
  const projectParam = ref('503');
  const storage = createStorage();
  saveProjectSession(storage, session(503));
  const first = deferred<{
    projectId: number;
    projectName: string;
  }>();
  const second = deferred<{
    projectId: number;
    projectName: string;
  }>();
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: projectParam,
    storage,
    fetchContext: (activeSession) => activeSession.projectId === 503
      ? first.promise
      : second.promise
  }));
  assert.ok(workspace);
  await flushWorkspace();

  saveProjectSession(storage, session(504));
  projectParam.value = '504';
  await flushWorkspace();
  second.resolve({ projectId: 504, projectName: '项目 504' });
  await flushWorkspace();
  assert.equal(workspace.context.value?.projectId, 504);

  first.reject(new ApiError('COLLAB_SESSION_STALE', '旧项目权限已变化'));
  await flushWorkspace();

  assert.equal(workspace.pageState.value, 'ready');
  assert.equal(workspace.context.value?.projectId, 504);
  assert.equal(workspace.workspaceSession.value?.token, 'workspace-504');
  assert.notEqual(storage.getItem('zhuoyu:collaboration:workspace:active'), null);
  scope.stop();
});

test('an older successful response cannot overwrite the newer route project context', async () => {
  const projectParam = ref('503');
  const storage = createStorage();
  saveProjectSession(storage, session(503));
  const first = deferred<{ projectId: number; projectName: string }>();
  const second = deferred<{ projectId: number; projectName: string }>();
  const scope = effectScope();
  const workspace = scope.run(() => useProjectWorkspace({
    projectId: projectParam,
    storage,
    fetchContext: (activeSession) => activeSession.projectId === 503
      ? first.promise
      : second.promise
  }));
  assert.ok(workspace);
  await flushWorkspace();

  saveProjectSession(storage, session(504));
  projectParam.value = '504';
  await flushWorkspace();
  second.resolve({ projectId: 504, projectName: '项目 504' });
  await flushWorkspace();
  first.resolve({ projectId: 503, projectName: '项目 503' });
  await flushWorkspace();

  assert.equal(workspace.pageState.value, 'ready');
  assert.equal(workspace.projectId.value, 504);
  assert.equal(workspace.context.value?.projectId, 504);
  assert.equal(workspace.workspaceSession.value?.projectId, 504);
  scope.stop();
});

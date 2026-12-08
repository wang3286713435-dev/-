import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createProjectUnreadStore,
  formatUnreadBadge
} from './useProjectUnreadStore';
import { ApiError } from '@/lib/api';

const workspace = {
  projectId: 503,
  projectName: '项目 503',
  roleCode: 'MEMBER',
  roleName: '项目成员',
  targetPath: '/p/503/overview',
  expiresAt: '2099-01-01T00:00:00Z'
};

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((accept, decline) => {
    resolve = accept;
    reject = decline;
  });
  return { promise, resolve, reject };
}

function fixture() {
  let hidden = false;
  let listener: () => void = () => undefined;
  const pending: Array<ReturnType<typeof deferred<{
    projectId: number;
    unreadCount: number;
    mentionCount: number;
  }>>> = [];
  const signals: AbortSignal[] = [];
  const timers: Array<() => void> = [];
  const delays: number[] = [];
  const store = createProjectUnreadStore({
    fetchSummary: (_active, signal) => {
      signals.push(signal);
      const next = deferred<{ projectId: number; unreadCount: number; mentionCount: number }>();
      pending.push(next);
      return next.promise;
    },
    visibility: {
      isHidden: () => hidden,
      subscribe: (next) => {
        listener = next;
        return () => {
          listener = () => undefined;
        };
      }
    },
    schedule: (callback, delay) => {
      timers.push(callback);
      delays.push(delay);
      return callback;
    },
    cancelSchedule: (handle) => {
      const index = timers.indexOf(handle as () => void);
      if (index >= 0) timers.splice(index, 1);
    }
  });
  return {
    store,
    pending,
    signals,
    timers,
    delays,
    hide() {
      hidden = true;
      listener();
    },
    show() {
      hidden = false;
      listener();
    }
  };
}

test('no CHAT project permission means no unread request', async () => {
  const testStore = fixture();
  testStore.store.start({
    projectId: 503,
    sessionKey: 'session-a',
    canViewChat: false,
    workspace
  });
  await Promise.resolve();
  assert.equal(testStore.pending.length, 0);
});

test('polling is single-flight and badge formatting is bounded', async () => {
  const testStore = fixture();
  testStore.store.start({
    projectId: 503,
    sessionKey: 'session-a',
    canViewChat: true,
    workspace
  });
  void testStore.store.refresh();
  assert.equal(testStore.pending.length, 1);
  testStore.pending[0]?.resolve({ projectId: 503, unreadCount: 125, mentionCount: 2 });
  await Promise.resolve();
  assert.equal(testStore.store.badge.value, '99+');
  assert.equal(testStore.store.reliable.value, true);
  assert.deepEqual(testStore.delays, [3_000]);
  assert.equal(formatUnreadBadge(0), null);
  assert.equal(formatUnreadBadge(99), '99');
});

test('re-publishing the same active identity updates its public workspace without restarting', async () => {
  const testStore = fixture();
  testStore.store.start({
    projectId: 503,
    sessionKey: 'session-a',
    canViewChat: true,
    workspace
  });
  testStore.pending[0]?.resolve({ projectId: 503, unreadCount: 8, mentionCount: 1 });
  await Promise.resolve();

  testStore.store.start({
    projectId: 503,
    sessionKey: 'session-a',
    canViewChat: true,
    workspace: { ...workspace, projectName: '更新后的公开项目名' }
  });

  assert.equal(testStore.pending.length, 1);
  assert.equal(testStore.store.badge.value, '8');
  assert.equal(testStore.store.reliable.value, true);
});

test('a renewed grant aborts the prior unread read without clearing the reliable badge or accepting its late expiry', async () => {
  const testStore = fixture();
  const currentWorkspace = { ...workspace };
  const options = { projectId: 503, sessionKey: 'stable-file-generation', canViewChat: true, workspace: currentWorkspace };
  testStore.store.start(options);
  testStore.pending[0]?.resolve({ projectId: 503, unreadCount: 8, mentionCount: 1 });
  await Promise.resolve();
  testStore.timers.shift()?.();
  assert.equal(testStore.pending.length, 2);

  // The workspace is updated in place by same-scope project renewal.
  currentWorkspace.expiresAt = '2099-01-01T00:30:00Z';
  testStore.store.start(options);
  try {
    assert.equal(testStore.signals[1]?.aborted, true);
    assert.equal(testStore.store.badge.value, '8');
    assert.equal(testStore.store.reliable.value, true);
    assert.equal(testStore.pending.length, 3);
    testStore.pending[1]?.reject(new ApiError('COLLAB_SESSION_EXPIRED', '旧凭据已失效', '', undefined, 401));
    await Promise.resolve();
    assert.equal(testStore.store.badge.value, '8');
    assert.equal(testStore.store.polling.value, true);
    testStore.pending[2]?.resolve({ projectId: 503, unreadCount: 9, mentionCount: 2 });
    await Promise.resolve();
    assert.equal(testStore.store.badge.value, '9');
    assert.equal(testStore.timers.length, 1);
  } finally {
    testStore.store.stop();
  }
});

test('hidden tabs abort and pause while preserving the last reliable badge, then resume immediately', async () => {
  const testStore = fixture();
  testStore.store.start({
    projectId: 503,
    sessionKey: 'session-a',
    canViewChat: true,
    workspace
  });
  testStore.pending[0]?.resolve({ projectId: 503, unreadCount: 8, mentionCount: 1 });
  await Promise.resolve();
  assert.equal(testStore.store.badge.value, '8');
  testStore.timers.shift()?.();
  assert.equal(testStore.pending.length, 2);
  testStore.hide();
  assert.equal(testStore.signals[1]?.aborted, true);
  assert.equal(testStore.store.badge.value, '8');
  testStore.show();
  assert.equal(testStore.pending.length, 3);
  testStore.pending[1]?.resolve({ projectId: 503, unreadCount: 99, mentionCount: 9 });
  await Promise.resolve();
  assert.equal(testStore.store.polling.value, true);
  assert.equal(testStore.timers.length, 0);
});

test('project, session and permission changes abort old work and clear counts', async () => {
  const testStore = fixture();
  testStore.store.start({
    projectId: 503,
    sessionKey: 'session-a',
    canViewChat: true,
    workspace
  });
  testStore.store.start({
    projectId: 504,
    sessionKey: 'session-b',
    canViewChat: false,
    workspace: { ...workspace, projectId: 504 }
  });
  assert.equal(testStore.signals[0]?.aborted, true);
  assert.equal(testStore.store.badge.value, null);
  assert.equal(testStore.store.reliable.value, false);
  testStore.pending[0]?.resolve({ projectId: 503, unreadCount: 7, mentionCount: 1 });
  await Promise.resolve();
  assert.equal(testStore.store.badge.value, null);
});

for (const terminalError of [
  new ApiError('HTTP_401', '未登录'),
  new ApiError('HTTP_403', '消息权限已撤销'),
  new ApiError('COLLAB_SESSION_EXPIRED', '会话已过期', '', undefined, 401),
  new ApiError('COLLAB_ACTION_FORBIDDEN', '消息权限已撤销', '', undefined, 403)
]) {
  test(`${terminalError.code} clears unread state and permanently stops its owner`, async () => {
    const testStore = fixture();
    testStore.store.start({
      projectId: 503,
      sessionKey: 'session-a',
      canViewChat: true,
      workspace
    });
    testStore.pending[0]?.resolve({ projectId: 503, unreadCount: 8, mentionCount: 1 });
    await Promise.resolve();
    testStore.timers.shift()?.();
    testStore.pending[1]?.reject(terminalError);
    await Promise.resolve();

    assert.equal(testStore.store.badge.value, null);
    assert.equal(testStore.store.reliable.value, false);
    assert.equal(testStore.store.polling.value, false);
    assert.equal(testStore.timers.length, 0);
  });
}

test('explicit stop aborts the owner, clears its reliable badge and ignores late completion', async () => {
  const testStore = fixture();
  testStore.store.start({
    projectId: 503,
    sessionKey: 'session-a',
    canViewChat: true,
    workspace
  });
  testStore.pending[0]?.resolve({ projectId: 503, unreadCount: 8, mentionCount: 1 });
  await Promise.resolve();
  testStore.timers.shift()?.();
  testStore.store.stop();

  assert.equal(testStore.signals[1]?.aborted, true);
  assert.equal(testStore.store.badge.value, null);
  assert.equal(testStore.store.reliable.value, false);
  assert.equal(testStore.timers.length, 0);

  testStore.pending[1]?.resolve({ projectId: 503, unreadCount: 10, mentionCount: 2 });
  await Promise.resolve();
  assert.equal(testStore.store.badge.value, null);
});

for (const transientError of [
  new TypeError('network unavailable'),
  new ApiError('HTTP_503', '服务暂不可用', '', undefined, 503)
]) {
  test(`${transientError.name} transient failure keeps reliable badge and schedules retry`, async () => {
    const testStore = fixture();
    testStore.store.start({
      projectId: 503,
      sessionKey: 'session-a',
      canViewChat: true,
      workspace
    });
    testStore.pending[0]?.resolve({ projectId: 503, unreadCount: 8, mentionCount: 1 });
    await Promise.resolve();
    testStore.timers.shift()?.();
    testStore.pending[1]?.reject(transientError);
    await Promise.resolve();

    assert.equal(testStore.store.badge.value, '8');
    assert.equal(testStore.store.reliable.value, true);
    assert.deepEqual(testStore.delays.slice(-1), [3_000]);
    assert.equal(testStore.timers.length, 1);
  });
}

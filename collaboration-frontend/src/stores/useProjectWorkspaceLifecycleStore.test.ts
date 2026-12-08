import assert from 'node:assert/strict';
import test from 'node:test';

import { createProjectWorkspaceLifecycleStore } from './useProjectWorkspaceLifecycleStore';

const workspace = {
  projectId: 503,
  projectName: '示例项目',
  roleCode: 'MEMBER',
  roleName: '项目成员',
  targetPath: '/p/503/overview',
  expiresAt: '2099-01-01T00:00:00Z'
};
const context = {
  ...workspace,
  permissions: ['CHAT:VIEW:PROJECT']
};

test('lifecycle publishes only public workspace fields under a deterministic session key', () => {
  const store = createProjectWorkspaceLifecycleStore();
  const generation = store.begin();
  store.publish(generation, workspace, context);
  assert.equal(store.active.value?.projectId, 503);
  assert.match(store.active.value?.sessionKey ?? '', /503.*MEMBER.*generation-1/);
  assert.doesNotMatch(JSON.stringify(store.active.value), /token|csrf|password/i);
});

test('stale owners cannot publish or clear the next project lifecycle', () => {
  const store = createProjectWorkspaceLifecycleStore();
  const oldGeneration = store.begin();
  const currentGeneration = store.begin();
  store.publish(oldGeneration, workspace, context);
  assert.equal(store.active.value, null);
  store.publish(currentGeneration, workspace, context);
  store.release(oldGeneration);
  assert.equal(
    (store.active.value as { projectId: number } | null)?.projectId,
    503
  );
  store.release(currentGeneration);
  assert.equal(store.active.value, null);
});

test('same-generation authorization renewal keeps cancellation identity while new owners differ', () => {
  const store = createProjectWorkspaceLifecycleStore();
  const generation = store.begin();
  store.publish(generation, workspace, context);
  const originalKey = store.active.value?.sessionKey;
  const renewed = { ...workspace, expiresAt: '2099-01-01T00:30:00Z' };
  store.publish(generation, renewed, { ...context, ...renewed });
  assert.equal(store.active.value?.sessionKey, originalKey);
  assert.equal(store.active.value?.workspace.expiresAt, renewed.expiresAt);
  const nextGeneration = store.begin();
  store.publish(nextGeneration, renewed, { ...context, ...renewed });
  assert.notEqual(store.active.value?.sessionKey, originalKey);
  store.release(generation);
  assert.equal(store.active.value?.projectId, 503);
});

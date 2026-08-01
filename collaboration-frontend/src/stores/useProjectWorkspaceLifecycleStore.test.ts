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
  assert.match(store.active.value?.sessionKey ?? '', /503.*MEMBER.*2099/);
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

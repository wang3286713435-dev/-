import assert from 'node:assert/strict';
import test from 'node:test';

import {
  ACTIVE_WORKSPACE_SESSION_KEY,
  clearActiveProjectSession,
  isWorkspaceSessionInvalid,
  projectSessionKey,
  readProjectSession,
  saveProjectSession
} from './session';
import { ApiError } from './api';

test('logout cleanup removes the one active workspace secret from this tab', () => {
  const values = new Map<string, string>([[ACTIVE_WORKSPACE_SESSION_KEY, 'workspace-secret']]);
  clearActiveProjectSession({
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key)
  });

  assert.equal(values.has(ACTIVE_WORKSPACE_SESSION_KEY), false);
});

test('an action denial keeps the valid workspace while real session failures clear it', () => {
  assert.equal(isWorkspaceSessionInvalid(
    new ApiError('COLLABORATION_ACTION_DENIED', '无权执行')
  ), false);
  assert.equal(isWorkspaceSessionInvalid(
    new ApiError('COLLABORATION_EXTERNAL_RESOURCE_SCOPE_REQUIRED', '尚未获得模型授权')
  ), false);
  assert.equal(isWorkspaceSessionInvalid(
    new ApiError('COLLABORATION_SESSION_INVALID', '会话失效')
  ), true);
  assert.equal(isWorkspaceSessionInvalid(
    new ApiError('COLLAB_PROJECT_CONTEXT_MISMATCH', '项目不一致')
  ), true);
  assert.equal(isWorkspaceSessionInvalid(
    new ApiError('COLLAB_SESSION_STALE', '权限已变化')
  ), true);
  assert.equal(isWorkspaceSessionInvalid(
    new ApiError('COLLAB_SESSION_EXPIRED', '会话已过期')
  ), true);
});

test('projectSessionKey keeps the compatibility API but resolves to the one active workspace slot', () => {
  assert.equal(projectSessionKey(503), 'zhuoyu:collaboration:workspace:active');
  assert.throws(() => projectSessionKey(0), /projectId/);
  assert.throws(() => projectSessionKey(1.5), /projectId/);
});

test('project session persistence cannot return another project session', () => {
  const values = new Map<string, string>();
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key)
  };
  saveProjectSession(storage, {
    sessionToken: 'session-503',
    projectId: 503,
    projectName: 'C 塔项目',
    roleCode: 'PROJECT_ADMIN',
    roleName: '项目负责人',
    targetPath: '/p/503/bim',
    expiresAt: '2099-07-13T00:00:00Z'
  });

  assert.equal(readProjectSession(storage, 503)?.sessionToken, 'session-503');
  assert.equal(readProjectSession(storage, 504), null);
});

test('one browser tab keeps only the most recently saved workspace', () => {
  const values = new Map<string, string>();
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key)
  };

  saveProjectSession(storage, {
    sessionToken: 'session-503',
    projectId: 503,
    projectName: 'C 塔项目',
    roleCode: 'PROJECT_ADMIN',
    roleName: '项目负责人',
    targetPath: '/p/503/overview',
    expiresAt: '2099-07-13T00:00:00Z'
  });
  saveProjectSession(storage, {
    sessionToken: 'session-504',
    projectId: 504,
    projectName: 'D 塔项目',
    roleCode: 'PROJECT_VIEWER',
    roleName: '只读观察者',
    targetPath: '/p/504/overview',
    expiresAt: '2099-07-13T00:00:00Z'
  });

  assert.equal(values.size, 1);
  assert.equal(readProjectSession(storage, 504)?.sessionToken, 'session-504');
  assert.equal(readProjectSession(storage, 503), null);
  assert.equal(values.size, 0);
});

test('stored workspace uses one canonical token field without duplicating the secret', () => {
  const values = new Map<string, string>();
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value)
  };

  saveProjectSession(storage, {
    sessionToken: 'session-503',
    projectId: 503,
    projectName: 'C 塔项目',
    roleCode: 'PROJECT_ADMIN',
    roleName: '项目负责人',
    targetPath: '/p/503/overview',
    expiresAt: '2099-07-13T00:00:00Z'
  });

  const stored = JSON.parse(String(values.get(ACTIVE_WORKSPACE_SESSION_KEY))) as Record<string, unknown>;
  assert.equal(stored.projectId, 503);
  assert.equal(stored.token, 'session-503');
  assert.equal(stored.expiresAt, '2099-07-13T00:00:00Z');
  assert.equal('sessionToken' in stored, false);
});

test('expired workspace is removed when it is read', () => {
  const values = new Map<string, string>();
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key)
  };
  saveProjectSession(storage, {
    token: 'expired-session-503',
    projectId: 503,
    projectName: 'C 塔项目',
    roleCode: 'PROJECT_LEADER',
    roleName: '项目负责人',
    targetPath: '/p/503/overview',
    expiresAt: '2026-07-13T00:00:00Z'
  });

  assert.equal(readProjectSession(storage, 503, Date.parse('2026-07-13T00:00:01Z')), null);
  assert.equal(values.has(ACTIVE_WORKSPACE_SESSION_KEY), false);
});

test('legacy per-project token slots are never reused as the active workspace', () => {
  const values = new Map<string, string>([[
    'zhuoyu:collaboration:project:503:session',
    JSON.stringify({
      sessionToken: 'legacy-project-token',
      projectId: 503,
      projectName: 'C 塔项目',
      roleCode: 'PROJECT_LEADER',
      roleName: '项目负责人',
      targetPath: '/p/503/overview',
      expiresAt: '2099-07-13T00:00:00Z'
    })
  ]]);
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key)
  };

  assert.equal(readProjectSession(storage, 503), null);
});

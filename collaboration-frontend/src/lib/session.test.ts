import assert from 'node:assert/strict';
import test from 'node:test';

import {
  ACTIVE_WORKSPACE_SESSION_KEY,
  clearActiveProjectSession,
  clearCollaborationCsrf,
  getCollaborationCsrf,
  isWorkspaceSessionInvalid,
  projectSessionKey,
  readProjectSession,
  setCollaborationCsrf,
  saveProjectSession
} from './session';
import { ApiError } from './api';

test('logout cleanup removes the one active public workspace from this tab', () => {
  const values = new Map<string, string>([[ACTIVE_WORKSPACE_SESSION_KEY, 'public-workspace']]);
  clearActiveProjectSession({
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key)
  });

  assert.equal(values.has(ACTIVE_WORKSPACE_SESSION_KEY), false);
});

test('CSRF bootstrap state stays in module memory and never reaches sessionStorage', () => {
  const values = new Map<string, string>();
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value)
  };

  clearCollaborationCsrf();
  setCollaborationCsrf({
    csrfToken: 'csrf-tab-a',
    expiresAt: '2099-07-13T00:10:00Z'
  });

  assert.deepEqual(getCollaborationCsrf(Date.parse('2099-07-13T00:00:00Z')),
    { csrfToken: 'csrf-tab-a', expiresAt: '2099-07-13T00:10:00Z' }
  );
  assert.equal(values.size, 0);
});

test('invalid or expired in-memory CSRF state fails closed', () => {
  clearCollaborationCsrf();
  setCollaborationCsrf({ csrfToken: 'csrf-invalid-time', expiresAt: 'not-a-time' });
  assert.equal(getCollaborationCsrf(Date.parse('2026-07-28T00:00:00Z')), null);

  setCollaborationCsrf({ csrfToken: 'csrf-expired', expiresAt: '2026-07-27T23:59:59Z' });
  assert.equal(getCollaborationCsrf(Date.parse('2026-07-28T00:00:00Z')), null);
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
  assert.equal(isWorkspaceSessionInvalid(
    new ApiError('COLLABORATION_LOBBY_SESSION_INVALID', '大厅会话已失效')
  ), true);
  assert.equal(isWorkspaceSessionInvalid(
    new ApiError('COLLABORATION_WEB_SESSION_INVALID', '账号终端会话已失效')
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
    projectId: 503,
    projectName: 'C 塔项目',
    roleCode: 'PROJECT_ADMIN',
    roleName: '项目负责人',
    targetPath: '/p/503/bim',
    expiresAt: '2099-07-13T00:00:00Z'
  });

  assert.deepEqual(readProjectSession(storage, 503), {
    projectId: 503,
    projectName: 'C 塔项目',
    roleCode: 'PROJECT_ADMIN',
    roleName: '项目负责人',
    targetPath: '/p/503/bim',
    expiresAt: '2099-07-13T00:00:00Z'
  });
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
    projectId: 503,
    projectName: 'C 塔项目',
    roleCode: 'PROJECT_ADMIN',
    roleName: '项目负责人',
    targetPath: '/p/503/overview',
    expiresAt: '2099-07-13T00:00:00Z'
  });
  saveProjectSession(storage, {
    projectId: 504,
    projectName: 'D 塔项目',
    roleCode: 'PROJECT_VIEWER',
    roleName: '只读观察者',
    targetPath: '/p/504/overview',
    expiresAt: '2099-07-13T00:00:00Z'
  });

  assert.equal(values.size, 1);
  assert.equal(readProjectSession(storage, 504)?.projectId, 504);
  assert.equal(readProjectSession(storage, 503), null);
  assert.equal(values.size, 0);
});

test('stored workspace keeps only public routing metadata and discards legacy secrets', () => {
  const values = new Map<string, string>();
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value)
  };

  const legacyShapedWorkspace = {
    sessionToken: 'session-503',
    token: 'legacy-token-503',
    lobbyToken: 'legacy-lobby-token',
    csrfToken: 'csrf-must-remain-in-memory',
    csrfExpiresAt: '2099-07-13T00:10:00Z',
    'X-Collaboration-Session': 'legacy-header-secret',
    projectId: 503,
    projectName: 'C 塔项目',
    roleCode: 'PROJECT_ADMIN',
    roleName: '项目负责人',
    targetPath: '/p/503/overview',
    expiresAt: '2099-07-13T00:00:00Z'
  };
  saveProjectSession(storage, legacyShapedWorkspace);

  const stored = JSON.parse(String(values.get(ACTIVE_WORKSPACE_SESSION_KEY))) as Record<string, unknown>;
  assert.equal(stored.projectId, 503);
  assert.equal(stored.expiresAt, '2099-07-13T00:00:00Z');
  assert.equal('token' in stored, false);
  assert.equal('sessionToken' in stored, false);
  assert.doesNotMatch(JSON.stringify(stored), /csrf|lobbyToken|X-Collaboration-Session/i);
});

test('reading an old active slot sanitizes legacy secrets from returned public state', () => {
  const storage = {
    getItem: () => JSON.stringify({
      projectId: 503,
      projectName: 'C 塔项目',
      roleCode: 'PROJECT_ADMIN',
      roleName: '项目负责人',
      targetPath: '/p/503/overview',
      expiresAt: '2099-07-13T00:00:00Z',
      token: 'legacy-workspace-secret',
      csrfToken: 'legacy-csrf-value'
    }),
    setItem: () => undefined
  };

  assert.deepEqual(readProjectSession(storage, 503), {
    projectId: 503,
    projectName: 'C 塔项目',
    roleCode: 'PROJECT_ADMIN',
    roleName: '项目负责人',
    targetPath: '/p/503/overview',
    expiresAt: '2099-07-13T00:00:00Z'
  });
});

test('expired workspace is removed when it is read', () => {
  const values = new Map<string, string>();
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key)
  };
  saveProjectSession(storage, {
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

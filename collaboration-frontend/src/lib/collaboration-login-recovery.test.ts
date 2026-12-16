import assert from 'node:assert/strict';
import test from 'node:test';

import { ApiError } from './api';
import * as recovery from './collaboration-login-recovery';

test('the unified web-session failure needs local login recovery', () => {
  assert.equal(recovery.requiresCollaborationLogin(new ApiError(
    'COLLABORATION_WEB_SESSION_INVALID', '登录会话无效', '', undefined, 401
  )), true);
});

test('a workspace-expired error is recoverable via :enter and does not require login', () => {
  const err = new ApiError('COLLAB_SESSION_EXPIRED', '会话已过期', '', undefined, 401);
  assert.equal(recovery.requiresCollaborationLogin(err), false);
  assert.equal(recovery.isRecoverableWorkspaceExpiry(err), true);
  assert.equal(recovery.isRecoverableWorkspaceExpiry(new ApiError(
    'COLLABORATION_SESSION_INVALID', '工作区失效', '', undefined, 401
  )), true);
});

test('CORE_AUTH_SESSION_EXPIRED triggers local login recovery', () => {
  assert.equal(recovery.requiresCollaborationLogin(new ApiError(
    'CORE_AUTH_SESSION_EXPIRED', '登录已失效', '', undefined, 401
  )), true);
});

test('buildCollaborationLoginLocation preserves valid returnTo and falls back to /projects', () => {
  assert.deepEqual(recovery.buildCollaborationLoginLocation('/p/505/files'), {
    name: 'login',
    query: { returnTo: '/p/505/files' }
  });
  assert.deepEqual(recovery.buildCollaborationLoginLocation('/p/505/files?bad=1'), {
    name: 'login',
    query: { returnTo: '/projects' }
  });
});

test('a service or permission response must not be reclassified as login failure', () => {
  for (const status of [403, 500, 503]) {
    assert.equal(recovery.requiresCollaborationLogin(new ApiError(
      'COLLABORATION_LOBBY_SESSION_INVALID', '非认证状态', '', undefined, status
    )), false);
  }
});

test('the login return target accepts only the project lobby or an explicit app page', () => {
  assert.deepEqual(recovery.parseCollaborationReturnTarget('/projects'), {
    ok: true, value: { path: '/projects', projectId: null }
  });
});

test('an allowed fixed-project page retains its project identity for server re-entry', () => {
  assert.deepEqual(recovery.parseCollaborationReturnTarget('/p/505/files'), {
    ok: true, value: { path: '/p/505/files', projectId: 505 }
  });
});

test('model detail and fixed revision Viewer paths are allowed without carrying credentials', () => {
  for (const path of ['/p/505/models/74', '/p/505/models/74/viewer/73341', '/p/505/files/lfh_abc-123/model-preview']) {
    assert.deepEqual(recovery.parseCollaborationReturnTarget(path), {
      ok: true, value: { path, projectId: 505 }
    });
  }
});

test('non-page and ambiguous return targets fail closed rather than normalizing URLs', () => {
  const values: unknown[] = [
    undefined, null, [], ['/projects'], {}, '', '/login', '/launch', '/activate',
    '/mobile-launch', '/viewer/mobile', '/public/model-preview',
    'https://collab.zhuoyusmart.top/projects', 'https://datahub.zhuoyusmart.top/projects',
    '//evil.example/projects', '/\\evil.example/projects', '/api/collaboration/me/projects',
    '/assets/app.js', '/p/505/files?token=not-a-real-token', '/projects#fragment',
    '/p/505/files/../team', '/p/505/%2e%2e/projects', '/p/505/%2ffiles',
    '/p/505/files\n', '/p/0/files', '/p/01/files', '/p/9007199254740992/files',
    '/p/505/models/9007199254740992', '/p/505/files/not_allowed.png/model-preview'
  ];
  for (const value of values) {
    assert.deepEqual(recovery.parseCollaborationReturnTarget(value), {
      ok: false, code: 'RETURN_TARGET_INVALID'
    });
  }
});

test('entry tickets, project changes and unrelated 401 failures never become automatic login recovery', () => {
  for (const code of ['COLLAB_LAUNCH_EXPIRED', 'COLLAB_TICKET_INVALID', 'COLLAB_SESSION_STALE',
    'COLLAB_PROJECT_CONTEXT_MISMATCH', 'COLLABORATION_AUTH_INVALID_CREDENTIAL', 'UNKNOWN_UNAUTHORIZED']) {
    assert.equal(recovery.requiresCollaborationLogin(new ApiError(code, '失败', '', undefined, 401)), false);
  }
  assert.equal(recovery.requiresCollaborationLogin(new TypeError('network failed')), false);
});

test('a post-login project return obtains a fresh authorized workspace before navigation', async () => {
  const workspace = {
    projectId: 505, projectName: '测试项目', roleCode: 'EMPLOYEE', roleName: '员工',
    targetPath: '/p/505/overview', expiresAt: '2099-01-01T00:00:00Z'
  };
  const entered: number[] = [];
  const result = await recovery.prepareCollaborationLoginReturn('/p/505/files', async id => {
    entered.push(id);
    return workspace;
  });
  assert.deepEqual(entered, [505]);
  assert.deepEqual(result, { ok: true, value: { path: '/p/505/files', workspace } });
});

test('a different project response never authorizes the requested return', async () => {
  const result = await recovery.prepareCollaborationLoginReturn('/p/505/files', async () => ({
    projectId: 506, projectName: '其他项目', roleCode: 'EMPLOYEE', roleName: '员工',
    targetPath: '/p/506/overview', expiresAt: '2099-01-01T00:00:00Z'
  }));
  assert.equal(result.ok, false);
  if (!result.ok) {
    assert.equal(result.error.code, 'PROJECT_REENTRY_FAILED');
    assert(result.error.cause instanceof ApiError);
    assert.equal(result.error.cause.code, 'COLLAB_RESPONSE_INVALID');
  }
});

test('an expired or incomplete fresh project response is not ready to navigate', async () => {
  const result = await recovery.prepareCollaborationLoginReturn('/p/505/files', async () => ({
    projectId: 505, projectName: '', roleCode: 'EMPLOYEE', roleName: '员工',
    targetPath: '/p/505/overview', expiresAt: '2000-01-01T00:00:00Z'
  }));
  assert.equal(result.ok, false);
  if (!result.ok) assert(result.error.cause instanceof ApiError);
});

test('an invalid target falls back to the lobby without calling project entry', async () => {
  const result = await recovery.prepareCollaborationLoginReturn('https://other.example/p/505/files', async () => {
    assert.fail('invalid return must not enter a project');
  });
  assert.deepEqual(result, { ok: true, value: { path: '/projects', workspace: null } });
});

test('project permission and service failures stay explicit failed returns without a second login', async () => {
  const cause = new ApiError('COLLABORATION_PROJECT_FORBIDDEN', '无权访问', '', undefined, 403);
  const result = await recovery.prepareCollaborationLoginReturn('/p/505/models', async () => { throw cause; });
  assert.deepEqual(result, { ok: false, error: { code: 'PROJECT_REENTRY_FAILED', cause } });
});

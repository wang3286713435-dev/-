import assert from 'node:assert/strict';
import test from 'node:test';

import {
  exchangeLaunchId,
  fetchProjectContext,
  friendlyCollaborationError
} from './collaboration';
import { ApiError } from '@/lib/api';
import { clearCollaborationCsrf, getCollaborationCsrf } from '@/lib/session';

test('launch exchange exposes no browser secret and installs CSRF in memory', async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => new Response(JSON.stringify({
    code: 'OK',
    message: 'success',
    data: {
      projectId: 503,
      projectName: 'C 塔项目',
      roleCode: 'PROJECT_LEADER',
      roleName: '项目负责人',
      targetPath: '/p/503/files',
      expiresAt: '2026-07-13T13:00:00Z',
      csrfToken: 'csrf-launch-wrapper',
      csrfExpiresAt: '2099-07-13T13:00:00Z'
    },
    traceId: 'trace-exchange',
    timestamp: '2026-07-13T12:00:00Z'
  }), { status: 200, headers: { 'Content-Type': 'application/json' } });

  try {
    const workspace = await exchangeLaunchId('l'.repeat(43));

    assert.equal(workspace.projectId, 503);
    assert.equal('token' in workspace, false);
    assert.equal('sessionToken' in workspace, false);
    assert.equal(
      getCollaborationCsrf(Date.parse('2099-07-13T12:00:00Z'))?.csrfToken,
      'csrf-launch-wrapper'
    );
  } finally {
    clearCollaborationCsrf();
    globalThis.fetch = originalFetch;
  }
});

test('project context accepts only the public project id and relies on the Cookie session', async () => {
  const originalFetch = globalThis.fetch;
  let capturedInit: RequestInit | undefined;
  globalThis.fetch = async (_input, init) => {
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        projectId: 503,
        projectName: 'C 塔项目'
      },
      traceId: 'trace-context',
      timestamp: '2026-07-13T12:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  try {
    await fetchProjectContext(503);

    assert.equal(fetchProjectContext.length, 1);
    assert.equal(capturedInit?.credentials, 'include');
    assert.equal(
      new Headers(capturedInit?.headers).get('X-Collaboration-Session'),
      null
    );
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test('changed project membership offers re-entry from the Collab project lobby', () => {
  assert.equal(
    friendlyCollaborationError(new ApiError('COLLAB_SESSION_STALE', '权限已变化')),
    '项目成员或权限已变化，请在项目大厅重新进入。'
  );
});

test('an expired lobby session offers login inside Collab instead of sending the user to DataHub', () => {
  assert.equal(
    friendlyCollaborationError(new ApiError('COLLABORATION_LOBBY_SESSION_INVALID', '大厅会话已失效', '', undefined, 401)),
    '登录状态已失效，请在协同平台重新登录。'
  );
  assert.equal(
    friendlyCollaborationError(new ApiError('COLLAB_SESSION_EXPIRED', '工作区过期', '', undefined, 401)),
    '项目工作区会话已过期，请重新进入项目。'
  );
});

test('a server outage is not described as an expired login even with a session-looking code', () => {
  assert.equal(
    friendlyCollaborationError(new ApiError('COLLABORATION_LOBBY_SESSION_INVALID', '服务不可用', '', undefined, 503)),
    '协同服务暂时不可用，请稍后重试。'
  );
});

test('a permission refusal stays a permission message rather than inviting repeated login', () => {
  assert.equal(
    friendlyCollaborationError(new ApiError('COLLAB_SESSION_EXPIRED', '无权访问', '', undefined, 403)),
    '你无权执行此操作，如有疑问请联系管理员。'
  );
});

test('an invalid upload ticket preserves its own retry guidance instead of forcing a new platform entry', () => {
  assert.equal(
    friendlyCollaborationError(new ApiError('COLLAB_UPLOAD_TICKET_INVALID', '上传票据已失效，请重新上传。', '', undefined, 400)),
    '上传票据已失效，请重新上传。'
  );
});

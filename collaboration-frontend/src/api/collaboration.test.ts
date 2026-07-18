import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createProjectInvitation,
  exchangeLaunchId,
  friendlyCollaborationError
} from './collaboration';
import { ApiError } from '@/lib/api';

test('launch exchange exposes one canonical workspace token with a compatibility alias', async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => new Response(
    JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        sessionToken: 'workspace-503',
        projectId: 503,
        projectName: 'C 塔项目',
        roleCode: 'PROJECT_LEADER',
        roleName: '项目负责人',
        targetPath: '/p/503/bim',
        expiresAt: '2026-07-13T13:00:00Z'
      },
      traceId: 'trace-exchange',
      timestamp: '2026-07-13T12:00:00Z'
    }),
    { status: 200, headers: { 'Content-Type': 'application/json' } }
  );

  try {
    const workspace = await exchangeLaunchId('l'.repeat(43));

    assert.equal(workspace.token, 'workspace-503');
    assert.equal(workspace.sessionToken, 'workspace-503');
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test('project invitation sends the workspace session header and fixed BIM WeChat body', async () => {
  const originalFetch = globalThis.fetch;
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  globalThis.fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(
      JSON.stringify({
        code: 'OK',
        message: 'success',
        data: {
          invitationToken: 'invite_Abc123456789',
          expiresAt: '2026-07-13T13:00:00Z',
          entryPath: 'pages/viewer/index?invitationToken=invite_Abc123456789'
        },
        traceId: 'trace-invite',
        timestamp: '2026-07-13T12:00:00Z'
      }),
      { status: 200, headers: { 'Content-Type': 'application/json' } }
    );
  };

  try {
    const result = await createProjectInvitation(
      503,
      4102,
      '13800138000',
      'project-session-503'
    );

    assert.equal(capturedInput, '/api/collaboration/projects/503/invitations');
    assert.equal(capturedInit?.method, 'POST');
    assert.equal(
      new Headers(capturedInit?.headers).get('X-Collaboration-Session'),
      'project-session-503'
    );
    assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
      phoneNumber: '13800138000',
      provider: 'WECHAT_MINIPROGRAM',
      target: 'BIM',
      jobId: 4102
    });
    assert.deepEqual(result, {
      invitationToken: 'invite_Abc123456789',
      expiresAt: '2026-07-13T13:00:00Z',
      entryPath: 'pages/viewer/index?invitationToken=invite_Abc123456789'
    });
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test('expired workspace guidance sends the user back through the project management platform', () => {
  assert.equal(
    friendlyCollaborationError(new ApiError('COLLAB_SESSION_STALE', '权限已变化')),
    '权限已变化，请从项目管理平台重新进入。'
  );
});

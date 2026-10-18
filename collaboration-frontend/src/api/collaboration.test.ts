import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createProjectInvitation,
  createViewerSession,
  exchangeLaunchId,
  fetchProjectContext,
  friendlyCollaborationError
} from './collaboration';
import { ApiError } from '@/lib/api';
import { clearCollaborationCsrf } from '@/lib/session';

test('launch exchange exposes no browser secret and installs CSRF for the next write', async () => {
  const originalFetch = globalThis.fetch;
  let writeInit: RequestInit | undefined;
  globalThis.fetch = async (input, init) => {
    if (String(input).endsWith('/invitations')) {
      writeInit = init;
      return new Response(JSON.stringify({
        code: 'OK',
        message: 'success',
        data: {
          invitationToken: 'invite_after_exchange',
          expiresAt: '2099-07-13T13:00:00Z',
          entryPath: 'pages/viewer/index?invitationToken=invite_after_exchange'
        },
        traceId: 'trace-invite-after-exchange',
        timestamp: '2026-07-13T12:00:00Z'
      }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        projectId: 503,
        projectName: 'C 塔项目',
        roleCode: 'PROJECT_LEADER',
        roleName: '项目负责人',
        targetPath: '/p/503/bim',
        expiresAt: '2026-07-13T13:00:00Z',
        csrfToken: 'csrf-launch-wrapper',
        csrfExpiresAt: '2099-07-13T13:00:00Z'
      },
      traceId: 'trace-exchange',
      timestamp: '2026-07-13T12:00:00Z'
    }),
      { status: 200, headers: { 'Content-Type': 'application/json' } }
    );
  };

  try {
    const workspace = await exchangeLaunchId('l'.repeat(43));
    await createProjectInvitation(503, 4102, '13800138000');

    assert.equal(workspace.projectId, 503);
    assert.equal('token' in workspace, false);
    assert.equal('sessionToken' in workspace, false);
    assert.equal(
      new Headers(writeInit?.headers).get('X-CSRF-Token'),
      'csrf-launch-wrapper'
    );
  } finally {
    clearCollaborationCsrf();
    globalThis.fetch = originalFetch;
  }
});

test('project invitation relies on the Cookie session and sends the fixed BIM WeChat body', async () => {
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
      '13800138000'
    );

    assert.equal(createProjectInvitation.length, 3);
    assert.equal(capturedInput, '/api/collaboration/projects/503/invitations');
    assert.equal(capturedInit?.method, 'POST');
    assert.equal(capturedInit?.credentials, 'include');
    assert.equal(
      new Headers(capturedInit?.headers).get('X-Collaboration-Session'),
      null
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

test('viewer session accepts no browser credential and delegates the write to the Cookie client', async () => {
  const originalFetch = globalThis.fetch;
  let capturedInit: RequestInit | undefined;
  globalThis.fetch = async (_input, init) => {
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        handle: 'viewer-handle',
        jobId: 4102,
        modelAccessAddress: '/api/collaboration/viewer-assets/viewer-handle/model',
        engineStaticBase: '/engine',
        expiresAt: '2026-07-13T13:00:00Z'
      },
      traceId: 'trace-viewer',
      timestamp: '2026-07-13T12:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  try {
    await createViewerSession(503, 4102);

    assert.equal(createViewerSession.length, 2);
    assert.equal(capturedInit?.credentials, 'include');
    assert.equal(
      new Headers(capturedInit?.headers).get('X-Collaboration-Session'),
      null
    );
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

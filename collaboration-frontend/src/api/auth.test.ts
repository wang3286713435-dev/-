import assert from 'node:assert/strict';
import test from 'node:test';

import {
  activateWebInvitation,
  exchangeLaunchId,
  logoutCollaboration,
  passwordLogin,
  previewWebInvitation
} from './auth';

test('launch exchange maps the wire session secret to the canonical workspace token', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const fetcher: typeof fetch = async (input) => {
    capturedInput = input;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        sessionToken: 'workspace-503',
        projectId: 503,
        projectName: 'C 塔项目',
        roleCode: 'PROJECT_LEADER',
        roleName: '项目负责人',
        targetPath: '/p/503/overview',
        expiresAt: '2026-07-13T00:30:00Z'
      },
      traceId: 'trace-launch-exchange',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const workspace = await exchangeLaunchId('L'.repeat(43), fetcher);

  assert.equal(capturedInput, '/api/collaboration/auth/exchange');
  assert.equal(workspace.token, 'workspace-503');
  assert.equal(workspace.sessionToken, 'workspace-503');
});

test('password login posts credentials to the fixed collaboration endpoint with the lobby cookie contract', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        userId: 9,
        displayName: '外部参建方',
        accountType: 'COLLAB_EXTERNAL',
        expiresAt: '2026-07-14T00:00:00Z'
      },
      traceId: 'trace-login',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const result = await passwordLogin(
    { loginName: '13800138000', password: 'strong-password' },
    fetcher
  );

  assert.equal(capturedInput, '/api/collaboration/auth/password-login');
  assert.equal(capturedInit?.method, 'POST');
  assert.equal(capturedInit?.credentials, 'same-origin');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    loginName: '13800138000',
    password: 'strong-password'
  });
  assert.equal(result.accountType, 'COLLAB_EXTERNAL');
});

test('web invitation preview sends the activation id only in the JSON body', async () => {
  const activationId = 'J'.repeat(43);
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        projectId: 503,
        projectName: 'C 塔项目',
        inviteeName: '外部参建方',
        phoneMasked: '138****8000',
        roleName: '受邀外部方',
        expiresAt: '2026-07-14T00:00:00Z'
      },
      traceId: 'trace-preview',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await previewWebInvitation(activationId, fetcher);

  assert.equal(capturedInput, '/api/collaboration/auth/web-invitations/preview');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), { activationId });
  assert.equal(String(capturedInput).includes(activationId), false);
});

test('web invitation activation sends the supplied identity fields only to the fixed endpoint', async () => {
  const activationId = 'K'.repeat(43);
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        userId: 9,
        projectId: 503,
        projectName: 'C 塔项目',
        accountType: 'COLLAB_EXTERNAL'
      },
      traceId: 'trace-activate',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await activateWebInvitation({
    activationId,
    phoneNumber: '13800138000',
    displayName: '外部参建方',
    password: 'strong-password'
  }, fetcher);

  assert.equal(capturedInput, '/api/collaboration/auth/web-invitations/activate');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    activationId,
    phoneNumber: '13800138000',
    displayName: '外部参建方',
    password: 'strong-password'
  });
});

test('collaboration logout revokes the lobby cookie through a same-origin POST', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: null,
      traceId: 'trace-logout',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await logoutCollaboration(fetcher);

  assert.equal(capturedInput, '/api/collaboration/auth/logout');
  assert.equal(capturedInit?.method, 'POST');
  assert.equal(capturedInit?.credentials, 'same-origin');
  assert.equal(capturedInit?.body, undefined);
});

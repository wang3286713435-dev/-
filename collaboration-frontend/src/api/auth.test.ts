import assert from 'node:assert/strict';
import test from 'node:test';

import {
  activateWebInvitation,
  bootstrapCollaborationCsrf,
  exchangeLaunchId,
  logoutCollaboration,
  passwordLogin,
  previewWebInvitation
} from './auth';
import {
  clearCollaborationCsrf,
  getCollaborationCsrf,
  setCollaborationCsrf
} from '@/lib/session';
import { ApiError } from '@/lib/api';
import { advanceCollaborationAuthEpoch, getCollaborationAuthEpoch } from '@/lib/collaboration-auth-epoch';

test('launch exchange stores backend CSRF fields in memory and returns only public workspace state', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const fetcher: typeof fetch = async (input) => {
    capturedInput = input;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        projectId: 503,
        projectName: 'C 塔项目',
        roleCode: 'PROJECT_LEADER',
        roleName: '项目负责人',
        targetPath: '/p/503/overview',
        expiresAt: '2099-07-13T00:30:00Z',
        csrfToken: 'csrf-launch-a',
        csrfExpiresAt: '2099-07-13T00:10:00Z',
        sessionToken: 'legacy-workspace-secret',
        lobbyToken: 'legacy-lobby-secret'
      },
      traceId: 'trace-launch-exchange',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  clearCollaborationCsrf();
  const workspace = await exchangeLaunchId('L'.repeat(43), fetcher);

  assert.equal(capturedInput, '/api/collaboration/auth/exchange');
  assert.deepEqual(workspace, {
    projectId: 503,
    projectName: 'C 塔项目',
    roleCode: 'PROJECT_LEADER',
    roleName: '项目负责人',
    targetPath: '/p/503/overview',
    expiresAt: '2099-07-13T00:30:00Z'
  });
  assert.deepEqual(getCollaborationCsrf(Date.parse('2099-07-13T00:00:00Z')), {
    csrfToken: 'csrf-launch-a',
    expiresAt: '2099-07-13T00:10:00Z'
  });
  clearCollaborationCsrf();
});

test('launch exchange fails closed when the backend omits its required CSRF grant', async () => {
  const fetcher: typeof fetch = async () => new Response(JSON.stringify({
    code: 'OK',
    message: 'success',
    data: {
      projectId: 503,
      projectName: 'C 塔项目',
      roleCode: 'PROJECT_LEADER',
      roleName: '项目负责人',
      targetPath: '/p/503/overview',
      expiresAt: '2099-07-13T00:30:00Z'
    },
    traceId: 'trace-missing-csrf',
    timestamp: '2026-07-13T00:00:00Z'
  }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  clearCollaborationCsrf();

  await assert.rejects(
    exchangeLaunchId('L'.repeat(43), fetcher),
    (error: unknown) => error instanceof ApiError && error.code === 'COLLAB_RESPONSE_INVALID'
  );
  assert.equal(getCollaborationCsrf(Date.parse('2099-07-13T00:00:00Z')), null);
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
        displayName: '内部员工',
        accountType: 'COMPANY',
        expiresAt: '2099-07-14T00:00:00Z',
        csrfToken: 'csrf-login-a',
        csrfExpiresAt: '2099-07-13T00:10:00Z'
      },
      traceId: 'trace-login',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  clearCollaborationCsrf();
  setCollaborationCsrf({ csrfToken: 'csrf-old', expiresAt: '2099-07-13T00:05:00Z' });
  const result = await passwordLogin(
    { loginName: '13800138000', password: 'strong-password' },
    fetcher
  );

  assert.equal(capturedInput, '/api/collaboration/auth/password-login');
  assert.equal(capturedInit?.method, 'POST');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-CSRF-Token'), null);
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    loginName: '13800138000',
    password: 'strong-password'
  });
  assert.equal(result.accountType, 'COMPANY');
  assert.equal('csrfToken' in result, false);
  assert.deepEqual(getCollaborationCsrf(Date.parse('2099-07-13T00:00:00Z')), {
    csrfToken: 'csrf-login-a',
    expiresAt: '2099-07-13T00:10:00Z'
  });
  clearCollaborationCsrf();
});

test('starting password login invalidates the prior local authorization epoch before sending', async () => {
  const previous = getCollaborationAuthEpoch();
  const fetcher: typeof fetch = async () => {
    assert.equal(getCollaborationAuthEpoch(), previous + 1);
    throw new Error('intentional offline login');
  };
  await assert.rejects(passwordLogin({ loginName: 'employee', password: 'not-a-secret-fixture' }, fetcher),
    /intentional offline login/);
});

test('CSRF bootstrap restores module memory from the Cookie-authenticated endpoint', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: { csrfToken: 'csrf-bootstrap-a', expiresAt: '2099-07-28T00:10:00Z' },
      traceId: 'trace-bootstrap',
      timestamp: '2026-07-28T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };
  clearCollaborationCsrf();

  const csrf = await bootstrapCollaborationCsrf(fetcher);

  assert.equal(capturedInput, '/api/collaboration/auth/csrf:bootstrap');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-CSRF-Token'), null);
  assert.deepEqual(csrf, {
    csrfToken: 'csrf-bootstrap-a',
    expiresAt: '2099-07-28T00:10:00Z'
  });
  assert.deepEqual(getCollaborationCsrf(Date.parse('2099-07-28T00:00:00Z')), csrf);
  clearCollaborationCsrf();
});

test('CSRF bootstrap rejects a malformed successful payload without installing it', async () => {
  const fetcher: typeof fetch = async () => new Response(JSON.stringify({
    code: 'OK',
    message: 'success',
    data: { csrfToken: '' },
    traceId: 'trace-bootstrap-invalid',
    timestamp: '2026-07-28T00:00:00Z'
  }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  clearCollaborationCsrf();

  await assert.rejects(
    bootstrapCollaborationCsrf(fetcher),
    (error: unknown) => error instanceof ApiError && error.code === 'COLLAB_RESPONSE_INVALID'
  );
  assert.equal(getCollaborationCsrf(Date.parse('2026-07-28T00:00:00Z')), null);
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

  clearCollaborationCsrf();
  setCollaborationCsrf({ csrfToken: 'csrf-preview-a', expiresAt: '2099-07-28T00:10:00Z' });
  await previewWebInvitation(activationId, fetcher);

  assert.equal(capturedInput, '/api/collaboration/auth/web-invitations/preview');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), { activationId });
  assert.equal(new Headers(capturedInit?.headers).get('X-CSRF-Token'), 'csrf-preview-a');
  assert.equal(String(capturedInput).includes(activationId), false);
  clearCollaborationCsrf();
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

  clearCollaborationCsrf();
  setCollaborationCsrf({ csrfToken: 'csrf-activate-a', expiresAt: '2099-07-28T00:10:00Z' });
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
  assert.equal(new Headers(capturedInit?.headers).get('X-CSRF-Token'), 'csrf-activate-a');
  clearCollaborationCsrf();
});

test('collaboration logout sends CSRF with the Cookie then clears module memory', async () => {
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

  clearCollaborationCsrf();
  setCollaborationCsrf({
    csrfToken: 'csrf-logout-a',
    expiresAt: '2099-07-28T00:10:00Z'
  });
  await logoutCollaboration(fetcher);

  assert.equal(capturedInput, '/api/collaboration/auth/logout');
  assert.equal(capturedInit?.method, 'POST');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-CSRF-Token'), 'csrf-logout-a');
  assert.equal(capturedInit?.body, undefined);
  assert.equal(getCollaborationCsrf(Date.parse('2099-07-28T00:00:00Z')), null);
});

test('launch exchange and explicit logout invalidate old work before their network requests', async () => {
  for (const transition of [
    (fetcher: typeof fetch) => exchangeLaunchId('one-use-launch', fetcher),
    (fetcher: typeof fetch) => logoutCollaboration(fetcher)
  ]) {
    const before = getCollaborationAuthEpoch();
    const fetcher: typeof fetch = async () => {
      assert.equal(getCollaborationAuthEpoch(), before + 1);
      throw new Error('intentional network refusal');
    };
    await assert.rejects(transition(fetcher), /intentional network refusal/);
  }
});

test('an older login response cannot install credentials after a newer auth transition', async () => {
  let respond!: (response: Response) => void;
  const fetcher: typeof fetch = () => new Promise<Response>((resolve) => { respond = resolve; });
  clearCollaborationCsrf();
  const login = passwordLogin({ loginName: 'employee', password: 'strong-password' }, fetcher);
  advanceCollaborationAuthEpoch();
  respond(new Response(JSON.stringify({
    code: 'OK', message: 'success', data: {
      userId: 9, displayName: '员工', accountType: 'EMPLOYEE',
      expiresAt: '2099-07-20T00:00:00Z', csrfToken: 'late-login-token',
      csrfExpiresAt: '2099-07-20T00:00:00Z'
    }
  }), { status: 200, headers: { 'Content-Type': 'application/json' } }));
  await assert.rejects(login, { code: 'COLLAB_AUTH_TRANSITION_STALE' });
  assert.equal(getCollaborationCsrf(), null);
});

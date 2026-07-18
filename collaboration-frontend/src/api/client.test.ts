import assert from 'node:assert/strict';
import test from 'node:test';

import { collaborationRequest } from './client';

test('collaboration request uses same-origin credentials without inventing an authorization token', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: { accepted: true },
      traceId: 'trace-client',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const result = await collaborationRequest<{ accepted: boolean }>(
    '/api/collaboration/auth/password-login',
    { method: 'POST', body: { loginName: 'member', password: 'secret' } },
    fetcher
  );

  assert.deepEqual(result, { accepted: true });
  assert.equal(capturedInput, '/api/collaboration/auth/password-login');
  assert.equal(capturedInit?.credentials, 'same-origin');
  assert.equal(capturedInit?.cache, 'no-store');
  assert.equal(new Headers(capturedInit?.headers).get('Authorization'), null);
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
});

test('collaboration request forwards PUT for replacement-style project writes', async () => {
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (_input, init) => {
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: null,
      traceId: 'trace-client-put',
      timestamp: '2026-07-17T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await collaborationRequest('/api/collaboration/projects/503/members/91/roles', {
    method: 'PUT',
    workspaceToken: 'workspace-503',
    body: { roleIds: [2], changeReason: '调整项目分工' }
  }, fetcher);

  assert.equal(capturedInit?.method, 'PUT');
});

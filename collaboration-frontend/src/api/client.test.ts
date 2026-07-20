import assert from 'node:assert/strict';
import test from 'node:test';

import { collaborationRawPut, collaborationRequest } from './client';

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

test('raw PUT preserves the Blob and sends both workspace and one-time upload tickets', async () => {
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (_input, init) => {
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: { status: 'UPLOADED' },
      traceId: 'trace-client-raw-put',
      timestamp: '2026-07-20T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };
  const content = new Blob([new Uint8Array([0, 255, 10])], {
    type: 'application/octet-stream'
  });

  const result = await collaborationRawPut<{ status: string }>(
    '/api/collaboration/projects/503/model-uploads/upload-1/content',
    content,
    {
      workspaceToken: 'workspace-503',
      uploadTicket: 'upload-ticket-once'
    },
    fetcher
  );

  const headers = new Headers(capturedInit?.headers);
  assert.equal(capturedInit?.method, 'PUT');
  assert.equal(capturedInit?.body, content);
  assert.equal(headers.get('Content-Type'), 'application/octet-stream');
  assert.equal(headers.get('X-Collaboration-Session'), 'workspace-503');
  assert.equal(headers.get('X-Collaboration-Upload-Ticket'), 'upload-ticket-once');
  assert.deepEqual(result, { status: 'UPLOADED' });
});

test('raw PUT preserves byte arrays and their declared content type', async () => {
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (_input, init) => {
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: null,
      traceId: 'trace-client-bytes',
      timestamp: '2026-07-20T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };
  const content = new Uint8Array([82, 86, 84]);

  await collaborationRawPut(
    '/api/collaboration/projects/503/model-uploads/upload-2/content',
    content,
    {
      workspaceToken: 'workspace-503',
      uploadTicket: 'upload-ticket-two',
      contentType: 'application/vnd.autodesk.revit'
    },
    fetcher
  );

  assert.equal(capturedInit?.body, content);
  assert.equal(
    new Headers(capturedInit?.headers).get('Content-Type'),
    'application/vnd.autodesk.revit'
  );
});

test('collaboration request forwards DELETE for project-scoped resource cancellation', async () => {
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (_input, init) => {
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: null,
      traceId: 'trace-client-delete',
      timestamp: '2026-07-20T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await collaborationRequest(
    '/api/collaboration/projects/503/model-uploads/upload-1',
    { method: 'DELETE', workspaceToken: 'workspace-503' },
    fetcher
  );

  assert.equal(capturedInit?.method, 'DELETE');
  assert.equal(
    new Headers(capturedInit?.headers).get('X-Collaboration-Session'),
    'workspace-503'
  );
});

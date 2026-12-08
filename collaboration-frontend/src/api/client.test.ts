import assert from 'node:assert/strict';
import test from 'node:test';

import { collaborationBinaryPut, collaborationRawPut, collaborationRequest } from './client';
import { clearCollaborationCsrf, getCollaborationCsrf, setCollaborationCsrf } from '@/lib/session';
import { ApiError } from '@/lib/api';

test('collaboration request includes the HttpOnly collaboration cookie without inventing a token', async () => {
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
  assert.equal(capturedInit?.credentials, 'include');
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

  clearCollaborationCsrf();
  setCollaborationCsrf({
    csrfToken: 'csrf-tab-put',
    expiresAt: '2099-07-28T00:10:00Z'
  });
  await collaborationRequest('/api/collaboration/projects/503/members/91/roles', {
    method: 'PUT',
    body: { roleIds: [2], changeReason: '调整项目分工' }
  }, fetcher);

  assert.equal(capturedInit?.method, 'PUT');
  assert.equal(
    new Headers(capturedInit?.headers).get('X-CSRF-Token'),
    'csrf-tab-put'
  );
  clearCollaborationCsrf();
});

test('a project POST sends the current in-memory CSRF nonce', async () => {
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (_input, init) => {
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: null,
      traceId: 'trace-client-csrf',
      timestamp: '2026-07-28T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };
  clearCollaborationCsrf();
  setCollaborationCsrf({
    csrfToken: 'csrf-tab-a',
    expiresAt: '2099-07-28T00:10:00Z'
  });

  await collaborationRequest(
    '/api/collaboration/projects/503:enter',
    { method: 'POST' },
    fetcher
  );

  assert.equal(
    new Headers(capturedInit?.headers).get('X-CSRF-Token'),
    'csrf-tab-a'
  );
  clearCollaborationCsrf();
});

test('a trusted download POST forwards its idempotency key without inventing auth headers', async () => {
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (_input, init) => {
    capturedInit = init;
    return Response.json({
      code: 'OK', message: 'success', data: { accepted: true }, traceId: 'trace-download', timestamp: '2026-08-12T00:00:00Z'
    });
  };

  await collaborationRequest('/api/collaboration/projects/503/files-v2/files/file-a/delivery-download-sessions', {
    method: 'POST',
    idempotencyKey: 'download-request-a'
  }, fetcher);

  const headers = new Headers(capturedInit?.headers);
  assert.equal(headers.get('Idempotency-Key'), 'download-request-a');
  assert.equal(headers.get('Authorization'), null);
  assert.equal(headers.get('X-Collaboration-Session'), null);
});

test('a project PATCH sends the current in-memory CSRF nonce', async () => {
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (_input, init) => {
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK', message: 'success', data: null, traceId: 'trace-patch', timestamp: '2026-07-28T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };
  clearCollaborationCsrf();
  setCollaborationCsrf({ csrfToken: 'csrf-tab-patch', expiresAt: '2099-07-28T00:10:00Z' });

  await collaborationRequest('/api/collaboration/projects/503/resource', {
    method: 'PATCH', body: { name: '新名称' }
  }, fetcher);

  assert.equal(new Headers(capturedInit?.headers).get('X-CSRF-Token'), 'csrf-tab-patch');
  clearCollaborationCsrf();
});

test('GET and HEAD never send the in-memory CSRF nonce', async () => {
  const captured: RequestInit[] = [];
  const fetcher: typeof fetch = async (_input, init) => {
    captured.push(init ?? {});
    return new Response(JSON.stringify({
      code: 'OK', message: 'success', data: null, traceId: 'trace-safe', timestamp: '2026-07-28T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };
  clearCollaborationCsrf();
  setCollaborationCsrf({ csrfToken: 'csrf-must-not-leak', expiresAt: '2099-07-28T00:10:00Z' });

  await collaborationRequest('/api/collaboration/me/projects', {}, fetcher);
  await collaborationRequest('/api/collaboration/me/projects', { method: 'HEAD' }, fetcher);

  assert.equal(new Headers(captured[0]?.headers).get('X-CSRF-Token'), null);
  assert.equal(new Headers(captured[1]?.headers).get('X-CSRF-Token'), null);
  clearCollaborationCsrf();
});

test('an explicit CSRF rejection bootstraps and retries the write exactly once', async () => {
  const calls: Array<{ input: RequestInfo | URL; init?: RequestInit }> = [];
  const fetcher: typeof fetch = async (input, init) => {
    calls.push({ input, init });
    if (calls.length === 1) {
      return new Response(JSON.stringify({
        code: 'COLLABORATION_CSRF_INVALID',
        message: 'CSRF 校验失败',
        data: null,
        traceId: 'trace-csrf-invalid',
        timestamp: '2026-07-28T00:00:00Z'
      }), { status: 403, headers: { 'Content-Type': 'application/json' } });
    }
    if (calls.length === 2) {
      return new Response(JSON.stringify({
        code: 'OK',
        message: 'success',
        data: { csrfToken: 'csrf-refreshed', expiresAt: '2099-07-28T00:10:00Z' },
        traceId: 'trace-bootstrap',
        timestamp: '2026-07-28T00:00:01Z'
      }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: { entered: true },
      traceId: 'trace-retry',
      timestamp: '2026-07-28T00:00:02Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };
  clearCollaborationCsrf();

  const result = await collaborationRequest<{ entered: boolean }>(
    '/api/collaboration/projects/503:enter',
    { method: 'POST' },
    fetcher
  );

  assert.deepEqual(result, { entered: true });
  assert.deepEqual(calls.map((call) => call.input), [
    '/api/collaboration/projects/503:enter',
    '/api/collaboration/auth/csrf:bootstrap',
    '/api/collaboration/projects/503:enter'
  ]);
  assert.equal(new Headers(calls[0]?.init?.headers).get('X-CSRF-Token'), null);
  assert.equal(new Headers(calls[1]?.init?.headers).get('X-CSRF-Token'), null);
  assert.equal(new Headers(calls[2]?.init?.headers).get('X-CSRF-Token'), 'csrf-refreshed');
  assert.equal(calls[1]?.init?.credentials, 'include');
  clearCollaborationCsrf();
});

test('a rejected write fetch is never retried even when its error resembles a CSRF response', async () => {
  let calls = 0;
  const networkError = new ApiError('COLLABORATION_CSRF_INVALID', 'network rejected');
  const fetcher: typeof fetch = async () => {
    calls += 1;
    throw networkError;
  };
  clearCollaborationCsrf();
  setCollaborationCsrf({ csrfToken: 'csrf-current', expiresAt: '2099-07-28T00:10:00Z' });

  await assert.rejects(
    collaborationRequest('/api/collaboration/projects/503:enter', { method: 'POST' }, fetcher),
    (error: unknown) => error === networkError
  );

  assert.equal(calls, 1);
  clearCollaborationCsrf();
});

test('raw PUT uses Cookie plus in-memory CSRF and keeps only the one-time upload ticket', async () => {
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
  clearCollaborationCsrf();
  setCollaborationCsrf({
    csrfToken: 'csrf-upload-a',
    expiresAt: '2099-07-28T00:10:00Z'
  });

  const result = await collaborationRawPut<{ status: string }>(
    '/api/collaboration/projects/503/model-uploads/upload-1/content',
    content,
    {
      uploadTicket: 'upload-ticket-once'
    },
    fetcher
  );

  const headers = new Headers(capturedInit?.headers);
  assert.equal(capturedInit?.method, 'PUT');
  assert.equal(capturedInit?.body, content);
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(headers.get('Content-Type'), 'application/octet-stream');
  assert.equal(headers.get('X-Collaboration-Session'), null);
  assert.equal(headers.get('X-CSRF-Token'), 'csrf-upload-a');
  assert.equal(headers.get('X-Collaboration-Upload-Ticket'), 'upload-ticket-once');
  assert.deepEqual(result, { status: 'UPLOADED' });
  clearCollaborationCsrf();
});

test('raw PUT retries once only after an explicit server CSRF rejection', async () => {
  const calls: Array<{ input: RequestInfo | URL; init?: RequestInit }> = [];
  const fetcher: typeof fetch = async (input, init) => {
    calls.push({ input, init });
    if (calls.length === 1) {
      return new Response(JSON.stringify({
        code: 'COLLABORATION_CSRF_INVALID', message: 'CSRF 校验失败', data: null,
        traceId: 'trace-upload-invalid', timestamp: '2026-07-28T00:00:00Z'
      }), { status: 403, headers: { 'Content-Type': 'application/json' } });
    }
    if (calls.length === 2) {
      return new Response(JSON.stringify({
        code: 'OK', message: 'success',
        data: { csrfToken: 'csrf-upload-refreshed', expiresAt: '2099-07-28T00:10:00Z' },
        traceId: 'trace-upload-bootstrap', timestamp: '2026-07-28T00:00:01Z'
      }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }
    return new Response(JSON.stringify({
      code: 'OK', message: 'success', data: { status: 'UPLOADED' },
      traceId: 'trace-upload-retry', timestamp: '2026-07-28T00:00:02Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };
  const body = new Blob(['model']);
  clearCollaborationCsrf();
  setCollaborationCsrf({ csrfToken: 'csrf-upload-stale', expiresAt: '2099-07-28T00:05:00Z' });

  await collaborationRawPut('/api/collaboration/projects/503/model-uploads/u/content', body, {
    uploadTicket: 'upload-ticket-once'
  }, fetcher);

  assert.equal(calls.length, 3);
  assert.equal(calls[0]?.init?.body, body);
  assert.equal(calls[2]?.init?.body, body);
  assert.equal(new Headers(calls[2]?.init?.headers).get('X-CSRF-Token'), 'csrf-upload-refreshed');
  assert.equal(new Headers(calls[2]?.init?.headers).get('X-Collaboration-Upload-Ticket'), 'upload-ticket-once');
  clearCollaborationCsrf();
});

test('browser binary upload reports bytes and resets the in-flight part on one CSRF replay', async (t) => {
  const path = '/api/collaboration/projects/503/files-v2/uploads/session/entries/1/parts/1';
  const payload = new Blob(['abcd']);
  const sent: number[] = [];
  const requests: Array<{ headers: Headers; body: Blob; credentials: boolean }> = [];
  const descriptor = Object.getOwnPropertyDescriptor(globalThis, 'XMLHttpRequest');
  let bootstraps = 0;
  t.mock.method(globalThis, 'fetch', async (url: RequestInfo, init?: RequestInit) => {
    assert.equal(url, '/api/collaboration/auth/csrf:bootstrap');
    assert.equal(init?.method, 'POST');
    bootstraps += 1;
    return new Response(JSON.stringify({ code: 'OK', data: { csrfToken: 'renewed', expiresAt: '2099-08-01T00:00:00Z' } }));
  });
  class Xhr {
    headers = new Headers();
    upload = { onprogress: null as ((event: { loaded: number }) => void) | null };
    onload: (() => void) | null = null;
    withCredentials = false;
    status = 0;
    responseText = '';
    open(method: string, url: string, async: boolean) {
      assert.equal(method, 'PUT');
      assert.equal(url, path);
      assert.equal(async, true);
    }
    setRequestHeader(name: string, value: string) { this.headers.set(name, value); }
    send(body: Blob) {
      requests.push({ headers: this.headers, body, credentials: this.withCredentials });
      const first = requests.length === 1;
      this.upload.onprogress?.({ loaded: first ? 3 : 2 });
      this.status = first ? 403 : 200;
      this.responseText = JSON.stringify(first
        ? { code: 'COLLABORATION_CSRF_INVALID' }
        : { code: 'OK', data: { receivedBytes: 4 } });
      this.onload?.();
    }
  }
  Object.defineProperty(globalThis, 'XMLHttpRequest', { value: Xhr, configurable: true });
  t.after(() => {
    if (descriptor) Object.defineProperty(globalThis, 'XMLHttpRequest', descriptor);
    else Reflect.deleteProperty(globalThis, 'XMLHttpRequest');
    clearCollaborationCsrf();
  });
  setCollaborationCsrf({ csrfToken: 'original', expiresAt: '2099-08-01T00:00:00Z' });

  const result = await collaborationBinaryPut(path, payload, {
    headers: { 'X-Upload-Part-Checksum': 'same-part-checksum' }, onUploadProgress: (bytes) => sent.push(bytes)
  });

  assert.equal(bootstraps, 1);
  assert.deepEqual(result, { receivedBytes: 4 });
  assert.deepEqual(sent, [0, 3, 0, 2]);
  assert.deepEqual(requests.map(({ headers }) => headers.get('X-CSRF-Token')), ['original', 'renewed']);
  assert.ok(requests.every((request) => request.credentials && request.body === payload
    && request.headers.get('X-Upload-Part-Checksum') === 'same-part-checksum'));
});

test('aborting a binary upload during CSRF renewal never replays bytes or installs the late token', async (t) => {
  const abort = new AbortController();
  let reportBootstrap!: () => void;
  const bootstrapping = new Promise<void>((resolve) => { reportBootstrap = resolve; });
  let releaseBootstrap!: () => void;
  const reply = new Promise<void>((resolve) => { releaseBootstrap = resolve; });
  const methods: string[] = [];
  setCollaborationCsrf({ csrfToken: 'old-token', expiresAt: '2099-08-01T00:00:00Z' });
  t.after(clearCollaborationCsrf);
  const transfer = collaborationBinaryPut('/api/collaboration/projects/503/files-v2/uploads/valid', new Blob(['a']), {
    signal: abort.signal
  }, async (_url, request) => {
    methods.push(request?.method ?? 'GET');
    if (request?.method === 'PUT') {
      return new Response(JSON.stringify({ code: 'COLLABORATION_CSRF_INVALID' }), { status: 403 });
    }
    reportBootstrap();
    await reply;
    assert.equal(request?.signal, abort.signal);
    return new Response(JSON.stringify({ code: 'OK', data: { csrfToken: 'late', expiresAt: '2099-08-01T00:00:00Z' } }));
  });
  await bootstrapping;
  abort.abort();
  releaseBootstrap();
  await assert.rejects(transfer, { name: 'AbortError' });
  assert.deepEqual(methods, ['PUT', 'POST']);
  assert.equal(getCollaborationCsrf()?.csrfToken, 'old-token');
});

test('a rejected raw PUT is never replayed', async () => {
  let calls = 0;
  const fetcher: typeof fetch = async () => {
    calls += 1;
    throw new TypeError('network unavailable');
  };
  clearCollaborationCsrf();
  setCollaborationCsrf({ csrfToken: 'csrf-upload', expiresAt: '2099-07-28T00:10:00Z' });

  await assert.rejects(
    collaborationRawPut('/api/collaboration/projects/503/model-uploads/u/content', new Blob(['model']), {
      uploadTicket: 'upload-ticket-once'
    }, fetcher),
    /network unavailable/
  );

  assert.equal(calls, 1);
  clearCollaborationCsrf();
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

  clearCollaborationCsrf();
  setCollaborationCsrf({
    csrfToken: 'csrf-tab-delete',
    expiresAt: '2099-07-28T00:10:00Z'
  });
  await collaborationRequest(
    '/api/collaboration/projects/503/model-uploads/upload-1',
    { method: 'DELETE' },
    fetcher
  );

  assert.equal(capturedInit?.method, 'DELETE');
  assert.equal(
    new Headers(capturedInit?.headers).get('X-Collaboration-Session'),
    null
  );
  assert.equal(
    new Headers(capturedInit?.headers).get('X-CSRF-Token'),
    'csrf-tab-delete'
  );
  clearCollaborationCsrf();
});

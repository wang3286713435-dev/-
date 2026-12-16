import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createCollaborationViewerSession,
  createCollaborationPreviewShare,
  createEmployeeViewerGateway,
  createPublicViewerGateway
} from './bimViewerV105';

const ok = <T>(data: T): Response => new Response(JSON.stringify({
  code: 'OK', message: 'ok', traceId: 'trace', data
}), { status: 200, headers: { 'Content-Type': 'application/json' } });

test('mobile employee viewer sends only the dedicated viewer session header', async () => {
  const requests: Array<{ url: string; init?: RequestInit }> = [];
  const gateway = createEmployeeViewerGateway({
    surface: 'mobile', projectId: '503', sessionHandle: 'viewer-session'
  }, async (url, init) => {
    requests.push({ url: String(url), init });
    return ok({ projectId: '503', modelId: '75', revisionId: '65537', artifactSetDigest: 'a'.repeat(64), artifacts: [] });
  });

  await gateway.resources();
  const request = requests[0]!;
  assert.equal(request.url, '/api/mobile/v1/projects/503/bim-lw/viewer-session/artifacts');
  const headers = new Headers(request.init?.headers);
  assert.equal(headers.get('X-Zhuoyu-BIM-Viewer-Session'), 'viewer-session');
  assert.equal(headers.has('Authorization'), false);
  assert.equal(headers.has('X-Collaboration-Session'), false);
});

test('Collab public preview creation fixes one model revision below the active workspace', async () => {
  const requests: Array<{ url: string; init?: RequestInit }> = [];
  await createCollaborationPreviewShare(
    '503', '75', '65537', { expiresAt: '2026-09-03T00:00:00Z' },
    async (url, init) => {
      requests.push({ url: String(url), init });
      return ok({
        shareId: 'share', publicUrl: 'https://collab.example/public/model-preview#token',
        versionLabel: 'V2', expiresAt: '2026-09-03T00:00:00Z',
        createdAt: '2026-08-27T00:00:00Z', createdByMe: true
      });
    }
  );
  assert.equal(
    requests[0]?.url,
    '/api/collaboration/projects/503/bim-lw/models/75/revisions/65537/preview-shares'
  );
  assert.equal(new Headers(requests[0]?.init?.headers).get('X-Collaboration-Session'), null);
  assert.equal(requests[0]?.init?.credentials, 'include');
  assert.deepEqual(JSON.parse(String(requests[0]?.init?.body)), { expiresAt: '2026-09-03T00:00:00Z' });
});

test('public viewer exchanges the fragment token using cookies and never puts it in a URL', async () => {
  const requests: Array<{ url: string; init?: RequestInit }> = [];
  const gateway = createPublicViewerGateway(async (url, init) => {
    requests.push({ url: String(url), init });
    return ok({ modelName: 'A', versionLabel: 'V2', expiresAt: '2026-09-01T00:00:00Z', readiness: 'INTERACTIVE_READY', capabilities: [] });
  });

  await gateway.exchange('fragment-secret');
  assert.equal(requests[0]?.url, '/api/public/bim-lw/model-preview/shares:exchange');
  assert.equal(requests[0]?.init?.credentials, 'include');
  assert.doesNotMatch(requests[0]?.url ?? '', /fragment-secret/);
  assert.equal(JSON.parse(String(requests[0]?.init?.body)).shareToken, 'fragment-secret');
});

test('public component search uses an encoded query and cookie session', async () => {
  let captured = '';
  const gateway = createPublicViewerGateway(async (url, init) => {
    captured = String(url);
    assert.equal(init?.credentials, 'include');
    return ok({ items: [], nextCursor: null, hasMore: false, total: 0 });
  });
  await gateway.components({ search: '风管 A&B', pageSize: 50 });
  assert.equal(
    captured,
    '/api/public/bim-lw/model-preview/session/components?search=%E9%A3%8E%E7%AE%A1+A%26B&pageSize=50'
  );
});

test('Collab launch uses the workspace token only until it receives a dedicated viewer session', async () => {
  const requests: Array<{ url: string; init?: RequestInit }> = [];
  const session = await createCollaborationViewerSession(
    '503', '75', '65537', async (url, init) => {
      requests.push({ url: String(url), init });
      return requests.length === 1
        ? ok({
          launchCode: 'launch-code', projectId: '503', modelId: '75', revisionId: '65537',
          artifactSetDigest: 'a'.repeat(64), expiresAt: '2026-09-01T00:00:00Z', allowedActions: ['VIEW_MODEL']
        })
        : ok({
          sessionHandle: 'viewer-session', projectId: '503', modelId: '75', revisionId: '65537',
          artifactSetDigest: 'a'.repeat(64), expiresAt: '2026-09-01T00:00:00Z', allowedActions: ['VIEW_MODEL']
        });
    }
  );

  assert.equal(session.sessionHandle, 'viewer-session');
  assert.equal(requests.length, 2);
  assert.equal(
    requests[0]?.url,
    '/api/collaboration/projects/503/bim-lw/models/75/revisions/65537/viewer-launches'
  );
  assert.equal(requests[1]?.url, '/api/collaboration/projects/503/bim-lw/viewer-launches:exchange');
  for (const request of requests) {
    assert.equal(new Headers(request.init?.headers).get('X-Collaboration-Session'), null);
    assert.equal(request.init?.credentials, 'include');
  }
});

test('public viewer resourceBytes uses same-origin + follow redirect and falls back to ?delivery=local on COS network failure', async () => {
  const payload = new Uint8Array([1, 2, 3, 4]);
  const calls: Array<{ url: string; credentials?: RequestCredentials; redirect?: RequestRedirect }> = [];
  const gateway = createPublicViewerGateway(async (url, init) => {
    const reqUrl = String(url);
    calls.push({ url: reqUrl, credentials: init?.credentials, redirect: init?.redirect });
    if (!reqUrl.includes('delivery=local')) {
      throw new TypeError('COS CORS failure');
    }
    return new Response(payload, { status: 200, headers: { 'Content-Length': String(payload.byteLength) } });
  });

  const bytes = await gateway.resourceBytes({ handle: 'res_frag_1', sizeBytes: payload.byteLength });
  assert.deepEqual(bytes, payload);
  assert.deepEqual(calls, [
    {
      url: '/api/public/bim-lw/model-preview/session/resources/res_frag_1/content',
      credentials: 'same-origin',
      redirect: 'follow'
    },
    {
      url: '/api/public/bim-lw/model-preview/session/resources/res_frag_1/content?delivery=local',
      credentials: 'same-origin',
      redirect: 'error'
    }
  ]);
});

test('public viewer resourceBytes stops immediately when same-origin session returns 401', async () => {
  let attempts = 0;
  const gateway = createPublicViewerGateway(async () => {
    attempts += 1;
    return new Response(null, { status: 401 });
  });

  await assert.rejects(
    gateway.resourceBytes({ handle: 'res_frag_1', sizeBytes: 4 }),
    /模型查看会话已失效/
  );
  assert.equal(attempts, 1);
});

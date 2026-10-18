import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createPublicFileShareDownloadSession,
  normalizeExtractCode,
  PublicFileDeliveryError,
  readPublicFileShare
} from '../api/publicFileDelivery.ts';

test('accepts only the six-digit extraction code issued by the platform', () => {
  assert.equal(normalizeExtractCode(' 012345 '), '012345');
  assert.equal(normalizeExtractCode('12345'), null);
  assert.equal(normalizeExtractCode('12345a'), null);
});

test('reads a public share without credentials or browser caching', async () => {
  let capturedUrl = '';
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedUrl = String(input);
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'ok',
      data: {
        shareId: 'share-1',
        fileName: '项目资料.pdf',
        sizeBytes: 1024,
        mimeType: 'application/pdf',
        expiresAt: '2026-08-20T00:00:00Z',
        remainingDownloads: 3,
        state: 'ACTIVE',
        codeRequired: true
      },
      traceId: 'trace-1',
      timestamp: '2026-08-12T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const token = 'A'.repeat(43);
  const summary = await readPublicFileShare(token, fetcher);
  assert.equal(summary.fileName, '项目资料.pdf');
  assert.equal(capturedUrl, `/api/public/file-shares/${token}`);
  assert.equal(capturedInit?.credentials, 'omit');
  assert.equal(capturedInit?.cache, 'no-store');
});

for (const businessError of [
  { status: 400, code: 'SHARE_CODE_INVALID', message: '提取码错误。' },
  { status: 401, code: 'SHARE_ACCESS_SESSION_INVALID', message: '访问会话无效。' },
  { status: 403, code: 'PROJECT_ACCESS_REVOKED', message: '项目权限已撤销。' },
  { status: 404, code: 'SHARE_NOT_FOUND', message: '分享不存在。' },
  { status: 409, code: 'SHARE_SOURCE_INVALID', message: '分享源版本已失效。' },
  { status: 422, code: 'FILE_SHARE_OPTIONS_INVALID', message: '分享参数无效。' },
  { status: 410, code: 'SHARE_REVOKED', message: '分享已撤销。' }
]) {
  test(`preserves the structured ${businessError.status} business error`, async () => {
    let attempts = 0;
    const fetcher: typeof fetch = async () => {
      attempts += 1;
      return new Response(JSON.stringify({
        code: businessError.code,
        message: businessError.message,
        data: null,
        traceId: 'trace-business',
        timestamp: '2026-08-15T00:00:00Z'
      }), {
        status: businessError.status,
        headers: { 'Content-Type': 'application/json;charset=UTF-8' }
      });
    };

    await assert.rejects(
      readPublicFileShare('R'.repeat(43), fetcher),
      (error: unknown) => {
        assert.ok(error instanceof PublicFileDeliveryError);
        assert.equal(error.code, businessError.code);
        assert.equal(error.status, businessError.status);
        assert.equal(error.message, businessError.message);
        assert.equal(error.traceId, 'trace-business');
        return true;
      }
    );
    assert.equal(attempts, 1);
  });
}

for (const fixture of [
  {
    name: 'an HTML 502 gateway response',
    expectedAttempts: 2,
    response: () => new Response('<html><h1>502 Bad Gateway</h1></html>', {
      status: 502,
      headers: { 'Content-Type': 'text/html;charset=UTF-8' }
    })
  },
  {
    name: 'an empty 504 gateway response',
    expectedAttempts: 2,
    response: () => new Response('', { status: 504 })
  },
  {
    name: 'a malformed JSON response',
    expectedAttempts: 1,
    response: () => new Response('{not-json', {
      status: 200,
      headers: { 'Content-Type': 'application/json' }
    })
  }
]) {
  test(`maps ${fixture.name} to the stable unavailable error`, async () => {
    let attempts = 0;
    const fetcher: typeof fetch = async () => {
      attempts += 1;
      return fixture.response();
    };

    await assert.rejects(
      readPublicFileShare('G'.repeat(43), fetcher),
      (error: unknown) => {
        assert.ok(error instanceof PublicFileDeliveryError);
        assert.equal(error.code, 'PUBLIC_FILE_SHARE_UNAVAILABLE');
        assert.equal(error.message, '分享服务暂时不可用，请稍后重试');
        return true;
      }
    );
    assert.equal(attempts, fixture.expectedAttempts);
  });
}

test('maps a transport failure without exposing the browser error text', async () => {
  let attempts = 0;
  const fetcher: typeof fetch = async () => {
    attempts += 1;
    throw new TypeError('Failed to fetch https://internal.example/object-secret');
  };

  await assert.rejects(
    readPublicFileShare('T'.repeat(43), fetcher),
    (error: unknown) => {
      assert.ok(error instanceof PublicFileDeliveryError);
      assert.equal(error.code, 'PUBLIC_FILE_SHARE_UNAVAILABLE');
      assert.equal(error.status, 0);
      assert.equal(error.message, '分享服务暂时不可用，请稍后重试');
      assert.doesNotMatch(error.message, /internal|object-secret/i);
      return true;
    }
  );
  assert.equal(attempts, 2);
});

test('retries one transient gateway failure and returns the recovered response', async () => {
  let attempts = 0;
  const fetcher: typeof fetch = async () => {
    attempts += 1;
    if (attempts === 1) {
      return new Response('<html><h1>503 Service Unavailable</h1></html>', {
        status: 503,
        headers: { 'Content-Type': 'text/html;charset=UTF-8' }
      });
    }
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'ok',
      data: {
        shareId: 'share-recovered',
        fileName: '恢复下载.pdf',
        sizeBytes: 2048,
        mimeType: 'application/pdf',
        expiresAt: '2026-08-20T00:00:00Z',
        remainingDownloads: 1,
        state: 'ACTIVE',
        codeRequired: true
      },
      traceId: 'trace-recovered',
      timestamp: '2026-08-16T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const result = await readPublicFileShare('Y'.repeat(43), fetcher);

  assert.equal(result.shareId, 'share-recovered');
  assert.equal(attempts, 2);
});

test('retries a download-session gateway failure with the same idempotency key', async () => {
  const captured: Array<{ url: string; key: string | null }> = [];
  const fetcher: typeof fetch = async (input, init) => {
    const headers = new Headers(init?.headers);
    captured.push({
      url: String(input),
      key: headers.get('Idempotency-Key')
    });
    if (captured.length === 1) {
      return new Response('', { status: 504 });
    }
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'ok',
      data: {
        downloadSessionId: 'session-reused',
        shareId: 'share-1',
        downloadUrl: 'https://cos.example.test/signed',
        expiresAt: '2026-08-16T00:05:00Z',
        rangeSupported: true,
        countedDownload: true,
        remainingDownloads: 4
      },
      traceId: 'trace-download',
      timestamp: '2026-08-16T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const result = await createPublicFileShareDownloadSession(
    'D'.repeat(43),
    'A'.repeat(43),
    'download-request-123',
    fetcher
  );

  assert.equal(result.downloadSessionId, 'session-reused');
  assert.equal(captured.length, 2);
  assert.deepEqual(captured[0], captured[1]);
  assert.equal(captured[0]?.key, 'download-request-123');
});

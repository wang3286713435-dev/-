import assert from 'node:assert/strict';
import test from 'node:test';
import { createOfficeUploadTransport, isLocalIntranetOrigin } from './office-upload';

const office = 'https://files-lan.zhuoyusmart.top';
const marker = office + '/.well-known/datahub-upload-route';
const session = '/api/collaboration/projects/7/files-v2/uploads/upload_test1';
const path = session + '/entries/1/parts/1';
const lane = office + '/api/office-upload/v1/projects/7/uploads/upload_test1/entries/1/parts/1';
const bytes = new Blob(['员工上传']);
const header = { 'X-Upload-Part-Checksum': 'a'.repeat(64), 'X-Upload-Content-Type': 'text/plain' };
const options = { headers: header, contentType: 'application/octet-stream' };
const part = { partNumber: 1, receivedBytes: bytes.size, idempotent: false };
const ok = (data: unknown) => Response.json({ code: 'OK', data });
const denied = (status: number, code: string) => Response.json({ code, message: code }, { status });
const found = () => new Response(null, { status: 204, headers: { 'X-Zhuoyu-File-Route': 'office-upload-v1' } });
type Handler = (url: string, init: RequestInit) => Response | Promise<Response>;
function setup(handler: Handler, enabled = true) {
  const requests: { url: string; init: RequestInit }[] = [];
  const fetcher: typeof fetch = async (input, init = {}) => {
    const url = String(input);
    requests.push({ url, init });
    return handler(url, init);
  };
  return { requests, transport: createOfficeUploadTransport(fetcher, () => enabled) };
}
const grant = () => ok({ grant: 'test-session-bound-grant', expiresAt: new Date(Date.now() + 600000).toISOString() });

test('only the file bytes cross the office origin; simultaneous parts reuse discovery and grant', async () => {
  const { requests, transport } = setup((url, init) => {
    if (url === marker) return found();
    if (url === session + '/office-grants') {
      assert.equal(init.credentials, 'include');
      assert.equal(init.method, 'POST');
      return grant();
    }
    assert.equal(url, lane);
    assert.equal(init.method, 'PUT');
    assert.equal(init.body, bytes);
    assert.equal(init.credentials, 'omit');
    assert.equal(init.redirect, 'error');
    const h = new Headers(init.headers);
    assert.equal(h.get('x-zhuoyu-upload-grant'), 'test-session-bound-grant');
    assert.equal(h.get('x-upload-part-checksum'), header['X-Upload-Part-Checksum']);
    assert.equal(h.has('x-csrf-token'), false);
    return ok(part);
  });
  await Promise.all([transport.put(path, bytes, options), transport.put(path, bytes, options)]);
  assert.equal(requests.filter(r => r.url === marker).length, 1);
  assert.equal(requests.filter(r => r.url.endsWith('/office-grants')).length, 1);
  assert.equal(requests.filter(r => r.url === lane).length, 2);
});

test('outside the office the same upload uses its original session and part', async () => {
  const { requests, transport } = setup(url => url === marker ? new Response(null, {status: 404}) : ok(part));
  assert.deepEqual(await transport.put(path, bytes, options), part);
  assert.deepEqual(requests.map(r => r.url), [marker, path]);
  const local = setup(() => ok(part), false);
  await local.transport.put(path, bytes, options);
  assert.deepEqual(local.requests.map(r => r.url), [path]);
});

test('lost office response replays the identical part just once through the existing route', async () => {
  const { requests, transport } = setup((url, init) => {
    if (url === marker) return found();
    if (url.endsWith('/office-grants')) return grant();
    if (url === lane) throw new TypeError('network lost');
    assert.equal(url, path);
    assert.equal(init.body, bytes);
    return ok({ ...part, idempotent: true });
  });
  const result = await transport.put<typeof part>(path, bytes, options);
  assert.equal(result.idempotent, true);
  assert.equal(requests.filter(r => r.url === path).length, 1);
});

test('authorization, integrity and business errors never replay a rejected part', async () => {
  for (const [status, code] of [[403, 'OFFICE_UPLOAD_GRANT_INVALID'], [409, 'UPLOAD_PART_CHECKSUM_MISMATCH'], [503, 'STORAGE_BUSY']] as const) {
    const { requests, transport } = setup(url => url === marker ? found() : url === lane ? denied(status, code) : grant());
    await assert.rejects(transport.put(path, bytes, options), { code });
    assert.equal(requests.some(r => r.url === path), false);
  }
});

test('grant expiry refreshes once, abort sends no more bytes', async () => {
  let puts = 0;
  const {requests, transport} = setup(url => {
    if (url === marker) return found();
    if (url === lane) return ++puts === 1 ? denied(410, 'OFFICE_UPLOAD_GRANT_EXPIRED') : ok(part);
    return grant();
  });
  assert.deepEqual(await transport.put(path, bytes, options), part);
  assert.equal(requests.filter(r => r.url.endsWith('/office-grants')).length, 2);
  const controller = new AbortController();
  controller.abort();
  await assert.rejects(transport.put(path, bytes, { ...options, signal: controller.signal }), {name: 'AbortError'});
  assert.equal(puts, 2);
});

test('requireOfficeRoute rejects public fallback for temporary IFC uploads outside intranet', async () => {
  const { requests, transport } = setup(url => url === marker ? new Response(null, { status: 404 }) : ok(part));
  await assert.rejects(
    transport.put(path, bytes, { ...options, requireOfficeRoute: true }),
    { code: 'TEMP_IFC_INTRANET_REQUIRED' }
  );
  assert.deepEqual(requests.map(r => r.url), [marker]);

  const disabled = setup(() => ok(part), false);
  assert.deepEqual(
    await disabled.transport.put(path, bytes, { ...options, requireOfficeRoute: true }),
    part
  );
  assert.deepEqual(disabled.requests.map(r => r.url), [path]);
});

test('local/intranet origins detect LAN hosts and route office uploads to same-origin without public probe', async () => {
  assert.equal(isLocalIntranetOrigin('http://127.0.0.1:15174'), true);
  assert.equal(isLocalIntranetOrigin('http://localhost:15174'), true);
  assert.equal(isLocalIntranetOrigin('http://192.168.1.22:15174'), true);
  assert.equal(isLocalIntranetOrigin('http://10.0.0.5:8080'), true);
  assert.equal(isLocalIntranetOrigin('http://172.16.5.2:8080'), true);
  assert.equal(isLocalIntranetOrigin('https://collab.zhuoyusmart.top'), false);
  assert.equal(isLocalIntranetOrigin(undefined), false);

  const requests: { url: string; init: RequestInit }[] = [];
  const fetcher: typeof fetch = async (input, init = {}) => {
    const url = String(input);
    requests.push({ url, init });
    if (url.endsWith('/office-grants')) return grant();
    assert.equal(url, '/api/office-upload/v1/projects/7/uploads/upload_test1/entries/1/parts/1');
    return ok(part);
  };
  const transport = createOfficeUploadTransport(fetcher, () => false, () => true);
  assert.deepEqual(
    await transport.put(path, bytes, { ...options, requireOfficeRoute: true }),
    part
  );
  assert.equal(requests.some(r => r.url.includes('files-lan.zhuoyusmart.top')), false);
  assert.equal(requests.length, 2);
});

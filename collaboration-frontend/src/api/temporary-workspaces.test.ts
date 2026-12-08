import assert from 'node:assert/strict';
import test from 'node:test';
import { createTemporaryWorkspaceApi } from './temporary-workspaces';
import { clearCollaborationCsrf, setCollaborationCsrf } from '@/lib/session';

function response(data: unknown, status = 200, code = 'OK'): Response {
  return new Response(JSON.stringify({ code, message: code === 'OK' ? 'success' : 'failure', data,
    traceId: 'temporary-workspace-api-test', timestamp: '2026-11-05T00:00:00Z' }),
  { status, headers: { 'Content-Type': 'application/json' } });
}

test('reads exact runtime workspace capabilities through Cookie without employee tokens', async () => {
  const capability = { identity: 'SUPER_ADMIN', canCreateTemporaryWorkspace: true, modelUploadFormats: ['IFC', 'OBJ'] };
  let path: RequestInfo | URL | undefined;
  let options: RequestInit | undefined;
  const api = createTemporaryWorkspaceApi(async (input, init) => {
    path = input; options = init; return response(capability);
  });
  const result = await api.capabilities();
  assert.deepEqual(result, { ok: true, value: capability });
  assert.equal(path, '/api/collaboration/me/workspace-capabilities');
  assert.equal(options?.method, 'GET');
  assert.equal(options?.credentials, 'include');
  assert.equal(options?.cache, 'no-store');
  assert.equal(new Headers(options?.headers).get('Authorization'), null);
  assert.equal(new Headers(options?.headers).get('X-Collaboration-Session'), null);
  assert.equal(new Headers(options?.headers).get('X-CSRF-Token'), null);
});

test('rejects contradictory employee creation capabilities instead of granting an admin action', async () => {
  const result = await createTemporaryWorkspaceApi(async () => response({
    identity: 'EMPLOYEE', canCreateTemporaryWorkspace: true, modelUploadFormats: ['IFC']
  })).capabilities();
  assert.equal(result.ok, false);
  if (!result.ok) assert.equal(result.error.code, 'INVALID_RESPONSE');
});

test('returns an explicit login-required error rather than throwing a Lobby Cookie rejection', async () => {
  const result = await createTemporaryWorkspaceApi(async () => response(null, 401, 'COLLABORATION_LOBBY_SESSION_INVALID')).capabilities();
  assert.equal(result.ok, false);
  if (!result.ok) assert.equal(result.error.code, 'AUTH_REQUIRED');
});

test('creates a ready temporary workspace with a stable key, CSRF and only the name body', async () => {
  const created = { workspace: { projectId: 700, projectType: 'TEMPORARY', name: '演示空间', readiness: 'READY' }, reused: false };
  let path: RequestInfo | URL | undefined;
  let options: RequestInit | undefined;
  setCollaborationCsrf({ csrfToken: 'temporary-test-csrf', expiresAt: '2099-11-05T00:00:00Z' });
  try {
    const api = createTemporaryWorkspaceApi(async (input, init) => { path = input; options = init; return response(created); });
    const result = await api.create({ name: '  演示空间  ', idempotencyKey: 'temporary-create-123' });
    assert.deepEqual(result, { ok: true, value: created });
    assert.equal(path, '/api/collaboration/temporary-workspaces');
    assert.equal(options?.method, 'POST');
    assert.deepEqual(JSON.parse(options?.body as string), { name: '演示空间' });
    assert.equal(new Headers(options?.headers).get('Idempotency-Key'), 'temporary-create-123');
    assert.equal(new Headers(options?.headers).get('X-CSRF-Token'), 'temporary-test-csrf');
    assert.equal(new Headers(options?.headers).get('Authorization'), null);
    assert.equal(options?.credentials, 'include');
  } finally { clearCollaborationCsrf(); }
});

test('keeps employee create rejection distinct from login expiry', async () => {
  const result = await createTemporaryWorkspaceApi(async () => response(null, 403, 'SUPER_ADMIN_REQUIRED'))
    .create({ name: '演示空间', idempotencyKey: 'temporary-create-403' });
  assert.equal(result.ok, false);
  if (!result.ok) assert.equal(result.error.code, 'FORBIDDEN');
});

test('reads one fixed temporary workspace and verifies its project binding', async () => {
  const workspace = { projectId: 700, projectType: 'TEMPORARY', name: '演示空间', readiness: 'READY' };
  let path: RequestInfo | URL | undefined;
  const api = createTemporaryWorkspaceApi(async input => { path = input; return response(workspace); });
  assert.deepEqual(await api.read(700), { ok: true, value: workspace });
  assert.equal(path, '/api/collaboration/temporary-workspaces/700');
});

test('lists only server returned employee identities for the requested workspace', async () => {
  let path: RequestInfo | URL | undefined;
  const members = [{ userId: 10, displayName: '员工甲' }];
  const api = createTemporaryWorkspaceApi(async input => { path = input; return response(members); });
  assert.deepEqual(await api.members(700), { ok: true, value: members });
  assert.equal(path, '/api/collaboration/temporary-workspaces/700/members');
});

test('searches bounded existing employee candidates with encoded query data', async () => {
  let path: RequestInfo | URL | undefined;
  const api = createTemporaryWorkspaceApi(async input => { path = input; return response([{ userId: 11, displayName: '王 & 李' }]); });
  const result = await api.candidates({ query: '  王 & 李/测试  ', limit: 20 });
  assert.equal(result.ok, true);
  const requested = new URL(String(path), 'https://collab.zhuoyusmart.top');
  assert.equal(requested.pathname, '/api/collaboration/temporary-workspaces/employee-candidates');
  assert.equal(requested.searchParams.get('query'), '王 & 李/测试');
  assert.equal(requested.searchParams.get('limit'), '20');
});

test('assigns an existing employee using the exact project and user path with CSRF', async () => {
  let path: RequestInfo | URL | undefined;
  let options: RequestInit | undefined;
  const members = [{ userId: 11, displayName: '员工乙' }];
  setCollaborationCsrf({ csrfToken: 'temporary-members-csrf', expiresAt: '2099-11-05T00:00:00Z' });
  try {
    const api = createTemporaryWorkspaceApi(async (input, init) => { path = input; options = init; return response(members); });
    assert.deepEqual(await api.setMember({ projectId: 700, userId: 11, assigned: true }), { ok: true, value: members });
    assert.equal(path, '/api/collaboration/temporary-workspaces/700/members/11');
    assert.equal(options?.method, 'PUT');
    assert.equal(options?.body, undefined);
    assert.equal(new Headers(options?.headers).get('X-CSRF-Token'), 'temporary-members-csrf');
    assert.equal(new Headers(options?.headers).get('X-Collaboration-Session'), null);
  } finally { clearCollaborationCsrf(); }
});

test('returns idempotency conflicts as a recoverable user decision, not login failure', async () => {
  const result = await createTemporaryWorkspaceApi(async () => response(null, 409, 'TEMP_WORKSPACE_IDEMPOTENCY_CONFLICT'))
    .create({ name: '演示空间', idempotencyKey: 'temporary-create-conflict' });
  assert.equal(result.ok, false);
  if (!result.ok) assert.equal(result.error.code, 'CONFLICT');
});

test('reports a removed or missing workspace without pretending the user must log in', async () => {
  const result = await createTemporaryWorkspaceApi(async () => response(null, 404, 'CORE_PROJECT_NOT_FOUND')).read(700);
  assert.equal(result.ok, false);
  if (!result.ok) assert.equal(result.error.code, 'NOT_FOUND');
});
test('a CSRF bootstrap replay keeps the same creation body and idempotency key', async () => {
  clearCollaborationCsrf();
  const requests: { path: string; init?: RequestInit }[] = [];
  const created = { workspace: { projectId: 700, projectType: 'TEMPORARY', name: 'name', readiness: 'READY' }, reused: true };
  const api = createTemporaryWorkspaceApi(async (path, init) => {
    requests.push({ path: String(path), init });
    if (String(path).endsWith('csrf:bootstrap')) return response({ csrfToken: 'new-test-csrf', expiresAt: '2099-11-05T00:00:00Z' });
    return requests.length === 1 ? response(null, 403, 'COLLABORATION_CSRF_INVALID') : response(created);
  });
  try {
    assert.deepEqual(await api.create({ name: 'name', idempotencyKey: 'same-intent-key' }), { ok: true, value: created });
    const creates = requests.filter(request => request.path === '/api/collaboration/temporary-workspaces');
    assert.equal(creates.length, 2);
    assert.equal(creates[0]!.init?.body, creates[1]!.init?.body);
    for (const request of creates) assert.equal(new Headers(request.init?.headers).get('Idempotency-Key'), 'same-intent-key');
  } finally { clearCollaborationCsrf(); }
});
test('returns non-auth service errors without exposing exception or server internals', async () => {
  for (const api of [
    createTemporaryWorkspaceApi(async () => { throw new Error('private /NAS/path'); }),
    createTemporaryWorkspaceApi(async () => response(null, 500, 'INTERNAL_SERVER_ERROR'))
  ]) {
    const result = await api.capabilities();
    assert.equal(result.ok, false);
    if (!result.ok) {
      assert.equal(result.error.code, 'UNAVAILABLE');
      assert.doesNotMatch(result.error.message, /NAS|private|INTERNAL/);
    }
  }
});
test('rejects malformed, cross-project and duplicated response identities', async () => {
  const workspace = { projectId: 700, projectType: 'TEMPORARY', name: 'name', readiness: 'READY' };
  const results = [
    await createTemporaryWorkspaceApi(async () => response({ identity: 'PROJECT_OWNER', canCreateTemporaryWorkspace: true, modelUploadFormats: ['IFC'] })).capabilities(),
    await createTemporaryWorkspaceApi(async () => response({ ...workspace, projectId: 701 })).read(700),
    await createTemporaryWorkspaceApi(async () => response({ workspace: { ...workspace, projectType: 'PROJECT' }, reused: false })).create({ name: 'name', idempotencyKey: 'valid-key-123' }),
    await createTemporaryWorkspaceApi(async () => response([{ userId: 1, displayName: 'A' }, { userId: 1, displayName: 'B' }])).members(700),
    await createTemporaryWorkspaceApi(async () => response([{ userId: 1, displayName: 'A' }, { userId: 2, displayName: 'B' }])).candidates({ query: '', limit: 1 })
  ];
  for (const result of results) {
    assert.equal(result.ok, false);
    if (!result.ok) assert.equal(result.error.code, 'INVALID_RESPONSE');
  }
});
test('rejects malformed command inputs before sending any request', async () => {
  let requests = 0;
  const api = createTemporaryWorkspaceApi(async () => { requests++; return response(null); });
  const results = [
    await api.create({ name: ' ', idempotencyKey: 'valid-key-123' }),
    await api.create({ name: 'x'.repeat(256), idempotencyKey: 'valid-key-123' }),
    await api.create({ name: 'name', idempotencyKey: 'short' }),
    await api.read(0), await api.members(Number.NaN),
    await api.candidates({ query: 'q'.repeat(101), limit: 30 }),
    await api.candidates({ query: '', limit: 51 }),
    await api.setMember({ projectId: 700, userId: -1, assigned: true })
  ];
  assert.equal(requests, 0);
  for (const result of results) {
    assert.equal(result.ok, false);
    if (!result.ok) assert.equal(result.error.code, 'INVALID_INPUT');
  }
});
test('removes membership through DELETE and uses the complete server list', async () => {
  let path: RequestInfo | URL | undefined;
  let method: string | undefined;
  const api = createTemporaryWorkspaceApi(async (input, init) => { path = input; method = init?.method; return response([]); });
  assert.deepEqual(await api.setMember({ projectId: 700, userId: 11, assigned: false }), { ok: true, value: [] });
  assert.equal(path, '/api/collaboration/temporary-workspaces/700/members/11');
  assert.equal(method, 'DELETE');
});

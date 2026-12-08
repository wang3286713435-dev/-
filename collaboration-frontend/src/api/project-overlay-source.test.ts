import assert from 'node:assert/strict';
import test from 'node:test';
import type { ReadyModelSummary } from '@zhuoyu/platform-contracts';
import { authorizeProjectOverlaySource } from './project-overlay-source';

const workspace = { projectId: 505 };
const selected = {
  modelId: '9007199254740993', revisionId: '73341', artifactSetDigest: 'a'.repeat(64),
  modelName: '机电', originalName: '机电.ifc', revisionLabel: 'V1', componentCount: 1,
  readyAt: '2026-11-20T10:00:00Z'
} satisfies ReadyModelSummary;
const scope = {
  projectId: '505', modelId: selected.modelId, revisionId: selected.revisionId,
  artifactSetDigest: selected.artifactSetDigest
};
const expiresAt = '2099-01-01T00:00:00Z';
const launchCode = 'bimlaunch_mock';
const sessionHandle = 'bimsession_mock';
const ok = (data: unknown) => new Response(JSON.stringify({ code: 'OK', message: 'ok', data }), {
  headers: { 'Content-Type': 'application/json' }
});

test('does not exchange a launch whose fixed revision changed since selection', async () => {
  const calls: string[] = [];
  await assert.rejects(authorizeProjectOverlaySource(workspace, selected, async (url) => {
    calls.push(String(url));
    return ok({ ...scope, revisionId: '73342', launchCode, expiresAt, allowedActions: ['VIEW_MODEL'] });
  }), { code: 'OVERLAY_SOURCE_CHANGED' });
  assert.deepEqual(calls, [
    '/api/collaboration/projects/505/bim-lw/models/9007199254740993/revisions/73341/viewer-launches'
  ]);
});

const artifact = (artifactCode: string, digit: string) => ({
  artifactCode, artifactHandle: `bimart_${digit.repeat(64)}`,
  checksum: digit.repeat(64), sizeBytes: 507, contentType: 'application/octet-stream', rangeSupported: true
});
const artifacts = [artifact('FRAGMENTS_MODEL', 'b'), artifact('COMPONENT_INDEX', 'c'), artifact('RELATIONS', 'd')];
const root = '/api/collaboration/projects/505/bim-lw';

test('authorizes exactly the selected source and reads only its session-bound catalog', async () => {
  const { signal } = new AbortController();
  const calls: string[] = [];
  const result = await authorizeProjectOverlaySource(workspace, selected, async (url, init) => {
    const path = String(url);
    calls.push(path);
    assert.equal(init?.signal, signal);
    assert.equal(init?.redirect, 'error');
    const headers = new Headers(init?.headers);
    assert.equal(headers.has('Authorization'), false);
    assert.equal(headers.has('X-Collaboration-Session'), false);
    if (path.endsWith('/viewer-launches')) {
      assert.equal(init?.method, 'POST');
      return ok({ ...scope, launchCode, expiresAt, allowedActions: ['VIEW_MODEL'] });
    }
    if (path.endsWith('/viewer-launches:exchange')) {
      assert.equal(init?.method, 'POST');
      assert.deepEqual(JSON.parse(String(init?.body)), { launchCode });
      return ok({ ...scope, sessionHandle, expiresAt, allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES'] });
    }
    assert.equal(path, `${root}/viewer-session/artifacts`);
    assert.equal(init?.method, 'GET');
    assert.equal(init?.credentials, 'omit');
    assert.deepEqual([...headers.keys()], ['accept', 'x-zhuoyu-bim-viewer-session']);
    assert.equal(headers.get('X-Zhuoyu-BIM-Viewer-Session'), sessionHandle);
    return ok({ ...scope, artifacts: [...artifacts, artifact('PROPERTIES', 'e')] });
  }, signal);
  assert.deepEqual(calls, [
    `${root}/models/9007199254740993/revisions/73341/viewer-launches`,
    `${root}/viewer-launches:exchange`, `${root}/viewer-session/artifacts`
  ]);
  assert.deepEqual(result, {
    ...scope, sessionHandle, expiresAt, allowedActions: ['VIEW_MODEL'],
    fragment: artifacts[0], componentIndex: artifacts[1], relations: artifacts[2]
  });
});

async function authorizeWithCatalog(data: unknown, allowedActions = ['VIEW_MODEL']) {
  let calls = 0;
  return authorizeProjectOverlaySource(workspace, selected, async () => {
    calls++;
    if (calls === 1) return ok({ ...scope, launchCode, expiresAt, allowedActions });
    if (calls === 2) return ok({ ...scope, sessionHandle, expiresAt, allowedActions });
    assert.equal(calls, 3);
    return ok(data);
  });
}

test('carries the validated overlay member manifest only for its property grant', async () => {
  const manifest = artifact('MANIFEST', 'f');
  const catalog = { ...scope, artifacts: [...artifacts, artifact('PROPERTIES', 'e'), manifest] };
  const granted = ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES'];
  assert.deepEqual((await authorizeWithCatalog(catalog, granted)).manifest, manifest);
  assert.equal('manifest' in await authorizeWithCatalog(catalog), false);
  assert.equal('manifest' in await authorizeWithCatalog({ ...scope, artifacts: catalog.artifacts.slice(0, -1) }, granted), false);
  await assert.rejects(authorizeWithCatalog({ ...catalog, artifactSetDigest: 'e'.repeat(64) }, granted),
    { code: 'OVERLAY_SOURCE_CHANGED' });
});

test('does not advertise granted property inspection when the fixed source has no property artifact', async () => {
  const allowedActions = ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES'];
  await assert.rejects(authorizeWithCatalog({ ...scope, artifacts }, allowedActions),
    { code: 'OVERLAY_SOURCE_RESPONSE_INVALID' });

  const properties = artifact('PROPERTIES', 'e');
  const source = await authorizeWithCatalog({ ...scope, artifacts: [...artifacts, properties] }, allowedActions);
  assert.deepEqual(source.allowedActions, allowedActions);
  assert.deepEqual(source.properties, properties);
});

test('rejects catalogs that changed scope or did not bind three distinct required artifacts', async () => {
  await assert.rejects(authorizeWithCatalog({ ...scope, projectId: '844', artifacts }), { code: 'OVERLAY_SOURCE_CHANGED' });
  await assert.rejects(authorizeWithCatalog({ ...scope, artifactSetDigest: 'b'.repeat(64), artifacts }),
    { code: 'OVERLAY_SOURCE_CHANGED' });
  for (const wrongArtifacts of [
    [artifacts[0], artifacts[1]],
    [...artifacts, artifact('FRAGMENTS_MODEL', 'f')],
    [artifacts[0], { ...artifacts[1]!, artifactHandle: artifacts[0]!.artifactHandle }, artifacts[2]],
    [{ ...artifacts[0]!, checksum: 'n'.repeat(64) }, ...artifacts.slice(1)],
    [{ ...artifacts[0]!, sizeBytes: 0 }, ...artifacts.slice(1)],
    [{ ...artifacts[0]!, artifactHandle: '/public/share/model' }, ...artifacts.slice(1)]
  ]) await assert.rejects(authorizeWithCatalog({ ...scope, artifacts: wrongArtifacts }),
    { code: 'OVERLAY_SOURCE_RESPONSE_INVALID' });
});

test('never reads resources after exchange lost permission or returned a different version', async () => {
  for (const [change, code] of [
    [{ allowedActions: ['VIEW_COMPONENT_PROPERTIES'] }, 'OVERLAY_SOURCE_NOT_AUTHORIZED'],
    [{ artifactSetDigest: 'f'.repeat(64) }, 'OVERLAY_SOURCE_CHANGED'],
    [{ sessionHandle: 'https://other.invalid/viewer' }, 'OVERLAY_SOURCE_RESPONSE_INVALID']
  ] as const) {
    const calls: string[] = [];
    await assert.rejects(authorizeProjectOverlaySource(workspace, selected, async (url) => {
      calls.push(String(url));
      return calls.length === 1 ? ok({ ...scope, launchCode, expiresAt, allowedActions: ['VIEW_MODEL'] })
        : ok(Object.assign({ ...scope, sessionHandle, expiresAt, allowedActions: ['VIEW_MODEL'] }, change));
    }), { code });
    assert.equal(calls.length, 2);
  }
});

test('cancellation issues no calls and request failures do not expose remote error details', async () => {
  const controller = new AbortController();
  controller.abort(sessionHandle);
  let calls = 0;
  const fail = async () => {
    calls++;
    throw new Error(`remote error mentioned ${sessionHandle}`);
  };
  await assert.rejects(authorizeProjectOverlaySource(workspace, selected, fail, controller.signal),
    { name: 'AbortError', message: '已取消读取叠图模型' });
  assert.equal(calls, 0);
  await assert.rejects(authorizeProjectOverlaySource(workspace, selected, fail),
    { code: 'OVERLAY_SOURCE_REQUEST_FAILED', message: '暂时无法授权此叠图模型，请稍后重试' });
  assert.equal(calls, 1);
});

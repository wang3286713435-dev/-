import assert from 'node:assert/strict';
import test from 'node:test';
import type { ReadyModelPage } from '@zhuoyu/platform-contracts';
import { readProjectReadyModels } from './project-ready-models';

const page: ReadyModelPage = {
  projectId: '844',
  items: [{
    modelId: '9007199254740993', revisionId: '116068', modelName: '机电',
    revisionLabel: 'V1', originalName: '机电.ifc', componentCount: 1,
    artifactSetDigest: 'a'.repeat(64), readyAt: '2026-11-20T10:00:00.123456Z'
  }],
  nextCursor: 'opaque+/=', hasMore: true, total: 2
};

const response = (data: unknown) => new Response(JSON.stringify({ code: 'OK', message: 'success', data }), {
  headers: { 'Content-Type': 'application/json' }
});

test('reads only the active project and preserves exact revision identity as strings', async () => {
  let calls = 0;
  const result = await readProjectReadyModels({ projectId: 844 }, { pageSize: 1, cursor: 'first+/=' }, async (url, init) => {
    calls++;
    assert.equal(String(url), '/api/collaboration/projects/844/bim-lw/ready-models?pageSize=1&cursor=first%2B%2F%3D');
    assert.equal(init?.method, 'GET');
    assert.equal(init?.credentials, 'include');
    assert.equal(new Headers(init?.headers).has('X-Bim-Viewer-Session'), false);
    return response(page);
  });
  assert.equal(calls, 1);
  assert.deepEqual(result, page);
});

test('rejects a revision identity outside the server long range rather than rounding it', async () => {
  await assert.rejects(readProjectReadyModels({ projectId: 844 }, { pageSize: 2, cursor: null }, async () => response({
    ...page, items: [{ ...page.items[0]!, revisionId: '9223372036854775808' }]
  })), { code: 'READY_MODEL_RESPONSE_INVALID' });
});

test('rejects a different project, duplicate model or non-advancing cursor', async () => {
  for (const data of [
    { ...page, projectId: '505' },
    { ...page, items: [page.items[0]!, { ...page.items[0]!, revisionId: '116069' }] },
    { ...page, nextCursor: 'same' }
  ]) {
    await assert.rejects(readProjectReadyModels({ projectId: 844 }, { pageSize: 2, cursor: 'same' }, async () => response(data)),
      { code: 'READY_MODEL_RESPONSE_INVALID' });
  }
});

test('normalizes an omitted terminal cursor and forwards cancellation to the request', async () => {
  const { signal } = new AbortController();
  const result = await readProjectReadyModels({ projectId: 844 }, { pageSize: 2, cursor: null }, async (url, init) => {
    assert.equal(String(url), '/api/collaboration/projects/844/bim-lw/ready-models?pageSize=2');
    assert.equal(init?.signal, signal);
    return response({ projectId: '844', items: [], hasMore: false, total: 0 });
  }, signal);
  assert.deepEqual(result, { projectId: '844', items: [], nextCursor: null, hasMore: false, total: 0 });
});

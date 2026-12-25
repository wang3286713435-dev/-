import test from 'node:test';
import assert from 'node:assert/strict';
import {
  createTemporaryPublication,
  deleteTemporaryPublication,
  extendTemporaryPublication,
  formatRemainingValidity,
  listTemporaryPublications,
  republishTemporaryPublication
} from './temporary-publications';

function jsonOk(data: unknown): Response {
  return new Response(JSON.stringify({ code: 'OK', data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' }
  });
}

const sampleItem = {
  publicationId: 'tpub_1',
  projectId: '505',
  fileId: 'cfh_1',
  revisionId: 'crh_1',
  modelName: 'tower.ifc',
  versionLabel: 'v2',
  stage: 'PUBLISHED' as const,
  stageMessage: '已完成轻量化、COS 上传与 Viewer 版本校验，可预览',
  failureCode: null,
  expiryDays: 7,
  generateQr: true,
  cosReady: true,
  cosCleaned: false,
  verifiedViewerBuildId: 'viewer-0.4.0-d54dde42b949209d',
  viewerVerifiedAt: '2026-12-16T00:00:00Z',
  viewerUrl: 'https://viewer.zhuoyusmart.top/public/model-preview#tok',
  expiresAt: '2026-12-23T00:00:00Z',
  cosCleanupAfter: '2026-12-30T00:00:00Z',
  createdAt: '2026-12-16T00:00:00Z',
  updatedAt: '2026-12-16T00:00:00Z',
  active: true,
  expired: false,
  canExtend: true,
  canRepublish: false
};

test('temporary publication API clients validate inputs and decode valid responses', async () => {
  const requests: Array<{ url: string; method: string; body: string | null }> = [];
  const fetcher: typeof fetch = async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    const body = typeof init?.body === 'string' ? init.body : null;
    requests.push({ url, method, body });
    if (method === 'GET') {
      return jsonOk({
        projectId: '505',
        expectedViewerBuildId: 'viewer-0.4.0-d54dde42b949209d',
        activeItems: [sampleItem],
        inProgressItems: [],
        expiredItems: []
      });
    }
    return jsonOk(sampleItem);
  };

  const listed = await listTemporaryPublications(505, undefined, fetcher);
  assert.equal(listed.activeItems.length, 1);
  assert.equal(listed.activeItems[0]!.modelName, 'tower.ifc');
  assert.equal(listed.workerAvailable, undefined);
  assert.equal(listed.workerStatusMessage, undefined);

  const created = await createTemporaryPublication(505, {
    fileId: 'cfh_1',
    expectedSourceRevisionId: 'crh_1',
    expiryDays: 7,
    generateQr: true
  }, fetcher);
  assert.equal(created.publicationId, 'tpub_1');

  await extendTemporaryPublication(505, 'tpub_1', { expiryDays: 30, generateQr: false }, fetcher);
  await republishTemporaryPublication(505, 'tpub_1', { expiryDays: 3 }, fetcher);

  assert.equal(requests[1]!.url, '/api/collaboration/projects/505/temporary-publications');
  assert.equal(requests[2]!.url, '/api/collaboration/projects/505/temporary-publications/tpub_1:extend');
  assert.equal(requests[3]!.url, '/api/collaboration/projects/505/temporary-publications/tpub_1:republish');
});

test('deleteTemporaryPublication sends DELETE and validates cleanup response', async () => {
  let calledUrl = '';
  let calledMethod = '';
  const fetcher: typeof fetch = async (input, init) => {
    calledUrl = String(input);
    calledMethod = init?.method ?? 'GET';
    return jsonOk({
      publicationId: 'tpub_1',
      shareRevoked: true,
      cosCleaned: true,
      message: '已删除轻量化链接并清理 COS 产物，释放存储空间'
    });
  };
  const result = await deleteTemporaryPublication(505, 'tpub_1', fetcher);
  assert.equal(calledUrl, '/api/collaboration/projects/505/temporary-publications/tpub_1');
  assert.equal(calledMethod, 'DELETE');
  assert.equal(result.cosCleaned, true);
  assert.equal(result.shareRevoked, true);
});

test('listTemporaryPublications parses worker availability status fields when present', async () => {
  const fetcher: typeof fetch = async () => jsonOk({
    projectId: '505',
    expectedViewerBuildId: 'viewer-0.4.0-d54dde42b949209d',
    activeItems: [sampleItem],
    inProgressItems: [],
    expiredItems: [],
    workerAvailable: false,
    workerStatusMessage: '本机轻量化引擎未就绪（请确认本机 Docker Desktop 与内嵌 Worker 已启动）'
  });

  const listed = await listTemporaryPublications(505, undefined, fetcher);
  assert.equal(listed.workerAvailable, false);
  assert.equal(
    listed.workerStatusMessage,
    '本机轻量化引擎未就绪（请确认本机 Docker Desktop 与内嵌 Worker 已启动）'
  );
});

test('listTemporaryPublications parses live progressPercent and progressDetail fields', async () => {
  const fetcher: typeof fetch = async () => jsonOk({
    projectId: '505',
    expectedViewerBuildId: 'viewer-0.4.0-d54dde42b949209d',
    activeItems: [],
    inProgressItems: [{
      ...sampleItem,
      stage: 'UPLOADING_COS',
      active: false,
      viewerUrl: null,
      progressPercent: 82,
      progressDetail: '正在压缩并上传产物到 COS（已完成 4 / 7 项，48%）…'
    }],
    expiredItems: []
  });

  const listed = await listTemporaryPublications(505, undefined, fetcher);
  assert.equal(listed.inProgressItems.length, 1);
  assert.equal(listed.inProgressItems[0]!.progressPercent, 82);
  assert.equal(listed.inProgressItems[0]!.progressDetail, '正在压缩并上传产物到 COS（已完成 4 / 7 项，48%）…');
});

test('createTemporaryPublication rejects out-of-range expiry days before network call', async () => {
  let called = false;
  const fetcher: typeof fetch = async () => {
    called = true;
    return jsonOk(sampleItem);
  };
  await assert.rejects(
    createTemporaryPublication(505, {
      fileId: 'cfh_1',
      expectedSourceRevisionId: 'crh_1',
      expiryDays: 31,
      generateQr: true
    }, fetcher),
    { code: 'BIM_LW_PREVIEW_SHARE_EXPIRY_INVALID' }
  );
  assert.equal(called, false);
});

test('formatRemainingValidity formats days, hours, minutes and expired states accurately', () => {
  const base = Date.parse('2026-12-16T00:00:00Z');
  assert.deepEqual(
    formatRemainingValidity(new Date(base + (2 * 24 + 5) * 3600_000).toISOString(), base),
    { label: '剩余 2 天 5 小时', expired: false, expiringSoon: false }
  );
  assert.deepEqual(
    formatRemainingValidity(new Date(base + 3 * 3600_000 + 15 * 60_000).toISOString(), base),
    { label: '剩余 3 小时 15 分钟', expired: false, expiringSoon: true }
  );
  assert.deepEqual(
    formatRemainingValidity(new Date(base + 42 * 60_000).toISOString(), base),
    { label: '剩余 42 分钟', expired: false, expiringSoon: true }
  );
  assert.deepEqual(
    formatRemainingValidity(new Date(base - 1000).toISOString(), base),
    { label: '已过期', expired: true, expiringSoon: false }
  );
});

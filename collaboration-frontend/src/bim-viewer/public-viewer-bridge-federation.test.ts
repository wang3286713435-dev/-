import assert from 'node:assert/strict';
import test from 'node:test';
import { createPublicShareReview } from './public-review-adapter';
import { prepareFastPublicUnifiedViewer, sha256HexBytes } from './public-viewer-bridge';

const HASH_A = 'a'.repeat(64);
const HASH_B = 'b'.repeat(64);
const HASH_C = 'c'.repeat(64);
const HASH_D = 'd'.repeat(64);

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' }
  });
}

function createFakeDocument(): Document {
  return {
    defaultView: null,
    documentElement: { dataset: {} },
    querySelector: () => null
  } as unknown as Document;
}

test('prepareFastPublicUnifiedViewer synthesizes /assets/federation.json and matching per-member manifests with local fallback', async () => {
  const fragBytes = new Uint8Array([1, 2, 3, 4]);
  const calls: string[] = [];

  const fetcher: typeof fetch = async (input) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    calls.push(url);
    if (url.endsWith('/shares:exchange')) {
      return jsonResponse({ data: { sessionExpiresAt: '2027-01-01T00:00:00Z' } });
    }
    if (url.endsWith('/session/manifest')) {
      return jsonResponse({
        data: {
          mode: 'FEDERATION',
          projectId: '42',
          overlayHandle: 'ovl_1234',
          shareHandle: 'shr_1234',
          modelName: '高频束流大厅 2F 叠图',
          versionLabel: 'F2',
          expiresAt: '2027-01-01T00:00:00Z',
          serverNow: '2026-12-25T00:00:00Z',
          coordinateSystemKey: 'EPSG:4547|IFC4|platform-overlay',
          members: [
            {
              key: 'structure-1-a',
              name: '土建模型',
              discipline: '结构',
              disciplineCode: 'STRUCTURE',
              fileName: 'S.ifc',
              modelId: '101',
              revisionId: '201',
              sourceSha256: HASH_A,
              isReference: true,
              visibleDefault: true,
              alignmentMode: 'AUTO_SHARED_COORDS',
              geometryUnit: { evidence: 'CONVERTER_GEOMETRY_FRAME', symbol: 'm', metersPerUnit: 1, fragmentSha256: HASH_B },
              artifacts: [
                { resourceHandle: 'res-s-frag', artifactCode: 'FRAGMENTS_MODEL', contentType: 'application/octet-stream', sizeBytes: 4, checksum: HASH_B }
              ]
            },
            {
              key: 'hvac-2-b',
              name: '机电模型',
              discipline: '暖通',
              disciplineCode: 'HVAC',
              fileName: 'MEP.ifc',
              modelId: '102',
              revisionId: '202',
              sourceSha256: HASH_C,
              isReference: false,
              visibleDefault: true,
              alignmentMode: 'NEEDS_MANUAL_ALIGNMENT',
              alignmentTransform: { dx: 1.5, dy: 0, dz: -2, yawDeg: 90, pivot: [0, 0, 0], method: 'MANUAL' },
              diagnostic: { strategy: 'NEEDS_MANUAL_ALIGNMENT', reasonCode: 'LARGE_OFFSET', message: '坐标偏差较大' },
              geometryUnit: { evidence: 'CONVERTER_GEOMETRY_FRAME', symbol: 'm', metersPerUnit: 1, fragmentSha256: HASH_D },
              artifacts: [
                { resourceHandle: 'res-m-frag', artifactCode: 'FRAGMENTS_MODEL', contentType: 'application/octet-stream', sizeBytes: 4, checksum: HASH_D }
              ]
            }
          ]
        }
      });
    }
    if (url.includes('res-s-frag/content') && !url.includes('delivery=local')) {
      return new Response('COS unavailable', { status: 502 });
    }
    if (url.includes('res-s-frag/content?delivery=local')) {
      return new Response(fragBytes, { status: 200, headers: { 'Content-Type': 'application/octet-stream' } });
    }
    return new Response('not found', { status: 404 });
  };

  const prepared = await prepareFastPublicUnifiedViewer('bmovt_test_token', { fetcher });
  assert.equal(prepared.isFederation, true);
  assert.equal(prepared.overlayHandle, 'ovl_1234');
  assert.equal(prepared.projectId, '42');

  const catalogRes = await prepared.sampleFetch('/assets/federation.json');
  assert.equal(catalogRes.ok, true);
  const catalog = await catalogRes.json() as {
    schemaVersion: string;
    members: Array<{ manifestSha256: string; alignmentMode: string }>;
  };
  assert.equal(catalog.schemaVersion, 'bim-viewer-federation-preview/1');
  assert.equal(catalog.members.length, 2);
  assert.equal(catalog.members[1]!.alignmentMode, 'NEEDS_MANUAL_ALIGNMENT');

  const sManifestRes = await prepared.sampleFetch('/models/structure-1-a/assets/manifest.json');
  const sManifestBytes = new Uint8Array(await sManifestRes.arrayBuffer());
  assert.equal(await sha256HexBytes(sManifestBytes), catalog.members[0]!.manifestSha256);

  const fragRes = await prepared.sampleFetch('/models/structure-1-a/assets/model.frag');
  assert.equal(fragRes.ok, true);
  assert.deepEqual(new Uint8Array(await fragRes.arrayBuffer()), fragBytes);
  assert.equal(calls.some((u) => u.includes('res-s-frag/content?delivery=local')), true);
});

test('createPublicShareReview allows visitor viewpoints on overlays while keeping single-model guest contract intact', async () => {
  const doc = createFakeDocument();
  const fetcher: typeof fetch = async () => jsonResponse({ data: { projectId: '42', user: null } });

  const overlayReview = createPublicShareReview(doc, {
    projectId: '42',
    allowVisitorViewpoints: true,
    fetchImpl: fetcher
  });
  const overlayState = await overlayReview.account.check();
  assert.equal(overlayState.status, 'guest');
  assert.equal(overlayState.projectAccess, 'allowed');
  overlayReview.dispose();

  const singleReview = createPublicShareReview(doc, {
    projectId: '42',
    fetchImpl: fetcher
  });
  const singleState = await singleReview.account.check();
  assert.equal(singleState.status, 'guest');
  assert.equal(singleState.projectAccess, 'unknown');
  singleReview.dispose();
});

test('saveOverlayAlignment surfaces 401 on unauthenticated save and resolves on 200', async () => {
  const doc = createFakeDocument();
  let statusToReturn = 401;
  const fetcher: typeof fetch = async () =>
    statusToReturn === 401
      ? jsonResponse({ message: '请先登录' }, 401)
      : jsonResponse({ data: { memberKey: 'hvac-2-b', alignmentMode: 'MANUAL_ALIGNED' } }, 200);
  const review = createPublicShareReview(doc, {
    projectId: '42',
    allowVisitorViewpoints: true,
    fetchImpl: fetcher
  });

  await assert.rejects(
    () => review.saveOverlayAlignment('hvac-2-b', { dx: 1, dy: 2, dz: 3, yawDeg: 45, method: 'MANUAL' }),
    (err: unknown) => Boolean(err && typeof err === 'object' && 'status' in err && (err as { status: number }).status === 401)
  );

  statusToReturn = 200;
  const saved = await review.saveOverlayAlignment('hvac-2-b', {
    dx: 1, dy: 2, dz: 3, yawDeg: 45, method: 'MANUAL'
  });
  assert.deepEqual(saved, { memberKey: 'hvac-2-b', alignmentMode: 'MANUAL_ALIGNED' });
  review.dispose();
});

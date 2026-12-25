import test from 'node:test';
import assert from 'node:assert/strict';
import {
  prepareEmployeeIntranetViewer,
  prepareFastPublicUnifiedViewer,
  preparePublicUnifiedViewer,
  type PublicViewerGatewayLike
} from './public-viewer-bridge';
import { employeeViewerReleaseInput } from '@/lib/employee-viewer-release-input';

test('preparePublicUnifiedViewer synthesizes a valid v0.4.2 sample manifest using all available public artifacts', async () => {
  const fragBytes = new Uint8Array([1, 2, 3, 4, 5]);
  const indexBytes = new TextEncoder().encode(JSON.stringify({
    schemaVersion: 'bim-lw-component-index/1',
    sourceSystem: 'IFC_GLOBAL_ID',
    components: [{ localId: 1, sourceStableId: 'guid-1', ifcClass: 'IfcWall', name: 'Wall 1' }]
  }));
  const relBytes = new TextEncoder().encode(JSON.stringify({
    schemaVersion: 'bim-lw-relations/1',
    relations: []
  }));
  const propsBytes = new TextEncoder().encode(JSON.stringify({
    schemaVersion: 'bim-lw-properties/1',
    records: []
  }));
  const metaBytes = new TextEncoder().encode(JSON.stringify({
    schemaVersion: 'bim-lw-model-metadata/1',
    lengthUnit: 'METRE'
  }));
  const store: Record<string, Uint8Array> = {
    h_frag: fragBytes,
    h_idx: indexBytes,
    h_rel: relBytes,
    h_props: propsBytes,
    h_meta: metaBytes
  };
  const requestedHandles: string[] = [];
  const gateway: PublicViewerGatewayLike = {
    exchange: async (token) => {
      assert.equal(token, 'tok_123');
      return {
        modelName: 'tower.ifc',
        versionLabel: 'v2',
        readiness: 'INTERACTIVE_READY',
        expiresAt: '2026-12-27T00:00:00Z',
        capabilities: ['ROTATE']
      } as Awaited<ReturnType<PublicViewerGatewayLike['exchange']>>;
    },
    resources: async () => ({
      resources: [
        { artifactCode: 'FRAGMENTS_MODEL', resourceHandle: 'h_frag', sizeBytes: fragBytes.byteLength },
        { artifactCode: 'COMPONENT_INDEX', resourceHandle: 'h_idx', sizeBytes: indexBytes.byteLength },
        { artifactCode: 'RELATIONS', resourceHandle: 'h_rel', sizeBytes: relBytes.byteLength },
        { artifactCode: 'PROPERTIES', resourceHandle: 'h_props', sizeBytes: propsBytes.byteLength },
        { artifactCode: 'MODEL_METADATA', resourceHandle: 'h_meta', sizeBytes: metaBytes.byteLength }
      ]
    }),
    resourceBytes: async ({ handle }) => {
      requestedHandles.push(handle);
      return store[handle]!;
    }
  };

  const nowMs = Date.parse('2026-12-20T00:00:00Z');
  const prepared = await preparePublicUnifiedViewer('tok_123', { gateway, nowMs });

  assert.equal(requestedHandles.includes('h_props'), false);
  assert.equal(prepared.buildId, employeeViewerReleaseInput.buildId);
  assert.equal(prepared.title, 'tower.ifc · v2');
  assert.deepEqual(prepared.accessValidity, {
    expiresAtUnix: Math.floor(Date.parse('2026-12-27T00:00:00Z') / 1000),
    serverNowUnix: Math.floor(nowMs / 1000)
  });

  const manifestRes = await prepared.sampleFetch('/assets/manifest.json');
  assert.equal(manifestRes.status, 200);
  const manifest = await manifestRes.json() as {
    profile: string;
    publicationState: string;
    source: { checksum: string; sizeBytes: number; ifcSchema: string };
    artifacts: Array<{ slot: string; path: string; sizeBytes: number; checksum: string }>;
  };
  assert.equal(manifest.profile, 'BIM_VIEW');
  assert.equal(manifest.publicationState, 'CANDIDATE_UNBOUND');
  assert.equal(manifest.source.sizeBytes, fragBytes.byteLength);
  assert.equal(manifest.artifacts.length, 5);
  assert.deepEqual(
    manifest.artifacts.map((a) => a.slot),
    ['FRAGMENTS_MODEL', 'COMPONENT_INDEX', 'RELATIONS', 'PROPERTIES', 'MODEL_METADATA']
  );

  const metaRes = await prepared.sampleFetch('/assets/model-metadata.json');
  assert.deepEqual(await metaRes.json(), {
    schemaVersion: 'bim-lw-model-metadata/1',
    lengthUnit: 'METRE'
  });
  const propsRes = await prepared.sampleFetch('/assets/properties.json');
  assert.deepEqual(await propsRes.json(), {
    schemaVersion: 'bim-lw-properties/1',
    records: []
  });
  assert.equal(requestedHandles.filter((h) => h === 'h_props').length, 1);
  await prepared.sampleFetch('/assets/properties.json');
  assert.equal(requestedHandles.filter((h) => h === 'h_props').length, 1);
  const missingRes = await prepared.sampleFetch('/assets/other.bin');
  assert.equal(missingRes.status, 404);
});

test('preparePublicUnifiedViewer synthesizes minimal sidecars when backend only exposes FRAGMENTS_MODEL', async () => {
  const fragBytes = new Uint8Array([9, 8, 7]);
  const gateway: PublicViewerGatewayLike = {
    exchange: async () => ({
      modelName: 'legacy.ifc',
      versionLabel: 'v1',
      readiness: 'INTERACTIVE_READY',
      expiresAt: '2026-12-25T00:00:00Z',
      capabilities: ['ROTATE']
    } as Awaited<ReturnType<PublicViewerGatewayLike['exchange']>>),
    resources: async () => ({
      resources: [
        { artifactCode: 'FRAGMENTS_MODEL', resourceHandle: 'h_frag', sizeBytes: fragBytes.byteLength }
      ]
    }),
    resourceBytes: async () => fragBytes
  };

  const prepared = await preparePublicUnifiedViewer('tok_legacy', { gateway });
  const indexRes = await prepared.sampleFetch('/assets/component-index.json');
  assert.deepEqual(await indexRes.json(), {
    schemaVersion: 'bim-lw-component-index/1',
    sourceSystem: 'IFC_GLOBAL_ID',
    components: []
  });
  const propsRes = await prepared.sampleFetch('/assets/properties.json');
  assert.deepEqual(await propsRes.json(), {
    schemaVersion: 'bim-lw-properties/1',
    records: []
  });
});

test('prepareEmployeeIntranetViewer fetches same-origin employee artifacts with viewer session header', async () => {
  const fragBytes = new Uint8Array([4, 5, 6]);
  const calls: Array<{ url: string; session: string | null }> = [];
  const fetcher: typeof fetch = async (input, init) => {
    const headers = new Headers(init?.headers);
    calls.push({
      url: String(input),
      session: headers.get('X-Zhuoyu-BIM-Viewer-Session')
    });
    return new Response(fragBytes, { status: 200, headers: { 'Content-Type': 'application/octet-stream' } });
  };
  const prepared = await prepareEmployeeIntranetViewer(
    {
      surface: 'collaboration',
      projectId: '844',
      modelId: '1',
      revisionId: '2',
      session: 'bimsession_test',
      fragment: 'bimart_' + '1'.repeat(64),
      fragmentSizeBytes: fragBytes.byteLength,
      allowedActions: ['VIEW_MODEL']
    },
    { fetcher, title: '测试模型' }
  );
  assert.equal(prepared.title, '测试模型');
  assert.equal(calls.length, 1);
  assert.equal(calls[0]!.url, `/api/collaboration/projects/844/bim-lw/viewer/artifacts/bimart_${'1'.repeat(64)}/content`);
  assert.equal(calls[0]!.session, 'bimsession_test');
  const manifestRes = await prepared.sampleFetch('/assets/manifest.json');
  assert.equal(manifestRes.status, 200);
});

test('prepareFastPublicUnifiedViewer builds manifest from /session/manifest without pre-fetching artifacts and streams COS on demand', async () => {
  const fragSha = 'a'.repeat(64);
  const idxSha = 'b'.repeat(64);
  const fetchedUrls: string[] = [];
  const fetcher: typeof fetch = async (input) => {
    const url = String(input);
    fetchedUrls.push(url);
    if (url.endsWith('/shares:exchange')) {
      return new Response(JSON.stringify({ code: 'OK', data: {} }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' }
      });
    }
    if (url.endsWith('/session/manifest')) {
      return new Response(
        JSON.stringify({
          code: 'OK',
          data: {
            projectId: '844',
            shareHandle: 'bmshare_' + '1'.repeat(64),
            modelName: 'S(6).ifc',
            versionLabel: 'V1',
            expiresAt: '2026-12-29T00:00:00Z',
            serverNow: '2026-12-22T10:00:00Z',
            geometryUnit: {
              evidence: 'CONVERTER_GEOMETRY_FRAME',
              symbol: 'm',
              metersPerUnit: 1,
              fragmentSha256: fragSha
            },
            artifacts: [
              { resourceHandle: 'h_frag', artifactCode: 'FRAGMENTS_MODEL', contentType: 'application/octet-stream', sizeBytes: 5, checksum: fragSha },
              { resourceHandle: 'h_idx', artifactCode: 'COMPONENT_INDEX', contentType: 'application/json', sizeBytes: 12, checksum: idxSha }
            ]
          }
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } }
      );
    }
    if (url.includes('/h_frag/content')) {
      return new Response(new Uint8Array([1, 2, 3, 4, 5]), {
        status: 200,
        headers: { 'Content-Type': 'application/octet-stream', 'Content-Length': '5' }
      });
    }
    return new Response('Not Found', { status: 404 });
  };

  const prepared = await prepareFastPublicUnifiedViewer('tok_fast_123', { fetcher });
  assert.equal(prepared.projectId, '844');
  assert.equal(prepared.title, 'S(6).ifc · V1');
  assert.deepEqual(prepared.geometryUnit, {
    evidence: 'CONVERTER_GEOMETRY_FRAME',
    symbol: 'm',
    metersPerUnit: 1,
    fragmentSha256: fragSha
  });
  // Must NOT pre-fetch geometry or properties before mountViewer (falls back when /session/bootstrap returns 404)
  assert.deepEqual(fetchedUrls, [
    '/api/public/bim-lw/model-preview/session/bootstrap',
    '/api/public/bim-lw/model-preview/shares:exchange',
    '/api/public/bim-lw/model-preview/session/manifest'
  ]);

  const manifestRes = await prepared.sampleFetch('/assets/manifest.json');
  const manifest = await manifestRes.json() as {
    source: { checksum: string };
    artifacts: Array<{ slot: string; checksum: string }>;
  };
  assert.equal(manifest.source.checksum, fragSha);
  assert.equal(manifest.artifacts.find((a) => a.slot === 'FRAGMENTS_MODEL')?.checksum, fragSha);

  const fragRes = await prepared.sampleFetch('/assets/model.frag');
  assert.equal(fragRes.status, 200);
  assert.equal((await fragRes.arrayBuffer()).byteLength, 5);
  assert.equal(fetchedUrls.some((u) => u.includes('/h_frag/content')), true);
});

test('prepareFastPublicUnifiedViewer uses 1-shot /session/bootstrap, direct COS url, and per-tab X-Bim-Preview-Session fallback', async () => {
  const fragSha = 'c'.repeat(64);
  const idxSha = 'd'.repeat(64);
  const directFragUrl = 'https://cos.example.myqcloud.com/bim/frag.bin?q-signature=abc';
  const calls: Array<{ url: string; init?: RequestInit }> = [];
  const fetcher: typeof fetch = async (input, init) => {
    const url = String(input);
    calls.push({ url, init });
    if (url.endsWith('/session/bootstrap')) {
      return new Response(
        JSON.stringify({
          code: 'OK',
          data: {
            sessionToken: 'tab_sess_alpha',
            manifest: {
              projectId: '844',
              shareHandle: 'bmshare_' + '2'.repeat(64),
              modelName: 'FastModel.ifc',
              versionLabel: 'V1',
              expiresAt: '2026-12-29T00:00:00Z',
              serverNow: '2026-12-25T10:00:00Z',
              artifacts: [
                {
                  resourceHandle: 'h_frag',
                  artifactCode: 'FRAGMENTS_MODEL',
                  contentType: 'application/octet-stream',
                  sizeBytes: 4,
                  checksum: fragSha,
                  directUrl: directFragUrl
                },
                {
                  resourceHandle: 'h_idx',
                  artifactCode: 'COMPONENT_INDEX',
                  contentType: 'application/json',
                  sizeBytes: 2,
                  checksum: idxSha,
                  directUrl: null
                }
              ]
            }
          }
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } }
      );
    }
    if (url === directFragUrl) {
      return new Response(new Uint8Array([9, 8, 7, 6]), {
        status: 200,
        headers: { 'Content-Type': 'application/octet-stream', 'Content-Length': '4' }
      });
    }
    if (url.includes('/h_idx/content')) {
      return new Response('{}', {
        status: 200,
        headers: { 'Content-Type': 'application/json', 'Content-Length': '2' }
      });
    }
    return new Response('Not Found', { status: 404 });
  };

  const prepared = await prepareFastPublicUnifiedViewer('tok_bootstrap_1', { fetcher });
  assert.equal(prepared.previewSessionToken, 'tab_sess_alpha');
  assert.deepEqual(
    calls.map((c) => c.url),
    ['/api/public/bim-lw/model-preview/session/bootstrap']
  );

  const fragRes = await prepared.sampleFetch('/assets/model.frag');
  assert.equal(fragRes.status, 200);
  assert.equal((await fragRes.arrayBuffer()).byteLength, 4);
  const directCall = calls.find((c) => c.url === directFragUrl);
  assert.ok(directCall);
  assert.equal(directCall.init?.credentials, 'omit');
  assert.equal(directCall.init?.headers, undefined);

  const idxRes = await prepared.sampleFetch('/assets/component-index.json');
  assert.equal(idxRes.status, 200);
  const fallbackCall = calls.find((c) => c.url.includes('/h_idx/content'));
  assert.ok(fallbackCall);
  assert.equal(
    (fallbackCall.init?.headers as Record<string, string>)?.['X-Bim-Preview-Session'],
    'tab_sess_alpha'
  );
});

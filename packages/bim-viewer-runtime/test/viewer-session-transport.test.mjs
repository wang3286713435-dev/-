import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

import {
  buildViewerArtifactRequest,
  resolveViewerApiRoot,
} from '../src/viewer-session-transport.mjs';

const source = await readFile(
  new URL('../src/main.js', import.meta.url),
  'utf8'
);

test('shared Viewer receives capabilities from the isolated bootstrap channel', () => {
  assert.match(source, /receiveViewerConnection/);
  assert.match(source, /viewerBootstrapReady = 'true'/);
  assert.doesNotMatch(source, /window\.location\.(?:hash|search)/);
});

test('artifact requests delegate to the dedicated short-session transport', () => {
  assert.match(source, /buildViewerArtifactRequest\(request\.session\)/);
  assert.doesNotMatch(source, /[?&](?:session|launchCode)=/);
  assert.doesNotMatch(source, /localStorage\.setItem\([^\n]*(?:session|launch)/);
});

test('all Viewer surfaces send only the short capability session', () => {
  const request = buildViewerArtifactRequest('bimsession_opaque');
  assert.deepEqual(request, {
    cache: 'no-store',
    credentials: 'omit',
    headers: {
      Accept: '*/*',
      'X-Zhuoyu-BIM-Viewer-Session': 'bimsession_opaque',
    },
  });
  assert.equal('Authorization' in request.headers, false);
  assert.throws(() => buildViewerArtifactRequest('mobile-bearer'), /短会话无效/);
});

test('each Viewer surface uses its explicit API authority from the isolated frame', () => {
  assert.equal(resolveViewerApiRoot({
    surface: 'datahub',
    projectId: '505',
    dataHubRoot: 'https://datahub.zhuoyusmart.top/',
  }), 'https://datahub.zhuoyusmart.top/api/data-steward/projects/505/bim-lw');
  assert.equal(resolveViewerApiRoot({
    surface: 'collaboration',
    projectId: '505',
    collaborationRoot: 'https://collab.zhuoyusmart.top/',
  }), 'https://collab.zhuoyusmart.top/api/collaboration/projects/505/bim-lw');
  assert.equal(resolveViewerApiRoot({
    surface: 'mobile',
    projectId: '505',
    mobileRoot: 'https://datahub.zhuoyusmart.top/',
  }), 'https://datahub.zhuoyusmart.top/api/mobile/v1/projects/505/bim-lw');
});

test('geometry tail carries the original session and exactly one numeric range, without credentials or redirects', () => {
  assert.deepEqual(buildViewerArtifactRequest('bimsession_fixed', 1048576), {
    cache: 'no-store', credentials: 'omit', redirect: 'error',
    headers: {Accept:'*/*', 'X-Zhuoyu-BIM-Viewer-Session':'bimsession_fixed', Range:'bytes=1048576-'},
  });
  for (const invalid of [0, -1, 2.5, '1-9,22-60']) {
    assert.throws(() => buildViewerArtifactRequest('bimsession_fixed', invalid), RangeError);
  }
});

test('ordinary single-model loader binds the geometry catalog hash, original URL and short session across a tail read', async () => {
  const start = source.indexOf('function readSingleModelGeometry(request)');
  assert.notEqual(start, -1, 'expected the single-model init to pass the fixed catalog identity to its reader');
  const end = source.indexOf('\nfunction ', start + 1);
  const fetches = [], controller = new AbortController();
  const request = {surface:'collaboration', session:'bimsession_first', fragment:'/fixed-content',
    fragmentSha256:'1'.repeat(64), fragmentSizeBytes:10, allowedActions:['VIEW_MODEL']};
  const opts = runInNewContext(source.slice(start,end) + '\nreadSingleModelGeometry(request)', {
    request, isSample:false, viewerAbort:controller, geometryCacheClient:null,
    buildViewerArtifactRequest, viewerFetch:()=>assert.fail('unexpected unbound transport'),
    readGeometryArtifact: options=>options, fetch:(path,init)=>fetches.push({path,init}),
  });
  assert.equal(opts.expectedSha256, request.fragmentSha256);
  assert.equal(opts.allowRangeResume, true);
  assert.equal(opts.expectedBytes, 10);
  await opts.fetchArtifact(request.fragment, {signal:controller.signal, rangeStart:4});
  assert.equal(fetches[0].path, '/fixed-content');
  assert.deepEqual(fetches[0].init.headers, {Accept:'*/*', 'X-Zhuoyu-BIM-Viewer-Session':'bimsession_first', Range:'bytes=4-'});
  assert.equal(fetches[0].init.signal, controller.signal);
  assert.equal(fetches[0].init.redirect,'error');
  assert.match(source, /buffer\s*=\s*await readSingleModelGeometry\(request\)/);
});

test('session runtime leaves absent directory slots unbound for each geometry-only source', async () => {
  const start = source.indexOf('async function viewerRequest()');
  const end = source.indexOf('function reportViewerProgress(', start);
  const viewerAbort = new AbortController();
  const primary = {
    surface: 'collaboration', projectId: '505', modelId: '82', revisionId: '19',
    session: 'bimsession_primary', fragment: 'bimart_' + 'a'.repeat(64),
    fragmentSizeBytes: 30, allowedActions: ['VIEW_MODEL'],
  };
  const full = {
    ...primary, modelId: '83', revisionId: '21', session: 'bimsession_full',
    componentIndex: 'bimart_' + 'b'.repeat(64), relations: 'bimart_' + 'c'.repeat(64),
    allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST'],
  };
  const attached = [];
  const run = (payload) => runInNewContext(
    source.slice(start, end).replaceAll('import.meta.env', 'settings') + '\nviewerRequest()',
    {
      isSample: false, viewerAbort, viewerDisposed: false, viewerConnection: null, window: {},
      settings: {}, viewerParentOrigins: () => [], reportViewerProgress() {},
      receiveViewerConnection: async () => ({ payload }), resolveViewerApiRoot, buildViewerArtifactRequest,
      fetch: (path, options) => attached.push([path, options.headers['X-Zhuoyu-BIM-Viewer-Session']]),
    },
  );

  const geometry = await run(primary);
  const pinned = await run({...primary, fragmentSha256:'4'.repeat(64)});
  assert.equal(pinned.fragmentSha256, '4'.repeat(64));
  assert.equal(geometry.fragmentSha256, undefined);
  assert.equal(geometry.componentIndex, null);
  assert.equal(geometry.relations, null);
  const oldRestricted = await run({
    ...primary, componentIndex: full.componentIndex, relations: full.relations,
  });
  assert.equal(oldRestricted.componentIndex, null);
  assert.equal(oldRestricted.relations, null);
  const combined = await run({
    ...primary, modelSources: [{ key: 'primary', bootstrap: primary }, { key: 'full', bootstrap: full }],
  });
  const [restricted, listed] = combined.federation.members;
  assert.equal(restricted.request.componentIndex, null);
  assert.equal(restricted.request.relations, null);
  assert.throws(() => restricted.fetchArtifact(listed.request.componentIndex), /不在固定修订清单中/);
  restricted.fetchArtifact(restricted.request.fragment);
  listed.fetchArtifact(listed.request.componentIndex);
  assert.deepEqual(attached, [
    [restricted.request.fragment, primary.session],
    [listed.request.componentIndex, full.session],
  ]);
});

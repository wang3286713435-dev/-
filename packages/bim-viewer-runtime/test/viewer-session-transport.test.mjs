import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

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

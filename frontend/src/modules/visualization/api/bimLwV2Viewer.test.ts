import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

import { buildDataHubBimLwViewerUrl } from './bimLwV2Viewer';

test('builds a static isolated Viewer URL without capability material', () => {
  const url = buildDataHubBimLwViewerUrl(
    '505',
    '74',
    '73341',
    'bimsession_opaque',
    [
      artifact('FRAGMENTS_MODEL', 'bimart_' + 'a'.repeat(64)),
      artifact('COMPONENT_INDEX', 'bimart_' + 'b'.repeat(64)),
      artifact('RELATIONS', 'bimart_' + 'c'.repeat(64))
    ]
  );

  assert.match(
    url,
    /^https:\/\/viewer\.zhuoyusmart\.top\/bim-viewer\.html$/
  );
  assert.doesNotMatch(url, /505|74|73341|bimsession_|bimart_/);
  assert.doesNotMatch(url, /\?/);
  assert.doesNotMatch(url, /#/);
  assert.doesNotMatch(url, /Authorization|accessToken|objectKey|bucket/);
});

test('refuses an incomplete immutable Viewer package', () => {
  assert.throws(
    () => buildDataHubBimLwViewerUrl(
      '505', '74', '73341', 'bimsession_opaque',
      [artifact('FRAGMENTS_MODEL', 'bimart_' + 'a'.repeat(64))]
    ),
    /轻量化产物不完整/
  );
});

test('grants same-origin only to the dedicated cross-origin Viewer host', () => {
  const component = readFileSync(
    new URL('../components/BimLwV2Viewer.vue', import.meta.url),
    'utf8'
  );
  assert.match(component, /sandbox="allow-scripts allow-same-origin"/);
  assert.match(component, /https:\/\/viewer\.zhuoyusmart\.top/);
  assert.match(component, /connectViewerFrame/);
});

function artifact(artifactCode: string, artifactHandle: string) {
  return {
    artifactCode,
    artifactHandle,
    contentType: 'application/octet-stream',
    sizeBytes: 1,
    checksum: 'd'.repeat(64),
    rangeSupported: true
  };
}

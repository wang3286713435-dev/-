import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(
  new URL('../../../packages/bim-viewer-runtime/src/main.js', import.meta.url),
  'utf8'
);

test('viewer receives its capability over a private transferred channel', () => {
  assert.match(source, /receiveViewerConnection/);
  assert.match(source, /viewerConnection\?\.reportProgress/);
  assert.doesNotMatch(source, /window\.location\.(?:hash|search)/);
});

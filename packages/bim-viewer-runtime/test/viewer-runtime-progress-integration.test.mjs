import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const source = await readFile(new URL('../src/main.js', import.meta.url), 'utf8');

test('the Viewer streams geometry and reports every real loading phase over the private channel', () => {
  assert.match(source, /receiveViewerConnection/);
  assert.match(source, /readViewerResponseBuffer/);
  assert.doesNotMatch(source, /response\.arrayBuffer\(\)/);
  for (const phase of [
    'CREATING_SESSION',
    'DOWNLOADING_GEOMETRY',
    'PARSING_COMPONENTS',
    'BUILDING_INDEXES',
    'RENDERING',
    'READY',
    'FAILED',
  ]) {
    assert.match(source, new RegExp(`reportViewerProgress\\('${phase}'`));
  }
});

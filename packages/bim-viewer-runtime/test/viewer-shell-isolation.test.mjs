import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const source = (path) => readFile(new URL(path, import.meta.url), 'utf8');
const [shell, runtime, session, sample] = await Promise.all([
  source('../src/viewer-shell.mjs'),
  source('../src/main.js'),
  source('../src/session-entry.mjs'),
  source('../../../workers/bim-fragments-worker/viewer-preview/src/main.js'),
]);

test('sample and production initialize the same shared runtime', () => {
  assert.match(session, /import \{ mountViewer \} from '\.\/main\.js'/);
  assert.match(session, /mountViewer\(\)/);
  assert.match(sample, /packages\/bim-viewer-runtime\/src\/main\.js/);
  assert.match(sample, /mode: 'sample'/);
  assert.match(runtime, /if \(isSample\) \{\s*if\s*\(!sampleFederation\)\s*return readSampleRequest/);
  assert.match(runtime, /receiveViewerConnection/);
  assert.doesNotMatch(runtime, /location\.(?:search|hash)/);
});

test('one shared shell exposes usable close controls without a platform shell', () => {
  for (const id of ['stage', 'fit', 'status', 'close-colors', 'close-tools', 'fullscreen', 'retry']) {
    assert.ok(shell.includes(`id="${id}"`));
  }
  assert.doesNotMatch(shell, /class="(?:rail|logo|topbar|facts)"/);
  assert.match(shell, /textContent = title/);
  assert.doesNotMatch(shell, /5,667|4\.44 MB|正式 READY/);
});

test('DataHub no longer ships a BIM Viewer shell or visualization module', () => {
  assert.equal(
    existsSync(new URL('../../../frontend/bim-viewer.html', import.meta.url)),
    false
  );
  assert.equal(
    existsSync(new URL('../../../frontend/src/modules/visualization', import.meta.url)),
    false
  );
});

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const root = new URL('../dist/', import.meta.url);
const manifest = JSON.parse(readFileSync(new URL('.vite/manifest.json', root), 'utf8'));

test('the launch dependency closure excludes full project workspaces', () => {
  const entry = Object.entries(manifest).find(([, item]) => item.isEntry && item.name === 'app');
  assert.ok(entry, 'the production app entry must exist');
  const eager = new Set();
  function visit(key) {
    if (eager.has(key)) return;
    eager.add(key);
    for (const imported of manifest[key].imports ?? []) visit(imported);
  }
  visit(entry[0]);

  for (const view of ['ProjectFilesView', 'ProjectMessagesView', 'ProjectTeamView',
    'ProjectModelsView', 'ProjectFileModelPreviewView']) {
    const key = `src/views/${view}.vue`;
    assert.ok(manifest[key], `${view} must be a separately loadable production chunk`);
    assert.equal(eager.has(key), false, `${view} must not block the launch handshake`);
  }

  const scriptBytes = [...eager].reduce((total, key) => total
    + readFileSync(fileURLToPath(new URL(manifest[key].file, root))).byteLength, 0);
  assert.ok(scriptBytes < 200_000, `launch JS must stay below 200 kB, got ${scriptBytes}`);
});

test('the published warmup manifest contains only bounded hashed static resources', () => {
  const hints = JSON.parse(readFileSync(new URL('entry-preload.json', root), 'utf8'));
  assert.equal(hints.schemaVersion, 1);
  assert.equal(hints.entryPath, '/launch');
  assert.ok(hints.resources.length > 0 && hints.resources.length <= 16);
  let total = 0;
  for (const resource of hints.resources) {
    assert.match(resource.path, /^\/assets\/[A-Za-z0-9_.-]+-[A-Za-z0-9_-]{6,}\.(?:js|css)$/);
    assert.doesNotMatch(resource.path, /viewer|ProjectFilesView|ProjectMessagesView|ProjectTeamView|ProjectModelsView/i);
    const bytes = readFileSync(new URL(resource.path.slice(1), root)).byteLength;
    assert.equal(resource.sizeBytes, bytes);
    total += bytes;
  }
  assert.ok(total <= 512_000);
});

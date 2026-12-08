import assert from 'node:assert/strict';
import { readFileSync, writeFileSync } from 'node:fs';

const root = new URL('../dist/', import.meta.url);
const manifest = JSON.parse(readFileSync(new URL('.vite/manifest.json', root), 'utf8'));
const app = Object.entries(manifest).find(([, item]) => item.isEntry && item.name === 'app');
assert.ok(app, 'app entry is missing');
const keys = new Set();
function visit(key) {
  if (keys.has(key)) return;
  assert.ok(manifest[key], 'entry import is missing');
  keys.add(key);
  for (const imported of manifest[key].imports ?? []) visit(imported);
}
visit(app[0]);
visit('src/views/ProjectOverviewView.vue');

const paths = new Set();
for (const key of keys) {
  paths.add(manifest[key].file);
  for (const css of manifest[key].css ?? []) paths.add(css);
}
const resources = [...paths].map(path => {
  assert.match(path, /^assets\/[A-Za-z0-9_.-]+-[A-Za-z0-9_-]{6,}\.(?:js|css)$/);
  return { path: `/${path}`, sizeBytes: readFileSync(new URL(path, root)).byteLength };
});
assert.ok(resources.length <= 16, 'too many warmup resources');
assert.ok(resources.reduce((total, item) => total + item.sizeBytes, 0) <= 512_000,
  'entry warmup exceeds 512 kB');
writeFileSync(new URL('entry-preload.json', root), JSON.stringify({
  schemaVersion: 1, entryPath: '/launch', resources
}) + '\n');

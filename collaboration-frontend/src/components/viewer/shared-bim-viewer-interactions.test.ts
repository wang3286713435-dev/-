import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const viewer = readFileSync(new URL('./SharedBimViewer.vue', import.meta.url), 'utf8');
const runtime = readFileSync(new URL('../../lib/fragments-runtime.ts', import.meta.url), 'utf8');

test('shared viewer exposes highlight, hide, isolate and restore actions', () => {
  assert.match(runtime, /selectExternalId\(/);
  assert.match(runtime, /hideExternalId\(/);
  assert.match(runtime, /isolateExternalId\(/);
  assert.match(runtime, /restoreAll\(/);
  assert.match(runtime, /model\.highlight\(/);
  assert.match(runtime, /model\.setVisible\(/);
  assert.match(viewer, />隐藏构件</);
  assert.match(viewer, />隔离构件</);
  assert.match(viewer, />恢复全部</);
});

test('component selection highlights before opening the property panel', () => {
  assert.match(viewer, /runtime\?\.selectExternalId\(component\.externalId/);
});

test('component tree and search expose cursor pagination instead of truncating at 100', () => {
  assert.match(viewer, /rootNextCursor/);
  assert.match(viewer, /childNextCursor/);
  assert.match(viewer, /searchNextCursor/);
  assert.match(viewer, /loadMoreRoot/);
  assert.match(viewer, /loadMoreChildren/);
  assert.match(viewer, /loadMoreSearch/);
  assert.match(viewer, />加载更多构件</);
});

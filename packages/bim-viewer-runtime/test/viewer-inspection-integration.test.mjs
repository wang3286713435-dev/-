import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

test('full runtime wires authorized inspection, current-display picking and focus', async () => {
  const source = await readFile(new URL('../src/main.js', import.meta.url), 'utf8');
  for (const module of ['viewer-component-panels.mjs', 'viewer-component-data.mjs',
    'viewer-component-properties-worker.mjs', 'viewer-component-interactions.mjs',
    'viewer-component-focus.mjs', 'viewer-display-transforms.mjs',
    'viewer-gpu-picking.mjs', 'viewer-displayed-bounds.mjs', 'viewer-inspection-artifact.mjs']) {
    assert.ok(source.includes(module), `full Viewer must wire ${module}`);
  }
  assert.ok(source.includes("new Worker(new URL('./viewer-component-properties-worker.mjs', import.meta.url)"));
  assert.ok(source.includes("on(canvas, 'dblclick'"));
  assert.ok(source.includes('new ResizeObserver(resize)'));
  assert.ok(!source.includes('baseWorldCenters'));
});

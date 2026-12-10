import test from 'node:test';
import assert from 'node:assert/strict';
import { createViewerPreparationFrame } from '../src/viewer-preparation-frame.mjs';

test('preparation holds one real rendered frame, bounds its memory, and releases it completely', () => {
  const calls = [], children = [];
  const image = { style: {}, setAttribute() {}, getContext: () => ({ drawImage: (...args) => calls.push(['copy', ...args]) }),
    remove() { children.splice(children.indexOf(this), 1); } };
  const canvas = { width: 4000, height: 2000 };
  const hold = createViewerPreparationFrame({ canvas, container: { append: node => children.push(node) },
    render: () => calls.push(['render']), createCanvas: () => image, maxPixels: 2_000_000 });
  assert.equal(hold.capture(), true);
  assert.deepEqual(calls.map(x => x[0]), ['render', 'copy']);
  assert.equal(children.length, 1);
  assert(image.width * image.height <= 2_000_000);
  hold.clear(); assert.equal(children.length, 0); assert.equal(image.width, 1);
  hold.dispose(); assert.equal(hold.capture(), false);
});

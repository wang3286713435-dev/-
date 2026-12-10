import assert from 'node:assert/strict';
import test from 'node:test';
import {createViewerInteractiveDpr} from '../src/viewer-interactive-dpr.mjs';

function fixture() {
  let time = 0;
  const timers = new Map();
  const ratios = [];
  const controller = createViewerInteractiveDpr({
    setRatio: ratio => ratios.push(ratio),
    now: () => time,
    schedule(callback, delay) {
      const handle = {};
      timers.set(handle, {callback, at: time + delay});
      return handle;
    },
    cancel: handle => timers.delete(handle),
  });
  return {controller, ratios, timers, advance(ms) {
    time += ms;
    for (const [handle, entry] of [...timers]) {
      if (entry.at > time) continue;
      timers.delete(handle);
      entry.callback();
    }
  }};
}

test('only the drawing ratio changes during real motion and the current viewport budget is restored once when idle', () => {
  const f = fixture();
  f.controller.setBaseRatio(1.25);
  f.controller.markMotion();
  assert.equal(f.controller.isMoving(), true);
  assert.deepEqual(f.ratios, [1.25, 1]);
  f.advance(100);
  f.controller.markMotion();
  assert.equal(f.timers.size, 1);
  f.controller.setBaseRatio(1);
  assert.deepEqual(f.ratios, [1.25, 1, .8]);
  f.advance(100);
  assert.equal(f.controller.isMoving(), true);
  f.advance(100);
  assert.equal(f.controller.isMoving(), false);
  assert.deepEqual(f.ratios, [1.25, 1, .8, 1]);
  f.controller.dispose();
  assert.equal(f.timers.size, 0);
});

test('a below-floor display stays below the floor and suspended rendering leaves no pending idle work', () => {
  const f = fixture();
  f.controller.setBaseRatio(.55);
  f.controller.markMotion();
  assert.deepEqual(f.ratios, [.55]);
  f.controller.suspend();
  assert.equal(f.controller.isMoving(), false);
  assert.equal(f.timers.size, 0);
  f.controller.setBaseRatio(.5);
  assert.deepEqual(f.ratios, [.55]);
  f.controller.resume();
  assert.deepEqual(f.ratios, [.55, .5]);
  f.controller.dispose();
  f.controller.markMotion();
  f.advance(1000);
  assert.equal(f.timers.size, 0);
});

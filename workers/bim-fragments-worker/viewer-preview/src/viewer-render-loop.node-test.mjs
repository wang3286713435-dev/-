import assert from 'node:assert/strict';
import test from 'node:test';

import { ViewerRenderLoop } from './viewer-render-loop.mjs';

function fakeFrameClock() {
  const frames = [];
  return {
    request(callback) {
      frames.push(callback);
      return frames.length;
    },
    cancel() {},
    flush(now = 16) {
      const callback = frames.shift();
      callback?.(now);
    },
    get pending() {
      return frames.length;
    },
  };
}

test('stops after one render failure and reports the error once', () => {
  const clock = fakeFrameClock();
  const failures = [];
  const loop = new ViewerRenderLoop({
    requestFrame: clock.request,
    cancelFrame: clock.cancel,
    update: () => false,
    render: () => {
      throw new Error('dynamic buffer was replaced');
    },
    onError: (error) => failures.push(error.message),
  });

  assert.equal(loop.request(), true);
  clock.flush();

  assert.equal(clock.pending, 0);
  assert.deepEqual(failures, ['dynamic buffer was replaced']);
  assert.equal(loop.request(), false);
});

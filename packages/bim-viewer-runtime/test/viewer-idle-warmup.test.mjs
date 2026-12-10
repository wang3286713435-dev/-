import { strict as assert } from 'node:assert';
import { test } from 'node:test';
import { createViewerIdleWarmup } from '../src/viewer-idle-warmup.mjs';

const tick = () => new Promise(resolve => setImmediate(resolve));

function fixture({ prepare, cancelPrepare } = {}) {
  let current = null;
  let eligible = true;
  const calls = [];
  const controller = createViewerIdleWarmup({
    prepare: prepare ?? (isCurrent => { calls.push(isCurrent()); return Promise.resolve(true); }),
    cancelPrepare,
    canRun: () => eligible,
    schedule(callback) {
      current = callback;
      return () => { current = null; };
    },
  });
  return {
    controller, calls, setEligible(value) { eligible = value; },
    pending: () => Boolean(current),
    run() { const callback = current; current = null; callback?.(); },
  };
}

test('a completed visible first frame arms one warmup, with idle work deferred while unavailable', async () => {
  const { controller, calls, pending, run, setEligible } = fixture();
  controller.request();
  assert.equal(pending(), false);
  setEligible(false);
  controller.firstFrame();
  assert.equal(pending(), false);
  setEligible(true);
  controller.request();
  assert.equal(pending(), true);
  // Motion or hiding can arrive before the idle callback.
  setEligible(false);
  run();
  assert.deepEqual(calls, []);
  setEligible(true);
  controller.request();
  run();
  await tick();
  assert.deepEqual(calls, [true]);
  assert.equal(controller.getStatus(), 'ready');
  controller.firstFrame();
  controller.request();
  assert.equal(pending(), false);
});

test('motion can cancel a scheduled callback and abort an owned warmup before roaming', async () => {
  let isCurrent;
  let finish;
  let cancelled = 0;
  const { controller, run, pending } = fixture({
    prepare: current => {
      isCurrent = current;
      return new Promise(resolve => { finish = resolve; });
    },
    cancelPrepare: () => { cancelled++; },
  });
  controller.firstFrame();
  controller.cancel();
  assert.equal(pending(), false);
  assert.equal(cancelled, 0);
  controller.request();
  run();
  await tick();
  assert.equal(isCurrent(), true);
  controller.cancel();
  assert.equal(isCurrent(), false);
  assert.equal(cancelled, 1);
  finish(true);
  await tick();
  assert.equal(controller.getStatus(), 'skipped');
  controller.request();
  assert.equal(pending(), false);
  controller.dispose();
  assert.equal(cancelled, 1);
});

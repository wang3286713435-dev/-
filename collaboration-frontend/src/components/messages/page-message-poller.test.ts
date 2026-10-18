import assert from 'node:assert/strict';
import test from 'node:test';

import { createPageMessagePoller } from './page-message-poller';

function deferred() {
  let resolve!: () => void;
  const promise = new Promise<void>((nextResolve) => {
    resolve = nextResolve;
  });
  return { promise, resolve };
}

test('polling waits for the active request before scheduling the next 3 second read', async () => {
  const active = deferred();
  const callbacks = new Map<number, () => void>();
  const delays: number[] = [];
  let timerId = 0;
  let calls = 0;
  const poller = createPageMessagePoller({
    poll: async () => {
      calls += 1;
      if (calls === 1) await active.promise;
    },
    intervalMs: 3_000,
    setTimeoutFn: (callback, delay) => {
      const id = ++timerId;
      callbacks.set(id, callback);
      delays.push(delay);
      return id;
    },
    clearTimeoutFn: (id) => callbacks.delete(id)
  });

  poller.start();
  assert.equal(calls, 1);
  assert.equal(callbacks.size, 0);
  active.resolve();
  await Promise.resolve();
  await Promise.resolve();

  assert.deepEqual(delays, [3_000]);
  assert.equal(callbacks.size, 1);
  callbacks.values().next().value?.();
  await Promise.resolve();
  assert.equal(calls, 2);
});

test('hidden pages pause and visibility recovery triggers one immediate non-overlapping read', async () => {
  const active = deferred();
  const callbacks = new Map<number, () => void>();
  let timerId = 0;
  let calls = 0;
  const poller = createPageMessagePoller({
    poll: async () => {
      calls += 1;
      if (calls === 1) await active.promise;
    },
    setTimeoutFn: (callback) => {
      const id = ++timerId;
      callbacks.set(id, callback);
      return id;
    },
    clearTimeoutFn: (id) => callbacks.delete(id)
  });

  poller.start();
  poller.setVisible(false);
  poller.setVisible(true);
  poller.setVisible(true);
  assert.equal(calls, 2);
  active.resolve();
  await Promise.resolve();
  await Promise.resolve();

  assert.equal(calls, 2);
  poller.setVisible(false);
  assert.equal(callbacks.size, 0);
});

test('failed reads back off from 3 to 6 to 12 and at most 15 seconds', async () => {
  const callbacks = new Map<number, () => void>();
  const delays: number[] = [];
  let timerId = 0;
  const poller = createPageMessagePoller({
    poll: async () => {
      throw new Error('网络暂时不可用');
    },
    setTimeoutFn: (callback, delay) => {
      const id = ++timerId;
      callbacks.set(id, callback);
      delays.push(delay);
      return id;
    },
    clearTimeoutFn: (id) => callbacks.delete(id)
  });

  poller.start();
  for (let index = 0; index < 4; index += 1) {
    await Promise.resolve();
    await Promise.resolve();
    const callback = callbacks.get(index + 1);
    assert.ok(callback);
    callback();
  }
  await Promise.resolve();
  await Promise.resolve();

  assert.deepEqual(delays, [3_000, 6_000, 12_000, 15_000, 15_000]);
});

test('hiding or stopping the page aborts its current read', async () => {
  const signals: AbortSignal[] = [];
  const poller = createPageMessagePoller({
    poll: async (signal) => {
      signals.push(signal);
      await new Promise<void>(() => undefined);
    }
  });

  poller.start();
  assert.equal(signals[0]?.aborted, false);
  poller.setVisible(false);
  assert.equal(signals[0]?.aborted, true);
  poller.setVisible(true);
  assert.equal(signals[1]?.aborted, false);
  poller.stop();
  assert.equal(signals[1]?.aborted, true);
});

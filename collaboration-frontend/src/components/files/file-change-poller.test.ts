import assert from 'node:assert/strict';
import test from 'node:test';

import { UnifiedFileChangePoller } from './file-change-poller';
import type { UnifiedFileProjectChanges } from '@zhuoyu/platform-contracts';

test('project changes refresh once and continue from the returned opaque cursor', async () => {
  const timers = fakeTimers();
  const cursors: Array<string | null> = [];
  let refreshes = 0;
  const poller = new UnifiedFileChangePoller({
    readChanges: async (cursor) => {
      cursors.push(cursor);
      return changes(cursor === null ? 'cursor-1' : 'cursor-2', cursor === null);
    },
    refresh: async () => { refreshes += 1; },
    onError: () => assert.fail('polling should not fail'),
    setTimer: timers.set,
    clearTimer: timers.clear
  });

  poller.start();
  await settle();
  assert.deepEqual(cursors, [null]);
  assert.equal(refreshes, 1);

  timers.runNext();
  await settle();
  assert.deepEqual(cursors, [null, 'cursor-1']);
  assert.equal(refreshes, 1);
});

test('hidden pages pause and foreground recovery performs one immediate catch-up read', async () => {
  const timers = fakeTimers();
  let reads = 0;
  const poller = new UnifiedFileChangePoller({
    readChanges: async () => {
      reads += 1;
      return changes(`cursor-${reads}`, false);
    },
    refresh: async () => undefined,
    onError: () => undefined,
    setTimer: timers.set,
    clearTimer: timers.clear
  });

  poller.start();
  await settle();
  poller.setVisible(false);
  timers.runAll();
  await settle();
  assert.equal(reads, 1);

  poller.setVisible(true);
  await settle();
  assert.equal(reads, 2);
});

test('stopped polling ignores a late response and never refreshes the next project', async () => {
  const pending = deferred<UnifiedFileProjectChanges>();
  let refreshes = 0;
  const poller = new UnifiedFileChangePoller({
    readChanges: async () => pending.promise,
    refresh: async () => { refreshes += 1; },
    onError: () => undefined
  });

  poller.start();
  poller.stop();
  pending.resolve(changes('stale-cursor', true));
  await settle();

  assert.equal(refreshes, 0);
  assert.equal(poller.cursor, null);
});

test('an expired cursor requests one authoritative full refresh', async () => {
  const timers = fakeTimers();
  let refreshes = 0;
  const poller = new UnifiedFileChangePoller({
    readChanges: async () => ({
      ...changes('cursor-reset', false),
      requiresFullRefresh: true
    }),
    refresh: async () => { refreshes += 1; },
    onError: () => undefined,
    setTimer: timers.set,
    clearTimer: timers.clear
  });

  poller.start();
  await settle();

  assert.equal(refreshes, 1);
  assert.equal(poller.cursor, 'cursor-reset');
  poller.stop();
});

function changes(cursor: string, withEvent: boolean): UnifiedFileProjectChanges {
  return {
    items: withEvent ? [{
      cursor,
      eventType: 'FILE_RENAMED',
      resourceType: 'FILE',
      occurredAt: '2026-08-16T12:00:00Z'
    }] : [],
    nextCursor: cursor,
    cursorExpiresAt: '2026-08-23T12:00:00Z',
    hasMore: false,
    requiresFullRefresh: false
  };
}

function fakeTimers() {
  const callbacks = new Map<number, () => void>();
  let nextId = 0;
  return {
    set(callback: () => void, _delay: number) {
      const id = ++nextId;
      callbacks.set(id, callback);
      return id;
    },
    clear(id: number) {
      callbacks.delete(id);
    },
    runNext() {
      const entry = callbacks.entries().next().value as [number, () => void] | undefined;
      if (!entry) return;
      callbacks.delete(entry[0]);
      entry[1]();
    },
    runAll() {
      [...callbacks.values()].forEach((callback) => callback());
      callbacks.clear();
    }
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}

async function settle(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await Promise.resolve();
}

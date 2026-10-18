import assert from 'node:assert/strict';
import test from 'node:test';

import { createDebouncedMemberSearch } from './debounced-member-search';

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((next) => {
    resolve = next;
  });
  return { promise, resolve };
}

test('remote search can return a member beyond the first fifty candidates', async () => {
  const results: string[][] = [];
  const search = createDebouncedMemberSearch<{ items: string[] }>({
    delayMs: 1,
    execute: async (request) => {
      assert.equal(request.query, '第51位员工');
      return { items: ['member-051'] };
    },
    accept: (_request, result) => results.push(result.items)
  });

  search.schedule({
    projectId: 503,
    viewGeneration: 7,
    surface: 'DIRECT',
    query: '第51位员工'
  });
  await new Promise((resolve) => setTimeout(resolve, 10));

  assert.deepEqual(results, [['member-051']]);
});

test('a newer query aborts and suppresses the late result from the old query', async () => {
  const oldResult = deferred<{ items: string[] }>();
  const accepted: string[][] = [];
  const aborted: string[] = [];
  const search = createDebouncedMemberSearch<{ items: string[] }>({
    delayMs: 1,
    execute: async (request) => {
      request.signal.addEventListener('abort', () => aborted.push(request.query));
      return request.query === '旧查询'
        ? oldResult.promise
        : { items: ['new-member'] };
    },
    accept: (_request, result) => accepted.push(result.items)
  });

  search.schedule({
    projectId: 503,
    viewGeneration: 7,
    surface: 'MENTION',
    query: '旧查询'
  });
  await new Promise((resolve) => setTimeout(resolve, 5));
  search.schedule({
    projectId: 503,
    viewGeneration: 7,
    surface: 'MENTION',
    query: '新查询'
  });
  await new Promise((resolve) => setTimeout(resolve, 5));
  oldResult.resolve({ items: ['stale-member'] });
  await Promise.resolve();

  assert.deepEqual(aborted, ['旧查询']);
  assert.deepEqual(accepted, [['new-member']]);
});

test('closing the picker cancels pending work and prevents late pollution', async () => {
  const pending = deferred<{ items: string[] }>();
  const accepted: string[][] = [];
  const search = createDebouncedMemberSearch<{ items: string[] }>({
    delayMs: 1,
    execute: async () => pending.promise,
    accept: (_request, result) => accepted.push(result.items)
  });

  search.schedule({
    projectId: 503,
    viewGeneration: 7,
    surface: 'DIRECT',
    query: ''
  });
  await new Promise((resolve) => setTimeout(resolve, 5));
  search.cancel();
  pending.resolve({ items: ['late-member'] });
  await Promise.resolve();

  assert.deepEqual(accepted, []);
});

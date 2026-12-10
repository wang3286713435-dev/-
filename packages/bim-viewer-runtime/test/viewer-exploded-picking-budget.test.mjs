import test from 'node:test';
import assert from 'node:assert/strict';
import * as prototype from '../src/viewer-exploded-picking-prototype.mjs';
import { lShapedMesh } from './fixtures/exploded-picking-fixture.mjs';

test('rejects excess candidate IDs before invoking any SDK geometry read', async () => {
  let reads = 0;
  const reader = prototype.createBoundedGeometryReader({
    loadGeometry: () => { reads += 1; return [[lShapedMesh()]]; },
    limits: { maxCandidates: 2 },
  });
  await assert.rejects(reader.read([101, 102, 103]), /CANDIDATE_BUDGET/);
  assert.equal(reads, 0);
  assert.deepEqual(await reader.read([101]), [[lShapedMesh()]]);
  assert.equal(reads, 1);
});

test('rejects an oversized SDK response instead of accepting or retaining its geometry', async () => {
  const reader = prototype.createBoundedGeometryReader({
    loadGeometry: () => [[lShapedMesh()]],
    limits: { maxReadBytes: 200 },
  });
  await assert.rejects(reader.read([101]), /READ_BYTES_BUDGET/);
  assert.equal(reader.stats.cacheBytes, 0);
  assert.equal(reader.stats.readBytes, 284);
});

test('keeps a byte-limited LRU of only requested candidates and releases it on disposal', async () => {
  const requests = [];
  const reader = prototype.createBoundedGeometryReader({
    loadGeometry: (ids) => {
      requests.push(ids);
      return ids.map((localId) => [{ ...lShapedMesh(), localId }]);
    }, limits: { maxCachedBytes: 568 },
  });
  const first = await reader.read([101]);
  await reader.read([102]);
  assert.equal((await reader.read([101]))[0], first[0]);
  await reader.read([103]);
  await reader.read([102]);
  assert.deepEqual(requests, [[101], [102], [103], [102]]);
  assert.equal(reader.stats.cacheBytes, 568);
  assert.equal(reader.stats.evictions, 2);
  reader.dispose();
  assert.equal(reader.stats.cacheBytes, 0);
  await assert.rejects(reader.read([101]), /DISPOSED/);
});

test('enforces the SDK read concurrency cap before dispatching another request', async () => {
  let finish;
  let calls = 0;
  const reader = prototype.createBoundedGeometryReader({
    loadGeometry: () => { calls += 1; return new Promise((resolve) => { finish = resolve; }); },
    limits: { maxConcurrent: 1 },
  });
  const first = reader.read([101]);
  const second = reader.read([102]);
  assert.equal(calls, 1);
  await assert.rejects(second, /CONCURRENCY_BUDGET/);
  finish([[lShapedMesh()]]);
  await first;
  assert.equal(reader.stats.inFlight, 0);
  assert.equal(reader.stats.peakInFlight, 1);
});

test('does not dispatch an aborted read or retain a response cancelled during the SDK call', async () => {
  const cancelled = new AbortController(); cancelled.abort(new Error('ABORTED'));
  let calls = 0;
  let finish;
  const reader = prototype.createBoundedGeometryReader({
    loadGeometry: () => { calls += 1; return new Promise((resolve) => { finish = resolve; }); },
  });
  const early = reader.read([101], { signal: cancelled.signal });
  assert.equal(calls, 0);
  await assert.rejects(early, /ABORTED/);
  const controller = new AbortController();
  const late = reader.read([101], { signal: controller.signal });
  controller.abort(new Error('ABORTED'));
  finish([[lShapedMesh()]]);
  await assert.rejects(late, /ABORTED/);
  assert.equal(reader.stats.cacheBytes, 0);
  assert.equal(reader.stats.inFlight, 0);
});

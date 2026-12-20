import assert from 'node:assert/strict';
import test from 'node:test';

import { createViewerWorkerUrl } from '../src/viewer-worker-url.mjs';

test('creates a blob-backed worker URL without forwarding credentials', async () => {
  const workerBlob = new Blob(['export const ready = true;'], {
    type: 'text/javascript',
  });
  const calls = [];

  const workerUrl = await createViewerWorkerUrl({
    workerPath: '/bim-viewer/fragments-worker.mjs',
    fetchImpl: async (...args) => {
      calls.push(args);
      return {
        ok: true,
        status: 200,
        blob: async () => workerBlob,
      };
    },
    createObjectUrl: (blob) => {
      assert.equal(blob, workerBlob);
      return 'blob:null/viewer-worker';
    },
  });

  assert.equal(workerUrl, 'blob:null/viewer-worker');
  assert.equal(calls.length, 1);
  const [pathname, { signal, ...policy }] = calls[0];
  assert.equal(pathname, '/bim-viewer/fragments-worker.mjs');
  assert.deepEqual(policy, { cache: 'no-store', credentials: 'omit' });
  assert(signal instanceof AbortSignal);
});

test('reuses HTTP cache for immutable content-addressed _code worker URLs without forwarding credentials', async () => {
  const workerBlob = new Blob(['export const ready = true;'], {
    type: 'text/javascript',
  });
  const calls = [];
  const treeSha = 'a'.repeat(64);
  const workerUrl = await createViewerWorkerUrl({
    workerPath: `/p/test-share/_code/${treeSha}/fragments-worker.mjs`,
    fetchImpl: async (...args) => {
      calls.push(args);
      return {
        ok: true,
        status: 200,
        blob: async () => workerBlob,
      };
    },
    createObjectUrl: (blob) => {
      assert.equal(blob, workerBlob);
      return 'blob:null/immutable-worker';
    },
  });

  assert.equal(workerUrl, 'blob:null/immutable-worker');
  assert.equal(calls.length, 1);
  const [pathname, { signal, ...policy }] = calls[0];
  assert.equal(pathname, `/p/test-share/_code/${treeSha}/fragments-worker.mjs`);
  assert.deepEqual(policy, { cache: 'default', credentials: 'omit' });
  assert(signal instanceof AbortSignal);
});

test('rejects failed and empty worker responses', async () => {
  await assert.rejects(
    createViewerWorkerUrl({
      workerPath: '/worker.mjs',
      fetchImpl: async () => ({ ok: false, status: 404 }),
      createObjectUrl: () => 'blob:null/unused',
    }),
    /HTTP 404/,
  );

  await assert.rejects(
    createViewerWorkerUrl({
      workerPath: '/worker.mjs',
      fetchImpl: async () => ({
        ok: true,
        status: 200,
        blob: async () => new Blob([]),
      }),
      createObjectUrl: () => 'blob:null/unused',
    }),
    /worker is empty/,
  );
});

test('worker preload aborts if the response headers never arrive', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  let requestSignal;
  let error;
  const pending = createViewerWorkerUrl({
    workerPath: '/worker.mjs',
    fetchImpl(_url, { signal }) {
      requestSignal = signal;
      return new Promise(() => {});
    },
    createObjectUrl: () => assert.fail('no URL can be created for an incomplete worker'),
  }).catch((caught) => { error = caught; });
  await Promise.resolve();
  t.mock.timers.tick(29_999);
  await Promise.resolve();
  assert.equal(error, undefined);
  t.mock.timers.tick(1);
  for (let index = 0; index < 8; index++) await Promise.resolve();
  assert.equal(error?.code, 'VIEWER_WORKER_TIMEOUT');
  await pending;
  assert.equal(requestSignal.aborted, true);
});

test('the Worker deadline includes reading its body and ignores a late successful blob', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  let resolveBody, bodyStarted, requestSignal;
  let compatibilityCalls = 0, objectUrls = 0;
  const openedBody = new Promise((resolve) => { bodyStarted = resolve; });
  const pending = createViewerWorkerUrl({
    workerPath: '/worker.mjs',
    fetchImpl(_url, { signal }) {
      requestSignal = signal;
      return {
        ok: true,
        blob() {
          bodyStarted();
          return new Promise((resolve) => { resolveBody = resolve; });
        },
      };
    },
    onCompatibility: () => { compatibilityCalls++; },
    createObjectUrl: () => { objectUrls++; },
  });
  const rejected = assert.rejects(pending, { code: 'VIEWER_WORKER_TIMEOUT' });
  await openedBody;
  t.mock.timers.tick(30_000);
  await rejected;
  assert.equal(requestSignal.aborted, true);
  resolveBody(new Blob(['export const ready = true;']));
  for (let index = 0; index < 8; index++) await Promise.resolve();
  assert.equal(compatibilityCalls, 0);
  assert.equal(objectUrls, 0);
});

test('viewer unmount cancels Worker preload even if a late response ignores the fetch signal', async () => {
  const controller = new AbortController();
  const abortReason = new DOMException('Viewer disposed', 'AbortError');
  let requested, resolveResponse, requestSignal;
  let cancelled = 0;
  const openedRequest = new Promise((resolve) => { requested = resolve; });
  const pending = createViewerWorkerUrl({
    workerPath: '/worker.mjs',
    signal: controller.signal,
    fetchImpl(_url, { signal }) {
      requestSignal = signal;
      requested();
      return new Promise((resolve) => { resolveResponse = resolve; });
    },
    onCompatibility: () => assert.fail('no compatibility side effect after unmount'),
    createObjectUrl: () => assert.fail('no Worker URL after unmount'),
  });
  const rejected = assert.rejects(pending, (error) => error === abortReason);
  await openedRequest;
  controller.abort(abortReason);
  await rejected;
  assert.equal(requestSignal.aborted, true);
  resolveResponse(new Response(new ReadableStream({ cancel() { cancelled++; } })));
  for (let index = 0; index < 8; index++) await Promise.resolve();
  assert.equal(cancelled, 1);
});

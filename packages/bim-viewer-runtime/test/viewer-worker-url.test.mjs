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
  assert.deepEqual(calls, [[
    '/bim-viewer/fragments-worker.mjs',
    { cache: 'no-store', credentials: 'omit' },
  ]]);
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

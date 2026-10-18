import assert from 'node:assert/strict';
import test from 'node:test';

import { readViewerResponseBuffer } from '../src/viewer-response-stream.mjs';

test('reads a geometry response in chunks and reports exact byte progress', async () => {
  const progress = [];
  const response = new Response(new Blob([
    new Uint8Array([1, 2]),
    new Uint8Array([3, 4, 5]),
  ]), {
    headers: { 'content-length': '5' },
  });

  const buffer = await readViewerResponseBuffer(response, {
    onProgress: (event) => progress.push(event),
  });

  assert.deepEqual([...new Uint8Array(buffer)], [1, 2, 3, 4, 5]);
  assert.deepEqual(progress.at(-1), {
    loadedBytes: 5,
    totalBytes: 5,
    progressBasisPoints: 10_000,
  });
  assert.ok(progress.length >= 1);
});

test('reports downloaded bytes without inventing a percentage when content length is absent', async () => {
  const progress = [];
  const response = {
    headers: new Headers(),
    body: new ReadableStream({
      start(controller) {
        controller.enqueue(new Uint8Array([7, 8, 9]));
        controller.close();
      },
    }),
  };

  await readViewerResponseBuffer(response, {
    onProgress: (event) => progress.push(event),
  });

  assert.deepEqual(progress.at(-1), {
    loadedBytes: 3,
    totalBytes: null,
    progressBasisPoints: null,
  });
});

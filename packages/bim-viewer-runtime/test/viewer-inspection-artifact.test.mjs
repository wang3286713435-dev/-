import test from 'node:test';
import assert from 'node:assert/strict';
import { readEmployeeSingleModelProperties, readInspectionArtifact } from '../src/viewer-inspection-artifact.mjs';

const employeeRequest = { surface: 'collaboration', allowedActions: ['VIEW_COMPONENT_PROPERTIES'],
  properties: '/opaque', propertiesSizeBytes: 3 };

test('lets an explicitly enabled single-model Collab property download finish at 138 seconds', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const fetchArtifact = async () => {
    let read = false;
    return { ok: true, body: { getReader: () => ({
      read() {
        if (read) return Promise.resolve({ done: true });
        read = true;
        return new Promise((resolve) => setTimeout(() => resolve({ done: false, value: new Uint8Array([1, 2, 3]) }), 138_000));
      },
      cancel() {}, releaseLock() {},
    }) } };
  };
  const pending = readEmployeeSingleModelProperties({ enabled: true, request: employeeRequest, fetchArtifact });
  const result = pending.then((buffer) => [...new Uint8Array(buffer)], (error) => error.message);
  await new Promise(setImmediate);
  t.mock.timers.tick(138_000);
  assert.deepEqual(await result, [1, 2, 3]);
});

test('denies the long property download outside the explicit authorized Collab single-model path', async () => {
  let calls = 0;
  const fetchArtifact = async () => { calls += 1; };
  const options = { enabled: true, request: employeeRequest, fetchArtifact };
  assert.equal(await readEmployeeSingleModelProperties({ ...options, enabled: 'true' }), null);
  assert.equal(await readEmployeeSingleModelProperties({ ...options, enabled: false }), null);
  for (const delta of [
    { surface: 'datahub' }, { surface: 'sample' }, { surface: 'share' }, { federation: {} }, { modelSources: [] },
    { allowedActions: ['VIEW_COMPONENT_LIST'] }, { allowedActions: 'VIEW_COMPONENT_PROPERTIES' }, { allowedActions: undefined },
  ]) assert.equal(await readEmployeeSingleModelProperties({ ...options, request: { ...employeeRequest, ...delta } }), null);
  assert.equal(calls, 0);
});

test('the fixed 180-second limit does not slide after progress or accept an override', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const never = new Promise(() => {});
  let signal;
  let readCalls = 0;
  let cancelled = false;
  const fetchArtifact = async (_url, options) => {
    signal = options.signal;
    return { ok: true, body: { getReader: () => ({
      read() {
        readCalls += 1;
        if (readCalls > 1) return never;
        return new Promise((resolve) => setTimeout(() => resolve({ done: false, value: new Uint8Array([1]) }), 138_000));
      },
      cancel() { cancelled = true; return never; }, releaseLock() {},
    }) } };
  };
  const pending = readEmployeeSingleModelProperties({ enabled: true, request: employeeRequest, fetchArtifact, timeoutMs: 1 });
  const result = pending.then(() => 'unexpected-success', (error) => error.message);
  await new Promise(setImmediate);
  t.mock.timers.tick(138_000);
  await new Promise(setImmediate);
  assert.equal(readCalls, 2);
  t.mock.timers.tick(41_999);
  assert.equal(signal.aborted, false);
  t.mock.timers.tick(1);
  assert.equal(await result, 'INSPECTION_READ_TIMEOUT');
  assert.equal(signal.aborted, true);
  assert.equal(cancelled, true);
});

test('aborting the captured model signal interrupts an already-started employee body read', async () => {
  const model = new AbortController();
  const never = new Promise(() => {});
  let cancelled = false;
  let transferSignal;
  let startedRead;
  const started = new Promise((resolve) => { startedRead = resolve; });
  const pending = readEmployeeSingleModelProperties({ enabled: true, request: employeeRequest, signal: model.signal,
    diagnoseBodyStream: true, fetchArtifact: async (_url, { signal }) => {
      transferSignal = signal;
      return { ok: true, body: { getReader: () => ({
        read() { startedRead(); return never; },
        cancel() { cancelled = true; return never; }, releaseLock() {},
      }) } };
    } });
  const result = assert.rejects(pending, { name: 'AbortError' });
  await started;
  model.abort();
  await result;
  assert.equal(transferSignal.aborted, true);
  assert.equal(cancelled, true);
});

test('ordinary inspection still defaults to 30 seconds and rejects caller budgets over 120 seconds', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  let transferSignal;
  const options = { allowed: true, url: '/opaque', expectedBytes: 3, fetchArtifact: async (_url, { signal }) => {
    transferSignal = signal;
    return new Promise(() => {});
  } };
  await assert.rejects(readInspectionArtifact({ ...options, timeoutMs: 120_001 }), { message: 'INSPECTION_DEADLINE_INVALID' });
  assert.equal(transferSignal, undefined);
  const result = assert.rejects(readInspectionArtifact(options), { message: 'INSPECTION_READ_TIMEOUT' });
  t.mock.timers.tick(29_999);
  assert.equal(transferSignal.aborted, false);
  t.mock.timers.tick(1);
  await result;
  assert.equal(transferSignal.aborted, true);
});

test('requires explicit permission and catalog size before fetching inspection data', async () => {
  let calls = 0;
  const fetchArtifact = async () => { calls += 1; throw new Error('must not fetch'); };
  assert.equal(await readInspectionArtifact({ allowed: false, url: '/opaque', expectedBytes: 2, fetchArtifact }), null);
  await assert.rejects(() => readInspectionArtifact({ allowed: true, url: '/opaque', fetchArtifact }), /INSPECTION_SIZE_INVALID/);
  assert.equal(calls, 0);
});

test('does not allocate an unbounded fallback body when streaming is unavailable', async () => {
  let allocated = false;
  await assert.rejects(() => readInspectionArtifact({ allowed: true, url: '/opaque', expectedBytes: 3,
    fetchArtifact: async () => ({ ok: true, headers: new Headers(),
      arrayBuffer: async () => { allocated = true; return new ArrayBuffer(3); } }) }), /INSPECTION_STREAM_UNAVAILABLE/);
  assert.equal(allocated, false);
});

test('returns exact authorized bytes and rejects truncated data', async () => {
  const options = { allowed: true, url: '/opaque', expectedBytes: 3 };
  const result = await readInspectionArtifact({ ...options,
    fetchArtifact: async () => new Response(new Uint8Array([1, 2, 3])) });
  assert.deepEqual([...new Uint8Array(result)], [1, 2, 3]);
  await assert.rejects(() => readInspectionArtifact({ ...options,
    fetchArtifact: async () => new Response(new Uint8Array([1, 2])) }), /INSPECTION_SIZE_MISMATCH/);
});

test('compressed transport length does not replace the authorized decoded byte count', async () => {
  // Fetch exposes decoded bytes while HTTP Content-Length describes gzip bytes.
  const options = { allowed: true, url: '/opaque', expectedBytes: 3 };
  const result = await readInspectionArtifact({ ...options, fetchArtifact: async () => new Response(new Uint8Array([1, 2, 3]),
    { headers: { 'content-encoding': 'gzip', 'content-length': '23' } }) });
  assert.deepEqual([...new Uint8Array(result)], [1, 2, 3]);
  await assert.rejects(() => readInspectionArtifact({ ...options, fetchArtifact: async () => new Response(new Uint8Array([1, 2]),
    { headers: { 'content-encoding': 'gzip', 'content-length': '22' } }) }), /INSPECTION_SIZE_MISMATCH/);
});

test('caps streamed bytes at the catalog size and cancels on mismatch', async () => {
  let cancelled = false;
  const response = { ok: true, headers: new Headers(), body: { getReader: () => ({
    read: async () => ({ done: false, value: new Uint8Array(4) }),
    cancel: async () => { cancelled = true; }, releaseLock() {},
  }) } };
  await assert.rejects(() => readInspectionArtifact({ allowed: true, url: '/opaque', expectedBytes: 3,
    fetchArtifact: async () => response }), /INSPECTION_SIZE_MISMATCH/);
  assert.equal(cancelled, true);
});

test('opts in to a safe classification for an interrupted response body', async () => {
  const originalError = new TypeError('internal transport detail');
  const fetchArtifact = async () => {
    let started = false;
    return new Response(new ReadableStream({
      pull(stream) {
        if (!started) {
          started = true;
          stream.enqueue(new Uint8Array([1]));
          return;
        }
        stream.error(originalError);
      },
    }));
  };
  const options = { allowed: true, url: '/opaque', expectedBytes: 3, fetchArtifact };
  await assert.rejects(() => readInspectionArtifact(options), (error) => error === originalError);
  await assert.rejects(() => readInspectionArtifact({ ...options, diagnoseBodyStream: true }), (error) => {
    assert.equal(error.message, 'INSPECTION_BODY_STREAM_INTERRUPTED');
    assert.equal(error.cause, undefined);
    return true;
  });
});

test('keeps response-body cancellation distinct from an interruption when opted in', async () => {
  const aborted = new DOMException('cancelled read', 'AbortError');
  const response = new Response(new ReadableStream({ start(stream) { stream.error(aborted); } }));
  await assert.rejects(() => readInspectionArtifact({ allowed: true, url: '/opaque', expectedBytes: 3,
    diagnoseBodyStream: true, fetchArtifact: async () => response }), (error) => error === aborted);
});

test('keeps the total deadline when aborting an opted-in body causes it to reject', async () => {
  let readStarted = false;
  await assert.rejects(() => readInspectionArtifact({ allowed: true, url: '/opaque', expectedBytes: 3,
    diagnoseBodyStream: true, timeoutMs: 5,
    fetchArtifact: async (_url, { signal }) => ({ ok: true, body: { getReader: () => ({
      read() {
        readStarted = true;
        return new Promise((_resolve, reject) => {
          signal.addEventListener('abort', () => reject(new TypeError('aborted stream')), { once: true });
        });
      },
      cancel() {}, releaseLock() {},
    }) } }),
  }), { message: 'INSPECTION_READ_TIMEOUT' });
  assert.equal(readStarted, true);
});

test('a total deadline aborts stalled fetches and streams without awaiting a stalled cancellation', async () => {
  for (const phase of ['fetch', 'stream']) {
    let signal;
    let cancelled = false;
    const pending = new Promise(() => {});
    const request = readInspectionArtifact({ allowed: true, url: '/opaque', expectedBytes: 3,
      timeoutMs: 5,
      fetchArtifact: async (_url, options) => {
        signal = options?.signal;
        if (phase === 'fetch') return pending;
        return { ok: true, headers: new Headers(), body: { getReader: () => ({
          read: () => pending, cancel: () => { cancelled = true; return pending; }, releaseLock() {},
        }) } };
      } });
    const outcome = await Promise.race([
      request.then(() => 'unexpected-success', (error) => error.message),
      new Promise((resolve) => setTimeout(() => resolve('still-pending'), 30)),
    ]);
    assert.equal(outcome, 'INSPECTION_READ_TIMEOUT', phase);
    assert.equal(signal?.aborted, true, phase);
    if (phase === 'stream') assert.equal(cancelled, true);
  }
});

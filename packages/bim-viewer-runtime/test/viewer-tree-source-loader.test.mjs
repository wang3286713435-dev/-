import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { createViewerTreeSourceLoader } from '../src/viewer-tree-source-loader.mjs';

function jsonResponse(value) {
  return new Response(JSON.stringify(value), { status: 200, headers: { 'content-type': 'application/json' } });
}

test('bound tree sources reject same-length altered JSON before exposing parsed records', async () => {
  const digest = (value) => createHash('sha256').update(JSON.stringify(value)).digest('hex');
  const loader = createViewerTreeSourceLoader({ fetchArtifact: async (url) =>
    jsonResponse(url === '/component' ? { value: 'b' } : { relation: true }) });
  assert.deepEqual(await loader.load({ componentIndex: '/component', relations: '/relations',
    expectedSha256s: { componentIndex: digest({ value: 'a' }), relations: digest({ relation: true }) } }), {
    componentIndex: null, relations: { relation: true }, errors: ['COMPONENT_INDEX_CHECKSUM_MISMATCH'],
  });
  loader.dispose();
});

test('tree digests bind original JSON bytes rather than reserialized values and protect relations independently', async () => {
  const index = ' { "valid" : true } \n';
  const relations = '{"relation":"a"}';
  const digest = (bytes) => createHash('sha256').update(bytes).digest('hex');
  let tamperRelations = false;
  const loader = createViewerTreeSourceLoader({ fetchArtifact: async (url) => new Response(url === '/component'
    ? index : tamperRelations ? '{"relation":"b"}' : relations) });
  const request = { componentIndex: '/component', relations: '/relations',
    expectedSha256s: { componentIndex: digest(index), relations: digest(relations) } };
  assert.deepEqual(await loader.load(request), { componentIndex: { valid: true }, relations: { relation: 'a' }, errors: [] });
  tamperRelations = true;
  assert.deepEqual(await loader.load(request), { componentIndex: { valid: true }, relations: null,
    errors: ['RELATIONS_CHECKSUM_MISMATCH'] });
  loader.dispose();
});

test('explicit missing or malformed tree digest fails before any request and diagnostics never echo it', async () => {
  let requests = 0;
  const loader = createViewerTreeSourceLoader({ fetchArtifact: async () => { requests++; return jsonResponse({}); } });
  for (const expectedSha256s of [{}, { componentIndex: null, relations: 'private-invalid-digest' },
    { componentIndex: 'a'.repeat(63), relations: 0 }]) {
    const result = await loader.load({ componentIndex: '/component', relations: '/relations', expectedSha256s });
    assert.deepEqual(result, { componentIndex: null, relations: null,
      errors: ['COMPONENT_INDEX_CHECKSUM_INVALID', 'RELATIONS_CHECKSUM_INVALID'] });
    assert.equal(JSON.stringify(result).includes('private'), false);
  }
  assert.equal(requests, 0);
  loader.dispose();
});

test('bound tree cancellation settles without exposing late or partially verified records', async () => {
  const signals = [];
  const loader = createViewerTreeSourceLoader({ fetchArtifact: async (_, { signal }) => {
    signals.push(signal); return new Response(new ReadableStream());
  } });
  const pending = loader.load({ componentIndex: '/component', relations: '/relations',
    expectedSha256s: { componentIndex: 'a'.repeat(64), relations: 'b'.repeat(64) } });
  loader.cancel();
  assert.equal(await pending, null);
  assert.ok(signals.every((signal) => signal.aborted));
  loader.dispose();
});

test('loads the two controlled JSON sources and supplies AbortSignals without raw response fallbacks', async () => {
  const signals = [];
  const loader = createViewerTreeSourceLoader({ fetchArtifact: async (url, { signal }) => {
    signals.push(signal);
    return jsonResponse({ source: url === '/component' ? 'index' : 'relations' });
  } });
  assert.deepEqual(await loader.load({ componentIndex: '/component', relations: '/relations' }), {
    componentIndex: { source: 'index' }, relations: { source: 'relations' }, errors: [],
  });
  assert.equal(signals.length, 2);
  assert.ok(signals.every((signal) => signal instanceof AbortSignal));
  loader.dispose();
});

test('HTTP and parse failures are source-specific and retryable without discarding the other valid source', async () => {
  let mode = 'http';
  const loader = createViewerTreeSourceLoader({ fetchArtifact: async (url) => {
    if (mode === 'http' && url === '/component') return new Response('private server text', { status: 403 });
    if (mode === 'parse' && url === '/relations') return new Response('{ invalid private source');
    return jsonResponse({ valid: true });
  } });
  assert.deepEqual(await loader.load({ componentIndex: '/component', relations: '/relations' }), {
    componentIndex: null, relations: { valid: true }, errors: ['COMPONENT_INDEX_HTTP_403'],
  });
  mode = 'parse';
  const parse = await loader.load({ componentIndex: '/component', relations: '/relations' });
  assert.deepEqual(parse.componentIndex, { valid: true }); assert.equal(parse.relations, null);
  assert.deepEqual(parse.errors, ['RELATIONS_PARSE_FAILED']);
  assert.equal(JSON.stringify(parse).includes('private'), false);
  mode = 'good';
  assert.deepEqual((await loader.load({ componentIndex: '/component', relations: '/relations' })).errors, []);
  loader.dispose();
});

test('an opted-in HTTP 200 body interrupted after its first chunk is never accepted as a complete tree', async () => {
  let chunksDelivered = 0;
  const loader = createViewerTreeSourceLoader({ fetchArtifact: async (url) => {
    if (url === '/component') return jsonResponse({ valid: true });
    const body = new ReadableStream({
      pull(controller) {
        if (chunksDelivered === 1) {
          controller.error(new Error('private response text'));
          return;
        }
        controller.enqueue(new TextEncoder().encode('{"aCompleteLookingValue":true}'));
        chunksDelivered++;
      },
    });
    return new Response(body, { status: 200 });
  } });
  const request = { componentIndex: '/component', relations: '/relations' };
  const result = await loader.load({ ...request, diagnoseBodyStream: true });
  assert.equal(chunksDelivered, 1);
  assert.deepEqual(result, {
    componentIndex: { valid: true }, relations: null, errors: ['RELATIONS_BODY_STREAM_INTERRUPTED'],
  });
  chunksDelivered = 0;
  assert.deepEqual(await loader.load(request), {
    componentIndex: { valid: true }, relations: null, errors: ['RELATIONS_FETCH_FAILED'],
  });
  assert.equal(chunksDelivered, 1);
  loader.dispose();
});

test('an opted-in read aborted by its own deadline reports timeout, even if the body rejects on abort', async () => {
  let bodyWasRead = false;
  let relationSignal;
  const loader = createViewerTreeSourceLoader({ timeoutMs: 5, fetchArtifact: async (url, { signal }) => {
    if (url === '/component') return jsonResponse({ valid: true });
    relationSignal = signal;
    return new Response(new ReadableStream({
      start(controller) {
        controller.enqueue(new TextEncoder().encode('{"aCompleteLookingValue":true}'));
        signal.addEventListener('abort', () => controller.error(new Error('private transport error')), { once: true });
      },
      pull() {
        bodyWasRead = true;
        return new Promise(() => {});
      },
    }));
  } });
  const load = loader.load({ componentIndex: '/component', relations: '/relations', diagnoseBodyStream: true });
  assert.deepEqual(await load, {
    componentIndex: { valid: true }, relations: null, errors: ['RELATIONS_TIMEOUT'],
  });
  assert.ok(bodyWasRead);
  assert.ok(relationSignal.aborted);
  loader.dispose();
});

test('only an opted-in relations stream can finish past 30 seconds', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const encoder = new TextEncoder();
  const sources = new Map();
  const loader = createViewerTreeSourceLoader({ fetchArtifact: async (url, { signal }) =>
    new Response(new ReadableStream({ start(controller) { sources.set(url, { signal, controller }); } })) });
  t.after(() => loader.dispose());

  const pending = loader.load({ componentIndex: '/component', relations: '/relations', diagnoseBodyStream: true });
  const component = sources.get('/component');
  const relations = sources.get('/relations');
  component.controller.enqueue(encoder.encode('{"valid":'));
  relations.controller.enqueue(encoder.encode('{"valid":'));
  for (const chunk of [' ', ' ', ' ', ' ', ' ']) {
    t.mock.timers.tick(7_000);
    assert.equal(relations.signal.aborted, false);
    relations.controller.enqueue(encoder.encode(chunk));
    await new Promise((resolve) => setImmediate(resolve));
  }

  t.mock.timers.tick(2_000);
  assert.equal(component.signal.aborted, true);
  assert.equal(relations.signal.aborted, false);
  relations.controller.enqueue(encoder.encode('true}'));
  relations.controller.close();
  assert.deepEqual(await pending, {
    componentIndex: null, relations: { valid: true }, errors: ['COMPONENT_INDEX_TIMEOUT'],
  });
});

test('relations timeout stays total and capped even when another chunk arrives', async (t) => {
  for (const { name, diagnoseBodyStream, timeoutMs, deadline } of [
    { name: 'unopted', diagnoseBodyStream: false, deadline: 15_000 },
    { name: 'employee default', diagnoseBodyStream: true, deadline: 45_000 },
    { name: 'employee cap', diagnoseBodyStream: true, timeoutMs: 25_000, deadline: 45_000 },
  ]) await t.test(name, async (subtest) => {
    subtest.mock.timers.enable({ apis: ['setTimeout'] });
    const encoder = new TextEncoder();
    let relationSignal, relationBody;
    const loader = createViewerTreeSourceLoader({ timeoutMs, fetchArtifact: async (url, { signal }) => {
      if (url === '/component') return jsonResponse({ valid: true });
      relationSignal = signal;
      return new Response(new ReadableStream({ start(controller) { relationBody = controller; } }));
    } });
    subtest.after(() => loader.dispose());
    const pending = loader.load({ componentIndex: '/component', relations: '/relations', diagnoseBodyStream });
    relationBody.enqueue(encoder.encode('{"aCompleteLookingValue":true}'));
    await new Promise((resolve) => setImmediate(resolve));

    subtest.mock.timers.tick(deadline - 1);
    assert.equal(relationSignal.aborted, false);
    relationBody.enqueue(encoder.encode(' '));
    await new Promise((resolve) => setImmediate(resolve));

    subtest.mock.timers.tick(1);
    assert.equal(relationSignal.aborted, true);
    assert.deepEqual(await pending, {
      componentIndex: { valid: true }, relations: null, errors: ['RELATIONS_TIMEOUT'],
    });
  });
});

test('declared or streamed oversized sources and missing streams fail within independent byte budgets', async () => {
  let mode = 'stream'; let cancelled = 0, unboundedFallbacks = 0;
  const loader = createViewerTreeSourceLoader({ maxComponentIndexBytes: 8, maxRelationsBytes: 16,
    fetchArtifact: async (url) => {
      if (url === '/relations') return jsonResponse({});
      if (mode === 'missing') return { ok: true, body: null,
        json() { unboundedFallbacks++; }, arrayBuffer() { unboundedFallbacks++; } };
      const body = new ReadableStream({ start(controller) { controller.enqueue(new TextEncoder().encode('"123456789"')); controller.close(); },
        cancel() { cancelled++; } });
      return new Response(body, { headers: mode === 'header' ? { 'content-length': '1000' } : {} });
    } });
  assert.deepEqual((await loader.load({ componentIndex: '/component', relations: '/relations' })).errors,
    ['COMPONENT_INDEX_BUDGET_EXCEEDED']);
  mode = 'header';
  assert.deepEqual((await loader.load({ componentIndex: '/component', relations: '/relations' })).errors,
    ['COMPONENT_INDEX_BUDGET_EXCEEDED']);
  assert.ok(cancelled > 0);
  mode = 'missing';
  assert.deepEqual((await loader.load({ componentIndex: '/component', relations: '/relations' })).errors,
    ['COMPONENT_INDEX_STREAM_UNAVAILABLE']);
  assert.equal(unboundedFallbacks, 0);
  loader.dispose();
});

test('independent deadlines abort a hanging fetch or stream while retaining the other source', async () => {
  for (const mode of ['fetch', 'stream']) {
    let sourceSignal;
    const loader = createViewerTreeSourceLoader({ timeoutMs: 5, fetchArtifact: async (url, { signal }) => {
      if (url === '/relations') return jsonResponse({ valid: true });
      sourceSignal = signal;
      return mode === 'fetch' ? new Promise(() => {}) : new Response(new ReadableStream());
    } });
    const pending = loader.load({ componentIndex: '/component', relations: '/relations' });
    let fallbackTimer;
    const result = await Promise.race([pending, new Promise((resolve) => {
      fallbackTimer = setTimeout(() => resolve('deadline-not-implemented'), 80);
    })]);
    clearTimeout(fallbackTimer);
    assert.notEqual(result, 'deadline-not-implemented');
    assert.deepEqual(result, { componentIndex: null, relations: { valid: true }, errors: ['COMPONENT_INDEX_TIMEOUT'] });
    assert.equal(sourceSignal.aborted, true);
    loader.dispose();
  }
});

test('a newer load immediately cancels obsolete work and late old responses cannot replace current tree data', async () => {
  const oldSignals = [], lateReplies = [];
  let cancelledLateBodies = 0;
  const loader = createViewerTreeSourceLoader({ fetchArtifact: async (url, { signal }) => {
    if (url.startsWith('/old')) { oldSignals.push(signal); return new Promise((resolve) => lateReplies.push(resolve)); }
    return jsonResponse({ current: true });
  } });
  const old = loader.load({ componentIndex: '/old-index', relations: '/old-relations' });
  const current = loader.load({ componentIndex: '/new-index', relations: '/new-relations' });
  let fallbackTimer;
  const obsoleteResult = await Promise.race([old, new Promise((resolve) => { fallbackTimer = setTimeout(() => resolve('not-cancelled'), 80); })]);
  clearTimeout(fallbackTimer);
  assert.equal(obsoleteResult, null);
  assert.ok(oldSignals.every((signal) => signal.aborted));
  assert.deepEqual(await current, { componentIndex: { current: true }, relations: { current: true }, errors: [] });
  for (const resolve of lateReplies) resolve(new Response(new ReadableStream({ cancel() { cancelledLateBodies++; } })));
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(cancelledLateBodies, 2);
  loader.dispose();
});

test('fetch exceptions never leak private text or arbitrary error codes into diagnostics', async () => {
  const loader = createViewerTreeSourceLoader({ fetchArtifact: async () => {
    throw Object.assign(new Error('private object key and session'), { treeSourceCode: '/private/source/session' });
  } });
  const result = await loader.load({ componentIndex: '/private-one', relations: '/private-two' });
  assert.deepEqual(result.errors, ['COMPONENT_INDEX_FETCH_FAILED', 'RELATIONS_FETCH_FAILED']);
  assert.equal(JSON.stringify(result).includes('private'), false);
  loader.dispose();
});

test('invalid deadlines and byte limits cannot remove the loader bounds', () => {
  const valid = { fetchArtifact: async () => jsonResponse({}) };
  for (const patch of [{ timeoutMs: 0 }, { timeoutMs: NaN }, { timeoutMs: Infinity },
    { maxComponentIndexBytes: 0 }, { maxRelationsBytes: Infinity }, { maxRelationsBytes: 1.5 },
    { fetchArtifact: null }]) {
    assert.throws(() => createViewerTreeSourceLoader({ ...valid, ...patch }), TypeError);
  }
});

test('missing artifact URLs are diagnosed without sending a request to an unintended fallback path', async () => {
  let requests = 0;
  const loader = createViewerTreeSourceLoader({ fetchArtifact: async () => { requests++; return jsonResponse({}); } });
  assert.deepEqual(await loader.load({ componentIndex: null, relations: undefined }), {
    componentIndex: null, relations: null, errors: ['COMPONENT_INDEX_UNAVAILABLE', 'RELATIONS_UNAVAILABLE'],
  });
  assert.equal(requests, 0);
  loader.dispose();
});

test('explicit cancel or dispose immediately settles obsolete loads as null and disposal is terminal', async () => {
  for (const method of ['cancel', 'dispose']) {
    const signals = []; let requests = 0;
    const loader = createViewerTreeSourceLoader({ fetchArtifact: async (_, { signal }) => {
      requests++; signals.push(signal); return new Promise(() => {});
    } });
    const pending = loader.load({ componentIndex: '/index', relations: '/relations' });
    loader[method]();
    assert.equal(await pending, null);
    assert.ok(signals.every((signal) => signal.aborted));
    loader.dispose(); loader.dispose();
    assert.equal(await loader.load({ componentIndex: '/new-index', relations: '/new-relations' }), null);
    assert.equal(requests, 2);
  }
});

test('tree source loader caches SHA-verified component-index and relations JSONs across loads', async () => {
  const { createVerifiedGeometryCache } = await import('../src/viewer-geometry-cache.mjs');
  const rows = new Map();
  const store = {
    async get(k) { return rows.get(k); },
    async put(v) { rows.set(v.key, v); },
    async delete(k) { rows.delete(k); },
    async list() { return [...rows.values()]; },
    close() {},
  };
  const cache = createVerifiedGeometryCache({ store, now: () => 1000, expiresAt: 10_000 });
  const indexRaw = JSON.stringify({ schemaVersion: 'bim-lw-component-index/1', components: [{ localId: 1 }] });
  const relationsRaw = JSON.stringify({ schemaVersion: 'bim-lw-relations/1', spatialTree: [] });
  const sha = (v) => createHash('sha256').update(v).digest('hex');
  let requests = 0;
  const loader = createViewerTreeSourceLoader({
    cache,
    fetchArtifact: async (url) => {
      requests++;
      return new Response(url === '/component' ? indexRaw : relationsRaw);
    },
  });
  const req = {
    componentIndex: '/component',
    relations: '/relations',
    expectedSha256s: { componentIndex: sha(indexRaw), relations: sha(relationsRaw) },
    expectedSizes: { componentIndex: Buffer.byteLength(indexRaw), relations: Buffer.byteLength(relationsRaw) },
  };
  const first = await loader.load(req);
  assert.deepEqual(first.errors, []);
  assert.equal(requests, 2);
  const second = await loader.load(req);
  assert.deepEqual(second, first);
  assert.equal(requests, 2);
  assert.equal(cache.getState().hits, 2);
  loader.dispose();
  cache.dispose();
});

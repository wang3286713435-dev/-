import test from 'node:test';
import assert from 'node:assert/strict';
import { createComponentPropertiesProtocol, createComponentPropertiesClient } from '../src/viewer-component-properties-worker.mjs';

const encode = (records) => new TextEncoder().encode(JSON.stringify({
  schemaVersion: 'bim-lw-properties/1', records,
})).buffer;

test('property worker returns only the selected semantic component and every matching geometry record', () => {
  const replies = [];
  const protocol = createComponentPropertiesProtocol({ postMessage: (reply) => replies.push(reply) });
  const buffer = encode([
    { localId: 1, sourceStableId: 'wall-a', attributes: { Name: '承重墙', Tag: 'W-01' }, propertySets: [] },
    { localId: 2, sourceStableId: 'wall-a', attributes: { Name: '承重墙' }, propertySets: [] },
    { localId: 3, sourceStableId: 'pipe-b', attributes: { Name: '其他构件秘密测试文本' }, propertySets: [] },
  ]);
  protocol.handleMessage({ type: 'INITIALIZE', generation: 7, buffer, expectedBytes: buffer.byteLength });
  assert.equal(replies[0].type, 'READY');
  protocol.handleMessage({ type: 'QUERY', modelGeneration: 7, generation: 10, requestId: 1, stableId: 'wall-a', localIds: [1, 2] });
  assert.equal(replies[1].type, 'DETAIL');
  assert.equal(replies[1].generation, 10);
  assert.equal(replies[1].detail.stableId, 'wall-a');
  assert.deepEqual(replies[1].detail.localIds, [1, 2]);
  assert.equal(replies[1].detail.name, '承重墙');
  assert.equal(replies[1].detail.identifiers.sourceCode, 'W-01');
  assert.equal(replies[1].detail.identifiers.workerComponentCode, null);
  assert.ok(!JSON.stringify(replies[1]).includes('其他构件秘密测试文本'));
});

test('dimensions preserve source values and explicit units without inheriting model units or interpreting HTML', () => {
  const replies = [];
  const protocol = createComponentPropertiesProtocol({ postMessage: (reply) => replies.push(reply) });
  const buffer = encode([{ localId: 1, sourceStableId: 'wall-a',
    attributes: { Name: '<img src=x onerror=alert(1)>', OverallWidth: 0 },
    propertySets: [{ name: '尺寸', properties: [
      { name: 'Height', value: 2400, attributes: { Unit: 'mm' } },
      { name: 'Length', value: 8, attributes: {} },
      { name: 'Area', value: 20, attributes: {} },
    ] }],
  }]);
  protocol.handleMessage({ type: 'INITIALIZE', generation: 1, buffer, expectedBytes: buffer.byteLength });
  protocol.handleMessage({ type: 'QUERY', modelGeneration: 1, generation: 1, requestId: 1, stableId: 'wall-a' });
  const detail = replies[1].detail;
  assert.equal(detail.name, '<img src=x onerror=alert(1)>');
  assert.deepEqual(detail.dimensions.map(({ name, value, unit }) => ({ name, value, unit })), [
    { name: 'OverallWidth', value: '0', unit: null },
    { name: 'Height', value: '2400', unit: 'mm' },
    { name: 'Length', value: '8', unit: null },
  ]);
  assert.equal(detail.groups[1].items[2].unit, null);
  assert.equal(detail.identifiers.filePlatformCode, null);
});

test('worker fails closed on byte/schema mismatches, stale generations and released indexes without leaking payload text', () => {
  const replies = [];
  const protocol = createComponentPropertiesProtocol({ postMessage: (reply) => replies.push(reply) });
  const buffer = encode([{ localId: 1, sourceStableId: 'wall-a', attributes: { Name: 'private-source' }, propertySets: [] }]);
  protocol.handleMessage({ type: 'INITIALIZE', generation: 1, buffer, expectedBytes: buffer.byteLength + 1 });
  assert.equal(replies.at(-1).code, 'PROPERTIES_SIZE_MISMATCH');
  const wrong = new TextEncoder().encode('{"schemaVersion":"foreign","records":[]}').buffer;
  protocol.handleMessage({ type: 'INITIALIZE', generation: 2, buffer: wrong, expectedBytes: wrong.byteLength });
  assert.equal(replies.at(-1).code, 'PROPERTIES_SCHEMA_INVALID');
  protocol.handleMessage({ type: 'INITIALIZE', generation: 3, buffer, expectedBytes: buffer.byteLength });
  protocol.handleMessage({ type: 'QUERY', modelGeneration: 2, generation: 10, requestId: 1, stableId: 'wall-a' });
  assert.equal(replies.at(-1).code, 'PROPERTIES_MODEL_STALE');
  protocol.handleMessage({ type: 'QUERY', modelGeneration: 3, generation: 10, requestId: 2, stableId: 'wall-a' });
  const count = replies.length;
  protocol.handleMessage({ type: 'QUERY', modelGeneration: 3, generation: 9, requestId: 3, stableId: 'wall-a' });
  assert.equal(replies.length, count);
  protocol.handleMessage({ type: 'RELEASE', generation: 3 });
  assert.equal(replies.at(-1).type, 'RELEASED');
  protocol.handleMessage({ type: 'QUERY', modelGeneration: 3, generation: 11, requestId: 4, stableId: 'wall-a' });
  assert.equal(replies.at(-1).code, 'PROPERTIES_NOT_READY');
  assert.ok(replies.filter((reply) => reply.type === 'ERROR').every((reply) => !JSON.stringify(reply).includes('private-source')));
});

class FakeWorker {
  messages = [];
  listeners = new Map();
  terminated = false;
  postMessage(message, transfer) { this.messages.push({ message, transfer }); }
  addEventListener(type, listener) { this.listeners.set(type, listener); }
  removeEventListener(type, listener) { if (this.listeners.get(type) === listener) this.listeners.delete(type); }
  emit(data) { this.listeners.get('message')?.({ data }); }
  terminate() { this.terminated = true; }
}

test('client transfers the buffer once and ignores late detail responses after a newer selection', async () => {
  const worker = new FakeWorker();
  const client = createComponentPropertiesClient({ worker });
  const buffer = encode([]);
  const loading = client.initialize(buffer, { expectedBytes: buffer.byteLength, generation: 3 });
  assert.equal(worker.messages[0].transfer[0], buffer);
  worker.emit({ type: 'READY', generation: 3, recordCount: 0 });
  await loading;
  const first = client.query('a', { generation: 10, localIds: [1] });
  const firstRequest = worker.messages.at(-1).message;
  const second = client.query('b', { generation: 11, localIds: [2] });
  const secondRequest = worker.messages.at(-1).message;
  assert.equal(await first, null);
  worker.emit({ type: 'DETAIL', modelGeneration: 3, generation: 10, requestId: firstRequest.requestId, detail: { stableId: 'a' } });
  worker.emit({ type: 'DETAIL', modelGeneration: 3, generation: 11, requestId: secondRequest.requestId, detail: { stableId: 'b' } });
  assert.equal((await second).detail.stableId, 'b');
  client.dispose();
  assert.equal(worker.terminated, true);
  assert.equal(worker.listeners.size, 0);
});

test('client sanitizes protocol and Worker failures and release settles requests without terminating model viewing', async () => {
  const worker = new FakeWorker();
  const client = createComponentPropertiesClient({ worker });
  let initializationError;
  const buffer = encode([]);
  client.initialize(buffer, { expectedBytes: buffer.byteLength, generation: 1 })
    .catch((error) => { initializationError = error; });
  worker.emit({ type: 'ERROR', generation: 1, modelGeneration: 1, code: 'PROPERTIES_PARSE_FAILED', message: 'private payload' });
  await Promise.resolve();
  assert.equal(initializationError?.code, 'PROPERTIES_PARSE_FAILED');
  assert.ok(!initializationError.message.includes('private payload'));
  const loading = client.initialize(buffer, { expectedBytes: buffer.byteLength, generation: 2 });
  worker.emit({ type: 'READY', generation: 2, recordCount: 0 });
  await loading;
  const pending = client.query('a', { generation: 1 });
  client.release();
  assert.equal(await pending, null);
  assert.equal(worker.terminated, false);
  const another = client.initialize(buffer, { expectedBytes: buffer.byteLength, generation: 3 });
  const failure = assert.rejects(another, { code: 'PROPERTIES_WORKER_FAILED' });
  worker.listeners.get('error')?.({ message: 'private file and payload' });
  await failure;
  client.dispose();
});

test('single-component replies and package initialization have explicit byte and item budgets', () => {
  const replies = [];
  const protocol = createComponentPropertiesProtocol({ postMessage: (reply) => replies.push(reply), maxBytes: 2_000_000 });
  const tooLargeDetail = encode([{ localId: 1, sourceStableId: 'a', attributes: {},
    propertySets: [{ name: 'oversized', properties: Array.from({ length: 5001 }, (_, index) => ({ name: `P${index}`, value: index, attributes: {} })) }],
  }]);
  protocol.handleMessage({ type: 'INITIALIZE', generation: 1, expectedBytes: tooLargeDetail.byteLength, buffer: tooLargeDetail });
  protocol.handleMessage({ type: 'QUERY', generation: 1, modelGeneration: 1, requestId: 1, stableId: 'a' });
  assert.equal(replies.at(-1).type, 'ERROR');
  assert.equal(replies.at(-1).code, 'PROPERTIES_DETAIL_BUDGET_EXCEEDED');
  const small = createComponentPropertiesProtocol({ postMessage: (reply) => replies.push(reply), maxBytes: 8 });
  const buffer = encode([]);
  small.handleMessage({ type: 'INITIALIZE', generation: 2, expectedBytes: buffer.byteLength, buffer });
  assert.equal(replies.at(-1).code, 'PROPERTIES_BUDGET_EXCEEDED');
});

test('client bounds initialization and detail waiting time and can still release after timeout', async () => {
  const worker = new FakeWorker();
  const client = createComponentPropertiesClient({ worker, timeoutMs: 5 });
  const buffer = encode([]);
  await assert.rejects(client.initialize(buffer, { expectedBytes: buffer.byteLength, generation: 1 }),
    { code: 'PROPERTIES_TIMEOUT' });
  const initialization = client.initialize(buffer, { expectedBytes: buffer.byteLength, generation: 2 });
  worker.emit({ type: 'READY', generation: 2, recordCount: 0 });
  await initialization;
  await assert.rejects(client.query('a', { generation: 1 }), { code: 'PROPERTIES_TIMEOUT' });
  client.dispose();
});

test('semantic detail queries do not silently omit unknown geometry or pick one conflicting source name', () => {
  const replies = [];
  const protocol = createComponentPropertiesProtocol({ postMessage: (reply) => replies.push(reply) });
  const buffer = encode([
    { localId: 1, sourceStableId: 'wall-a', attributes: { Name: '名称 A' }, propertySets: [] },
    { localId: 2, sourceStableId: 'wall-a', attributes: { Name: '名称 B' }, propertySets: [] },
  ]);
  protocol.handleMessage({ type: 'INITIALIZE', generation: 1, buffer, expectedBytes: buffer.byteLength });
  protocol.handleMessage({ type: 'QUERY', modelGeneration: 1, generation: 1, requestId: 1, stableId: 'wall-a', localIds: [1, 999] });
  assert.equal(replies.at(-1).code, 'PROPERTIES_COMPONENT_MISMATCH');
  protocol.handleMessage({ type: 'QUERY', modelGeneration: 1, generation: 2, requestId: 2, stableId: 'wall-a', localIds: [1, 2] });
  assert.equal(replies.at(-1).detail.name, null);
  assert.deepEqual(replies.at(-1).detail.names, ['名称 A', '名称 B']);
  assert.ok(replies.at(-1).detail.diagnostics.includes('COMPONENT_NAME_CONFLICT'));
});

test('empty property groups cannot bypass the bounded detail reply budget', () => {
  const replies = [];
  const protocol = createComponentPropertiesProtocol({ postMessage: (reply) => replies.push(reply) });
  const buffer = encode([{ localId: 1, sourceStableId: 'a', attributes: {},
    propertySets: Array.from({ length: 5001 }, () => ({ name: '空属性集', properties: [] })),
  }]);
  protocol.handleMessage({ type: 'INITIALIZE', generation: 1, buffer, expectedBytes: buffer.byteLength });
  protocol.handleMessage({ type: 'QUERY', modelGeneration: 1, generation: 1, requestId: 1, stableId: 'a' });
  assert.equal(replies.at(-1).code, 'PROPERTIES_DETAIL_BUDGET_EXCEEDED');
});

test('querying after a READY worker fails explicitly instead of claiming that component properties are absent', async () => {
  const worker = new FakeWorker();
  const client = createComponentPropertiesClient({ worker });
  const buffer = encode([]);
  const initialization = client.initialize(buffer, { expectedBytes: buffer.byteLength, generation: 1 });
  worker.emit({ type: 'READY', generation: 1, recordCount: 0 });
  await initialization;
  worker.listeners.get('error')?.({ message: 'private input must not be exposed' });
  const messageCount = worker.messages.length;
  await assert.rejects(client.query('a', { generation: 1 }), { code: 'PROPERTIES_NOT_READY' });
  assert.equal(worker.messages.length, messageCount);
  client.dispose();
});

test('explicit cancellation and disposal still settle obsolete requests as null without leaking failures', async () => {
  const worker = new FakeWorker(); const client = createComponentPropertiesClient({ worker });
  const buffer = encode([]);
  const initialization = client.initialize(buffer, { expectedBytes: buffer.byteLength, generation: 1 });
  worker.emit({ type: 'READY', generation: 1 }); await initialization;
  const cancelled = client.query('a', { generation: 1 });
  const cancelledRequest = worker.messages.at(-1).message;
  client.cancel(); assert.equal(await cancelled, null);
  const obsolete = client.query('b', { generation: 2 });
  worker.emit({ type: 'DETAIL', modelGeneration: 1, generation: 1,
    requestId: cancelledRequest.requestId, detail: { stableId: 'a' } });
  client.dispose(); client.dispose();
  assert.equal(await obsolete, null);
  assert.equal(await client.query('c', { generation: 3 }), null);
  assert.equal(worker.terminated, true); assert.equal(worker.listeners.size, 0);
});

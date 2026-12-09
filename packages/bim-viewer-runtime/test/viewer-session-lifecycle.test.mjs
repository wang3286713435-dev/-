import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';

test('a connection resolved after disposal is closed without restoring the released session', async () => {
  const source = await readFile(new URL('../src/main.js', import.meta.url), 'utf8');
  const start = source.indexOf('async function viewerRequest()');
  const end = source.indexOf('  const request = viewerConnection.payload;', start);
  assert.ok(start >= 0 && end > start);
  let resolveConnection;
  const waiting = new Promise(resolve => { resolveConnection = resolve; });
  let receivedSignal, closed = 0;
  const controller = new AbortController();
  const context = vm.createContext({ isSample: false, viewerAbort: controller, viewerDisposed: false,
    viewerConnection: null, window: {}, DOMException, viewerParentOrigins: () => ['https://collab.zhuoyusmart.top'],
    receiveViewerConnection(options) { receivedSignal = options.signal; return waiting; } });
  vm.runInContext(`${source.slice(start, end)}\n return viewerConnection;\n}\n globalThis.request = viewerRequest;`, context);
  const pending = context.request();
  assert.equal(receivedSignal, controller.signal);
  context.viewerDisposed = true;
  controller.abort();
  resolveConnection({ close() { closed++; }, payload: { session: 'synthetic-expired-capability' } });
  await assert.rejects(pending, { name: 'AbortError' });
  assert.equal(closed, 1);
  assert.equal(context.viewerConnection, null);
});

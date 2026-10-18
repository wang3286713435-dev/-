import assert from 'node:assert/strict';
import test from 'node:test';

import {
  connectViewerFrame,
  receiveViewerBootstrap,
  receiveViewerConnection,
} from '../src/viewer-bootstrap-channel.mjs';

test('delivers the capability only through a transferred one-time channel', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const payload = bootstrap();
  const delivered = receiveViewerBootstrap({
    windowObject: viewer,
    allowedParentOrigins: [parent.origin],
    timeoutMs: 1_000,
  });

  const sent = connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload,
    createChannel: () => new MessageChannel(),
    timeoutMs: 1_000,
  });

  assert.deepEqual(await delivered, payload);
  await sent;
  assert.equal(viewer.publicMessages.some((message) =>
    JSON.stringify(message.data).includes(payload.session)
  ), false);
});

test('accepts backend-issued opaque model and revision handles', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const payload = {
    ...bootstrap(),
    modelId: `bmm_${'d'.repeat(64)}`,
    revisionId: `bmr_${'e'.repeat(64)}`,
  };
  const delivered = receiveViewerBootstrap({
    windowObject: viewer,
    allowedParentOrigins: [parent.origin],
    timeoutMs: 1_000,
  });

  const sent = connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload,
    timeoutMs: 1_000,
  });

  assert.deepEqual(await delivered, payload);
  await sent;
});

test('keeps the transferred channel for Viewer progress without using public messages', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const progress = [];
  const received = receiveViewerConnection({
    windowObject: viewer,
    allowedParentOrigins: [parent.origin],
    timeoutMs: 1_000,
  });

  const sent = connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload: bootstrap(),
    onProgress: (event) => progress.push(event),
    timeoutMs: 1_000,
  });
  const connection = await received;
  const parentConnection = await sent;
  connection.reportProgress({
    phase: 'DOWNLOADING_GEOMETRY',
    progressBasisPoints: 2_500,
    loadedBytes: 256,
    totalBytes: 1_024,
    progressUpdatedAt: '2026-08-20T10:02:00.000Z',
  });
  await new Promise((resolve) => setImmediate(resolve));

  assert.deepEqual(progress, [{
    phase: 'DOWNLOADING_GEOMETRY',
    progressBasisPoints: 2_500,
    loadedBytes: 256,
    totalBytes: 1_024,
    completedUnits: null,
    totalUnits: null,
    progressUpdatedAt: '2026-08-20T10:02:00.000Z',
  }]);
  assert.equal(viewer.publicMessages.some((message) =>
    message.data?.type === 'zhuoyu:bim-viewer:progress'
  ), false);
  parentConnection.close();
  connection.close();
});

test('ignores an unapproved parent origin and never acknowledges its capability', async () => {
  const attacker = fakeWindow('https://untrusted.example');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const received = receiveViewerBootstrap({
    windowObject: viewer,
    allowedParentOrigins: ['https://datahub.zhuoyusmart.top'],
    timeoutMs: 20,
  });

  const channel = new MessageChannel();
  viewer.dispatchFrom(attacker, {
    type: 'zhuoyu:bim-viewer:connect',
    protocolVersion: 1,
  }, [channel.port2]);
  channel.port1.postMessage({
    type: 'zhuoyu:bim-viewer:bootstrap',
    payload: bootstrap(),
  });

  await assert.rejects(received, /接收超时/);
  channel.port1.close();
});

test('does not transfer a capability after the Viewer navigates to another origin', async () => {
  const parent = fakeWindow('https://datahub.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const navigated = viewer.peer(parent);
  navigated.currentOrigin = 'https://untrusted.example';

  const connection = connectViewerFrame({
    targetWindow: navigated,
    targetOrigin: viewer.origin,
    payload: bootstrap(),
    timeoutMs: 20,
  });

  await assert.rejects(connection, /交接超时/);
  assert.equal(viewer.publicMessages.length, 0);
});

test('allows exact loopback HTTP origins only for isolated development', () => {
  const viewer = fakeWindow('http://127.0.0.1:15174');
  const connection = connectViewerFrame({
    targetWindow: viewer.peer(fakeWindow('http://127.0.0.1:15173')),
    targetOrigin: viewer.origin,
    payload: bootstrap(),
    timeoutMs: 5,
  });
  connection.catch(() => {});

  assert.throws(() => connectViewerFrame({
    targetWindow: viewer.peer(fakeWindow('http://192.168.1.8:15173')),
    targetOrigin: 'http://192.168.1.8:15174',
    payload: bootstrap(),
    timeoutMs: 5,
  }), /HTTPS origin/);
});

function bootstrap() {
  return {
    surface: 'collaboration',
    projectId: '505',
    modelId: '74',
    revisionId: '73341',
    session: 'bimsession_opaque',
    fragment: 'bimart_' + 'a'.repeat(64),
    componentIndex: 'bimart_' + 'b'.repeat(64),
    relations: 'bimart_' + 'c'.repeat(64),
  };
}

function fakeWindow(origin) {
  const listeners = new Set();
  return {
    origin,
    publicMessages: [],
    addEventListener(type, listener) {
      if (type === 'message') listeners.add(listener);
    },
    removeEventListener(type, listener) {
      if (type === 'message') listeners.delete(listener);
    },
    peer(source) {
      return {
        currentOrigin: origin,
        postMessage(data, targetOrigin, ports) {
          if (targetOrigin !== this.currentOrigin) return;
          this.publicMessages?.push?.({ data, origin: source.origin });
          const event = { data, origin: source.origin, ports: ports || [] };
          for (const listener of listeners) listener(event);
        },
        publicMessages: this.publicMessages,
      };
    },
    dispatchFrom(source, data, ports) {
      this.publicMessages.push({ data, origin: source.origin });
      for (const listener of listeners) {
        listener({ data, origin: source.origin, ports: ports || [] });
      }
    },
  };
}

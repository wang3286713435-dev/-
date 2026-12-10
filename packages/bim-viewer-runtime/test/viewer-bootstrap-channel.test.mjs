import assert from 'node:assert/strict';
import test from 'node:test';

import {
  connectViewerFrame,
  receiveViewerBootstrap,
  receiveViewerConnection,
} from '../src/viewer-bootstrap-channel.mjs';

test('aborting a waiting receiver removes its public listener and deadline before a parent can connect', async (t) => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  viewer.parent = parent;
  const controller = new AbortController();
  const timers = trackTimers(t);
  const received = receiveViewerConnection({ windowObject: viewer,
    allowedParentOrigins: [parent.origin], signal: controller.signal });
  const observed = received.catch(() => undefined);
  const channel = new MessageChannel();
  const replies = [];
  t.mock.method(channel.port2, 'postMessage', message => replies.push(message));
  try {
    controller.abort();
    assert.equal(viewer.messageListenerCount(), 0);
    assert.equal(timers.size, 0);
    await assert.rejects(received, { name: 'AbortError' });
    viewer.dispatchFrom(parent, { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 }, [channel.port2]);
    assert.deepEqual(replies, []);
  } finally {
    for (const timer of [...timers]) timer.callback();
    await observed;
    channel.port1.close(); channel.port2.close();
  }
});

test('receiver cancellation after CONNECT closes the owned private port and rejects late bootstrap', async (t) => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  viewer.parent = parent;
  const controller = new AbortController();
  const timers = trackTimers(t);
  const replies = [];
  let closed = 0;
  const port = { postMessage(message) { replies.push(message.type); }, start() {}, close() { closed++; } };
  const received = receiveViewerConnection({ windowObject: viewer,
    allowedParentOrigins: [parent.origin], signal: controller.signal });
  viewer.dispatchFrom(parent, { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 }, [port]);
  const lateMessage = port.onmessage;
  controller.abort();
  await assert.rejects(received, { name: 'AbortError' });
  lateMessage({ data: { type: 'zhuoyu:bim-viewer:bootstrap', payload: bootstrap() } });
  assert.deepEqual(replies, ['zhuoyu:bim-viewer:ready']);
  assert.equal(closed, 1);
  assert.equal(timers.size, 0);
  assert.equal(port.onmessage, null);
});

test('receiver cancellation after acceptance closes its progress port exactly once', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  viewer.parent = parent;
  const controller = new AbortController();
  const replies = [];
  let closed = 0;
  const port = { postMessage(message) { replies.push(message.type); }, start() {}, close() { closed++; } };
  const received = receiveViewerConnection({ windowObject: viewer,
    allowedParentOrigins: [parent.origin], signal: controller.signal });
  viewer.dispatchFrom(parent, { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 }, [port]);
  port.onmessage({ data: { type: 'zhuoyu:bim-viewer:bootstrap', payload: bootstrap() } });
  const connection = await received;
  controller.abort();
  connection.close();
  connection.reportProgress({ phase: 'READY', progressUpdatedAt: '2026-11-04T07:00:00.000Z' });
  assert.equal(closed, 1);
  assert.deepEqual(replies, ['zhuoyu:bim-viewer:ready', 'zhuoyu:bim-viewer:accepted']);
});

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

test('a same-origin sibling cannot claim READY, consume the listener or take over the capability', async (t) => {
  const legitimateParent = fakeWindow('https://collab.zhuoyusmart.top');
  const sibling = fakeWindow(legitimateParent.origin);
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  viewer.parent = legitimateParent;
  const timers = trackTimers(t);
  const attack = new MessageChannel();
  const acknowledgements = [];
  const post = attack.port2.postMessage.bind(attack.port2);
  t.mock.method(attack.port2, 'postMessage', (message) => {
    acknowledgements.push(message);
    return post(message);
  });
  let settled = false;
  const received = receiveViewerConnection({
    windowObject: viewer, allowedParentOrigins: [legitimateParent.origin],
  });
  received.then(() => { settled = true; }, () => { settled = true; });
  let receiver;
  try {
    viewer.dispatchFrom(sibling, { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 }, [attack.port2]);
    assert.deepEqual(acknowledgements, [], 'an unbound peer cannot receive READY');
    assert.equal(viewer.messageListenerCount(), 1, 'an unbound peer must not consume the parent listener');
    attack.port2.onmessage?.({ data: { type: 'zhuoyu:bim-viewer:bootstrap', payload: {
      ...bootstrap(), session: 'bimsession_sibling_owned',
    } } });
    await Promise.resolve();
    assert.equal(settled, false, 'an unbound peer cannot supply the capability');
    const sent = connectViewerFrame({
      targetWindow: viewer.peer(legitimateParent), targetOrigin: viewer.origin,
      payload: bootstrap(), createChannel: () => new MessageChannel(),
    });
    receiver = await received;
    await sent;
    assert.deepEqual(receiver.payload, bootstrap());
    assert.equal(viewer.messageListenerCount(), 0);
  } finally {
    for (const timer of [...timers]) timer.callback();
    await received.catch(() => undefined);
    receiver?.close();
    attack.port1.close();
    attack.port2.close();
  }
});

test('missing and null MessageEvent sources cannot consume the legitimate parent listener', async (t) => {
  const timers = trackTimers(t);
  for (const sourceFields of [{}, { source: undefined }, { source: null }]) {
    const parent = fakeWindow('https://collab.zhuoyusmart.top');
    const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
    viewer.parent = parent;
    const channel = new MessageChannel();
    const acknowledgements = [];
    const post = channel.port2.postMessage.bind(channel.port2);
    t.mock.method(channel.port2, 'postMessage', (message) => { acknowledgements.push(message); return post(message); });
    const received = receiveViewerConnection({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
    const observed = received.catch(() => undefined);
    let receiver;
    try {
      viewer.dispatchMessage({ data: { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 },
        origin: parent.origin, ports: [channel.port2], ...sourceFields });
      assert.deepEqual(acknowledgements, []);
      assert.equal(viewer.messageListenerCount(), 1);
      const sent = connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin,
        payload: bootstrap(), createChannel: () => new MessageChannel() });
      receiver = await received;
      await sent;
      assert.deepEqual(receiver.payload, bootstrap());
    } finally {
      for (const timer of [...timers]) timer.callback();
      await observed;
      receiver?.close();
      channel.port1.close(); channel.port2.close();
    }
  }
});

test('the embed-only receiver never trusts a missing parent or standalone self-parent', async (t) => {
  const timers = trackTimers(t);
  for (const parentCase of ['missing', 'null', 'self']) {
    const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
    viewer.parent = parentCase === 'self' ? viewer : parentCase === 'null' ? null : undefined;
    const channel = new MessageChannel();
    const acknowledgements = [];
    const post = channel.port2.postMessage.bind(channel.port2);
    t.mock.method(channel.port2, 'postMessage', (message) => { acknowledgements.push(message); return post(message); });
    const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [viewer.origin] });
    const observed = received.catch(() => undefined);
    try {
      viewer.dispatchMessage({ data: { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 },
        origin: viewer.origin, source: viewer.parent, ports: [channel.port2] });
      assert.deepEqual(acknowledgements, [], `cannot trust ${parentCase} parent`);
      assert.equal(viewer.messageListenerCount(), 1);
      [...timers][0].callback();
      await assert.rejects(received, /接收超时/);
      assert.equal(viewer.messageListenerCount(), 0);
    } finally {
      for (const timer of [...timers]) timer.callback();
      await observed;
      channel.port1.close(); channel.port2.close();
    }
  }
});

test('a legitimate parent binds once and later CONNECT replays cannot replace its capability', async (t) => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  viewer.parent = parent;
  const received = receiveViewerConnection({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  const sent = connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin,
    payload: bootstrap(), createChannel: () => new MessageChannel() });
  const receiver = await received;
  await sent;
  const replay = new MessageChannel();
  const acknowledgements = [];
  const post = replay.port2.postMessage.bind(replay.port2);
  t.mock.method(replay.port2, 'postMessage', (message) => { acknowledgements.push(message); return post(message); });
  try {
    assert.equal(viewer.messageListenerCount(), 0);
    viewer.dispatchFrom(parent, { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 }, [replay.port2]);
    replay.port1.postMessage({ type: 'zhuoyu:bim-viewer:bootstrap', payload: {
      ...bootstrap(), session: 'bimsession_replayed',
    } });
    await new Promise((resolve) => setImmediate(resolve));
    assert.deepEqual(acknowledgements, []);
    assert.equal(replay.port2.onmessage, null);
    assert.deepEqual(receiver.payload, bootstrap());
    assert.equal(viewer.messageListenerCount(), 0);
  } finally {
    receiver.close(); replay.port1.close(); replay.port2.close();
  }
});

test('an already aborted frame handoff creates no channel and never sends', async () => {
  const controller = new AbortController();
  controller.abort(new Error('PRIVATE_ABORT_REASON'));
  let channels = 0;
  let sends = 0;
  const connection = connectViewerFrame({
    targetWindow: { postMessage() { sends += 1; } },
    targetOrigin: 'https://viewer.zhuoyusmart.top',
    payload: bootstrap(),
    signal: controller.signal,
    timeoutMs: 10,
    createChannel() { channels += 1; return new MessageChannel(); },
  });

  await assert.rejects(connection, {
    name: 'AbortError',
    code: 'VIEWER_FRAME_ABORTED',
    message: 'Viewer 会话交接已取消',
  });
  assert.equal(channels, 0);
  assert.equal(sends, 0);
});

test('aborting a pending handoff releases its timer, listener and capability port immediately', async (t) => {
  const controller = new AbortController();
  const listeners = trackAbortListeners(t, controller.signal);
  const timers = trackTimers(t);
  const tracked = trackChannel(t);
  let failure;
  try {
    connectViewerFrame({
      targetWindow: { postMessage() {} },
      targetOrigin: 'https://viewer.zhuoyusmart.top',
      payload: bootstrap(),
      signal: controller.signal,
      createChannel: () => tracked.channel,
    }).catch((error) => { failure = error; });
    const staleMessage = tracked.channel.port1.onmessage;
    controller.abort(new Error('PRIVATE_ABORT_REASON'));
    await Promise.resolve();

    assert.equal(failure?.name, 'AbortError', 'the pending handoff must reject on abort');
    assert.equal(failure?.code, 'VIEWER_FRAME_ABORTED');
    assert.equal(failure?.message, 'Viewer 会话交接已取消');
    assert.equal(timers.size, 0);
    assert.equal(listeners.size, 0);
    assert.equal(tracked.parentCloseCount(), 1);
    assert.equal(tracked.channel.port1.onmessage, null);
    staleMessage?.({ data: { type: 'zhuoyu:bim-viewer:ready' } });
    assert.equal(tracked.sent.length, 0, 'a stale callback cannot transfer the capability');
  } finally {
    tracked.channel.port1.close();
    tracked.channel.port2.close();
  }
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

test('aborting after acceptance closes the retained progress connection', async (t) => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const controller = new AbortController();
  const listeners = trackAbortListeners(t, controller.signal);
  const timers = trackTimers(t);
  const tracked = trackChannel(t);
  const progress = [];
  const received = receiveViewerConnection({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  const sent = connectViewerFrame({
    targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload: bootstrap(),
    signal: controller.signal, createChannel: () => tracked.channel,
    onProgress: (event) => progress.push(event),
  });
  const receiver = await received;
  const connection = await sent;
  const staleMessage = tracked.channel.port1.onmessage;
  try {
    controller.abort(new Error('PRIVATE_POST_ACCEPT_ABORT_REASON'));
    assert.equal(tracked.parentCloseCount(), 1);
    assert.equal(listeners.size, 0);
    assert.equal(timers.size, 0);
    assert.equal(tracked.channel.port1.onmessage, null);
    receiver.reportProgress({ phase: 'RENDERING', progressUpdatedAt: '2026-11-02T10:00:00.000Z' });
    await new Promise((resolve) => setImmediate(resolve));
    staleMessage?.({ data: { type: 'zhuoyu:bim-viewer:progress', progress: {
      phase: 'READY', progressUpdatedAt: '2026-11-02T10:00:01.000Z',
    } } });
    assert.deepEqual(progress, []);
  } finally {
    connection?.close();
    receiver.close();
    tracked.channel.port2.close();
  }
});

test('closing an accepted connection removes abort listeners and is idempotent', async (t) => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const controller = new AbortController();
  const listeners = trackAbortListeners(t, controller.signal);
  const timers = trackTimers(t);
  const tracked = trackChannel(t);
  const received = receiveViewerConnection({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  const sent = connectViewerFrame({
    targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload: bootstrap(),
    signal: controller.signal, createChannel: () => tracked.channel, onProgress() {},
  });
  const receiver = await received;
  const connection = await sent;
  try {
    connection.close();
    assert.equal(listeners.size, 0);
    assert.equal(timers.size, 0);
    assert.equal(tracked.parentCloseCount(), 1);
    connection.close();
    controller.abort();
    assert.equal(tracked.parentCloseCount(), 1);
  } finally {
    connection?.close();
    receiver.close();
    tracked.channel.port2.close();
  }
});

test('terminal Viewer progress releases the retained listener and channel', async (t) => {
  const timers = trackTimers(t);
  for (const phase of ['READY', 'FAILED']) {
    const parent = fakeWindow('https://collab.zhuoyusmart.top');
    const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
    const controller = new AbortController();
    const listeners = trackAbortListeners(t, controller.signal);
    const tracked = trackChannel(t);
    const progress = [];
    const received = receiveViewerConnection({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
    const sent = connectViewerFrame({
      targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload: bootstrap(),
      signal: controller.signal, createChannel: () => tracked.channel,
      onProgress: (event) => progress.push(event),
    });
    const receiver = await received;
    const connection = await sent;
    try {
      receiver.reportProgress({ phase, progressUpdatedAt: '2026-11-02T10:00:00.000Z' });
      await new Promise((resolve) => setImmediate(resolve));
      assert.equal(progress.length, 1);
      assert.equal(progress[0].phase, phase);
      assert.equal(listeners.size, 0);
      assert.equal(timers.size, 0);
      assert.equal(tracked.parentCloseCount(), 1);
      connection.close();
      controller.abort();
      assert.equal(tracked.parentCloseCount(), 1);
    } finally {
      connection?.close();
      receiver.close();
      tracked.channel.port2.close();
    }
  }
});

test('a synchronous frame postMessage failure releases all owned resources without exposing its reason', async (t) => {
  const controller = new AbortController();
  const listeners = trackAbortListeners(t, controller.signal);
  const timers = trackTimers(t);
  const tracked = trackChannel(t);
  try {
    const sent = connectViewerFrame({
      targetWindow: { postMessage() { throw new Error('PRIVATE_TRANSPORT_FAILURE'); } },
      targetOrigin: 'https://viewer.zhuoyusmart.top', payload: bootstrap(),
      signal: controller.signal, createChannel: () => tracked.channel,
    });
    await assert.rejects(sent, {
      message: 'Viewer 会话交接失败', code: 'VIEWER_FRAME_CONNECTION_FAILED',
    });
    assert.equal(timers.size, 0);
    assert.equal(listeners.size, 0);
    assert.equal(tracked.parentCloseCount(), 1);
    assert.equal(tracked.peerCloseCount(), 1, 'the untransferred peer remains locally owned');
    assert.equal(tracked.channel.port1.onmessage, null);
    controller.abort();
    assert.equal(tracked.parentCloseCount(), 1);
  } finally {
    tracked.channel.port1.close();
    tracked.channel.port2.close();
  }
});

test('an abort during channel creation never transfers either local port', async (t) => {
  const controller = new AbortController();
  const listeners = trackAbortListeners(t, controller.signal);
  const timers = trackTimers(t);
  const tracked = trackChannel(t);
  let sends = 0;
  let failure;
  try {
    connectViewerFrame({
      targetWindow: { postMessage() { sends += 1; } },
      targetOrigin: 'https://viewer.zhuoyusmart.top', payload: bootstrap(),
      signal: controller.signal,
      createChannel() { controller.abort(); return tracked.channel; },
    }).catch((error) => { failure = error; });
    await Promise.resolve();
    assert.equal(failure?.code, 'VIEWER_FRAME_ABORTED');
    assert.equal(sends, 0);
    assert.equal(listeners.size, 0);
    assert.equal(timers.size, 0);
    assert.equal(tracked.parentCloseCount(), 1);
    assert.equal(tracked.peerCloseCount(), 1);
    assert.equal(tracked.channel.port1.onmessage, null);
  } finally {
    tracked.channel.port1.close();
    tracked.channel.port2.close();
  }
});

test('handoff timeout removes the abort listener and prevents later capability delivery', async (t) => {
  const controller = new AbortController();
  const listeners = trackAbortListeners(t, controller.signal);
  const timers = trackTimers(t);
  const tracked = trackChannel(t);
  let failure;
  try {
    connectViewerFrame({
      targetWindow: { postMessage() {} }, targetOrigin: 'https://viewer.zhuoyusmart.top',
      payload: bootstrap(), signal: controller.signal, createChannel: () => tracked.channel,
    }).catch((error) => { failure = error; });
    const staleMessage = tracked.channel.port1.onmessage;
    [...timers][0].callback();
    await Promise.resolve();
    assert.equal(failure?.message, 'Viewer 会话交接超时');
    assert.equal(listeners.size, 0);
    assert.equal(timers.size, 0);
    assert.equal(tracked.parentCloseCount(), 1);
    staleMessage?.({ data: { type: 'zhuoyu:bim-viewer:ready' } });
    assert.equal(tracked.sent.length, 0);
    controller.abort();
    assert.equal(tracked.parentCloseCount(), 1);
  } finally {
    tracked.channel.port1.close();
    tracked.channel.port2.close();
  }
});

test('a synchronous private bootstrap send failure rejects safely and closes the handoff', async (t) => {
  const controller = new AbortController();
  const listeners = trackAbortListeners(t, controller.signal);
  const timers = trackTimers(t);
  const tracked = trackChannel(t);
  let failure;
  t.mock.method(tracked.channel.port1, 'postMessage', () => {
    throw new Error('PRIVATE_BOOTSTRAP_TRANSPORT_FAILURE');
  });
  try {
    connectViewerFrame({
      targetWindow: { postMessage() {} }, targetOrigin: 'https://viewer.zhuoyusmart.top',
      payload: bootstrap(), signal: controller.signal, createChannel: () => tracked.channel,
    }).catch((error) => { failure = error; });
    assert.doesNotThrow(() => tracked.channel.port1.onmessage({
      data: { type: 'zhuoyu:bim-viewer:ready' },
    }));
    await Promise.resolve();
    assert.equal(failure?.message, 'Viewer 会话交接失败');
    assert.equal(failure?.code, 'VIEWER_FRAME_CONNECTION_FAILED');
    assert.equal(timers.size, 0);
    assert.equal(listeners.size, 0);
    assert.equal(tracked.parentCloseCount(), 1);
    assert.equal(tracked.channel.port1.onmessage, null);
  } finally {
    tracked.channel.port1.close();
    tracked.channel.port2.close();
  }
});

test('terminal progress still releases resources when the consumer callback throws', async (t) => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const controller = new AbortController();
  const listeners = trackAbortListeners(t, controller.signal);
  const timers = trackTimers(t);
  const tracked = trackChannel(t);
  const received = receiveViewerConnection({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  const sent = connectViewerFrame({
    targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload: bootstrap(),
    signal: controller.signal, createChannel: () => tracked.channel,
    onProgress() { throw new Error('PRIVATE_PROGRESS_CALLBACK_FAILURE'); },
  });
  const receiver = await received;
  const connection = await sent;
  try {
    receiver.reportProgress({ phase: 'READY', progressUpdatedAt: '2026-11-02T10:00:00.000Z' });
    await new Promise((resolve) => setImmediate(resolve));
    assert.equal(listeners.size, 0);
    assert.equal(timers.size, 0);
    assert.equal(tracked.parentCloseCount(), 1);
    assert.equal(tracked.channel.port1.onmessage, null);
  } finally {
    connection?.close();
    receiver.close();
    tracked.channel.port2.close();
  }
});

test('an invalid frame window is rejected before allocating a capability channel', () => {
  let channels = 0;
  assert.throws(() => connectViewerFrame({
    targetWindow: null, targetOrigin: 'https://viewer.zhuoyusmart.top', payload: bootstrap(),
    createChannel() { channels += 1; return new MessageChannel(); },
  }), /Viewer 窗口尚未就绪/);
  assert.equal(channels, 0);
});

test('terminal progress before acceptance is ignored without cancelling the handoff deadline', async (t) => {
  const timers = trackTimers(t);
  for (const phase of ['READY', 'FAILED']) {
    const controller = new AbortController();
    const tracked = trackChannel(t);
    const progress = [];
    let failure;
    let resolved = false;
    try {
      connectViewerFrame({
        targetWindow: { postMessage() {} }, targetOrigin: 'https://viewer.zhuoyusmart.top',
        payload: bootstrap(), signal: controller.signal, createChannel: () => tracked.channel,
        onProgress: (event) => progress.push(event),
      }).then(() => { resolved = true; }, (error) => { failure = error; });
      await dispatchPeerMessage(tracked.channel, { type: 'zhuoyu:bim-viewer:ready' });
      assert.equal(tracked.sent.length, 1);
      await new Promise((resolve) => {
        const receive = tracked.channel.port1.onmessage;
        tracked.channel.port1.onmessage = (event) => { receive(event); resolve(); };
        tracked.channel.port2.postMessage({
          type: 'zhuoyu:bim-viewer:progress',
          progress: { phase, progressUpdatedAt: '2026-11-02T10:00:00.000Z' },
        });
      });

      assert.deepEqual(progress, [], 'unaccepted progress is not forwarded');
      assert.equal(resolved, false);
      assert.equal(failure, undefined);
      assert.equal(timers.size, 1, 'the unaccepted handoff must retain its deadline');
      [...timers][0].callback();
      await Promise.resolve();
      assert.equal(failure?.message, 'Viewer 会话交接超时');
      assert.equal(timers.size, 0);
      assert.equal(tracked.parentCloseCount(), 1);
    } finally {
      controller.abort();
      tracked.channel.port1.close();
      tracked.channel.port2.close();
    }
  }
});

test('repeated READY messages transfer the bootstrap capability only once', async (t) => {
  const controller = new AbortController();
  const timers = trackTimers(t);
  const tracked = trackChannel(t);
  let connection;
  try {
    const sent = connectViewerFrame({
      targetWindow: { postMessage() {} }, targetOrigin: 'https://viewer.zhuoyusmart.top',
      payload: bootstrap(), signal: controller.signal, createChannel: () => tracked.channel,
      onProgress() {},
    });
    const observed = sent.catch(() => undefined);
    await dispatchPeerMessage(tracked.channel, { type: 'zhuoyu:bim-viewer:ready' });
    await dispatchPeerMessage(tracked.channel, { type: 'zhuoyu:bim-viewer:ready' });
    assert.equal(tracked.sent.length, 1);
    assert.equal(tracked.sent[0].type, 'zhuoyu:bim-viewer:bootstrap');
    assert.deepEqual(tracked.sent[0].payload, bootstrap());
    assert.equal(timers.size, 1, 'duplicate READY must not cancel the acceptance deadline');

    await dispatchPeerMessage(tracked.channel, { type: 'zhuoyu:bim-viewer:accepted' });
    connection = await observed;
    assert.equal(typeof connection?.close, 'function');
    assert.equal(timers.size, 0);
    await dispatchPeerMessage(tracked.channel, { type: 'zhuoyu:bim-viewer:ready' });
    assert.equal(tracked.sent.length, 1, 'accepted connections cannot resend a capability');
  } finally {
    controller.abort();
    connection?.close();
    tracked.channel.port1.close();
    tracked.channel.port2.close();
  }
});

test('acceptance before a bootstrap was sent cannot authorize progress or clear the deadline', async (t) => {
  const controller = new AbortController();
  const timers = trackTimers(t);
  const tracked = trackChannel(t);
  const progress = [];
  let resolved = false;
  let failure;
  try {
    connectViewerFrame({
      targetWindow: { postMessage() {} }, targetOrigin: 'https://viewer.zhuoyusmart.top',
      payload: bootstrap(), signal: controller.signal, createChannel: () => tracked.channel,
      onProgress: (event) => progress.push(event),
    }).then(() => { resolved = true; }, (error) => { failure = error; });
    await dispatchPeerMessage(tracked.channel, { type: 'zhuoyu:bim-viewer:accepted' });
    assert.equal(resolved, false);
    assert.equal(failure, undefined);
    assert.equal(timers.size, 1);
    await dispatchPeerMessage(tracked.channel, {
      type: 'zhuoyu:bim-viewer:progress',
      progress: { phase: 'READY', progressUpdatedAt: '2026-11-02T10:00:00.000Z' },
    });
    assert.deepEqual(progress, []);
    [...timers][0].callback();
    await Promise.resolve();
    assert.equal(failure?.message, 'Viewer 会话交接超时');
  } finally {
    controller.abort();
    tracked.channel.port1.close();
    tracked.channel.port2.close();
  }
});

test('transfers optional inspection artifacts and exact allowed actions only on the private channel', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const payload = {
    ...bootstrap(),
    properties: `bimart_${'d'.repeat(64)}`,
    metadata: `bimart_${'e'.repeat(64)}`,
    allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST', 'VIEW_COMPONENT_PROPERTIES'],
  };
  const received = receiveViewerBootstrap({
    windowObject: viewer, allowedParentOrigins: [parent.origin], timeoutMs: 1_000,
  });
  const sent = connectViewerFrame({
    targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload, timeoutMs: 1_000,
  });
  assert.deepEqual(await received, payload);
  await sent;
  assert.equal(viewer.publicMessages.some(({ data }) => JSON.stringify(data).includes(payload.properties)), false);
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

test('rejects unknown inspection actions before creating or transferring a capability', () => {
  let channels = 0;
  assert.throws(() => connectViewerFrame({
    targetWindow: { postMessage() { assert.fail('must not send'); } },
    targetOrigin: 'https://viewer.zhuoyusmart.top',
    payload: { ...bootstrap(), allowedActions: ['ADMIN_MODEL'] },
    createChannel: () => { channels += 1; return new MessageChannel(); },
  }), /允许动作无效/);
  assert.equal(channels, 0);
});

test('does not pass an inspection artifact without its explicitly granted action', () => {
  assert.throws(() => connectViewerFrame({
    targetWindow: { postMessage() { assert.fail('must not send'); } },
    targetOrigin: 'https://viewer.zhuoyusmart.top',
    payload: {
      ...bootstrap(), allowedActions: ['VIEW_MODEL'],
      properties: `bimart_${'d'.repeat(64)}`,
    },
    createChannel() { assert.fail('must validate before creating a channel'); },
  }), /属性查看未授权/);
});

test('preserves the exact catalog byte expectations for the optional inspection files', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const payload = {
    ...bootstrap(), allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES'],
    properties: `bimart_${'d'.repeat(64)}`, propertiesSizeBytes: 123,
    metadata: `bimart_${'e'.repeat(64)}`, metadataSizeBytes: 456,
  };
  const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  const sent = connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload });
  assert.deepEqual(await received, payload);
  await sent;
});

function recordProof() {
  return { manifest: 'bimart_' + '2'.repeat(64), manifestSizeBytes: 2140,
    manifestSha256: '1'.repeat(64), fragmentSha256: 'f'.repeat(64),
    propertiesSha256: '4'.repeat(64), artifactSetDigest: '5'.repeat(64) };
}

test('a single employee source privately receives its immutable exact property record proof', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const payload = { ...federationBootstrap().modelSources[0].bootstrap, propertyRecordProof: recordProof() };
  const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  const sent = connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload });
  const actual = await received;
  await sent;
  assert.deepEqual(actual.propertyRecordProof, payload.propertyRecordProof);
  assert(Object.isFrozen(actual.propertyRecordProof));
  assert(!viewer.publicMessages.some(({ data }) => JSON.stringify(data).includes(payload.propertyRecordProof.manifest)));
});

test('both ends reject URL, mixed slot, bad hash or length, and proof outside authorized employee properties', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const valid = { ...federationBootstrap().modelSources[0].bootstrap, propertyRecordProof: recordProof() };
  const changed = { manifest: 'https://other.test/x', manifestSizeBytes: 0,
    manifestSha256: 'A'.repeat(64), fragmentSha256: false, propertiesSha256: '0', artifactSetDigest: null,
    url: 'https://other.test' };
  const values = Object.entries(changed).map(([key, bad]) => ({
    ...valid, propertyRecordProof: { ...recordProof(), [key]: bad },
  }));
  values.push(...[valid.fragment, valid.componentIndex, valid.relations, valid.properties].map(manifest =>
    ({ ...valid, propertyRecordProof: { ...recordProof(), manifest } })));
  values.push({ ...valid, allowedActions: ['VIEW_MODEL'] }, { ...valid, surface: 'mobile' },
    { ...valid, surface: 'datahub' }, { ...valid, properties: undefined, propertiesSizeBytes: undefined },
    { ...valid, propertiesSizeBytes: undefined }, { ...valid, fragmentSizeBytes: undefined });
  for (const payload of values) {
    const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
    assert.throws(() => connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload,
      createChannel() { assert.fail('invalid proof should be rejected before a capability port is opened'); } }), /Viewer/);
    const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [parent.origin], timeoutMs: 1000 });
    const wire = new MessageChannel();
    try {
      viewer.dispatchFrom(parent, { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 }, [wire.port2]);
      wire.port1.postMessage({ type: 'zhuoyu:bim-viewer:bootstrap', payload });
      await assert.rejects(received, /Viewer (属性记录证明无效|会话信息无效|属性查看未授权|产物长度无效)/);
    } finally { wire.port1.close(); }
  }
});

test('a custom URL field cannot take the place of an inherited manifest hash', () => {
  const proof = Object.assign(Object.create({ manifestSha256: '1'.repeat(64) }), recordProof(),
    { url: 'https://other.test' });
  delete proof.manifestSha256;
  const payload = { ...federationBootstrap().modelSources[0].bootstrap, propertyRecordProof: proof };
  assert.throws(() => connectViewerFrame({ targetWindow: {}, targetOrigin: 'https://viewer.zhuoyusmart.top', payload }),
    /属性记录证明/);
});

test('the sender and receiver reject malformed or conflicting geometry checksums', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const base = federationBootstrap().modelSources[0].bootstrap;
  for (const payload of [
    { ...base, propertyRecordProof: recordProof(), fragmentSha256: '0'.repeat(64) },
    { ...base, fragmentSha256: 'not-a-digest' },
  ]) {
    const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
    assert.throws(() => connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload,
      createChannel() { assert.fail('invalid geometry binding reached port creation'); } }), /Viewer/);
    const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
    const wire = new MessageChannel();
    try {
      viewer.dispatchFrom(parent, { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 }, [wire.port2]);
      wire.port1.postMessage({ type: 'zhuoyu:bim-viewer:bootstrap', payload });
      await assert.rejects(received, /Viewer/);
    } finally { wire.port1.close(); }
  }
});

test('privately transfers geometry without directory handles with an explicit model-only grant', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const { componentIndex, relations, ...geometryOnly } = bootstrap();
  const payload = { ...geometryOnly, allowedActions: ['VIEW_MODEL'] };
  const receiverAbort = new AbortController();
  const received = receiveViewerConnection({ windowObject: viewer,
    allowedParentOrigins: [parent.origin], signal: receiverAbort.signal });
  let connection;
  try {
    await connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload });
    connection = await received;
    assert.deepEqual(connection.payload, payload);
    assert.equal(Object.hasOwn(connection.payload, 'componentIndex'), false);
    assert.equal(Object.hasOwn(connection.payload, 'relations'), false);
  } finally {
    receiverAbort.abort();
    connection?.close();
    await received.catch(() => undefined);
  }
});

test('passes the optional geometry catalog SHA on the private channel without a property grant', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const { componentIndex, relations, ...geometryOnly } = bootstrap();
  const payload = { ...geometryOnly, allowedActions: ['VIEW_MODEL'], fragmentSha256: '37'.repeat(32) };
  const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  await connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload });
  assert.deepEqual(await received, payload);
  assert(!viewer.publicMessages.some(({ data }) => JSON.stringify(data).includes(payload.fragmentSha256)));
});

test('the Viewer receiver requires a complete directory pair and an explicit no-list geometry grant before omission', async (t) => {
  const { componentIndex, relations, ...geometryOnly } = bootstrap();
  const cases = [
    ['old payload missing directory', geometryOnly],
    ['explicit list grant missing directory', { ...geometryOnly, allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST'] }],
    ['empty grant missing directory', { ...geometryOnly, allowedActions: [] }],
    ['model grant with a partial pair', { ...geometryOnly, allowedActions: ['VIEW_MODEL'], componentIndex }],
  ];
  for (const [name, payload] of cases) await t.test(name, async () => {
    const parent = fakeWindow('https://collab.zhuoyusmart.top');
    const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
    const received = receiveViewerBootstrap({ windowObject: viewer,
      allowedParentOrigins: [parent.origin], timeoutMs: 1_000 });
    const channel = new MessageChannel();
    try {
      viewer.dispatchFrom(parent, { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 }, [channel.port2]);
      channel.port1.postMessage({ type: 'zhuoyu:bim-viewer:bootstrap', payload });
      await assert.rejects(received, /会话信息无效/);
    } finally {
      channel.port1.close();
    }
  });
});

test('privately preserves the optional exact geometry catalog length while old payloads remain optional', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const payload = { ...bootstrap(), fragmentSizeBytes: 4_655_677 };
  const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  const sent = connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload });
  try {
    assert.deepEqual(await received, payload);
    await sent;
    assert.equal(viewer.publicMessages.some(({ data }) => Object.hasOwn(data, 'fragmentSizeBytes')), false);
  } finally {
    await sent;
  }
});

test('rejects invalid optional geometry lengths before opening a private channel', () => {
  let channels = 0;
  for (const fragmentSizeBytes of [null, 0, -1, 1.5, NaN, Infinity, '123', Number.MAX_SAFE_INTEGER + 1]) {
    assert.throws(() => connectViewerFrame({
      targetWindow: { postMessage() { assert.fail('must not transfer'); } },
      targetOrigin: 'https://viewer.zhuoyusmart.top',
      payload: { ...bootstrap(), fragmentSizeBytes },
      createChannel() { channels += 1; throw new Error('UNVALIDATED_CHANNEL'); },
    }), /产物长度无效/);
  }
  assert.equal(channels, 0);
});

test('the Viewer receiver independently rejects an invalid geometry catalog length', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const received = receiveViewerBootstrap({ windowObject: viewer,
    allowedParentOrigins: [parent.origin], timeoutMs: 1000 });
  const channel = new MessageChannel();
  try {
    viewer.dispatchFrom(parent, { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 }, [channel.port2]);
    channel.port1.postMessage({ type: 'zhuoyu:bim-viewer:bootstrap',
      payload: { ...bootstrap(), fragmentSizeBytes: '4655677' } });
    await assert.rejects(received, /产物长度无效/);
  } finally {
    channel.port1.close();
  }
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


test('a federated capability privately retains independent fixed-revision sources and deeply freezes them', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const payload = federationBootstrap();
  const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  const sent = connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload });
  const actual = await received;
  await sent;
  assert.deepEqual(actual, payload);
  assert.equal(actual.modelSources[0].bootstrap.session, actual.session);
  assert.notEqual(actual.modelSources[0].bootstrap.session, actual.modelSources[1].bootstrap.session);
  assert.deepEqual(actual.modelSources[1].bootstrap.allowedActions, ['VIEW_MODEL']);
  assert.equal(actual.modelSources[1].bootstrap.properties, undefined, 'one source cannot inherit another source property grant');
  assert(Object.isFrozen(actual.modelSources));
  for (const source of actual.modelSources) {
    assert(Object.isFrozen(source)); assert(Object.isFrozen(source.bootstrap));
    assert(Object.isFrozen(source.bootstrap.allowedActions)); assert(Object.isFrozen(source.geometryUnit));
    assert.equal(viewer.publicMessages.some(({ data }) => JSON.stringify(data).includes(source.bootstrap.session)), false);
  }
});


test('property proof stays per federation leaf and all primary proof fields match by value', async () => {
  const payload = federationBootstrap();
  payload.propertyRecordProof = recordProof();
  payload.modelSources[0].bootstrap.propertyRecordProof = { ...payload.propertyRecordProof };
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  const sent = connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload });
  const actual = await received;
  await sent;
  assert.deepEqual(actual.modelSources[0].bootstrap.propertyRecordProof, payload.propertyRecordProof);
  assert(!('propertyRecordProof' in actual.modelSources[1].bootstrap));
  for (const key of Object.keys(recordProof())) {
    const badValue = { ...recordProof(), [key]: key === 'manifestSizeBytes' ? 2100
      : key === 'manifest' ? 'bimart_' + '9'.repeat(64) : '9'.repeat(64) };
    assert.throws(() => connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin,
      payload: { ...payload, propertyRecordProof: badValue } }), /参考成员与主会话不一致/);
  }
});

test('a manifest cannot use another federation member’s artifact handle in either selection order', () => {
  const payload = federationBootstrap();
  payload.propertyRecordProof = { ...recordProof(), manifest: payload.modelSources[1].bootstrap.fragment };
  payload.modelSources[0].bootstrap.propertyRecordProof = payload.propertyRecordProof;
  for (const members of [payload.modelSources, [...payload.modelSources].reverse()]) {
    assert.throws(() => connectViewerFrame({ targetWindow: {}, targetOrigin: 'https://viewer.zhuoyusmart.top',
      payload: { ...payload, modelSources: members } }), /属性记录证明/);
  }
});

test('a geometry-only federation reference leaves the other member directory and property grants intact', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const inspected = federationBootstrap();
  const [inspectedMember, geometryMember] = inspected.modelSources;
  const { componentIndex, relations, ...reference } = geometryMember.bootstrap;
  const payload = { ...reference, modelSources: [{ ...geometryMember, bootstrap: reference }, inspectedMember] };
  const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [parent.origin], timeoutMs: 1_000 });
  const sent = connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload, timeoutMs: 1_000 });
  const [actual] = await Promise.all([received, sent]);
  assert.deepEqual(actual, payload);
  assert.deepEqual(actual.allowedActions, ['VIEW_MODEL']);
  assert.equal(actual.modelSources[0].bootstrap.componentIndex, undefined);
  assert.equal(actual.modelSources[1].bootstrap.componentIndex, inspected.componentIndex);
  assert.equal(actual.modelSources[1].bootstrap.properties, inspected.properties);
});

test('an invalid federated receiver payload closes its owned port once and cannot fall back to a late single-model capability', async (t) => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top'), viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  viewer.parent = parent;
  const timers = trackTimers(t), replies = []; let closed = 0;
  const port = { postMessage(message) { replies.push(message.type); }, start() {}, close() { closed++; } };
  const received = receiveViewerConnection({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  viewer.dispatchFrom(parent, { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 }, [port]);
  const stale = port.onmessage, invalid = federationBootstrap(); invalid.modelSources[1].key = invalid.modelSources[0].key;
  stale({ data: { type: 'zhuoyu:bim-viewer:bootstrap', payload: invalid } });
  await assert.rejects(received, /叠图成员身份或会话重复/);
  stale({ data: { type: 'zhuoyu:bim-viewer:bootstrap', payload: bootstrap() } });
  assert.deepEqual(replies, ['zhuoyu:bim-viewer:ready']);
  assert.equal(closed, 1); assert.equal(port.onmessage, null);
  assert.equal(viewer.messageListenerCount(), 0); assert.equal(timers.size, 0);
});


test('invalid member sets are rejected before a capability channel or public message exists', async (t) => {
  const mutations = [
    ['null member list', p => { p.modelSources = null; }],
    ['too few members', p => { p.modelSources.pop(); }],
    ['too many members', p => { p.modelSources = Array(13).fill(p.modelSources[0]); }],
    ['geometry-only member with only one directory handle', p => { delete p.modelSources[1].bootstrap.relations; }],
    ['malformed directory handle without a list grant', p => { p.modelSources[1].bootstrap.relations = 'malformed'; }],
    ['member geometry length is required', p => { delete p.modelSources[1].bootstrap.fragmentSizeBytes; }],
    ['member geometry exceeds 128 MiB', p => { p.modelSources[1].bootstrap.fragmentSizeBytes = 134217729; }],
    ['combined geometry exceeds 256 MiB', p => {
      p.fragmentSizeBytes = 134217728; p.modelSources[0].bootstrap.fragmentSizeBytes = 134217728;
      p.modelSources[1].bootstrap.fragmentSizeBytes = 134217728;
      p.modelSources.push({ key: 'M', name: '通风', discipline: 'M', fileName: 'ventilation.ifc',
        bootstrap: { ...p.modelSources[1].bootstrap, modelId: '23', revisionId: '34', session: 'bimsession_third', fragmentSizeBytes: 1 } });
    }],
    ['duplicate keys', p => { p.modelSources[1].key = 'A'; }],
    ['duplicate revision identity', p => { p.modelSources[1].bootstrap.modelId = p.modelId; p.modelSources[1].bootstrap.revisionId = p.revisionId; }],
    ['shared member token', p => { p.modelSources[1].bootstrap.session = p.session; }],
    ['different project', p => { p.modelSources[1].bootstrap.projectId = '506'; }],
    ['different surface', p => { p.modelSources[1].bootstrap.surface = 'mobile'; }],
    ['missing geometry grant', p => { p.modelSources[1].bootstrap.allowedActions = ['VIEW_COMPONENT_LIST']; }],
    ['unknown member action', p => { p.modelSources[1].bootstrap.allowedActions = ['ADMIN_MODEL']; }],
    ['property grant borrowed from reference', p => { p.modelSources[1].bootstrap.properties = p.properties; }],
    ['recursive members', p => { p.modelSources[1].bootstrap.modelSources = []; }],
    ['recursive marker even when undefined', p => { p.modelSources[1].bootstrap.modelSources = undefined; }],
    ['arbitrary artifact URL', p => { p.modelSources[1].bootstrap.fragment = 'https://outside.example/model.frag'; }],
    ['session in a URL', p => { p.modelSources[1].bootstrap.session = 'https://outside.example/#bimsession_one'; }],
    ['missing primary reference', p => { p.modelSources[0].bootstrap.modelId = '999'; }],
    ['reference omits the primary legacy directory pair', p => {
      p.allowedActions = ['VIEW_MODEL'];
      delete p.properties;
      delete p.propertiesSizeBytes;
      const { componentIndex, relations, ...reference } = p;
      delete reference.modelSources;
      p.modelSources[0].bootstrap = reference;
    }],
    ['reference token differs from primary', p => { p.modelSources[0].bootstrap.session = 'bimsession_other_reference'; }],
    ['reference artifact differs from primary', p => { p.modelSources[0].bootstrap.fragment = `bimart_${'9'.repeat(64)}`; }],
    ['reference byte count differs from primary', p => { p.modelSources[0].bootstrap.fragmentSizeBytes++; }],
    ['reference grants differ from primary', p => { p.modelSources[0].bootstrap.allowedActions = [...p.modelSources[0].bootstrap.allowedActions, 'VIEW_MODEL_DRAWINGS']; }],
    ['unsafe member key', p => { p.modelSources[1].key = '../S'; }],
    ['long member key', p => { p.modelSources[1].key = 'S'.repeat(65); }],
    ['empty member label', p => { p.modelSources[1].name = '  '; }],
    ['long member label', p => { p.modelSources[1].name = 'S'.repeat(129); }],
    ['long discipline', p => { p.modelSources[1].discipline = 'S'.repeat(65); }],
    ['long filename', p => { p.modelSources[1].fileName = 'S'.repeat(257); }],
    ['control in filename', p => { p.modelSources[1].fileName = 'S\n.ifc'; }],
    ['C1 control in name', p => { p.modelSources[1].name = 'S\u0085'; }],
    ['geometry source-unit evidence', p => { p.modelSources[1].geometryUnit.evidence = 'IFC_PROJECT_UNIT'; }],
    ['zero coordinate scale', p => { p.modelSources[1].geometryUnit.metersPerUnit = 0; }],
    ['nonfinite coordinate scale', p => { p.modelSources[1].geometryUnit.metersPerUnit = Infinity; }],
    ['text coordinate scale', p => { p.modelSources[1].geometryUnit.metersPerUnit = '1'; }],
    ['invalid geometry digest', p => { p.modelSources[1].geometryUnit.fragmentSha256 = 'ABC'; }],
    ['empty coordinate symbol', p => { p.modelSources[1].geometryUnit.symbol = ' '; }],
    ['long coordinate symbol', p => { p.modelSources[1].geometryUnit.symbol = 'm'.repeat(25); }],
  ];
  for (const [label, mutate] of mutations) await t.test(label, () => {
    const payload = federationBootstrap(); mutate(payload); let channels = 0;
    assert.throws(() => connectViewerFrame({ targetWindow: { postMessage() { assert.fail('unvalidated public transfer'); } },
      targetOrigin: 'https://viewer.zhuoyusmart.top', payload,
      createChannel() { channels++; throw new Error('UNVALIDATED_CHANNEL'); } }), error => error.message !== 'UNVALIDATED_CHANNEL');
    assert.equal(channels, 0);
  });
});


test('member capabilities are snapshotted before READY and whitelist unknown fields at every level', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top'), viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const payload = federationBootstrap();
  payload.untrustedExtra = 'root-extra';
  payload.modelSources[1].untrustedExtra = 'member-extra';
  payload.modelSources[1].bootstrap.untrustedExtra = 'bootstrap-extra';
  payload.modelSources[1].geometryUnit.untrustedExtra = 'unit-extra';
  const expected = structuredClone(payload);
  delete expected.untrustedExtra; delete expected.modelSources[1].untrustedExtra;
  delete expected.modelSources[1].bootstrap.untrustedExtra; delete expected.modelSources[1].geometryUnit.untrustedExtra;
  const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  const sent = connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload });
  payload.modelSources[1].name = 'modified after CONNECT';
  payload.modelSources[1].bootstrap.session = 'bimsession_late_mutation';
  payload.modelSources[1].bootstrap.allowedActions.push('VIEW_COMPONENT_PROPERTIES');
  payload.modelSources[1].geometryUnit.metersPerUnit = 1000;
  const actual = await received; await sent;
  assert.deepEqual(actual, expected);
  assert.equal(Object.isFrozen(payload), false, 'validation copies rather than mutating the host object');
  assert.equal(Object.isFrozen(payload.modelSources[1]), false);
});

test('a bounded twelve-source envelope keeps optional coordinate facts and member grants independent', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top'), viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const payload = federationBootstrap();
  for (let i = 2; i < 12; i++) payload.modelSources.push({ key: 'M'+i, name: '专业'+i, discipline: 'M'+i,
    fileName: `model-${i}.ifc`, bootstrap: { ...bootstrap(), modelId: String(100+i), revisionId: String(200+i),
      session: `bimsession_member_${i}`, fragmentSizeBytes: 100+i, allowedActions: ['VIEW_MODEL'] } });
  const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  const sent = connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload });
  const actual = await received; await sent;
  assert.equal(actual.modelSources.length, 12);
  assert.equal(Object.hasOwn(actual.modelSources[2], 'geometryUnit'), false);
  assert.equal(Object.hasOwn(actual.modelSources[2].bootstrap, 'properties'), false);
  assert.deepEqual(actual.modelSources[2].bootstrap.allowedActions, ['VIEW_MODEL']);
  assert.deepEqual(actual.allowedActions, payload.allowedActions, 'the primary grant must never become a member permission union');
});


test('the exact 128 MiB member and 256 MiB combined geometry boundary is accepted', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top'), viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const payload = federationBootstrap(); payload.fragmentSizeBytes = 134217728;
  for (const source of payload.modelSources) source.bootstrap.fragmentSizeBytes = 134217728;
  const received = receiveViewerBootstrap({ windowObject: viewer, allowedParentOrigins: [parent.origin] });
  const sent = connectViewerFrame({ targetWindow: viewer.peer(parent), targetOrigin: viewer.origin, payload });
  assert.equal((await received).modelSources.reduce((bytes, source) => bytes+source.bootstrap.fragmentSizeBytes, 0), 268435456);
  await sent;
});

function federationBootstrap() {
  const primary = { ...bootstrap(), allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST', 'VIEW_COMPONENT_PROPERTIES'],
    properties: `bimart_${'d'.repeat(64)}`, propertiesSizeBytes: 123, fragmentSizeBytes: 456 };
  const other = { ...bootstrap(), modelId: '22', revisionId: '33', session: 'bimsession_structure_source',
    fragment: `bimart_${'e'.repeat(64)}`, allowedActions: ['VIEW_MODEL'], fragmentSizeBytes: 789 };
  const geometryUnit = fragmentSha256 => ({ evidence: 'CONVERTER_GEOMETRY_FRAME', symbol: 'm', metersPerUnit: 1, fragmentSha256 });
  return { ...primary, modelSources: [
    { key: 'A', name: '建筑', discipline: 'A', fileName: 'architecture.ifc', geometryUnit: geometryUnit('f'.repeat(64)), bootstrap: { ...primary } },
    { key: 'S', name: '结构', discipline: 'S', fileName: 'structure.ifc', geometryUnit: geometryUnit('e'.repeat(64)), bootstrap: other },
  ] };
}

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
    messageListenerCount() { return listeners.size; },
    dispatchMessage(event) {
      for (const listener of listeners) listener(event);
    },
    peer(source) {
      if (!Object.hasOwn(this, 'parent')) this.parent = source;
      return {
        currentOrigin: origin,
        postMessage(data, targetOrigin, ports) {
          if (targetOrigin !== this.currentOrigin) return;
          this.publicMessages?.push?.({ data, origin: source.origin });
          const event = { data, source, origin: source.origin, ports: ports || [] };
          for (const listener of listeners) listener(event);
        },
        publicMessages: this.publicMessages,
      };
    },
    dispatchFrom(source, data, ports) {
      if (!Object.hasOwn(this, 'parent')) this.parent = source;
      this.publicMessages.push({ data, origin: source.origin });
      for (const listener of listeners) {
        listener({ data, source, origin: source.origin, ports: ports || [] });
      }
    },
  };
}

function trackAbortListeners(t, signal) {
  const listeners = new Set();
  const add = signal.addEventListener.bind(signal);
  const remove = signal.removeEventListener.bind(signal);
  t.mock.method(signal, 'addEventListener', (type, listener, options) => {
    if (type === 'abort') listeners.add(listener);
    return add(type, listener, options);
  });
  t.mock.method(signal, 'removeEventListener', (type, listener, options) => {
    if (type === 'abort') listeners.delete(listener);
    return remove(type, listener, options);
  });
  return listeners;
}

function trackTimers(t) {
  const timers = new Set();
  t.mock.method(globalThis, 'setTimeout', (callback) => {
    const timer = { callback };
    timers.add(timer);
    return timer;
  });
  t.mock.method(globalThis, 'clearTimeout', (timer) => timers.delete(timer));
  return timers;
}

function trackChannel(t) {
  const channel = new MessageChannel();
  const sent = [];
  let parentCloses = 0;
  let peerCloses = 0;
  const close = channel.port1.close.bind(channel.port1);
  const closePeer = channel.port2.close.bind(channel.port2);
  const post = channel.port1.postMessage.bind(channel.port1);
  t.mock.method(channel.port1, 'close', () => { parentCloses += 1; close(); });
  t.mock.method(channel.port2, 'close', () => { peerCloses += 1; closePeer(); });
  t.mock.method(channel.port1, 'postMessage', (...args) => {
    sent.push(args[0]);
    return post(...args);
  });
  return { channel, sent, parentCloseCount: () => parentCloses, peerCloseCount: () => peerCloses };
}

async function dispatchPeerMessage(channel, message) {
  const receive = channel.port1.onmessage;
  assert.equal(typeof receive, 'function');
  try {
    await new Promise((resolve) => {
      channel.port1.onmessage = (event) => { receive(event); resolve(); };
      channel.port2.postMessage(message);
    });
  } finally {
    if (channel.port1.onmessage !== null) channel.port1.onmessage = receive;
  }
}

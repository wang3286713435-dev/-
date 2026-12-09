import assert from 'node:assert/strict';
import test from 'node:test';

import {
  connectViewerFrame,
  receiveViewerBootstrap,
  receiveViewerConnection,
} from '../src/viewer-bootstrap-channel.mjs';
import {
  connectViewerFrame as collabConnectViewerFrame,
  receiveViewerConnection as collabReceiveViewerConnection,
} from '../../../collaboration-frontend/src/lib/employee-viewer-channel.mjs';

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

test('requires windowObject.parent and matching event.source even for an approved origin', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const sibling = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top', parent);

  const received = receiveViewerBootstrap({
    windowObject: viewer,
    allowedParentOrigins: [parent.origin],
    timeoutMs: 20,
  });

  const channel = new MessageChannel();
  viewer.dispatchFrom(sibling, {
    type: 'zhuoyu:bim-viewer:connect',
    protocolVersion: 1,
  }, [channel.port2]);

  await assert.rejects(received, /接收超时/);
  channel.port1.close();
  channel.port2.close();

  const selfParentViewer = fakeWindow('https://viewer.zhuoyusmart.top');
  selfParentViewer.parent = selfParentViewer;
  const selfParentReceived = receiveViewerBootstrap({
    windowObject: selfParentViewer,
    allowedParentOrigins: [selfParentViewer.origin],
    timeoutMs: 20,
  });
  const selfChannel = new MessageChannel();
  selfParentViewer.dispatchFrom(selfParentViewer, {
    type: 'zhuoyu:bim-viewer:connect',
    protocolVersion: 1,
  }, [selfChannel.port2]);
  await assert.rejects(selfParentReceived, /接收超时/);
  selfChannel.port1.close();
  selfChannel.port2.close();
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

test('supports enhanced single-model grants, canOmitDirectory, properties, metadata, and propertyRecordProof', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const modelOnlyPayload = {
    surface: 'collaboration',
    projectId: '844',
    modelId: `bmm_${'1'.repeat(64)}`,
    revisionId: `bmr_${'2'.repeat(64)}`,
    session: 'bimsession_model_only',
    fragment: `bimart_${'3'.repeat(64)}`,
    fragmentSizeBytes: 512,
    fragmentSha256: '4'.repeat(64),
    allowedActions: ['VIEW_MODEL'],
  };

  const deliveredModelOnly = receiveViewerBootstrap({
    windowObject: viewer,
    allowedParentOrigins: [parent.origin],
    timeoutMs: 1_000,
  });
  await connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload: modelOnlyPayload,
    timeoutMs: 1_000,
  });
  assert.deepEqual(await deliveredModelOnly, modelOnlyPayload);

  const fullPayload = {
    ...bootstrap(),
    fragmentSizeBytes: 1_024,
    fragmentSha256: '4'.repeat(64),
    allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST', 'VIEW_COMPONENT_PROPERTIES'],
    properties: `bimart_${'5'.repeat(64)}`,
    propertiesSizeBytes: 256,
    metadata: `bimart_${'6'.repeat(64)}`,
    metadataSizeBytes: 128,
    propertyRecordProof: {
      manifest: `bimart_${'7'.repeat(64)}`,
      manifestSizeBytes: 64,
      manifestSha256: '8'.repeat(64),
      fragmentSha256: '4'.repeat(64),
      propertiesSha256: '9'.repeat(64),
      artifactSetDigest: '0'.repeat(64),
    },
  };
  const deliveredFull = receiveViewerBootstrap({
    windowObject: viewer,
    allowedParentOrigins: [parent.origin],
    timeoutMs: 1_000,
  });
  await connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload: fullPayload,
    timeoutMs: 1_000,
  });
  assert.deepEqual(await deliveredFull, fullPayload);

  assert.throws(() => connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload: {
      ...modelOnlyPayload,
      allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST'],
    },
    timeoutMs: 50,
  }), /会话信息无效/);

  assert.throws(() => connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload: {
      ...bootstrap(),
      allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST'],
      properties: `bimart_${'5'.repeat(64)}`,
    },
    timeoutMs: 50,
  }), /属性查看未授权/);
});

test('supports bounded modelSources overlay capabilities and enforces isolation invariants', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const payload = overlayPayload();

  const delivered = receiveViewerBootstrap({
    windowObject: viewer,
    allowedParentOrigins: [parent.origin],
    timeoutMs: 1_000,
  });
  await connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload,
    timeoutMs: 1_000,
  });
  assert.deepEqual(await delivered, payload);

  assert.throws(() => connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload: {
      ...payload,
      modelSources: [payload.modelSources[0]],
    },
    timeoutMs: 50,
  }), /叠图成员数量无效/);

  assert.throws(() => connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload: {
      ...payload,
      modelSources: [
        payload.modelSources[0],
        {
          ...payload.modelSources[1],
          bootstrap: {
            ...payload.modelSources[1].bootstrap,
            projectId: '999',
          },
        },
      ],
    },
    timeoutMs: 50,
  }), /同一项目和访问端/);

  assert.throws(() => connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload: {
      ...payload,
      modelSources: [
        payload.modelSources[0],
        {
          ...payload.modelSources[1],
          bootstrap: {
            ...payload.modelSources[1].bootstrap,
            allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES'],
            properties: `bimart_${'f'.repeat(64)}`,
            propertiesSizeBytes: 120,
            propertyRecordProof: {
              ...payload.propertyRecordProof,
              manifest: payload.propertyRecordProof.manifest,
            },
          },
        },
      ],
    },
    timeoutMs: 50,
  }), /跨成员使用/);
});

test('supports AbortSignal cancellation on sender and receiver', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');

  const senderAbort = new AbortController();
  senderAbort.abort();
  await assert.rejects(connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload: bootstrap(),
    signal: senderAbort.signal,
    timeoutMs: 1_000,
  }), { code: 'VIEWER_FRAME_ABORTED' });

  const receiverAbort = new AbortController();
  const receiving = receiveViewerBootstrap({
    windowObject: viewer,
    allowedParentOrigins: [parent.origin],
    signal: receiverAbort.signal,
    timeoutMs: 1_000,
  });
  receiverAbort.abort();
  await assert.rejects(receiving, { code: 'VIEWER_FRAME_ABORTED' });

  const midAbort = new AbortController();
  const pendingSend = connectViewerFrame({
    targetWindow: viewer.peer(parent),
    targetOrigin: viewer.origin,
    payload: bootstrap(),
    signal: midAbort.signal,
    timeoutMs: 1_000,
  });
  midAbort.abort();
  await assert.rejects(pendingSend, { code: 'VIEWER_FRAME_ABORTED' });
});

test('maintains full protocol parity with collaboration-frontend employee-viewer-channel', async () => {
  const parent = fakeWindow('https://collab.zhuoyusmart.top');
  const viewer = fakeWindow('https://viewer.zhuoyusmart.top');
  const payloads = [bootstrap(), overlayPayload()];

  for (const payload of payloads) {
    const collabReceived = collabReceiveViewerConnection({
      windowObject: viewer,
      allowedParentOrigins: [parent.origin],
      timeoutMs: 1_000,
    });
    const runtimeSent = connectViewerFrame({
      targetWindow: viewer.peer(parent),
      targetOrigin: viewer.origin,
      payload,
      timeoutMs: 1_000,
    });
    const collabConn = await collabReceived;
    await runtimeSent;
    assert.deepEqual(collabConn.payload, payload);
    collabConn.close();

    const runtimeReceived = receiveViewerConnection({
      windowObject: viewer,
      allowedParentOrigins: [parent.origin],
      timeoutMs: 1_000,
    });
    const collabSent = collabConnectViewerFrame({
      targetWindow: viewer.peer(parent),
      targetOrigin: viewer.origin,
      payload,
      timeoutMs: 1_000,
    });
    const runtimeConn = await runtimeReceived;
    await collabSent;
    assert.deepEqual(runtimeConn.payload, payload);
    runtimeConn.close();
  }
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

function overlayPayload() {
  const slot = (ch) => `bimart_${ch.repeat(64)}`;
  const primary = {
    surface: 'collaboration',
    projectId: '844',
    modelId: '4',
    revisionId: '6',
    session: 'bimsession_primary',
    fragment: slot('1'),
    fragmentSizeBytes: 64,
    fragmentSha256: '7'.repeat(64),
    componentIndex: slot('2'),
    relations: slot('3'),
    allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST', 'VIEW_COMPONENT_PROPERTIES'],
    properties: slot('4'),
    propertiesSizeBytes: 128,
    propertyRecordProof: {
      manifest: slot('5'),
      manifestSizeBytes: 32,
      manifestSha256: '6'.repeat(64),
      fragmentSha256: '7'.repeat(64),
      propertiesSha256: '8'.repeat(64),
      artifactSetDigest: '9'.repeat(64),
    },
  };
  const secondary = {
    surface: 'collaboration',
    projectId: '844',
    modelId: '7',
    revisionId: '9',
    session: 'bimsession_secondary',
    fragment: slot('a'),
    fragmentSizeBytes: 32,
    allowedActions: ['VIEW_MODEL'],
  };
  return {
    ...primary,
    modelSources: [
      {
        key: 'primary',
        name: '建筑模型',
        discipline: 'ARCH',
        fileName: 'arch.ifc',
        geometryUnit: {
          evidence: 'CONVERTER_GEOMETRY_FRAME',
          fragmentSha256: '7'.repeat(64),
          symbol: 'm',
          metersPerUnit: 1,
        },
        bootstrap: primary,
      },
      {
        key: 'secondary',
        name: '结构模型',
        discipline: 'STRUCT',
        fileName: 'struct.ifc',
        bootstrap: secondary,
      },
    ],
  };
}

function fakeWindow(origin, initialParent = null) {
  const listeners = new Set();
  const win = {
    origin,
    parent: initialParent,
    publicMessages: [],
    addEventListener(type, listener) {
      if (type === 'message') listeners.add(listener);
    },
    removeEventListener(type, listener) {
      if (type === 'message') listeners.delete(listener);
    },
    peer(source) {
      if (win.parent === null) win.parent = source;
      return {
        currentOrigin: origin,
        postMessage(data, targetOrigin, ports) {
          if (targetOrigin !== this.currentOrigin) return;
          this.publicMessages?.push?.({ data, origin: source.origin });
          const event = { data, origin: source.origin, source, ports: ports || [] };
          for (const listener of listeners) listener(event);
        },
        publicMessages: this.publicMessages,
      };
    },
    dispatchFrom(source, data, ports) {
      this.publicMessages.push({ data, origin: source.origin });
      for (const listener of listeners) {
        listener({ data, origin: source.origin, source, ports: ports || [] });
      }
    },
  };
  return win;
}

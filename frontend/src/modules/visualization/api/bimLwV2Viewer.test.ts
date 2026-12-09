import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { connectViewerFrame } from '@zhuoyu/bim-viewer-runtime/bootstrap-channel';
import type { ViewerArtifactCode, ViewerAction } from '@zhuoyu/platform-contracts';

import {
  buildDataHubBimLwViewerBootstrap,
  buildDataHubBimLwViewerUrl
} from './bimLwV2Viewer';

test('builds a static isolated Viewer URL without capability material', () => {
  const url = buildDataHubBimLwViewerUrl(
    '505',
    '74',
    '73341',
    'bimsession_opaque',
    [
      artifact('FRAGMENTS_MODEL', 'bimart_' + 'a'.repeat(64)),
      artifact('COMPONENT_INDEX', 'bimart_' + 'b'.repeat(64)),
      artifact('RELATIONS', 'bimart_' + 'c'.repeat(64))
    ]
  );

  assert.match(
    url,
    /^https:\/\/viewer\.zhuoyusmart\.top\/bim-viewer\.html$/
  );
  assert.doesNotMatch(url, /505|74|73341|bimsession_|bimart_/);
  assert.doesNotMatch(url, /\?/);
  assert.doesNotMatch(url, /#/);
  assert.doesNotMatch(url, /Authorization|accessToken|objectKey|bucket/);
});

test('refuses an incomplete immutable Viewer package', () => {
  assert.throws(
    () => buildDataHubBimLwViewerUrl(
      '505', '74', '73341', 'bimsession_opaque',
      [artifact('FRAGMENTS_MODEL', 'bimart_' + 'a'.repeat(64))]
    ),
    /轻量化产物不完整/
  );
});

test('allows omitting component index and relations when allowedActions grants only VIEW_MODEL', () => {
  const fragmentOnly = [artifact('FRAGMENTS_MODEL', 'bimart_' + 'a'.repeat(64), 2048)];
  const url = buildDataHubBimLwViewerUrl(
    '505',
    '74',
    '73341',
    'bimsession_opaque',
    fragmentOnly,
    ['VIEW_MODEL']
  );
  assert.equal(url, 'https://viewer.zhuoyusmart.top/bim-viewer.html');

  const bootstrap = buildDataHubBimLwViewerBootstrap({
    projectId: '505',
    modelId: '74',
    revisionId: '73341',
    launch: { allowedActions: ['VIEW_MODEL'] },
    session: { sessionHandle: 'bimsession_opaque', allowedActions: ['VIEW_MODEL'] },
    catalog: {
      artifacts: [
        ...fragmentOnly,
        artifact('PROPERTIES', 'bimart_' + 'e'.repeat(64), 512)
      ]
    }
  });

  assert.deepEqual(bootstrap.allowedActions, ['VIEW_MODEL']);
  assert.equal(bootstrap.fragment, 'bimart_' + 'a'.repeat(64));
  assert.equal(bootstrap.fragmentSizeBytes, 2048);
  assert.equal(bootstrap.fragmentSha256, 'd'.repeat(64));
  assert.equal('componentIndex' in bootstrap, false);
  assert.equal('relations' in bootstrap, false);
  assert.equal('properties' in bootstrap, false);
});

test('requires full directory and property slots when VIEW_COMPONENT_LIST and VIEW_COMPONENT_PROPERTIES are granted', () => {
  const allowedActions: ViewerAction[] = [
    'VIEW_MODEL',
    'VIEW_COMPONENT_LIST',
    'VIEW_COMPONENT_PROPERTIES'
  ];
  const baseArtifacts = [
    artifact('FRAGMENTS_MODEL', 'bimart_' + 'a'.repeat(64), 4096),
    artifact('COMPONENT_INDEX', 'bimart_' + 'b'.repeat(64), 256),
    artifact('RELATIONS', 'bimart_' + 'c'.repeat(64), 128)
  ];

  assert.throws(
    () => buildDataHubBimLwViewerUrl(
      '505', '74', '73341', 'bimsession_opaque', baseArtifacts, allowedActions
    ),
    /轻量化产物不完整/
  );

  const fullArtifacts = [
    ...baseArtifacts,
    artifact('PROPERTIES', 'bimart_' + 'e'.repeat(64), 1024),
    artifact('MODEL_METADATA', 'bimart_' + 'f'.repeat(64), 64)
  ];

  const url = buildDataHubBimLwViewerUrl(
    '505', '74', '73341', 'bimsession_opaque', fullArtifacts, allowedActions
  );
  assert.equal(url, 'https://viewer.zhuoyusmart.top/bim-viewer.html');

  const bootstrap = buildDataHubBimLwViewerBootstrap({
    projectId: '505',
    modelId: '74',
    revisionId: '73341',
    launch: { allowedActions },
    session: { sessionHandle: 'bimsession_opaque', allowedActions },
    catalog: { artifacts: fullArtifacts }
  });

  assert.deepEqual(bootstrap.allowedActions, allowedActions);
  assert.equal(bootstrap.componentIndex, 'bimart_' + 'b'.repeat(64));
  assert.equal(bootstrap.relations, 'bimart_' + 'c'.repeat(64));
  assert.equal(bootstrap.properties, 'bimart_' + 'e'.repeat(64));
  assert.equal(bootstrap.propertiesSizeBytes, 1024);
  assert.equal(bootstrap.metadata, 'bimart_' + 'f'.repeat(64));
  assert.equal(bootstrap.metadataSizeBytes, 64);
});

test('bootstrap payload is accepted by @zhuoyu/bim-viewer-runtime connectViewerFrame for both VIEW_MODEL and full inspection', async () => {
  const cases = [
    {
      allowedActions: ['VIEW_MODEL'] as ViewerAction[],
      artifacts: [artifact('FRAGMENTS_MODEL', 'bimart_' + 'a'.repeat(64), 2048)]
    },
    {
      allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST', 'VIEW_COMPONENT_PROPERTIES'] as ViewerAction[],
      artifacts: [
        artifact('FRAGMENTS_MODEL', 'bimart_' + 'a'.repeat(64), 4096),
        artifact('COMPONENT_INDEX', 'bimart_' + 'b'.repeat(64), 256),
        artifact('RELATIONS', 'bimart_' + 'c'.repeat(64), 128),
        artifact('PROPERTIES', 'bimart_' + 'e'.repeat(64), 1024)
      ]
    }
  ];

  for (const entry of cases) {
    const payload = buildDataHubBimLwViewerBootstrap({
      projectId: '505',
      modelId: '74',
      revisionId: '73341',
      launch: { allowedActions: entry.allowedActions },
      session: { sessionHandle: 'bimsession_opaque', allowedActions: entry.allowedActions },
      catalog: { artifacts: entry.artifacts }
    });
    const controller = new AbortController();
    const channel = new MessageChannel();
    const targetWindow = {
      postMessage(_message: unknown, _origin: string, ports?: Transferable[]) {
        const port = ports?.[0] as MessagePort;
        port.onmessage = (event) => {
          if (event.data?.type === 'zhuoyu:bim-viewer:bootstrap') {
            assert.deepEqual(event.data.payload.allowedActions, entry.allowedActions);
            port.postMessage({ type: 'zhuoyu:bim-viewer:accepted' });
          }
        };
        port.postMessage({ type: 'zhuoyu:bim-viewer:ready' });
      }
    } as unknown as Window;
    await connectViewerFrame({
      targetWindow,
      targetOrigin: 'https://viewer.zhuoyusmart.top',
      payload,
      createChannel: () => channel,
      timeoutMs: 1_000,
      signal: controller.signal
    });
  }
});

test('grants same-origin only to the dedicated cross-origin Viewer host', () => {
  const component = readFileSync(
    new URL('../components/BimLwV2Viewer.vue', import.meta.url),
    'utf8'
  );
  assert.match(component, /sandbox="allow-scripts allow-same-origin"/);
  assert.match(component, /https:\/\/viewer\.zhuoyusmart\.top/);
  assert.match(component, /connectViewerFrame/);
  assert.match(component, /buildDataHubBimLwViewerBootstrap/);
});

function artifact(artifactCode: ViewerArtifactCode, artifactHandle: string, sizeBytes = 1) {
  return {
    artifactCode,
    artifactHandle,
    contentType: 'application/octet-stream',
    sizeBytes,
    checksum: 'd'.repeat(64),
    rangeSupported: true
  };
}

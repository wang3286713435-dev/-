import assert from 'node:assert/strict';
import test from 'node:test';
import { createApp, shallowRef } from 'vue';
import {
  projectOverlayReceiverKey,
  useProjectOverlayReceiver,
  type AttestedProjectOverlayReceiver
} from './project-overlay-receiver';

test('the ordinary Collab app has no overlay receiver without explicit paired composition', () => {
  const ordinaryApp = createApp({});
  assert.equal(ordinaryApp.runWithContext(useProjectOverlayReceiver), null);
});

test('only the supplying app receives the pair and can revoke it reactively', () => {
  const pairedApp = createApp({});
  const ordinaryApp = createApp({});
  const receiver: AttestedProjectOverlayReceiver = Object.freeze({
    origin: 'https://viewer.fixture.test',
    frameUrl: 'https://viewer.fixture.test/paired/bim-viewer.html',
    connect: async () => assert.fail('injection must not open a Viewer')
  });
  const activePair = shallowRef<AttestedProjectOverlayReceiver | null>(receiver);
  pairedApp.provide(projectOverlayReceiverKey, activePair);
  const received = pairedApp.runWithContext(useProjectOverlayReceiver);
  assert.equal(received?.value, receiver);
  assert.equal(ordinaryApp.runWithContext(useProjectOverlayReceiver), null);
  activePair.value = null;
  assert.equal(received?.value, null);
});

test('the ordinary build pair is a default, never an override for a revoked explicit provider', () => {
  const ordinary = createApp({});
  const paired = createApp({});
  const disabled = createApp({});
  const release = Object.freeze({origin:'https://viewer.fixture.test', frameUrl:'https://viewer.fixture.test/current/bim-viewer.html',
    connect: async () => assert.fail('resolving the default must not open a Viewer')});
  const fallback = shallowRef<AttestedProjectOverlayReceiver | null>(release);
  const override = shallowRef<AttestedProjectOverlayReceiver | null>(null);
  paired.provide(projectOverlayReceiverKey, override);
  disabled.provide(projectOverlayReceiverKey, null);
  assert.equal(ordinary.runWithContext(() => useProjectOverlayReceiver(fallback)), fallback);
  assert.equal(paired.runWithContext(() => useProjectOverlayReceiver(fallback)), override);
  assert.equal(disabled.runWithContext(() => useProjectOverlayReceiver(fallback)), null);
});

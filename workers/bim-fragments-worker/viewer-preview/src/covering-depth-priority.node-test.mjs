import assert from 'node:assert/strict';
import test from 'node:test';

import {
  COVERING_DEPTH_CUSTOM_ID,
  CoveringDepthPriorityController,
} from './covering-depth-priority.mjs';

class FakeEvent {
  handlers = new Set();

  add(handler) {
    this.handlers.add(handler);
  }

  remove(handler) {
    this.handlers.delete(handler);
  }
}

test('applies polygon offset only to the relation-backed covering material', async () => {
  const ordinary = { userData: {}, needsUpdate: false };
  const covering = {
    userData: { customId: COVERING_DEPTH_CUSTOM_ID },
    needsUpdate: false,
  };
  const highlightCalls = [];
  const model = {
    highlight: async (...args) => highlightCalls.push(args),
    tiles: Object.assign(new Map([
      [1, { material: [ordinary, covering] }],
    ]), {
      onItemSet: new FakeEvent(),
      onItemUpdated: new FakeEvent(),
    }),
    onViewUpdated: new FakeEvent(),
  };
  const controller = new CoveringDepthPriorityController({
    model,
    localIds: new Set([38052]),
    createColor: (value) => value,
    renderedFaces: 0,
  });

  const result = await controller.apply('#A89983');

  assert.equal(result, true);
  assert.deepEqual(highlightCalls[0][0], [38052]);
  assert.equal(highlightCalls[0][1].customId, COVERING_DEPTH_CUSTOM_ID);
  assert.equal(highlightCalls[0][1].preserveOriginalMaterial, true);
  assert.deepEqual(highlightCalls[0][1]._explicitProps, [
    'customId',
    'depthTest',
    'depthWrite',
    'renderedFaces',
    'opacity',
    'transparent',
  ]);
  assert.equal(highlightCalls[0][1]._explicitProps.includes('color'), false);
  assert.equal(covering.polygonOffset, true);
  assert.equal(covering.polygonOffsetFactor, -2);
  assert.equal(covering.polygonOffsetUnits, -2);
  assert.equal(covering.depthTest, true);
  assert.equal(covering.depthWrite, true);
  assert.equal(covering.needsUpdate, true);
  assert.equal(ordinary.polygonOffset, undefined);
});

test('falls back without blocking the viewer when native highlight is unavailable', async () => {
  const failures = [];
  const model = {
    highlight: async () => {
      throw new Error('native material rejected');
    },
    tiles: Object.assign(new Map(), {
      onItemSet: new FakeEvent(),
      onItemUpdated: new FakeEvent(),
    }),
    onViewUpdated: new FakeEvent(),
  };
  const controller = new CoveringDepthPriorityController({
    model,
    localIds: [38052],
    createColor: (value) => value,
    renderedFaces: 0,
    onFallback: (error) => failures.push(error.message),
  });

  assert.equal(await controller.apply('#A89983'), false);
  assert.equal(controller.state, 'FALLBACK');
  assert.deepEqual(failures, ['native material rejected']);
});

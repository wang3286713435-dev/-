import assert from 'node:assert/strict';
import test from 'node:test';

import { NativeSelectionController } from './native-selection-controller.mjs';

function deferred() {
  let resolve;
  const promise = new Promise((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

test('selects with the native model color API and never creates an overlay mesh', async () => {
  const calls = [];
  const model = {
    setColor: async (localIds, color) => calls.push(['setColor', localIds, color]),
  };
  const fragments = {
    update: async (force) => calls.push(['update', force]),
  };
  const controller = new NativeSelectionController({
    model,
    fragments,
    resolveBaseColor: () => '#8FA1B3',
    createColor: (value) => value,
  });

  const result = await controller.select({
    stableId: 'ifc-guid-a',
    pickedLocalId: 11,
    localIds: [12, 11, 12],
    color: '#FFD400',
  });

  assert.deepEqual(result, { accepted: true, mode: 'NATIVE_COLOR' });
  assert.deepEqual(calls, [
    ['setColor', [11, 12], '#FFD400'],
    ['update', true],
  ]);
  assert.equal(controller.current.stableId, 'ifc-guid-a');
});

test('accepts only the latest selection when an earlier native update is late', async () => {
  const firstPaint = deferred();
  const firstPaintStarted = deferred();
  const calls = [];
  const model = {
    setColor: async (localIds, color) => {
      calls.push(['setColor', localIds, color]);
      if (localIds[0] === 11) {
        firstPaintStarted.resolve();
        await firstPaint.promise;
      }
    },
  };
  const fragments = { update: async () => calls.push(['update']) };
  const controller = new NativeSelectionController({
    model,
    fragments,
    resolveBaseColor: () => '#8FA1B3',
    createColor: (value) => value,
  });

  const stale = controller.select({
    stableId: 'ifc-guid-a',
    localIds: [11],
    color: '#FFD400',
  });
  await firstPaintStarted.promise;
  const latest = controller.select({
    stableId: 'ifc-guid-b',
    localIds: [21],
    color: '#FFD400',
  });
  firstPaint.resolve();

  assert.deepEqual(await stale, { accepted: false, mode: 'NATIVE_COLOR' });
  assert.deepEqual(await latest, { accepted: true, mode: 'NATIVE_COLOR' });
  assert.equal(controller.current.stableId, 'ifc-guid-b');
  assert.deepEqual(calls, [
    ['setColor', [11], '#FFD400'],
    ['setColor', [11], '#8FA1B3'],
    ['setColor', [21], '#FFD400'],
    ['update'],
  ]);
});

test('clears a semantic selection by restoring every local ID to its category color', async () => {
  const calls = [];
  const controller = new NativeSelectionController({
    model: {
      setColor: async (localIds, color) => calls.push(['setColor', localIds, color]),
    },
    fragments: { update: async (force) => calls.push(['update', force]) },
    resolveBaseColor: (localId) => localId === 11 ? '#5B8DB8' : '#6FA493',
    createColor: (value) => value,
  });
  await controller.select({
    stableId: 'ifc-guid-a',
    localIds: [11, 12],
    color: '#FFD400',
  });
  calls.length = 0;

  const result = await controller.clear();

  assert.equal(result, true);
  assert.deepEqual(calls, [
    ['setColor', [11], '#5B8DB8'],
    ['setColor', [12], '#6FA493'],
    ['update', true],
  ]);
  assert.equal(controller.current, null);
});

test('switches selections by restoring the previous semantic component in one update', async () => {
  const calls = [];
  const controller = new NativeSelectionController({
    model: {
      setColor: async (localIds, color) => calls.push(['setColor', localIds, color]),
    },
    fragments: { update: async (force) => calls.push(['update', force]) },
    resolveBaseColor: () => '#5B8DB8',
    createColor: (value) => value,
  });
  await controller.select({
    stableId: 'ifc-guid-a',
    localIds: [11, 12],
    color: '#FFD400',
  });
  calls.length = 0;

  await controller.select({
    stableId: 'ifc-guid-b',
    localIds: [21],
    color: '#FFD400',
  });

  assert.deepEqual(calls, [
    ['setColor', [21], '#FFD400'],
    ['setColor', [11, 12], '#5B8DB8'],
    ['update', true],
  ]);
});

test('rolls back a failed switch and keeps the previous stable selection', async () => {
  const calls = [];
  let failPreviousRestore = true;
  const controller = new NativeSelectionController({
    model: {
      setColor: async (localIds, color) => {
        calls.push(['setColor', localIds, color]);
        if (localIds[0] === 11 && color === '#5B8DB8' && failPreviousRestore) {
          failPreviousRestore = false;
          throw new Error('tile material update failed');
        }
      },
    },
    fragments: { update: async (force) => calls.push(['update', force]) },
    resolveBaseColor: () => '#5B8DB8',
    createColor: (value) => value,
  });
  await controller.select({
    stableId: 'ifc-guid-a',
    localIds: [11],
    color: '#FFD400',
  });
  calls.length = 0;

  await assert.rejects(controller.select({
    stableId: 'ifc-guid-b',
    localIds: [21],
    color: '#FFD400',
  }), /tile material update failed/);

  assert.equal(controller.current.stableId, 'ifc-guid-a');
  assert.deepEqual(calls.slice(-3), [
    ['setColor', [21], '#5B8DB8'],
    ['setColor', [11], '#FFD400'],
    ['update', true],
  ]);
});

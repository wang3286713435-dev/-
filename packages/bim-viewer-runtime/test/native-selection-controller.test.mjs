import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { readFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';
import { Worker as NodeWorker } from 'node:worker_threads';
import { NativeSelectionController } from '../src/native-selection-controller.mjs';

function deferred() {
  let resolve, reject;
  const promise = new Promise((done, fail) => { resolve = done; reject = fail; });
  return { promise, resolve, reject };
}

function harness() {
  const colors = new Map(), calls = [];
  const state = { paint: null, update: null };
  const base = (id) => id === 12 ? '#6FA493' : '#5B8DB8';
  const controller = new NativeSelectionController({
    model: { async setColor(ids, color) {
      calls.push(['paint', [...ids], color]);
      for (const id of ids) colors.set(id, color);
      await state.paint?.(ids, color);
    } },
    fragments: { async update(force) { calls.push(['update', force]); await state.update?.(); } },
    resolveBaseColor: base, createColor: (value) => value,
  });
  const select = (stableId, localIds, color = '#FFD400') => controller.select({ stableId, localIds, color });
  return { controller, colors, calls, state, base, select };
}

test('cancelPending increments the epoch without clearing an already stable selection or colors', async () => {
  const { controller, calls, select, colors } = harness();
  await select('a', [11, 12]); const stable = controller.current;
  const count = calls.length, generation = controller.generation;
  controller.cancelPending();
  assert.equal(controller.generation, generation + 1);
  assert.equal(controller.current, stable);
  assert.equal(calls.length, count);
  assert.equal(colors.get(11), '#FFD400'); assert.equal(colors.get(12), '#FFD400');
});

test('cancellation during a late fragments update restores the previous stable selection including overlapping IDs', async () => {
  const { controller, select, state, colors, base, calls } = harness();
  await select('a', [11, 12]); const stable = controller.current;
  const started = deferred(), update = deferred();
  state.update = async () => { started.resolve(); await update.promise; };
  const obsolete = select('b', [12, 21]); await started.promise;
  controller.cancelPending(); state.update = null; update.resolve();
  assert.deepEqual(await obsolete, { accepted: false, mode: 'NATIVE_COLOR' });
  assert.equal(controller.current, stable);
  assert.equal(colors.get(11), '#FFD400'); assert.equal(colors.get(12), '#FFD400');
  assert.equal(colors.get(21), base(21));
  assert.equal(calls.filter(([kind]) => kind === 'update').length, 6, 'rollback after a visible update must complete both native view rounds');
});

test('a clear cancelled during its late visible update cannot erase the stable selection', async () => {
  const { controller, select, state, colors } = harness();
  await select('a', [11, 12]); const stable = controller.current;
  const started = deferred(), update = deferred();
  state.update = async () => { started.resolve(); await update.promise; };
  const obsolete = controller.clear(); await started.promise;
  controller.cancelPending(); state.update = null; update.resolve();
  assert.equal(await obsolete, false);
  assert.equal(controller.current, stable);
  assert.equal(colors.get(11), '#FFD400'); assert.equal(colors.get(12), '#FFD400');
});

test('a clear cancelled during base-color painting restores the stable highlight before returning false', async () => {
  const { controller, select, state, colors, base } = harness();
  await select('a', [11, 12]); const stable = controller.current;
  const started = deferred(), paint = deferred();
  state.paint = async (ids, color) => { if (ids.includes(11) && color === base(11)) {
    started.resolve(); await paint.promise;
  } };
  const obsolete = controller.clear(); await started.promise;
  controller.cancelPending(); state.paint = null; paint.resolve();
  assert.equal(await obsolete, false); assert.equal(controller.current, stable);
  assert.equal(colors.get(11), '#FFD400'); assert.equal(colors.get(12), '#FFD400');
});

test('a rejected obsolete native update is rolled back and reports unaccepted rather than surfacing a stale error', async () => {
  const { controller, select, state, colors, base } = harness();
  await select('a', [11]); const stable = controller.current;
  const started = deferred(), update = deferred();
  state.update = async () => { started.resolve(); await update.promise; };
  const obsolete = select('b', [21]); await started.promise;
  controller.cancelPending(); state.update = null; update.reject(new Error('obsolete renderer failure'));
  assert.deepEqual(await obsolete, { accepted: false, mode: 'NATIVE_COLOR' });
  assert.equal(controller.current, stable);
  assert.equal(colors.get(11), '#FFD400'); assert.equal(colors.get(21), base(21));
});

test('a native paint that mutates then rejects after cancellation cannot leave a temporary highlight', async () => {
  const { controller, select, state, colors, base } = harness();
  await select('a', [11]); const stable = controller.current;
  const started = deferred(), paint = deferred();
  state.paint = async (ids) => { if (ids.includes(21)) { started.resolve(); await paint.promise; } };
  const obsolete = select('b', [21]); await started.promise;
  controller.cancelPending(); state.paint = null; paint.reject(new Error('late paint failure'));
  assert.deepEqual(await obsolete, { accepted: false, mode: 'NATIVE_COLOR' });
  assert.equal(controller.current, stable);
  assert.equal(colors.get(21), base(21)); assert.equal(colors.get(11), '#FFD400');
});

test('a cancelled clear with a late restore failure re-highlights stable geometry and stays unaccepted', async () => {
  const { controller, select, state, colors, base } = harness();
  await select('a', [11, 12]); const stable = controller.current;
  const started = deferred(), paint = deferred();
  state.paint = async (ids, color) => { if (ids.includes(11) && color === base(11)) {
    started.resolve(); await paint.promise;
  } };
  const obsolete = controller.clear(); await started.promise;
  controller.cancelPending(); state.paint = null; paint.reject(new Error('late base restore failure'));
  assert.equal(await obsolete, false); assert.equal(controller.current, stable);
  assert.equal(colors.get(11), '#FFD400'); assert.equal(colors.get(12), '#FFD400');
});

test('a current clear restores every selected fragment to its category base color through two native view rounds', async () => {
  const { controller, select, colors, calls, base } = harness();
  await select('a', [12, 11, 12]); calls.length = 0;
  assert.equal(await controller.clear(), true);
  assert.equal(controller.current, null);
  assert.equal(colors.get(11), base(11)); assert.equal(colors.get(12), base(12));
  assert.deepEqual(calls, [['paint', [11], base(11)], ['paint', [12], base(12)], ['update', true], ['update', true]]);
});

async function realNativeStage() {
  const require = createRequire(new URL('../package.json', import.meta.url));
  const three = require('three');
  const sdk = await import(pathToFileURL(require.resolve('@thatopen/fragments').replace(/index\.cjs$/, 'index.mjs')));
  const oldWorker = Object.getOwnPropertyDescriptor(globalThis, 'Worker');
  const oldWindow = Object.getOwnPropertyDescriptor(globalThis, 'window');
  const workers = [];
  // Browser environment adapter only: executes the installed, unmodified SDK
  // Worker and its real MessagePort RPC in Node. No SDK/model methods mocked.
  globalThis.window = { innerWidth: 900, innerHeight: 560,
    devicePixelRatio: 1, screen: { width: 900, height: 560 } };
  globalThis.Worker = class {
    constructor(url) {
      this.worker = new NodeWorker(new URL('data:text/javascript,' + encodeURIComponent(`
        import { parentPort, workerData } from 'node:worker_threads';
        await import(workerData.url);
        parentPort.on('message', data => globalThis.onmessage({ data }));
      `)), { workerData: { url: String(url) }, execArgv: [] });
      workers.push(this.worker);
    }
    postMessage(...args) { this.worker.postMessage(...args); }
    terminate() { return this.worker.terminate(); }
  };
  const manager = new sdk.FragmentsModels(pathToFileURL(require.resolve('@thatopen/fragments/worker')).href,
    { maxWorkers: 2 });
  manager.settings.maxUpdateRate = 0;
  manager.settings.graphicsQuality = 1;
  const camera = new three.PerspectiveCamera(42, 900 / 560, 0.01, 1000);
  camera.position.set(5, 4, 10); camera.lookAt(5, 1, 0); camera.updateMatrixWorld(true);
  const close = async () => {
    try { await manager.dispose(); }
    finally {
      await Promise.all(workers.map((worker) => worker.terminate()));
      if (oldWorker) Object.defineProperty(globalThis, 'Worker', oldWorker); else delete globalThis.Worker;
      if (oldWindow) Object.defineProperty(globalThis, 'window', oldWindow); else delete globalThis.window;
    }
  };
  try {
    const bytes = new Uint8Array(await readFile(new URL('./fixtures/picking-prototype.frag', import.meta.url)));
    const model = await manager.load(bytes, { modelId: 'native-selection-regression', camera });
    model.useCamera(camera);
    await model.setLodMode(sdk.LodMode.ALL_VISIBLE); await manager.update(true);
    return { model, manager, three, sdk, close };
  } catch (error) { await close(); throw error; }
}

async function displayedColors(model, localId) {
  const result = [];
  for (const chunk of await model.getItemDrawChunks([localId])) {
    const mesh = model.tiles.get(chunk.tileId);
    if (!mesh?.visible) continue;
    const materials = Array.isArray(mesh.material) ? mesh.material : [mesh.material];
    for (let index = 0; index < chunk.position.length; index += 1) {
      for (const group of mesh.geometry.groups) {
        const start = Math.max(chunk.position[index], group.start);
        const end = Math.min(chunk.position[index] + chunk.size[index], group.start + group.count);
        if (end > start) result.push(materials[group.materialIndex].color.getHexString());
      }
    }
  }
  return result.sort();
}

test('real SDK restores category draw materials after native selection and focus LOD refresh', { timeout: 15000 }, async () => {
  const stage = await realNativeStage();
  try {
    const { model, manager, three, sdk } = stage;
    await model.setColor([16, 27], new three.Color('#8195A3'));
    await manager.update(true); await manager.update(true);
    const before = await displayedColors(model, 27);
    assert.ok(before.length > 0, 'actual SDK must draw component27 before testing restoration');
    assert.deepEqual(before, ['8195a3']);
    const controller = new NativeSelectionController({ model, fragments: manager,
      resolveBaseColor: () => '#8195A3', createColor: (value) => new three.Color(value) });
    for (let round = 0; round < 8; round += 1) {
      await controller.select({ stableId: 'fixture-b', localIds: [27], color: '#FFD400' });
      assert.deepEqual(await displayedColors(model, 27), ['ffd400']);
      await model.setLodMode(round % 2 ? sdk.LodMode.ALL_VISIBLE : sdk.LodMode.DEFAULT);
      await manager.update(true);
      assert.equal(await controller.clear(), true);
      assert.deepEqual(await displayedColors(model, 27), before,
        'clearing stable UI identity must restore the actual indexed draw material, not only worker color metadata');
    }
  } finally { await stage.close(); }
});

test('real SDK restores the latest category color while retaining unrelated native opacity', { timeout: 15000 }, async () => {
  const stage = await realNativeStage();
  try {
    const { model, manager, three } = stage;
    await model.setColor([27], new three.Color('#8195A3'));
    await model.setOpacity([27], 0.6); await manager.update(true); await manager.update(true);
    let baseColor = '#8195A3';
    const controller = new NativeSelectionController({ model, fragments: manager,
      resolveBaseColor: () => baseColor, createColor: (value) => new three.Color(value) });
    await controller.select({ stableId: 'fixture-b', localIds: [27], color: '#FFD400' });
    baseColor = '#6FA493';
    assert.equal(await controller.clear(), true);
    assert.deepEqual(await displayedColors(model, 27), ['6fa493']);
    const [highlight] = await model.getHighlight([27]);
    assert.equal(highlight.opacity, 0.6);
    assert.equal(highlight.transparent, true);
  } finally { await stage.close(); }
});

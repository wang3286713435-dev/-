import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import * as bounds from '../src/viewer-displayed-bounds.mjs';

const require = createRequire(new URL('../package.json', import.meta.url));
const three = require('three');

test('requires both public float-render and float-blending capabilities', () => {
  const renderer = { extensions: { has: (name) => name === 'EXT_color_buffer_float' } };
  assert.equal(bounds.supportsGpuDisplayedBounds(renderer), false);
  assert.equal(bounds.supportsGpuDisplayedBounds({ extensions: { has: () => true } }), true);
});

test('intersects public item chunks with visible material groups and the active draw range', () => {
  const ranges = bounds.intersectVisibleDrawRanges({
    chunk: { position: new Uint32Array([0, 12]), size: new Uint32Array([9, 12]) },
    groups: [
      { start: 0, count: 6, materialIndex: 0 },
      { start: 6, count: 12, materialIndex: 1 },
      { start: 18, count: 6, materialIndex: 0 },
    ],
    drawRange: { start: 3, count: 18 }, indexCount: 24,
    materials: [{ visible: true, opacity: 1 }, { visible: false, opacity: 1 }],
  });
  assert.deepEqual(ranges, [{ start: 3, count: 3 }, { start: 18, count: 3 }]);
});

test('reduces only public visible chunks, without CPU positions, and restores shared geometry state', async () => {
  const geometry = new three.BoxGeometry(1, 1, 1);
  geometry.computeBoundingBox();
  const oldGroups = geometry.groups.map((group) => ({ ...group }));
  delete geometry.attributes.position.array;
  delete geometry.index.array;
  const mesh = new three.Mesh(geometry, new three.MeshBasicMaterial());
  const object = new three.Group(); object.add(mesh); object.updateMatrixWorld(true);
  let currentTarget = null;
  let color = new three.Color('#112233');
  let reads = 0;
  let renders = 0;
  const renderer = {
    extensions: { has: () => true }, autoClear: true,
    getRenderTarget: () => currentTarget,
    setRenderTarget: (target) => { currentTarget = target; },
    getViewport: (out) => out.set(0, 0, 100, 100), setViewport() {},
    getScissor: (out) => out.set(0, 0, 100, 100), setScissor() {},
    getScissorTest: () => false, setScissorTest() {},
    getClearColor: (out) => out.copy(color), getClearAlpha: () => 1,
    setClearColor: (value) => { color = new three.Color(value); },
    clear() {},
    render(scene) {
      renders += 1;
      const points = scene.children.find((child) => child.isPoints);
      assert.equal(points.geometry, geometry);
      assert.equal(points.frustumCulled, false);
    },
    readRenderTargetPixels(_target, _x, _y, _w, _h, pixel) {
      pixel.set(reads++ === 0 ? [0, 0.2, 0.3, 1] : [1, 0.8, 0.9, 1]);
    },
  };
  const reader = bounds.createDisplayedBoundsReader({
    three, renderer, model: {
      object, tiles: new Map([[7, mesh]]),
      getVisible: async (ids) => ids.map(() => true),
      getItemDrawChunks: async () => [{ tileId: 7,
        position: new Uint32Array([0]), size: new Uint32Array([geometry.index.count]) }],
    }, getTransformVersion: () => 3,
  });
  const result = await reader.read([101]);
  assert.equal(result.version, 3);
  result.bounds.min.forEach((value, index) => assert.ok(Math.abs(value - [-0.5, -0.3, -0.2][index]) < 1e-6));
  result.bounds.max.forEach((value, index) => assert.ok(Math.abs(value - [0.5, 0.3, 0.4][index]) < 1e-6));
  assert.equal(renders, 2);
  assert.deepEqual(geometry.groups, oldGroups);
  assert.equal(currentTarget, null);
  assert.equal(color.getHexString(), '112233');
  assert.equal(renderer.autoClear, true);
  reader.dispose();
});

test('restores source groups even when a temporary Points constructor throws', async () => {
  const geometry = new three.BoxGeometry(1, 1, 1);
  geometry.computeBoundingBox();
  const oldGroups = geometry.groups.map((group) => ({ ...group }));
  const mesh = new three.Mesh(geometry, new three.MeshBasicMaterial());
  const object = new three.Group(); object.add(mesh);
  const renderer = {
    extensions: { has: () => true }, autoClear: true,
    getRenderTarget: () => null, setRenderTarget() {},
    getViewport: (out) => out.set(0, 0, 100, 100), setViewport() {},
    getScissor: (out) => out.set(0, 0, 100, 100), setScissor() {},
    getScissorTest: () => false, setScissorTest() {},
    getClearColor: (out) => out.set('#ffffff'), getClearAlpha: () => 1,
    setClearColor() {},
  };
  const reader = bounds.createDisplayedBoundsReader({
    three: { ...three, Points: class { constructor() { throw new Error('synthetic-construction-error'); } } },
    renderer, model: { object, tiles: new Map([[7, mesh]]),
      getVisible: async (ids) => ids.map(() => true),
      getItemDrawChunks: async () => [{ tileId: 7,
        position: new Uint32Array([0]), size: new Uint32Array([6]) }],
    }, getTransformVersion: () => 1,
  });
  await assert.rejects(reader.read([101]), /synthetic-construction-error/);
  assert.deepEqual(geometry.groups, oldGroups);
});

test('merges repeated chunks for one tile before drawing and restores after a render error', async () => {
  const geometry = new three.BoxGeometry(1, 1, 1); geometry.computeBoundingBox();
  const oldGroups = geometry.groups.map((group) => ({ ...group }));
  const mesh = new three.Mesh(geometry, new three.MeshBasicMaterial());
  const object = new three.Group(); object.add(mesh);
  const renderer = {
    extensions: { has: () => true }, autoClear: true,
    getRenderTarget: () => null, setRenderTarget() {},
    getViewport: (out) => out.set(0, 0, 1, 1), setViewport() {},
    getScissor: (out) => out.set(0, 0, 1, 1), setScissor() {},
    getScissorTest: () => false, setScissorTest() {},
    getClearColor: (out) => out.set('#ffffff'), getClearAlpha: () => 1,
    setClearColor() {}, clear() {},
    render(scene) {
      assert.equal(scene.children.length, 1);
      assert.deepEqual(geometry.groups.map(({ start, count }) => ({ start, count })), [
        { start: 0, count: 3 }, { start: 3, count: 3 },
      ]);
      throw new Error('after-merge-render-error');
    },
  };
  const reader = bounds.createDisplayedBoundsReader({ three, renderer,
    model: { object, tiles: new Map([[7, mesh]]),
      getVisible: async (ids) => ids.map(() => true), getItemDrawChunks: async () => [
      { tileId: 7, position: new Uint32Array([0]), size: new Uint32Array([3]) },
      { tileId: 7, position: new Uint32Array([3]), size: new Uint32Array([3]) },
    ] }, getTransformVersion: () => 1,
  });
  await assert.rejects(reader.read([101]), /after-merge-render-error/);
  assert.deepEqual(geometry.groups, oldGroups);
});

test('does not accept zero, missing, non-finite, or out-of-range GPU reduction pixels', () => {
  assert.throws(() => bounds.validateGpuBoundsPixels(new Float32Array(4), new Float32Array(4)), /INVALID_GPU_BOUNDS_RESULT/);
  assert.throws(() => bounds.validateGpuBoundsPixels(new Float32Array(4).fill(NaN), new Float32Array([1, 1, 1, 1])), /INVALID_GPU_BOUNDS_RESULT/);
  assert.throws(() => bounds.validateGpuBoundsPixels(new Float32Array([0, 0, 0, 1]), new Float32Array([2, 1, 1, 1])), /INVALID_GPU_BOUNDS_RESULT/);
  assert.doesNotThrow(() => bounds.validateGpuBoundsPixels(new Float32Array([0, 0.2, 0.3, 1]), new Float32Array([1, 0.8, 0.9, 1])));
});

test('rejects explicitly user-hidden items before consulting potentially stale draw chunks', async () => {
  let chunksRead = 0;
  const reader = bounds.createDisplayedBoundsReader({ three,
    renderer: { extensions: { has: () => true } },
    model: {
      getVisible: async (ids) => { assert.deepEqual(ids, [27]); return [false]; },
      getItemDrawChunks: async () => { chunksRead += 1; throw new Error('stale draw chunks must not be read'); },
    }, getTransformVersion: () => 1,
  });
  assert.equal(await reader.read([27]), null);
  assert.equal(chunksRead, 0);
});

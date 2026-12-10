import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import * as gpu from '../src/viewer-gpu-picking.mjs';

const require = createRequire(new URL('../package.json', import.meta.url));
const three = require('three');

function fakeStage() {
  const scene = new three.Scene();
  scene.background = new three.Color('#aabbcc');
  const originalBackground = scene.background;
  const object = new three.Group();
  const geometry = new three.BoxGeometry(1, 1, 1);
  geometry.setAttribute('id', new three.BufferAttribute(
    new Uint8Array(geometry.attributes.position.count * 4), 4, false,
  ));
  const material = new three.MeshStandardMaterial({
    side: three.DoubleSide, polygonOffset: true, polygonOffsetFactor: -2,
    polygonOffsetUnits: -2,
  });
  const mesh = new three.Mesh(geometry, material);
  object.add(mesh);
  scene.add(object);
  const camera = new three.PerspectiveCamera(42, 2, 0.02, 100);
  const projection = camera.projectionMatrix.clone();
  const priorTarget = { label: 'original-target' };
  let target = priorTarget;
  let viewport = new three.Vector4(3, 4, 30, 40);
  let scissor = new three.Vector4(5, 6, 50, 60);
  let scissorTest = true;
  let clearColor = new three.Color('#123456');
  let clearAlpha = 0.4;
  const renderer = {
    autoClear: true,
    xr: { enabled: false },
    renderCalls: 0,
    getDrawingBufferSize: (out) => out.set(200, 100),
    getRenderTarget: () => target,
    getActiveCubeFace: () => 0,
    getActiveMipmapLevel: () => 0,
    setRenderTarget: (value) => { target = value; },
    getViewport: (out) => out.copy(viewport),
    setViewport: (...args) => { viewport = args[0]?.isVector4 ? args[0].clone() : new three.Vector4(...args); },
    getScissor: (out) => out.copy(scissor),
    setScissor: (...args) => { scissor = args[0]?.isVector4 ? args[0].clone() : new three.Vector4(...args); },
    getScissorTest: () => scissorTest,
    setScissorTest: (value) => { scissorTest = value; },
    getClearColor: (out) => out.copy(clearColor),
    getClearAlpha: () => clearAlpha,
    setClearColor: (value, alpha) => {
      clearColor = new three.Color(value); clearAlpha = alpha;
    },
    clear() {},
    render() {
      this.renderCalls += 1;
      assert.notEqual(mesh.material, material);
      assert.equal(mesh.material.side, material.side);
      assert.equal(mesh.material.polygonOffsetFactor, -2);
      assert.equal(mesh.material.depthTest, material.depthTest);
      assert.equal(mesh.geometry, geometry);
      assert.equal(scene.background, null);
    },
    readRenderTargetPixels(_target, _x, _y, _w, _h, bytes) { bytes.set([0, 0, 0, 1]); },
  };
  const calls = [];
  const model = {
    object,
    async getLocalIdsFromItemIds(ids) { calls.push(ids); return [101]; },
    async getVisible(ids) { return ids.map(() => true); },
  };
  return {
    three, renderer, scene, camera, model, mesh, material, geometry,
    canvas: { getBoundingClientRect: () => ({ left: 10, top: 20, width: 200, height: 100 }) },
    getTransformVersion: () => 7,
    calls,
    assertRestored() {
      assert.equal(target, priorTarget);
      assert.equal(mesh.material, material);
      assert.equal(scene.background, originalBackground);
      assert.deepEqual(viewport.toArray(), [3, 4, 30, 40]);
      assert.deepEqual(scissor.toArray(), [5, 6, 50, 60]);
      assert.equal(scissorTest, true);
      assert.equal(clearColor.getHexString(), '123456');
      assert.equal(clearAlpha, 0.4);
      assert.equal(renderer.autoClear, true);
      assert.equal(camera.aspect, 2);
      assert.deepEqual(camera.projectionMatrix.toArray(), projection.toArray());
    },
  };
}

test('does not render or query SDK when the pointer is outside the canvas', async () => {
  let renders = 0;
  const picker = gpu.createGpuPicker({
    three, renderer: { render() { renders += 1; } },
    scene: new three.Scene(), camera: new three.PerspectiveCamera(),
    canvas: { getBoundingClientRect: () => ({ left: 10, top: 20, width: 100, height: 80 }) },
    model: { object: new three.Group(), getLocalIdsFromItemIds() { throw new Error('unexpected SDK query'); } },
    getTransformVersion: () => 1,
  });
  assert.equal(await picker.pick({ clientX: 9, clientY: 30 }), null);
  assert.equal(renders, 0);
  picker.dispose();
});

test('uses an exact ID render with existing geometry and restores all temporary drawing state', async () => {
  const stage = fakeStage();
  const picker = gpu.createGpuPicker(stage);
  assert.deepEqual(await picker.pick({ clientX: 110, clientY: 70 }), { localId: 101, version: 7 });
  assert.deepEqual(stage.calls, [[0]]);
  assert.equal(stage.renderer.renderCalls, 1);
  stage.assertRestored();
  picker.dispose();
});

test('discards delayed SDK mapping when the display version or picker lifecycle changes', async () => {
  const stage = fakeStage();
  let finish;
  let version = 7;
  stage.getTransformVersion = () => version;
  stage.model.getLocalIdsFromItemIds = () => new Promise((resolve) => { finish = resolve; });
  const picker = gpu.createGpuPicker(stage);
  const pending = picker.pick({ clientX: 110, clientY: 70 });
  stage.assertRestored();
  version = 8;
  picker.dispose();
  finish([101]);
  assert.equal(await pending, null);
});

test('fails closed for a visible LOD without public identity attributes', async () => {
  const stage = fakeStage();
  stage.mesh.geometry.deleteAttribute('id');
  const picker = gpu.createGpuPicker(stage);
  await assert.rejects(picker.pick({ clientX: 110, clientY: 70 }), /UNSUPPORTED_PICK_GEOMETRY/);
  assert.equal(stage.renderer.renderCalls, 0);
  stage.assertRestored();
});

test('reports only numeric readback diagnostics when explicitly requested by a probe', async () => {
  const stage = fakeStage();
  let diagnostic;
  const picker = gpu.createGpuPicker({ ...stage, onDiagnostic: (value) => { diagnostic = value; } });
  await picker.pick({ clientX: 110, clientY: 70 });
  assert.deepEqual(diagnostic, { rgba: [0, 0, 0, 1], itemId: 0, version: 7 });
});

test('does not silently pick through unsupported material alpha masks', async () => {
  const stage = fakeStage();
  stage.material.alphaMap = new three.Texture();
  const picker = gpu.createGpuPicker(stage);
  await assert.rejects(picker.pick({ clientX: 110, clientY: 70 }), /UNSUPPORTED_PICK_MATERIAL/);
  assert.equal(stage.renderer.renderCalls, 0);
  stage.assertRestored();
});

test('does not leak a target when renderer state capture fails before a draw', async () => {
  const stage = fakeStage();
  let created = 0;
  let released = 0;
  class Target extends three.WebGLRenderTarget {
    constructor(...args) {
      super(...args); created += 1;
      this.addEventListener('dispose', () => { released += 1; });
    }
  }
  stage.three = { ...three, WebGLRenderTarget: Target };
  stage.renderer.getClearColor = () => { throw new Error('state capture failed'); };
  const picker = gpu.createGpuPicker(stage);
  await assert.rejects(picker.pick({ clientX: 110, clientY: 70 }), /state capture failed/);
  assert.equal(created, released);
  assert.equal(stage.mesh.material, stage.material);
});

test('releases temporary GPU resources even when target restoration itself fails', async () => {
  const stage = fakeStage();
  let created = 0; let released = 0; let targetChanges = 0;
  class Target extends three.WebGLRenderTarget {
    constructor(...args) {
      super(...args); created += 1;
      this.addEventListener('dispose', () => { released += 1; });
    }
  }
  stage.three = { ...three, WebGLRenderTarget: Target };
  const setTarget = stage.renderer.setRenderTarget;
  stage.renderer.setRenderTarget = (...args) => {
    if (++targetChanges === 2) throw new Error('restore-target-failed');
    return setTarget(...args);
  };
  const picker = gpu.createGpuPicker(stage);
  await assert.rejects(picker.pick({ clientX: 110, clientY: 70 }), /restore-target-failed/);
  assert.equal(created, released);
  assert.equal(stage.mesh.material, stage.material);
});

test('does not return an explicitly user-hidden ID even if native draw groups are stale', async () => {
  const stage = fakeStage();
  stage.model.getVisible = async (ids) => { assert.deepEqual(ids, [101]); return [false]; };
  const picker = gpu.createGpuPicker(stage);
  assert.equal(await picker.pick({ clientX: 110, clientY: 70 }), null);
  stage.assertRestored();
});

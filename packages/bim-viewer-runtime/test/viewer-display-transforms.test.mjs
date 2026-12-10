import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
import { createViewerDisplayTransforms } from '../src/viewer-display-transforms.mjs';

const require = createRequire(new URL('../package.json', import.meta.url));
const three = require('three');
const near = (actual, expected) => assert.ok(Math.abs(actual - expected) < 1e-9, `${actual} != ${expected}`);

function fixture() {
  const root = new three.Group();
  const meshes = [];
  const sourceBox = new three.Box3(new three.Vector3(-5, -5, -5), new three.Vector3(5, 5, 5));
  const model = { object: root, get box() { return sourceBox.clone().applyMatrix4(root.matrixWorld); } };
  const add = (x, y = 0, z = 0) => {
    const mesh = new three.Object3D();
    mesh.isMesh = true;
    mesh.position.set(x, y, z);
    mesh.geometry = new Proxy({}, { get() { throw new Error('geometry arrays are not part of display transforms'); } });
    root.add(mesh);
    meshes.push(mesh);
    root.updateMatrixWorld(true);
    return mesh;
  };
  return { root, meshes, model, add };
}

test('a new LOD mesh at the same explosion progress does not cancel active component focus',async()=>{
  const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
  const start=source.indexOf('    onChange: ({ progress }) => {'),end=source.indexOf('\n    } });',start);
  assert(start>0&&end>start);
  let cancelled=0;
  const context={explosion:0,displayVersion:0,focusPreparationCount:0,focusDestination:{target:[1,2,3]},
    componentInteractions:{cancel(){}},clearSectionContours(){},invalidatePendingComponentWork(){},scheduleSectionAppearance(){},
    cancelComponentFocus(){cancelled++;},document:{documentElement:{dataset:{}}},renderLoop:{request(){}},
    explosionTarget:0,precisionMode:false,precisionDesired:false,setPrecisionGeometry(){}};
  const onChange=vm.runInNewContext(`({${source.slice(start,end)}\n}}).onChange`,context);
  const f=fixture();f.add(4);
  const display=createViewerDisplayTransforms({three,getModel:()=>f.model,getMeshes:()=>f.meshes,onChange});
  display.capture();cancelled=0;f.add(-4);display.refresh();
  assert.equal(cancelled,0,'ordinary view/LOD refresh must let the focus animation finish');
  display.apply(.5);assert(cancelled>0,'actual explosion changes still invalidate a running focus');display.dispose();
});

test('applies display-only offsets and restores the exact original local transform at zero', () => {
  const f = fixture();
  const mesh = f.add(4);
  mesh.rotation.set(0.2, 0.3, 0.4);
  mesh.scale.set(1.2, 0.8, 2);
  mesh.updateMatrix();
  const original = mesh.matrix.elements.slice();
  const originalPosition = mesh.position.toArray();
  const display = createViewerDisplayTransforms({ three, getModel: () => f.model, getMeshes: () => f.meshes });
  display.capture();
  display.apply(1);
  assert.ok(mesh.position.x > 4);
  assert.equal(display.currentProgress, 1);
  const snapshot = display.snapshot();
  assert.equal(snapshot.meshes.length, 1);
  assert.equal(snapshot.meshes[0].mesh, mesh);
  assert.equal(snapshot.meshes[0].visible, true);
  assert.notDeepEqual(snapshot.meshes[0].worldMatrix.elements, snapshot.meshes[0].baseWorldMatrix.elements);
  display.apply(0);
  assert.deepEqual(mesh.matrix.elements, original);
  assert.deepEqual(mesh.position.toArray(), originalPosition);
});

test('world explosion direction is converted through rotated and nonuniformly scaled parents for both matrix modes', () => {
  for (const autoUpdate of [true, false]) {
    const f = fixture();
    f.root.position.set(10, -7, 3);
    f.root.rotation.set(0.4, Math.PI / 2, 0.3);
    f.root.scale.set(2, 3, 4);
    const mesh = f.add(4, 1, 2);
    mesh.updateMatrix();
    mesh.matrixAutoUpdate = autoUpdate;
    const original = mesh.matrix.elements.slice();
    const center = f.model.box.getCenter(new three.Vector3());
    const before = mesh.getWorldPosition(new three.Vector3());
    const expected = before.clone().sub(center).normalize()
      .multiplyScalar(f.model.box.getSize(new three.Vector3()).length() * 0.14);
    const display = createViewerDisplayTransforms({ three, getModel: () => f.model, getMeshes: () => f.meshes });
    display.capture();
    display.apply(1);
    const actual = mesh.getWorldPosition(new three.Vector3()).sub(before);
    near(actual.x, expected.x);
    near(actual.y, expected.y);
    near(actual.z, expected.z);
    display.apply(0);
    assert.deepEqual(mesh.matrix.elements, original);
  }
});

test('LOD replacement replays progress once, drops removed meshes and reports ancestor visibility without retaining buffers', () => {
  const f = fixture();
  const old = f.add(4);
  const display = createViewerDisplayTransforms({ three, getModel: () => f.model, getMeshes: () => f.meshes });
  display.apply(0.5);
  f.root.remove(old);
  f.meshes.splice(0, 1);
  const replacement = f.add(1, 2, 3);
  const original = replacement.matrix.elements.slice();
  const beforeVersion = display.version;
  display.refresh();
  const after = replacement.position.toArray();
  assert.notDeepEqual(after, [1, 2, 3]);
  assert.equal(display.snapshot().meshes.length, 1);
  assert.equal(display.snapshot().meshes[0].mesh, replacement);
  assert.ok(display.version > beforeVersion);
  display.refresh();
  assert.deepEqual(replacement.position.toArray(), after);
  f.root.visible = false;
  assert.equal(display.snapshot().meshes[0].visible, false);
  display.apply(0);
  assert.deepEqual(replacement.matrix.elements, original);
});

function fakeRaf() {
  let nextId = 0;
  const callbacks = new Map();
  return {
    request: (callback) => { callbacks.set(++nextId, callback); return nextId; },
    cancel: (id) => callbacks.delete(id),
    step(time) { const batch = [...callbacks.values()]; callbacks.clear(); batch.forEach((callback) => callback(time)); },
    first: () => callbacks.values().next().value,
    get size() { return callbacks.size; },
  };
}

test('one 420ms linear animation is latest-wins even if a cancelled frame arrives late', () => {
  const f = fixture();
  f.add(4);
  const raf = fakeRaf();
  const updates = [];
  const display = createViewerDisplayTransforms({ three, getModel: () => f.model, getMeshes: () => f.meshes,
    requestFrame: raf.request, cancelFrame: raf.cancel, onChange: (event) => updates.push(event) });
  display.animate(1);
  assert.equal(raf.size, 1);
  raf.step(0);
  raf.step(210);
  near(display.currentProgress, 0.5);
  const cancelled = raf.first();
  display.animate(0.2);
  assert.equal(raf.size, 1);
  raf.step(210);
  raf.step(420);
  near(display.currentProgress, 0.35);
  cancelled(1000);
  near(display.currentProgress, 0.35);
  assert.equal(raf.size, 1);
  raf.step(630);
  near(display.currentProgress, 0.2);
  assert.equal(raf.size, 0);
  assert.ok(updates.every((event, index) => index === 0 || event.version > updates[index - 1].version));
});

test('invalid progress never corrupts transforms and dispose cancels late frames, restores bases and releases mesh references', () => {
  const f = fixture();
  const mesh = f.add(4);
  const original = mesh.matrix.elements.slice();
  const raf = fakeRaf();
  const display = createViewerDisplayTransforms({ three, getModel: () => f.model, getMeshes: () => f.meshes,
    requestFrame: raf.request, cancelFrame: raf.cancel });
  assert.throws(() => display.apply(NaN), /progress/);
  assert.throws(() => display.animate(Infinity), /progress/);
  assert.deepEqual(mesh.matrix.elements, original);
  display.animate(1);
  raf.step(0);
  raf.step(210);
  const late = raf.first();
  display.dispose();
  assert.equal(raf.size, 0);
  assert.deepEqual(mesh.matrix.elements, original);
  assert.equal(display.snapshot().meshes.length, 0);
  late(420);
  assert.deepEqual(mesh.matrix.elements, original);
  assert.equal(display.apply(1), false);
  assert.equal(display.animate(1), false);
  display.dispose();
});

test('an SDK transform replacement on the same mesh becomes the new exact base rather than being overwritten by stale state', () => {
  const f = fixture();
  const mesh = f.add(4);
  const display = createViewerDisplayTransforms({ three, getModel: () => f.model, getMeshes: () => f.meshes });
  display.apply(0.5);
  mesh.position.set(2, 3, 1);
  mesh.rotation.set(0.1, 0.4, 0.6);
  mesh.updateMatrix();
  const sdkBase = mesh.matrix.elements.slice();
  display.refresh();
  assert.notDeepEqual(mesh.position.toArray(), [2, 3, 1]);
  display.apply(0);
  assert.deepEqual(mesh.matrix.elements, sdkBase);
  const snapshot = display.snapshot();
  snapshot.meshes[0].baseMatrix.elements[12] = 999;
  assert.notEqual(display.snapshot().meshes[0].baseMatrix.elements[12], 999);
});

test('refresh ignores camera-only redraws and notifies only when mesh membership or base transforms change', () => {
  const f = fixture();
  const mesh = f.add(4);
  const changes = [];
  const display = createViewerDisplayTransforms({ three, getModel: () => f.model, getMeshes: () => f.meshes,
    onChange: (event) => changes.push(event) });
  display.apply(0.5);
  const version = display.version;
  const changeCount = changes.length;
  display.refresh();
  display.refresh();
  assert.equal(display.version, version);
  assert.equal(changes.length, changeCount);
  mesh.position.set(3, 2, 1);
  mesh.updateMatrix();
  display.refresh();
  assert.equal(display.version, version + 1);
  assert.equal(changes.length, changeCount + 1);
  f.add(2);
  display.refresh();
  assert.equal(display.version, version + 2);
  display.refresh();
  assert.equal(display.version, version + 2);
});

test('nested meshes each move once in world space regardless of enumeration order', () => {
  for (const reverse of [false, true]) {
    const f = fixture();
    f.root.rotation.set(0.2, 0.4, 0.3);
    f.root.scale.set(2, 3, 4);
    const parent = f.add(4, 1, 0);
    parent.rotation.set(0.3, 0.1, 0.2);
    const child = f.add(2, 1, 1);
    parent.add(child);
    f.root.updateWorldMatrix(true, true);
    if (reverse) f.meshes.reverse();
    const original = new Map(f.meshes.map((mesh) => [mesh, mesh.matrix.elements.slice()]));
    const before = new Map(f.meshes.map((mesh) => [mesh, mesh.getWorldPosition(new three.Vector3())]));
    const center = f.model.box.getCenter(new three.Vector3());
    const strength = f.model.box.getSize(new three.Vector3()).length() * 0.14;
    const display = createViewerDisplayTransforms({ three, getModel: () => f.model, getMeshes: () => f.meshes });
    display.apply(1);
    for (const mesh of f.meshes) {
      const expected = before.get(mesh).clone().sub(center).normalize().multiplyScalar(strength);
      const actual = mesh.getWorldPosition(new three.Vector3()).sub(before.get(mesh));
      near(actual.x, expected.x);
      near(actual.y, expected.y);
      near(actual.z, expected.z);
    }
    display.refresh();
    display.apply(0);
    for (const mesh of f.meshes) assert.deepEqual(mesh.matrix.elements, original.get(mesh));
  }
});

test('capture includes newly arrived LOD meshes at the current displayed progress without a second drift', () => {
  const f = fixture();
  f.add(4);
  const changes = [];
  const display = createViewerDisplayTransforms({ three, getModel: () => f.model, getMeshes: () => f.meshes,
    onChange: (event) => changes.push(event) });
  display.apply(0.5);
  const added = f.add(1, 2, 3);
  const original = added.matrix.elements.slice();
  const snapshot = display.capture();
  assert.notDeepEqual(added.position.toArray(), [1, 2, 3]);
  assert.equal(snapshot.meshes.length, 2);
  const displayed = added.position.toArray();
  const changeCount = changes.length;
  display.capture();
  assert.deepEqual(added.position.toArray(), displayed);
  assert.equal(changes.length, changeCount);
  display.apply(0);
  assert.deepEqual(added.matrix.elements, original);
});

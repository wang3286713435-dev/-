import test from 'node:test';
import assert from 'node:assert/strict';
import * as THREE from 'three';
import { createNativeExplosionController } from '../src/viewer-native-explosion.mjs';

function fixture({ editHook = null, onRenderModel = null, omitTransform = false, semanticGroups } = {}) {
  const calls = [], scene = new THREE.Scene(), camera = new THREE.PerspectiveCamera();
  const ids = [10, 20], originalPositions = [[-3, 0, 0], [3, 0, 0]];
  const boxes = [new THREE.Box3(new THREE.Vector3(-4, -1, -1), new THREE.Vector3(-2, 1, 1)),
    new THREE.Box3(new THREE.Vector3(2, -1, -1), new THREE.Vector3(4, 1, 1))];
  const core = { models: { list: new Map() }, editor: {} };
  const base = () => ({ modelId: 'source', parentModelId: null, deltaModelId: null, object: new THREE.Group(), camera,
    box: new THREE.Box3(new THREE.Vector3(-4, -1, -1), new THREE.Vector3(4, 1, 1)),
    async getItemsIdsWithGeometry() { return ids; },
    async getBoxes(requested) { return requested.map(id => boxes[ids.indexOf(id)].clone()); },
    async getGlobalTransforms() { return new Map(ids.filter((_, i) => !omitTransform || i === 0).map((id, i) => [100 + id, {
      position: originalPositions[i].slice(), xDirection: [1, 0, 0], yDirection: [0, 1, 0], itemId: id }])); },
  });
  let model = base(), deltaCounter = 0, active = model;
  scene.add(model.object); core.models.list.set(model.modelId, model);
  core.editor.edit = async (id, actions, config) => {
    calls.push({ type: 'edit', id, actions: structuredClone(actions), config });
    await editHook?.(actions);
    const delta = { modelId: `delta-${++deltaCounter}`, parentModelId: id, object: new THREE.Group(),
      async getGlobalTransforms() { throw new Error('A target must never accumulate from delta transforms'); } };
    core.models.list.set(delta.modelId, delta); model.object.add(delta.object); model.deltaModelId = delta.modelId;
  };
  core.editor.reset = async id => {
    calls.push({ type: 'reset', id });
    for (const [key, candidate] of core.models.list) if (candidate.parentModelId === id) {
      candidate.object.removeFromParent(); core.models.list.delete(key);
    }
  };
  core.disposeModel = async id => { calls.push({ type: 'disposeModel', id });
    core.models.list.get(id).object.removeFromParent(); core.models.list.delete(id); };
  core.load = async (bytes, options) => { calls.push({ type: 'load', bytes: [...bytes], options });
    model = base(); core.models.list.set(model.modelId, model); return model; };
  core.update = async () => {};
  const busy = [];
  const sourceBytes = new Uint8Array([1, 2, 3]);
  const controller = createNativeExplosionController({ fragments: core, getModel: () => active,
    sourceBytes, modelId: 'source', camera, debounceMs: 1, semanticGroups,
    onBusy(value) { busy.push(value); }, async onRenderModel(next, info) {
      active = next; await onRenderModel?.(next, info);
    } });
  return { controller, core, calls, sourceBytes, scene, busy, getActive: () => active, originalPositions };
}

test('duplicate nonzero input/change targets share the current edit and committed targets do not rebind or replay', async () => {
  let entered, release, renders = 0;
  const started = new Promise(resolve => { entered = resolve; });
  const blocked = new Promise(resolve => { release = resolve; });
  let edits = 0;
  const f = fixture({ editHook: async () => { if (++edits === 1) { entered(); await blocked; } },
    onRenderModel: () => { renders++; } });
  try {
    const input = f.controller.request(.5, { immediate: true });
    await started;
    const change = f.controller.request(.5, { immediate: true });
    release();
    const receipts = await Promise.all([input, change]);
    assert(receipts.every(receipt => receipt.status === 'APPLIED'), 'identical callers must observe the same successful target');
    assert.equal(f.calls.filter(call => call.type === 'edit').length, 1, 'one native allocation for identical in-flight targets');
    assert.equal(renders, 1, 'the same target must not replay its presentation callback');
    assert.deepEqual(f.busy, [true, false]);
    const before = f.calls.length;
    assert.equal((await f.controller.request(.5, { immediate: true })).status, 'APPLIED');
    assert.equal(f.calls.length, before, 'already committed nonzero targets must not reset or rebuild');
    assert.equal(renders, 1);
    assert.deepEqual(f.busy, [true, false]);
  } finally { release(); await f.controller.dispose(); }
});

test('one stable component spanning distinct localIds shares one nonzero rigid displacement', async () => {
  const f = fixture({ semanticGroups: new Map([['stable-component', [10, 20]]]) });
  f.getActive().box.max.y = 7;
  await f.controller.request(.5, { immediate: true });
  const edit = f.calls.find(call => call.type === 'edit');
  const shifts = edit.actions.map((action, i) => action.data.position.map((value, axis) => value - f.originalPositions[i][axis]));
  assert.deepEqual(shifts[0], shifts[1], 'different geometry ids must move as one business component');
  assert(new THREE.Vector3(...shifts[0]).length() > 0);
  await f.controller.dispose();
});

test('received semantic groups are immutable snapshots and malformed or foreign groups cannot edit geometry', async () => {
  const members = [10, 20], groups = new Map([['stable-component', members]]);
  const f = fixture({ semanticGroups: groups });
  groups.clear(); members.pop();
  await f.controller.request(.5, { immediate: true });
  const offsets = await f.controller.getWorldOffsets();
  assert.deepEqual(offsets.get(10), offsets.get(20));
  await f.controller.dispose();
  for (const bad of [new Map([['A', [10, 10]]]), new Map([['A', [10]], ['B', [10]]]), new Map([['A', [-1]]])]) {
    assert.throws(() => fixture({ semanticGroups: bad }), /semantic/i);
  }
  const foreign = fixture({ semanticGroups: new Map([['A', [10, 999]]]) });
  await assert.rejects(foreign.controller.request(.5, { immediate: true }), /foreign geometry/);
  assert.equal(foreign.calls.length, 0);
  await foreign.controller.dispose();
});

test('a changed semantic map returns to the old-basis zero before adopting the new group, while an equal map keeps its target', async () => {
  const f = fixture();
  await f.controller.request(.5, { immediate: true });
  assert.notDeepEqual((await f.controller.getWorldOffsets()).get(10), (await f.controller.getWorldOffsets()).get(20));
  const next = new Map([['stable-component', [10, 20]]]);
  const changed = await f.controller.setSemanticGroups(next, { resetToZero: true });
  assert.equal(changed.status, 'UPDATED'); assert.equal(f.controller.getProgress(), 0);
  assert.equal(f.calls.at(-1).type, 'load', 'source zero must finish before changing the direction basis');
  await f.controller.request(.5, { immediate: true });
  const offsets = await f.controller.getWorldOffsets(); assert.deepEqual(offsets.get(10), offsets.get(20));
  const count = f.calls.length;
  assert.equal((await f.controller.setSemanticGroups(new Map([['stable-component', [20, 10]]]), { resetToZero: true })).status, 'UNCHANGED');
  assert.equal(f.calls.length, count); assert.equal(f.controller.getProgress(), .5);
  await assert.rejects(f.controller.setSemanticGroups(new Map()), /zero/i);
  assert.equal(f.controller.getProgress(), .5);
  await f.controller.dispose();
});

test('group world displacement honors fresh parent placement, rotation, nonuniform scale and a 0.001 unit scale exactly once', async () => {
  const f = fixture({ semanticGroups: new Map([['whole', [10, 20]]]) });
  const source = f.getActive(), parent = new THREE.Group();
  const localBoxes = [new THREE.Box3(new THREE.Vector3(-4, -1, -1), new THREE.Vector3(-2, 1, 1)),
    new THREE.Box3(new THREE.Vector3(2, -1, -1), new THREE.Vector3(4, 1, 1))];
  const localBounds = new THREE.Box3(new THREE.Vector3(-4, -1, -1), new THREE.Vector3(4, 7, 1));
  Object.defineProperty(source, 'box', { get: () => localBounds.clone().applyMatrix4(source.object.matrixWorld) });
  source.getBoxes = async ids => ids.map(id => localBoxes[id === 10 ? 0 : 1].clone().applyMatrix4(source.object.matrixWorld));
  parent.position.set(100, -50, 3); parent.rotation.y = .2; parent.scale.setScalar(.001);
  source.object.position.set(6, -2, 3); source.object.rotation.z = .37; source.object.scale.set(2, .75, 1.5);
  parent.add(source.object); f.scene.add(parent);
  // Public SDK box getters do not update matrixWorld; no fixture refresh here.
  const world = new THREE.Matrix4().compose(parent.position, parent.quaternion, parent.scale)
    .multiply(new THREE.Matrix4().compose(source.object.position, source.object.quaternion, source.object.scale));
  const union = localBoxes.reduce((all, box) => all.union(box.clone().applyMatrix4(world)), new THREE.Box3());
  const bounds = localBounds.clone().applyMatrix4(world);
  const expected = union.getCenter(new THREE.Vector3()).sub(bounds.getCenter(new THREE.Vector3())).normalize()
    .multiplyScalar(bounds.getSize(new THREE.Vector3()).length() * .14);
  await f.controller.request(.5, { immediate: true });
  const offsets = await f.controller.getWorldOffsets();
  for (const id of [10, 20]) assert(new THREE.Vector3(...offsets.get(id)).distanceTo(expected) < 1e-12);
  for (const [index, action] of f.calls.find(call => call.type === 'edit').actions.entries()) {
    const shift = new THREE.Vector3(...action.data.position).sub(new THREE.Vector3(...f.originalPositions[index]))
      .applyMatrix3(new THREE.Matrix3().setFromMatrix4(world));
    assert(shift.distanceTo(expected.clone().multiplyScalar(.5)) < 1e-12);
  }
  await f.controller.dispose();
});

test('every part transform across grouped localIds receives the common shift while preserving its own orientation', async () => {
  const f = fixture({ semanticGroups: new Map([['whole', [10, 20]]]) });
  const model = f.getActive(), read = model.getGlobalTransforms.bind(model);
  const originals = await read();
  originals.set(510, { itemId: 10, position: [-2, 4, 1], xDirection: [0, 1, 0], yDirection: [-1, 0, 0] });
  originals.set(620, { itemId: 20, position: [4, 6, -1], xDirection: [0, 0, 1], yDirection: [0, 1, 0] });
  model.getGlobalTransforms = async () => structuredClone(originals);
  model.box.max.y = 7;
  await f.controller.request(.5, { immediate: true });
  const actions = f.calls.find(call => call.type === 'edit').actions;
  assert.equal(actions.length, 4);
  const shifts = actions.map(action => {
    const original = originals.get(action.localId);
    assert.deepEqual(action.data.xDirection, original.xDirection);
    assert.deepEqual(action.data.yDirection, original.yDirection);
    return new THREE.Vector3(...action.data.position).sub(new THREE.Vector3(...original.position));
  });
  for (const shift of shifts) assert(shift.distanceTo(shifts[0]) < 1e-12);
  assert(shifts[0].length() > 0);
  await f.controller.dispose();
});

test('animation offsets match the official edit in world space without exposing controller metadata', async () => {
  const f = fixture();
  const original = f.getActive();
  original.object.rotation.z = Math.PI / 2;
  original.object.scale.set(2, 3, 1);
  original.object.updateWorldMatrix(true, true);
  const linear = new THREE.Matrix3().setFromMatrix4(original.object.matrixWorld);
  await f.controller.request(0.5, { immediate: true });
  const offsets = await f.controller.getWorldOffsets();
  const edit = f.calls.find(call => call.type === 'edit');
  for (let i = 0; i < edit.actions.length; i++) {
    const action = edit.actions[i];
    const moved = new THREE.Vector3().fromArray(action.data.position)
      .sub(new THREE.Vector3().fromArray(f.originalPositions[i])).applyMatrix3(linear);
    assert(moved.distanceTo(new THREE.Vector3().fromArray(offsets.get(action.data.itemId)).multiplyScalar(0.5)) < 1e-12);
  }
  offsets.delete(10);
  assert.equal((await f.controller.getWorldOffsets()).size, 2);
  await f.controller.dispose();
});

test('second nonzero target uses immutable base transforms and zero publicly reloads an undetached source', async () => {
  const f = fixture();
  f.sourceBytes[0] = 99;
  const first = await f.controller.request(0.25, { immediate: true });
  assert.equal(first.status, 'APPLIED');
  assert.equal(f.getActive().parentModelId, 'source');
  await f.controller.request(0.5, { immediate: true });
  const edits = f.calls.filter(x => x.type === 'edit');
  assert.equal(edits.length, 2);
  for (let i = 0; i < 2; i++) for (let axis = 0; axis < 3; axis++) {
    const base = f.originalPositions[i][axis];
    assert(Math.abs((edits[1].actions[i].data.position[axis] - base)
      - 2 * (edits[0].actions[i].data.position[axis] - base)) < 1e-12);
  }
  assert.deepEqual(f.calls.map(x => x.type), ['edit', 'reset', 'edit']);
  assert.equal(f.core.models.list.size, 2, 'Only one base and one delta survive a completed target');
  await f.controller.request(0, { immediate: true });
  assert.deepEqual(f.calls.map(x => x.type), ['edit', 'reset', 'edit', 'reset', 'disposeModel', 'load']);
  assert.deepEqual(f.calls.find(x => x.type === 'load').bytes, [1, 2, 3]);
  assert.equal(f.core.models.list.size, 1);
  assert.equal(f.scene.children.length, 1);
  assert.equal(f.getActive().parentModelId, null);
  assert.equal(f.controller.getProgress(), 0);
  await f.controller.dispose();
  assert.equal(f.core.models.list.size, 1, 'The viewer owns final disposal of its base model');
});

test('rapid slider changes keep one in-flight edit and apply only the newest queued target', async () => {
  let entered, release;
  const started = new Promise(resolve => { entered = resolve; });
  const blocked = new Promise(resolve => { release = resolve; });
  let active = 0, maximum = 0, count = 0;
  const f = fixture({ editHook: async () => {
    active++; maximum = Math.max(maximum, active);
    if (++count === 1) { entered(); await blocked; }
    active--;
  } });
  const first = f.controller.request(0.1, { immediate: true });
  await started;
  const middle = f.controller.request(0.4);
  const latest = f.controller.request(0.8, { immediate: true });
  release();
  const results = await Promise.allSettled([first, middle, latest]);
  await f.controller.dispose();
  assert.equal(maximum, 1, 'There must never be concurrent full-model edit allocations');
  assert(results.every(result => result.status === 'fulfilled'));
  assert.equal(results[1].value.status, 'SUPERSEDED');
  assert.equal(results[2].value.status, 'APPLIED');
  assert.equal(f.calls.filter(call => call.type === 'edit').length, 2);
  assert.equal(f.controller.getProgress(), 0.8);
});

test('an edit failure reloads the unchanged source and a later target can still succeed', async () => {
  let edits = 0;
  const renders = [];
  const f = fixture({ editHook: () => { if (++edits === 2) throw new Error('Worker edit failed'); },
    onRenderModel: (_model, info) => { renders.push(info); } });
  await f.controller.request(0.25, { immediate: true });
  await assert.rejects(f.controller.request(0.5, { immediate: true }), /Worker edit failed/);
  assert.equal(f.controller.getProgress(), 0, 'A failed target must never become the reported committed value');
  assert.equal(f.core.models.list.size, 1);
  assert.equal(f.getActive().parentModelId, null);
  assert.equal(renders.at(-1).recovery, true);
  assert.equal(renders.at(-1).reloaded, true);
  assert.equal(f.controller.isBusy(), false);
  await f.controller.request(0.75, { immediate: true });
  assert.equal(f.controller.getProgress(), 0.75);
  assert.equal(f.core.models.list.size, 2);
  await f.controller.dispose();
});

test('missing semantic transform coverage fails before editing any source object', async () => {
  const f = fixture({ omitTransform: true });
  await assert.rejects(f.controller.request(0.5, { immediate: true }), /coverage/i);
  assert.equal(f.calls.filter(call => call.type === 'edit').length, 0);
  assert.equal(f.core.models.list.size, 1);
  assert.equal(f.controller.getProgress(), 0);
  await f.controller.dispose();
});

test('busy remains true until the caller reapplies its latest visibility and selection state', async () => {
  let entered, release;
  const started = new Promise(resolve => { entered = resolve; });
  const blocked = new Promise(resolve => { release = resolve; });
  const f = fixture({ onRenderModel: async () => { entered(); await blocked; } });
  const pending = f.controller.request(0.25, { immediate: true });
  await started;
  assert.equal(f.controller.isBusy(), true);
  assert.equal(f.controller.getProgress(), 0);
  assert.deepEqual(f.busy, [true]);
  release();
  await pending;
  assert.equal(f.controller.getProgress(), 0.25);
  assert.equal(f.controller.isBusy(), false);
  assert.deepEqual(f.busy, [true, false]);
  await f.controller.dispose();
});

test('dispose waits for an in-flight public edit and releases its delta without deleting the viewer base', async () => {
  let entered, release, renders = 0;
  const started = new Promise(resolve => { entered = resolve; });
  const blocked = new Promise(resolve => { release = resolve; });
  const f = fixture({ editHook: async () => { entered(); await blocked; }, onRenderModel: () => { renders++; } });
  const pending = f.controller.request(0.5, { immediate: true });
  await started;
  const disposal = f.controller.dispose();
  release();
  assert.equal((await pending).status, 'DISPOSED');
  await disposal;
  assert.equal(renders, 0);
  assert.equal(f.core.models.list.size, 1);
  assert.equal(f.calls.filter(call => call.type === 'disposeModel').length, 0);
  await assert.rejects(f.controller.request(0.8), /disposed/);
});

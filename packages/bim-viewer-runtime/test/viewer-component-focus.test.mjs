import test from 'node:test';
import assert from 'node:assert/strict';
import { computeComponentFocus, createComponentFocusController } from '../src/viewer-component-focus.mjs';

test('fits a component while retaining the current viewing direction', () => {
  const result = computeComponentFocus({
    bounds: { min: [-1, -2, -3], max: [1, 2, 3] },
    position: [20, 30, 40], target: [0, 0, 0], up: [0, 1, 0],
    verticalFovDegrees: 45, width: 1200, height: 800,
  });
  assert.ok(result);
  assert.deepEqual(result.target, [0, 0, 0]);
  for (let axis = 0; axis < 3; axis++) {
    assert.ok(Math.abs(result.position[axis] / result.distance
      - [20, 30, 40][axis] / Math.hypot(20, 30, 40)) < 1e-12);
  }
  assert.ok(result.distance > 3);
  assert.ok(result.near > 0 && result.far > result.near);
});

test('returns null for unusable bounds, viewport or camera rather than moving', () => {
  const valid = {
    bounds: { min: [-1, -1, -1], max: [1, 1, 1] },
    position: [0, 0, 10], target: [0, 0, 0],
    verticalFovDegrees: 45, width: 1200, height: 800,
  };
  for (const patch of [
    { bounds: null }, { bounds: { min: [2, 0, 0], max: [1, 1, 1] } },
    { bounds: { min: [0, 0, 0], max: [Infinity, 1, 1] } },
    { width: 0 }, { height: NaN }, { verticalFovDegrees: 180 },
    { padding: -0.1 }, { position: [0, 0, 0] }, { up: [0, 0, 1] },
  ]) assert.equal(computeComponentFocus({ ...valid, ...patch }), null);
  assert.equal(computeComponentFocus(null), null);
});

test('handles point and microscopic thin bounds without a fixed engineering-unit floor', () => {
  for (const bounds of [
    { min: [0, 0, 0], max: [0, 0, 0] },
    { min: [-1e-12, -2e-12, 0], max: [1e-12, 2e-12, 0] },
  ]) {
    const result = computeComponentFocus({
      bounds, position: [0, 0, 10], target: [0, 0, 0],
      verticalFovDegrees: 45, width: 800, height: 600,
    });
    assert.ok(result);
    assert.ok(result.distance > 0 && result.distance < 1e-8);
    assert.ok(result.near > 0 && result.far > result.near);
  }
});

test('keeps the large scene far plane without imposing its scale on component near distance', () => {
  const result = computeComponentFocus({
    bounds: { min: [-0.001, -0.001, 0], max: [0.001, 0.001, 0] },
    sceneBounds: { min: [-10000, -10000, -10000], max: [10000, 10000, 10000] },
    position: [0, 0, 100], target: [0, 0, 0],
    verticalFovDegrees: 45, width: 800, height: 600,
  });
  assert.ok(result.far > 10000);
  assert.ok(result.near < 0.001);
  assert.ok(result.minDistance > 0 && result.minDistance < 0.001);
});

function fakeFrames() {
  let nextId = 0;
  const callbacks = new Map();
  const history = [];
  return {
    requestFrame(callback) { callbacks.set(++nextId, callback); history.push(callback); return nextId; },
    cancelFrame(id) { callbacks.delete(id); },
    tick(time) {
      const pending = [...callbacks.values()];
      callbacks.clear();
      for (const callback of pending) callback(time);
    },
    get lastCallback() { return history.at(-1); },
    get size() { return callbacks.size; },
  };
}

const focusRequest = () => ({
  bounds: { min: [4, -1, -1], max: [6, 1, 1] },
  position: [0, 0, 100], target: [0, 0, 0],
  verticalFovDegrees: 45, width: 1200, height: 800,
});

test('runs one injected RAF animation for 280ms without mutating inputs', () => {
  const frames = fakeFrames();
  const updates = [];
  const request = focusRequest();
  const original = structuredClone(request);
  const controller = createComponentFocusController({ ...frames,
    onUpdate: (state) => updates.push(state),
  });
  assert.equal(controller.focus(request), true);
  assert.equal(frames.size, 1);
  frames.tick(1000);
  frames.tick(1140);
  assert.equal(frames.size, 1);
  assert.ok(updates[1].position[2] < 100 && updates[1].position[2] > 5);
  frames.tick(1280);
  assert.equal(frames.size, 0);
  assert.deepEqual(updates.at(-1), computeComponentFocus(request));
  assert.deepEqual(request, original);
});

test('latest focus wins and cancel fences even a late cancelled frame', () => {
  const frames = fakeFrames();
  const updates = [];
  const controller = createComponentFocusController({ ...frames, onUpdate: (state) => updates.push(state) });
  controller.focus(focusRequest());
  const stale = frames.lastCallback;
  const next = { ...focusRequest(), bounds: { min: [19, -1, -1], max: [21, 1, 1] } };
  controller.focus(next);
  assert.equal(frames.size, 1);
  stale(0);
  assert.equal(updates.length, 0);
  frames.tick(100);
  const pending = frames.lastCallback;
  controller.cancel();
  pending(380);
  assert.equal(frames.size, 0);
  assert.equal(updates.length, 1);
});

test('reduced motion applies immediately and dispose permanently rejects new work', () => {
  const frames = fakeFrames();
  const updates = [];
  const controller = createComponentFocusController({ ...frames, onUpdate: (state) => updates.push(state) });
  assert.equal(controller.focus(focusRequest(), { reducedMotion: true }), true);
  assert.equal(frames.size, 0);
  assert.deepEqual(updates, [computeComponentFocus(focusRequest())]);
  controller.focus(focusRequest());
  const late = frames.lastCallback;
  controller.dispose();
  controller.dispose();
  late(100);
  assert.equal(controller.focus(focusRequest()), false);
  assert.equal(frames.size, 0);
  assert.equal(updates.length, 1);
});

test('every animation frame reports its actual distance and valid target/scene clipping', () => {
  const frames = fakeFrames();
  const updates = [];
  const request = { ...focusRequest(), sceneBounds: { min: [-1000, -1000, -1000], max: [1000, 1000, 1000] } };
  const controller = createComponentFocusController({ ...frames, onUpdate: (state) => updates.push(state) });
  controller.focus(request);
  for (const time of [0, 70, 140, 210, 280]) frames.tick(time);
  for (const state of updates) {
    const actualDistance = Math.hypot(...state.position.map((value, axis) => value - state.target[axis]));
    assert.ok(Math.abs(state.distance - actualDistance) < 1e-10);
    assert.ok(state.near > 0 && state.near < state.distance - 1);
    assert.ok(state.far > 1000 + state.distance);
  }
  assert.ok(updates[0].near > updates.at(-1).near);
});

test('snapshots requested bounds and camera so caller mutation cannot redirect pending frames', () => {
  const frames = fakeFrames();
  const updates = [];
  const request = focusRequest();
  const original = structuredClone(request);
  const controller = createComponentFocusController({ ...frames, onUpdate: (state) => updates.push(state) });
  controller.focus(request);
  request.position[2] = 10000;
  request.target[0] = -10000;
  request.bounds.min[0] = -10000;
  frames.tick(0);
  assert.deepEqual(updates[0].position, original.position);
  assert.deepEqual(updates[0].target, original.target);
  frames.tick(280);
  assert.deepEqual(updates.at(-1), computeComponentFocus(original));
});

test('projects all eight union-bounds corners within padding for long pipes, thin walls and narrow viewports', () => {
  const dot = (a, b) => a.reduce((sum, value, axis) => sum + value * b[axis], 0);
  const difference = (a, b) => a.map((value, axis) => value - b[axis]);
  const normal = (vector) => vector.map((value) => value / Math.hypot(...vector));
  const cross = (a, b) => [a[1]*b[2]-a[2]*b[1], a[2]*b[0]-a[0]*b[2], a[0]*b[1]-a[1]*b[0]];
  for (const bounds of [
    { min: [-200, -0.01, -0.01], max: [200, 0.01, 0.01] },
    { min: [-20, -30, 0], max: [20, 30, 0] },
    // Upstream unions all visible fragments of the same semantic component.
    { min: [-200, -20, -5], max: [160, 30, 7] },
  ]) for (const [width, height] of [[280, 1200], [1600, 400]]) {
    const input = { bounds, position: [200, 170, -80], target: [3, -2, 1], up: [0, 1, 0],
      width, height, verticalFovDegrees: 50, padding: 0.15 };
    const result = computeComponentFocus(input);
    assert.ok(result);
    const forward = normal(difference(result.target, result.position));
    const right = normal(cross(forward, input.up));
    const up = normal(cross(right, forward));
    const tanVertical = Math.tan(input.verticalFovDegrees * Math.PI / 360);
    for (const x of [bounds.min[0], bounds.max[0]]) for (const y of [bounds.min[1], bounds.max[1]]) {
      for (const z of [bounds.min[2], bounds.max[2]]) {
        const offset = difference([x, y, z], result.position);
        const depth = dot(offset, forward);
        assert.ok(depth > result.near && depth < result.far);
        assert.ok(Math.abs(dot(offset, right) / depth / (tanVertical * width / height)) <= 1 / 1.15 + 1e-12);
        assert.ok(Math.abs(dot(offset, up) / depth / tanVertical) <= 1 / 1.15 + 1e-12);
      }
    }
  }
});

test('rejects invalid callback or duration configuration before scheduling work', () => {
  const callbacks = { requestFrame() {}, cancelFrame() {}, onUpdate() {} };
  for (const patch of [{ duration: NaN }, { duration: -1 }, { duration: Infinity },
    { requestFrame: null }, { cancelFrame: null }, { onUpdate: null }]) {
    assert.throws(() => createComponentFocusController({ ...callbacks, ...patch }), TypeError);
  }
});

test('stops on a nonfinite or regressing injected clock without emitting invalid camera state', () => {
  for (const invalidTime of [NaN, Infinity, -1]) {
    const frames = fakeFrames();
    const updates = [];
    const controller = createComponentFocusController({ ...frames, onUpdate: (state) => updates.push(state) });
    controller.focus(focusRequest());
    frames.tick(0);
    frames.tick(invalidTime);
    assert.equal(updates.length, 1);
    assert.equal(frames.size, 0);
    assert.ok(updates[0].position.every(Number.isFinite));
  }
});

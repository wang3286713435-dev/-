import test from 'node:test';
import assert from 'node:assert/strict';
import { Box3, Group, Plane, Scene, Vector3 } from 'three';
import { createViewerSectionContours } from '../src/viewer-section-contours.mjs';

const box = (min, max) => new Box3(new Vector3(...min), new Vector3(...max));
const section = (points = [0, -1, 0, 0, 1, 0], index = points.length / 3, capacity = points.length + 6) => ({
  buffer: Float32Array.from([...points, ...Array(Math.max(0, capacity - points.length)).fill(0)]), index,
  get fillsIndices() { throw new Error('Fills must not be consumed'); },
});
function fixture(options = {}) {
  const scene = new Scene(), object = new Group(); scene.add(object);
  const calls = [], changes = [], planes = [new Plane(new Vector3(1, 0, 0), 0)];
  const ids = new Set([11, 12, 13]), hidden = new Set([13]);
  const boxes = new Map([[11, box([-1, -2, -1], [1, 2, 1])], [12, box([4, -1, -1], [5, 1, 1])], [13, box([-1, -1, -1], [1, 1, 1])]]);
  const model = { object, getBoxes: async values => { calls.push(['boxes', [...values]]);
    return values.map(id => boxes.get(id).clone().applyMatrix4(object.matrixWorld)); },
    getSection: async (plane, values) => { calls.push(['section', plane.clone(), [...values]]); return section(); } };
  let current = model;
  const contours = createViewerSectionContours({ scene, getModel: () => current, getPlanes: () => planes,
    getGeometryIds: () => ids, getHiddenIds: () => hidden, requestRender() {}, onState: value => changes.push(value), ...options });
  return { scene, object, model, planes, ids, hidden, boxes, contours, calls, changes, setModel: value => { current = value; } };
}
const lines = scene => { const result = []; scene.traverse(node => { if (node.isLineSegments && node.userData.viewerSectionContour) result.push(node); }); return result; };
const deferred = () => { let resolve; const promise = new Promise(done => { resolve = done; }); return { promise, resolve }; };
const flush = async () => { for (let i = 0; i < 8; i++) await Promise.resolve(); };

test('official contour extraction filters hidden and non-intersecting IDs through bounded public world boxes and ignores fills', async () => {
  const f = fixture(); const result = await f.contours.update();
  assert.equal(result.status, 'READY'); assert.equal(result.segmentCount, 1);
  assert.deepEqual(f.calls[0], ['boxes', [11, 12]]);
  assert.deepEqual(f.calls[1][2], [11]); assert.equal(f.calls.length, 2);
  assert.equal(result.scope, 'OFFICIAL_GEOMETRY_EDGES_EXCLUDING_IFCSPACE');
  const [line] = lines(f.scene); assert(line); assert.equal(line.geometry.getAttribute('position').count, 2);
  f.scene.updateMatrixWorld(true);
  const point = new Vector3().fromBufferAttribute(line.geometry.getAttribute('position'), 0).applyMatrix4(line.matrixWorld);
  assert(f.planes[0].distanceToPoint(point) > 0, 'draw just inside the kept half-space');
  f.contours.dispose(); assert.equal(lines(f.scene).length, 0);
});

test('repeated updates keep one actual public RPC in flight and only the latest pending request extracts contours', async () => {
  const f = fixture(), gate = deferred(); let active = 0, maximum = 0, requests = 0;
  const original = f.model.getBoxes;
  f.model.getBoxes = async ids => { active++; maximum = Math.max(maximum, active);
    try { if (++requests === 1) await gate.promise; return await original(ids); } finally { active--; } };
  const first = f.contours.update(); const second = f.contours.update(); const latest = f.contours.update();
  await flush(); assert.equal(maximum, 1, 'cancellation cannot release the actual-RPC fence early');
  gate.resolve(); const results = await Promise.all([first, second, latest]);
  assert.deepEqual(results.map(value => value.status), ['SUPERSEDED', 'SUPERSEDED', 'READY']);
  assert.equal(requests, 2); assert.equal(f.calls.filter(call => call[0] === 'section').length, 1);
  assert.equal(f.contours.getState().generation, 3); assert.equal(lines(f.scene).length, 1); f.contours.dispose();
});

test('AbortSignal resolves cancellation promptly while a late official result cannot publish geometry', async t => {
  const f = fixture(), gate = deferred(), abort = new AbortController(); let entered = false, result;
  t.after(() => { gate.resolve(); f.contours.dispose(); });
  f.model.getSection = async () => { entered = true; await gate.promise; return section(); };
  const pending = f.contours.update({ signal: abort.signal }).then(value => { result = value; });
  await flush(); assert.equal(entered, true);
  abort.abort(); await flush(); assert.equal(result?.status, 'CANCELLED');
  assert.equal(f.contours.getState().status, 'CANCELLED'); assert.equal(lines(f.scene).length, 0);
  gate.resolve(); await pending; await flush(); assert.equal(lines(f.scene).length, 0);
  assert.equal(f.contours.getState().status, 'CANCELLED');
});

test('model, clipping, visibility and placement changes fence late results even before the host schedules another update', async () => {
  for (const mutate of [
    f => f.setModel({ ...f.model, object: new Group() }),
    f => { f.planes[0].constant = -2; },
    f => f.hidden.add(11),
    f => { f.object.position.x = 4; },
  ]) {
    const f = fixture(), gate = deferred();
    f.model.getSection = async () => { await gate.promise; return section(); };
    const pending = f.contours.update(); await flush(); mutate(f); gate.resolve();
    assert.equal((await pending).status, 'CANCELLED'); assert.equal(lines(f.scene).length, 0);
    assert.equal(f.changes.some(value => value.status === 'READY'), false); f.contours.dispose();
  }
});

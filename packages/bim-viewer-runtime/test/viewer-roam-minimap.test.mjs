import test from 'node:test';
import assert from 'node:assert/strict';
import { Box3, PerspectiveCamera, Vector3 } from 'three';
import { createViewerRoamMinimap } from '../src/viewer-roam-minimap.mjs';

function fixture() {
  const jobs = new Map();
  let nextJob = 0;
  let now = 0;
  const view = {
    devicePixelRatio: 2,
    setTimeout(callback) { const id = ++nextJob; jobs.set(id, callback); return id; },
    clearTimeout(id) { jobs.delete(id); },
  };
  const document = new EventTarget();
  document.defaultView = view;
  document.hidden = false;
  const calls = [];
  const methods = ['setTransform', 'clearRect', 'fillRect', 'strokeRect', 'beginPath',
    'moveTo', 'lineTo', 'closePath', 'fill', 'stroke', 'arc'];
  const context = Object.fromEntries(methods.map(name => [name, (...args) => calls.push([name, ...args])]));
  document.createElement = tag => ({
    tag, children: [], attributes: {}, clientWidth: 160, clientHeight: 100,
    append(...children) { this.children.push(...children); },
    remove() { this.removed = true; },
    setAttribute(name, value) { this.attributes[name] = value; },
    getContext(kind) { assert.equal(kind, '2d'); return context; },
  });
  const bounds = new Box3(new Vector3(0, -8, 0), new Vector3(100, 32, 50));
  const memberBounds = new Box3(new Vector3(30, 5, 10), new Vector3(50, 31, 45));
  const camera = new PerspectiveCamera();
  camera.position.set(50, 8, 25);
  const container = document.createElement('div');
  let readBounds = 0;
  let readMembers = 0;
  const map = createViewerRoamMinimap({container, document, camera,
    getBounds: () => { readBounds += 1; return bounds; },
    getMemberBounds: () => { readMembers += 1; return [memberBounds]; },
    now: () => now,
  });
  return {container, document, camera, map, calls, jobs,
    readCounts: () => [readBounds, readMembers],
    tick(ms) {
      now += ms;
      const pending = [...jobs.values()];
      jobs.clear();
      pending.forEach(callback => callback());
    },
  };
}

test('a roam map shows model footprints and camera heading, reusing bounds until exit', () => {
  const f = fixture();
  const panel = f.container.children[0];
  assert.equal(panel.hidden, true);
  assert.deepEqual(f.readCounts(), [0, 0]);

  f.map.setActive(true);
  assert.equal(panel.hidden, false);
  const draws = () => f.calls.filter(([name]) => name === 'clearRect').length;
  assert.equal(draws(), 1);
  assert(f.calls.some(([name, x, y, width, height]) => name === 'strokeRect'
    && x > 12 && y > 12 && width > 15 && width < 45 && height > width));
  const markerTip = f.calls.filter(([name]) => name === 'moveTo').at(-1);
  assert.equal(markerTip[1], 80);
  assert(markerTip[2] < 50);

  f.camera.position.x = 130;
  f.camera.lookAt(150, 8, 25);
  f.map.update();
  f.map.update();
  assert.equal(draws(), 1);
  assert.equal(f.jobs.size, 1);
  f.tick(120);
  assert.equal(draws(), 2);
  const updatedTip = f.calls.filter(([name]) => name === 'moveTo').at(-1);
  assert(updatedTip[1] > 146 && updatedTip[1] < 160);
  assert(Math.abs(updatedTip[2] - 50) < 1e-6);
  assert.deepEqual(f.readCounts(), [1, 1]);

  f.map.update();
  assert.equal(f.jobs.size, 1);
  f.map.setActive(false);
  assert.equal(panel.hidden, true);
  assert.equal(f.jobs.size, 0);
  f.map.dispose();
  assert.equal(panel.removed, true);
});

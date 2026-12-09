import assert from 'node:assert/strict';
import test from 'node:test';
import {computeViewerPolygonArea} from '../src/viewer-polygon-area.mjs';

function expectArea(points, unit, expected) {
  const result = computeViewerPolygonArea(points, unit);
  assert.equal(result.status, 'READY');
  assert.ok(Math.abs(result.squareMeters - expected) < 1e-8, `Expected ${expected} m², got ${result.squareMeters}`);
}

test('a millimetre-scale concave floor outline is measured in square metres in either direction', () => {
  const boundary = [[0, 0, 0], [4000, 0, 0], [4000, 2000, 0], [1000, 2000, 0], [1000, 3000, 0], [0, 3000, 0]];
  expectArea(boundary, 0.001, 9);
  expectArea(boundary.toReversed(), 0.001, 9);
});

test('a 2 by 3 surface retains its area when tilted and translated within survey coordinates', () => {
  const rise = Math.sqrt(2);
  const points = [[0, 0, 0], [rise, 0, rise], [rise, 3, rise], [0, 3, 0]]
    .map(([x, y, z]) => [x + 120000, y + 3500000, z + 600]);
  expectArea(points, 1, 6);
});

test('unsafe captures return specific reasons instead of a misleading area', () => {
  const crossed = [[0, 0, 0], [4, 4, 0], [0, 4, 0], [4, 0, 0]];
  const twisted = [[0, 0, 0], [4, 0, 0], [4, 4, 1], [0, 4, 0]];
  const overlaps = [[0, 0, 0], [4, 0, 0], [2, 0, 0], [2, 3, 0], [0, 3, 0]];
  assert.equal(computeViewerPolygonArea(crossed, 1).status, 'SELF_INTERSECTING');
  assert.equal(computeViewerPolygonArea(overlaps, 1).status, 'SELF_INTERSECTING');
  assert.equal(computeViewerPolygonArea(twisted, 1).status, 'NON_PLANAR');
  assert.equal(computeViewerPolygonArea(twisted.slice(0, 2), 1).status, 'TOO_FEW_POINTS');
  assert.equal(computeViewerPolygonArea([...twisted, twisted[0]], 1).status, 'DUPLICATE_POINT');
  assert.equal(computeViewerPolygonArea([[0, 0, 0], [1, 1, 1], [2, 2, 2]], 1).status, 'DEGENERATE');
  assert.equal(computeViewerPolygonArea(crossed, NaN).status, 'INVALID_UNIT');
});

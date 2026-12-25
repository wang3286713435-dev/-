import assert from 'node:assert/strict';
import test from 'node:test';
import { Box3, Object3D, Vector3 } from 'three';
import {
  applyMemberAlignmentToObject,
  computeElevationAlignment,
  computeMemberWorldPlacement,
  computeQuickBringNear,
  solveOnePointTranslation,
  solveTwoPointRigidAlignment,
} from '../src/viewer-federation-alignment.mjs';

function approx(actual, expected, eps = 1e-6) {
  assert.ok(Math.abs(actual - expected) <= eps, `expected ${actual} ≈ ${expected} (diff=${Math.abs(actual - expected)})`);
}

test('one-point translation aligns target point onto reference point preserving yaw', () => {
  const next = solveOnePointTranslation({
    currentTransform: { dx: 10, dy: 2, dz: -5, yawDeg: 30, pivot: [0, 0, 0] },
    referencePoint: [100, 12, 40],
    targetPoint: [80, 10, 45],
  });
  approx(next.dx, 30);
  approx(next.dy, 4);
  approx(next.dz, -10);
  approx(next.yawDeg, 30);
  assert.equal(next.method, 'ONE_POINT');
});

test('two-point rigid alignment solves 90-degree horizontal yaw and translation accurately', () => {
  const basePlacement = { position: [5, 0, 3], quaternion: [0, 0, 0, 1] };
  const initial = { dx: 0, dy: 0, dz: 0, yawDeg: 0, pivot: [0, 0, 0] };
  // Target feature points along +X (length 20m)
  const tgtQ1 = [10, 1, 20];
  const tgtQ2 = [30, 1, 20];
  // Reference feature points along -Z (90 deg rotation around +Y maps +X -> -Z!)
  const refP1 = [100, 5, 50];
  const refP2 = [100, 5, 30];

  const { transform, diagnostic } = solveTwoPointRigidAlignment({
    basePlacement,
    currentTransform: initial,
    refP1,
    refP2,
    tgtQ1,
    tgtQ2,
  });
  approx(transform.yawDeg, 90, 1e-5);
  assert.equal(diagnostic.warning, null);

  const obj = new Object3D();
  applyMemberAlignmentToObject(obj, basePlacement, transform);
  // Check where local point (tgtQ1 - basePos) lands after applying transform
  const q1Local = new Vector3().fromArray(tgtQ1).sub(new Vector3().fromArray(basePlacement.position));
  const q2Local = new Vector3().fromArray(tgtQ2).sub(new Vector3().fromArray(basePlacement.position));
  const q1World = q1Local.applyMatrix4(obj.matrixWorld);
  const q2World = q2Local.applyMatrix4(obj.matrixWorld);
  approx(q1World.x, refP1[0], 1e-4);
  approx(q1World.y, refP1[1], 1e-4);
  approx(q1World.z, refP1[2], 1e-4);
  approx(q2World.x, refP2[0], 1e-4);
  approx(q2World.z, refP2[2], 1e-4);
});

test('two-point alignment warns when selected segment lengths differ significantly', () => {
  const { diagnostic } = solveTwoPointRigidAlignment({
    basePlacement: { position: [0, 0, 0], quaternion: [0, 0, 0, 1] },
    currentTransform: { dx: 0, dy: 0, dz: 0, yawDeg: 0, pivot: [0, 0, 0] },
    refP1: [0, 0, 0],
    refP2: [20, 0, 0],
    tgtQ1: [0, 0, 0],
    tgtQ2: [10, 0, 0],
  });
  assert.ok(diagnostic.warning && diagnostic.warning.includes('相差'));
  assert.ok(diagnostic.relativeError > 0.4);
});

test('quick bring-near and elevation alignment compute expected deltas', () => {
  const refBox = new Box3(new Vector3(0, 0, 0), new Vector3(40, 12, 20));
  const farBox = new Box3(new Vector3(10000, 4, 20000), new Vector3(10040, 16, 20020));
  const brought = computeQuickBringNear({
    referenceBounds: refBox,
    targetBounds: farBox,
    currentTransform: { dx: 0, dy: 0, dz: 0, yawDeg: 0, pivot: [0, 0, 0] },
  });
  approx(brought.dx, -10000);
  approx(brought.dy, -4);
  approx(brought.dz, -20000);

  const elevated = computeElevationAlignment({
    referenceElevationY: 0,
    targetElevationY: 3.6,
    currentTransform: brought,
  });
  approx(elevated.dy, -7.6);
  const placed = computeMemberWorldPlacement({ position: [0, 0, 0], quaternion: [0, 0, 0, 1] }, elevated);
  approx(placed.position[1], -7.6);
});

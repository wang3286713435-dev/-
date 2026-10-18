import assert from 'node:assert/strict';
import test from 'node:test';

import {
  computeDynamicCameraClipping,
  shouldUpdateCameraClipping,
} from './viewer-camera-clipping.mjs';

test('returns finite clipping and minimum-distance values for a valid model', () => {
  const clipping = computeDynamicCameraClipping({
    cameraDistance: 100,
    modelDiagonal: 80,
  });

  assert.ok(clipping);
  assert.ok(Number.isFinite(clipping.near) && clipping.near > 0);
  assert.ok(Number.isFinite(clipping.far) && clipping.far > clipping.near);
  assert.ok(
    Number.isFinite(clipping.minDistance) && clipping.minDistance > 0,
  );
});

test('shrinks the near plane continuously as the camera reaches component scale', () => {
  const farView = computeDynamicCameraClipping({
    cameraDistance: 100,
    modelDiagonal: 80,
  });
  const mediumView = computeDynamicCameraClipping({
    cameraDistance: 10,
    modelDiagonal: 80,
  });
  const componentView = computeDynamicCameraClipping({
    cameraDistance: 0.5,
    modelDiagonal: 80,
  });

  assert.ok(farView.near > mediumView.near);
  assert.ok(mediumView.near > componentView.near);
  assert.ok(componentView.near < 0.002);
  assert.ok(componentView.near < 0.02 * 0.5);
});

test('updates projection only when clipping changes beyond damping jitter', () => {
  assert.equal(shouldUpdateCameraClipping({
    currentNear: 0.1,
    currentFar: 320,
    nextNear: 0.099,
    nextFar: 321,
  }), false);
  assert.equal(shouldUpdateCameraClipping({
    currentNear: 0.1,
    currentFar: 320,
    nextNear: 0.05,
    nextFar: 320,
  }), true);
});

test('keeps a scale-aware positive floor at extreme component proximity', () => {
  const clipping = computeDynamicCameraClipping({
    cameraDistance: 1e-12,
    modelDiagonal: 80,
  });

  assert.equal(clipping.near, 0.0008);
  assert.equal(clipping.minDistance, 0.02);
  assert.ok(clipping.far >= 320);
});

test('fails safely for invalid camera and model measurements', () => {
  for (const input of [
    { cameraDistance: 0, modelDiagonal: 80 },
    { cameraDistance: -1, modelDiagonal: 80 },
    { cameraDistance: Number.NaN, modelDiagonal: 80 },
    { cameraDistance: 1, modelDiagonal: 0 },
    { cameraDistance: 1, modelDiagonal: Number.POSITIVE_INFINITY },
  ]) {
    assert.equal(computeDynamicCameraClipping(input), null);
  }
});

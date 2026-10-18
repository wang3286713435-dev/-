import assert from 'node:assert/strict';
import test from 'node:test';

import {
  computeDynamicCameraClipping,
  shouldUpdateCameraClipping
} from '@zhuoyu/bim-viewer-runtime/camera-clipping';

test('component zoom lowers the near plane while keeping a scale-aware floor', () => {
  const fullView = computeDynamicCameraClipping({ cameraDistance: 100, modelDiagonal: 80 });
  const componentView = computeDynamicCameraClipping({ cameraDistance: 0.5, modelDiagonal: 80 });

  assert.ok(fullView && componentView);
  assert.ok(componentView.near < fullView.near);
  assert.equal(componentView.minDistance, 0.02);
  assert.ok(componentView.far > componentView.near);
});

test('projection updates ignore damping jitter and reject invalid measurements', () => {
  assert.equal(shouldUpdateCameraClipping({
    currentNear: 0.1,
    currentFar: 320,
    nextNear: 0.099,
    nextFar: 321
  }), false);
  assert.equal(shouldUpdateCameraClipping({
    currentNear: 0.1,
    currentFar: 320,
    nextNear: 0.05,
    nextFar: 320
  }), true);
  assert.equal(computeDynamicCameraClipping({ cameraDistance: 0, modelDiagonal: 80 }), null);
});

import assert from 'node:assert/strict';
import test from 'node:test';
import { Box3, PerspectiveCamera, Vector3 } from 'three';

import {
  createRuntimeModelId,
  fitCameraToBox,
  normalizeRuntimeExternalId
} from './fragments-runtime-math';

test('camera fitting keeps a finite model centered and visible', () => {
  const camera = new PerspectiveCamera(45, 1, 0.01, 10_000);
  const target = new Vector3();
  fitCameraToBox(camera, target, new Box3(
    new Vector3(-10, -5, -2),
    new Vector3(10, 5, 8)
  ));
  assert.deepEqual(target.toArray(), [0, 0, 3]);
  assert.ok(camera.position.distanceTo(target) > 10);
  assert.ok(camera.far > camera.near);
});

test('runtime selection exposes only a safe non-empty external identity', () => {
  assert.equal(normalizeRuntimeExternalId('  2bT4_GUID  '), '2bT4_GUID');
  assert.equal(normalizeRuntimeExternalId(''), null);
  assert.equal(normalizeRuntimeExternalId('x'.repeat(257)), null);
});

test('runtime model ids do not depend on browser randomUUID support', () => {
  const first = createRuntimeModelId(1_700_000_000_000);
  const second = createRuntimeModelId(1_700_000_000_000);
  assert.match(first, /^zhuoyu-viewer-[a-z0-9]+-[a-z0-9]+$/);
  assert.notEqual(first, second);
});

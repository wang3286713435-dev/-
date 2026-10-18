import assert from 'node:assert/strict';
import test from 'node:test';

import { computeDefaultHomeView } from './viewer-home-view.mjs';

function assertEveryCornerFits(bounds, view, verticalFovDegrees, width, height) {
  const forward = view.target.map(
    (coordinate, index) => (coordinate - view.position[index]) / view.distance,
  );
  const rightLength = Math.hypot(forward[2], forward[0]);
  const right = [-forward[2] / rightLength, 0, forward[0] / rightLength];
  const up = [
    right[1] * forward[2] - right[2] * forward[1],
    right[2] * forward[0] - right[0] * forward[2],
    right[0] * forward[1] - right[1] * forward[0],
  ];
  const verticalTangent = Math.tan(verticalFovDegrees * Math.PI / 360);
  const horizontalTangent = verticalTangent * width / height;

  for (const x of [bounds.min[0], bounds.max[0]]) {
    for (const y of [bounds.min[1], bounds.max[1]]) {
      for (const z of [bounds.min[2], bounds.max[2]]) {
        const offset = [
          x - view.position[0],
          y - view.position[1],
          z - view.position[2],
        ];
        const depth = offset.reduce(
          (total, value, index) => total + value * forward[index],
          0,
        );
        const horizontal = Math.abs(offset.reduce(
          (total, value, index) => total + value * right[index],
          0,
        ));
        const vertical = Math.abs(offset.reduce(
          (total, value, index) => total + value * up[index],
          0,
        ));
        assert.ok(depth > view.near && depth < view.far);
        assert.ok(horizontal / depth <= horizontalTangent / 1.15 + 1e-12);
        assert.ok(vertical / depth <= verticalTangent / 1.15 + 1e-12);
      }
    }
  }
}

test('computes a finite default home view for one valid model box', () => {
  const view = computeDefaultHomeView({
    bounds: {
      min: [-10, -20, 0],
      max: [10, 20, 12],
    },
    verticalFovDegrees: 42,
    viewportWidth: 1280,
    viewportHeight: 720,
  });

  assert.ok(view);
  assert.deepEqual(view.target, [0, 0, 6]);
  assert.equal(view.pitchDegrees, 45);
  assert.equal(view.padding, 0.15);
  assert.ok(view.position.every(Number.isFinite));
  assert.ok(Number.isFinite(view.distance) && view.distance > 0);
  assert.ok(Number.isFinite(view.near) && view.near > 0);
  assert.ok(Number.isFinite(view.far) && view.far > view.near);
});

test('places a Y-up IFC model above the bounds and looks diagonally downward', () => {
  const bounds = {
    min: [-20.166734208, -3.61657231, -8.984861206],
    max: [34.433333863, 0.964068997, 49.555708314],
  };
  const view = computeDefaultHomeView({
    bounds,
    verticalFovDegrees: 42,
    viewportWidth: 1536,
    viewportHeight: 864,
  });

  assert.ok(view);
  assert.ok(view.position[1] > bounds.max[1]);
  const rise = view.position[1] - view.target[1];
  const horizontalRun = Math.hypot(
    view.position[0] - view.target[0],
    view.position[2] - view.target[2],
  );
  assert.ok(Math.abs(rise - horizontalRun) < 1e-9);
});

test('keeps every real-model corner inside a 15% margin on wide and portrait viewports', () => {
  const bounds = {
    min: [-20.166734208, -3.61657231, -8.984861206],
    max: [34.433333863, 0.964068997, 49.555708314],
  };
  for (const [width, height] of [[1536, 864], [390, 844]]) {
    const view = computeDefaultHomeView({
      bounds,
      verticalFovDegrees: 42,
      viewportWidth: width,
      viewportHeight: height,
    });
    assert.ok(view);
    assertEveryCornerFits(bounds, view, 42, width, height);
  }
});

test('fails safely for invalid bounds, viewport, and field of view', () => {
  assert.equal(computeDefaultHomeView({
    bounds: { min: [0, 0, 0], max: [Number.NaN, 1, 1] },
    verticalFovDegrees: 42,
    viewportWidth: 1280,
    viewportHeight: 720,
  }), null);
  assert.equal(computeDefaultHomeView({
    bounds: { min: [0, 0, 0], max: [1, 1, 1] },
    verticalFovDegrees: 0,
    viewportWidth: 1280,
    viewportHeight: 720,
  }), null);
  assert.equal(computeDefaultHomeView({
    bounds: { min: [0, 0, 0], max: [1, 1, 1] },
    verticalFovDegrees: 42,
    viewportWidth: 0,
    viewportHeight: 720,
  }), null);
});

test('keeps the near and far planes outside every corner of a tiny model', () => {
  const bounds = {
    min: [-0.00001, -0.00001, -0.00001],
    max: [0.00001, 0.00001, 0.00001],
  };
  const view = computeDefaultHomeView({
    bounds,
    verticalFovDegrees: 42,
    viewportWidth: 390,
    viewportHeight: 844,
  });
  const forward = view.target.map(
    (coordinate, index) => (coordinate - view.position[index]) / view.distance,
  );
  const cornerDepths = [];
  for (const x of [bounds.min[0], bounds.max[0]]) {
    for (const y of [bounds.min[1], bounds.max[1]]) {
      for (const z of [bounds.min[2], bounds.max[2]]) {
        cornerDepths.push(
          (x - view.position[0]) * forward[0]
          + (y - view.position[1]) * forward[1]
          + (z - view.position[2]) * forward[2],
        );
      }
    }
  }

  assert.ok(view.near > 0);
  assert.ok(view.near < Math.min(...cornerDepths));
  assert.ok(view.far > Math.max(...cornerDepths));
});

test('rejects an extreme finite box when the calculated camera would overflow', () => {
  const maximum = Number.MAX_VALUE;
  assert.equal(computeDefaultHomeView({
    bounds: {
      min: [maximum / 2, maximum / 2, maximum / 2],
      max: [maximum, maximum, maximum],
    },
    verticalFovDegrees: 42,
    viewportWidth: 1280,
    viewportHeight: 720,
  }), null);
});

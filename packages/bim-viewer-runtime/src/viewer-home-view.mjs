const DEFAULT_PADDING = 0.15;
const DEFAULT_PITCH_DEGREES = 45;

function add(left, right) {
  return left.map((value, index) => value + right[index]);
}

function subtract(left, right) {
  return left.map((value, index) => value - right[index]);
}

function scale(vector, factor) {
  return vector.map((value) => value * factor);
}

function dot(left, right) {
  return left.reduce(
    (total, value, index) => total + value * right[index],
    0,
  );
}

function cross(left, right) {
  return [
    left[1] * right[2] - left[2] * right[1],
    left[2] * right[0] - left[0] * right[2],
    left[0] * right[1] - left[1] * right[0],
  ];
}

function normalize(vector) {
  const length = Math.hypot(...vector);
  return vector.map((value) => value / length);
}

function cornersOf(bounds) {
  const corners = [];
  for (const x of [bounds.min[0], bounds.max[0]]) {
    for (const y of [bounds.min[1], bounds.max[1]]) {
      for (const z of [bounds.min[2], bounds.max[2]]) {
        corners.push([x, y, z]);
      }
    }
  }
  return corners;
}

function validVector(vector) {
  return Array.isArray(vector)
    && vector.length === 3
    && vector.every(Number.isFinite);
}

function validInput({
  bounds,
  verticalFovDegrees,
  viewportWidth,
  viewportHeight,
  padding,
}) {
  return validVector(bounds?.min)
    && validVector(bounds?.max)
    && bounds.min.every((minimum, index) => minimum <= bounds.max[index])
    && Number.isFinite(verticalFovDegrees)
    && verticalFovDegrees > 0
    && verticalFovDegrees < 180
    && Number.isFinite(viewportWidth)
    && viewportWidth > 0
    && Number.isFinite(viewportHeight)
    && viewportHeight > 0
    && Number.isFinite(padding)
    && padding >= 0;
}

export function computeDefaultHomeView({
  bounds,
  verticalFovDegrees,
  viewportWidth,
  viewportHeight,
  padding = DEFAULT_PADDING,
}) {
  if (!validInput({
    bounds,
    verticalFovDegrees,
    viewportWidth,
    viewportHeight,
    padding,
  })) return null;
  const target = bounds.min.map(
    (minimum, index) => (minimum + bounds.max[index]) / 2,
  );
  // Fragments/Three uses Y as world-up. Keep the camera on a fixed X/Z
  // diagonal while raising it by the same horizontal run for a 45-degree
  // downward pitch.
  const toCamera = normalize([1, Math.SQRT2, -1]);
  const forward = scale(toCamera, -1);
  const right = normalize(cross(forward, [0, 1, 0]));
  const up = normalize(cross(right, forward));
  const verticalHalfFov = verticalFovDegrees * Math.PI / 360;
  const horizontalHalfFov = Math.atan(
    Math.tan(verticalHalfFov) * viewportWidth / viewportHeight,
  );
  const marginFactor = 1 + padding;
  const projections = cornersOf(bounds).map((corner) => {
    const offset = subtract(corner, target);
    return {
      horizontal: dot(offset, right),
      vertical: dot(offset, up),
      forward: dot(offset, forward),
    };
  });
  let distance = 0;
  for (const projection of projections) {
    distance = Math.max(
      distance,
      Math.abs(projection.horizontal) * marginFactor
        / Math.tan(horizontalHalfFov) - projection.forward,
      Math.abs(projection.vertical) * marginFactor
        / Math.tan(verticalHalfFov) - projection.forward,
    );
  }
  const forwardValues = projections.map((projection) => projection.forward);
  const minimumForward = Math.min(...forwardValues);
  const maximumForward = Math.max(...forwardValues);
  const depthSpan = maximumForward - minimumForward;
  distance = Math.max(
    distance,
    -minimumForward + Math.max(depthSpan * padding, 0.001),
    0.001,
  );
  const nearestDepth = distance + minimumForward;
  const farthestDepth = distance + maximumForward;

  const result = {
    position: add(target, scale(toCamera, distance)),
    target,
    near: Math.max(0.000001, nearestDepth * 0.5),
    far: Math.max(0.001, farthestDepth * 1.5),
    distance,
    pitchDegrees: DEFAULT_PITCH_DEGREES,
    padding,
  };
  if (
    !validVector(result.position)
    || !validVector(result.target)
    || !Number.isFinite(result.distance)
    || !Number.isFinite(result.near)
    || !Number.isFinite(result.far)
    || result.near <= 0
    || result.far <= result.near
  ) return null;
  return result;
}

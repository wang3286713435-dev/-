const dot = (a, b) => a.reduce((sum, value, index) => sum + value * b[index], 0);
const subtract = (a, b) => a.map((value, index) => value - b[index]);
const cross = (a, b) => [
  a[1] * b[2] - a[2] * b[1],
  a[2] * b[0] - a[0] * b[2],
  a[0] * b[1] - a[1] * b[0],
];
const normalize = (vector) => {
  const length = Math.hypot(...vector);
  return vector.map((value) => value / length);
};
const validVector = (vector) => Array.isArray(vector)
  && vector.length === 3 && vector.every(Number.isFinite);
const validBounds = (bounds) => validVector(bounds?.min) && validVector(bounds?.max)
  && bounds.min.every((value, axis) => value <= bounds.max[axis]);

function cornersOf(bounds) {
  const corners = [];
  for (const x of [bounds.min[0], bounds.max[0]]) {
    for (const y of [bounds.min[1], bounds.max[1]]) {
      for (const z of [bounds.min[2], bounds.max[2]]) corners.push([x, y, z]);
    }
  }
  return corners;
}

function clippingAt(bounds, sceneBounds, position, target, precision) {
  const forward = normalize(subtract(target, position));
  const depths = cornersOf(bounds).map((corner) => dot(subtract(corner, position), forward));
  const sceneDepths = validBounds(sceneBounds)
    ? cornersOf(sceneBounds).map((corner) => dot(subtract(corner, position), forward)) : [];
  return {
    distance: Math.hypot(...subtract(position, target)),
    near: Math.max(precision * 0.25, Math.min(...depths) * 0.25),
    far: Math.max(precision, ...depths, ...sceneDepths) * 1.5,
  };
}

/**
 * Pure perspective fitting. Bounds are the union of CURRENT visible display
 * fragments of one semantic component, never source/design dimensions.
 * width/height describe the unobstructed canvas after panels have taken space.
 * padding matches home-view semantics: inflate projected extents by 1 + padding.
 * Returns a fresh camera state, or null without touching any caller state.
 */
export function computeComponentFocus(input) {
  if (!input || typeof input !== 'object') return null;
  const {
    bounds, position, target, up = [0, 1, 0],
    verticalFovDegrees, width, height, padding = 0.15, sceneBounds,
  } = input;
  if (!validBounds(bounds) || !validVector(position) || !validVector(target)
    || !validVector(up) || !Number.isFinite(width) || width <= 0
    || !Number.isFinite(height) || height <= 0
    || !Number.isFinite(verticalFovDegrees) || verticalFovDegrees <= 0
    || verticalFovDegrees >= 180 || !Number.isFinite(padding) || padding < 0) return null;
  const nextTarget = bounds.min.map((value, axis) => (value + bounds.max[axis]) / 2);
  const toCamera = normalize(subtract(position, target));
  const forward = toCamera.map((value) => -value);
  const right = normalize(cross(forward, up));
  const cameraUp = normalize(cross(right, forward));
  if (![nextTarget, toCamera, right, cameraUp].every(validVector)) return null;
  const tanVertical = Math.tan(verticalFovDegrees * Math.PI / 360);
  const tanHorizontal = tanVertical * width / height;
  const projected = cornersOf(bounds).map((corner) => {
    const offset = subtract(corner, nextTarget);
    return [dot(offset, right), dot(offset, cameraUp), dot(offset, forward)];
  });
  let distance = 0;
  for (const [horizontal, vertical, depth] of projected) {
    distance = Math.max(distance,
      Math.abs(horizontal) * (1 + padding) / tanHorizontal - depth,
      Math.abs(vertical) * (1 + padding) / tanVertical - depth);
  }
  // Scale only to actual coordinates/geometry precision; never assume metres.
  const extent = Math.hypot(...subtract(bounds.max, bounds.min));
  const coordinateScale = Math.max(...bounds.min.map(Math.abs), ...bounds.max.map(Math.abs));
  const precisionScale = Math.max(extent, coordinateScale,
    extent === 0 && coordinateScale === 0 ? Math.hypot(...subtract(position, target)) : 0);
  const precision = Math.max(Number.MIN_VALUE * 1024, precisionScale * Number.EPSILON * 32);
  distance = Math.max(distance, -Math.min(...projected.map((corner) => corner[2])) + precision);
  const depths = projected.map((corner) => distance + corner[2]);
  const sceneDepths = validBounds(sceneBounds)
    ? cornersOf(sceneBounds).map((corner) => distance + dot(subtract(corner, nextTarget), forward))
    : [];
  const result = {
    position: nextTarget.map((value, axis) => value + toCamera[axis] * distance),
    target: nextTarget,
    distance,
    near: Math.min(...depths) * 0.25,
    far: Math.max(...depths, ...sceneDepths) * 1.5,
    minDistance: precision,
  };
  if (!validVector(result.position) || !Number.isFinite(result.distance)
    || !Number.isFinite(result.near) || !Number.isFinite(result.far)
    || result.near <= 0 || result.far <= result.near) return null;
  return result;
}

/**
 * One RAF chain; focus() returns whether a valid request was accepted. Callers
 * cancel on pointer navigation, explosion/LOD invalidation, reset or model swap.
 * Reduced-motion calls apply synchronously; dispose is idempotent and terminal.
 * Callbacks are injected: this module owns no DOM, SDK or home-view state.
 */
export function createComponentFocusController({ requestFrame, cancelFrame, onUpdate, duration = 280 }) {
  if (![requestFrame, cancelFrame, onUpdate].every((callback) => typeof callback === 'function')
    || !Number.isFinite(duration) || duration < 0) {
    throw new TypeError('Focus controller requires frame callbacks and a finite nonnegative duration');
  }
  let frameId = null;
  let generation = 0;
  let disposed = false;
  const cancel = () => {
    generation += 1;
    if (frameId !== null) cancelFrame(frameId);
    frameId = null;
  };
  const focus = (input, { reducedMotion = false } = {}) => {
    cancel();
    if (disposed) return false;
    const destination = computeComponentFocus(input);
    if (!destination) return false;
    if (reducedMotion || duration === 0) {
      onUpdate(destination);
      return true;
    }
    const snapshot = {
      position: [...input.position], target: [...input.target],
      bounds: { min: [...input.bounds.min], max: [...input.bounds.max] },
      sceneBounds: validBounds(input.sceneBounds)
        ? { min: [...input.sceneBounds.min], max: [...input.sceneBounds.max] } : undefined,
    };
    const requestGeneration = generation;
    let startedAt = null;
    let lastTimestamp = null;
    const tick = (timestamp) => {
      if (requestGeneration !== generation) return;
      frameId = null;
      if (!Number.isFinite(timestamp) || (lastTimestamp !== null && timestamp < lastTimestamp)) {
        cancel();
        return;
      }
      lastTimestamp = timestamp;
      startedAt ??= timestamp;
      const fraction = Math.min(1, Math.max(0, (timestamp - startedAt) / duration));
      const amount = fraction * fraction * (3 - 2 * fraction);
      const interpolate = (from, to) => from.map((value, axis) => value + (to[axis] - value) * amount);
      const state = fraction === 1 ? destination : {
        ...destination,
        position: interpolate(snapshot.position, destination.position),
        target: interpolate(snapshot.target, destination.target),
      };
      if (fraction !== 1) Object.assign(state, clippingAt(snapshot.bounds, snapshot.sceneBounds,
        state.position, state.target, destination.minDistance));
      onUpdate(state);
      if (fraction < 1 && requestGeneration === generation) frameId = requestFrame(tick);
    };
    frameId = requestFrame(tick);
    return true;
  };
  return { focus, cancel, dispose() { cancel(); disposed = true; } };
}

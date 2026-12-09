function unitRay(endpoint, vertex) {
  const delta = endpoint.map((value, axis) => value - vertex[axis]);
  const length = Math.hypot(...delta);
  return length > 0 && Number.isFinite(length) ? delta.map(value => value / length) : null;
}

/** Interior angle between the two rays at the second world-space pick. */
export function viewerAngleDegrees(first, vertex, last) {
  const a = unitRay(first, vertex);
  const b = unitRay(last, vertex);
  if (!a || !b) return null;

  const [ax, ay, az] = a;
  const [bx, by, bz] = b;
  const sine = Math.hypot(ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx);
  const cosine = ax * bx + ay * by + az * bz;
  return Math.atan2(sine, cosine) * (180 / Math.PI);
}

export function formatViewerAngle(degrees) {
  return degrees > 0 && degrees < 0.01 ? '＜0.01°' : `${degrees.toFixed(2)}°`;
}

export const MAX_VIEWER_AREA_POINTS = 64;

const subtract = (a, b) => a.map((value, axis) => value - b[axis]);
const divide = (vector, length) => vector.map(value => value / length);
const dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
const cross = (a, b) => [
  a[1] * b[2] - a[2] * b[1],
  a[2] * b[0] - a[0] * b[2],
  a[0] * b[1] - a[1] * b[0],
];
const lengthOf = vector => Math.hypot(...vector);
const orientation = (a, b, c) =>
  (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);

function segmentsIntersect(a, b, c, d, tolerance, crossTolerance) {
  const sign = value => Math.abs(value) <= crossTolerance ? 0 : Math.sign(value);
  const inBounds = (p, start, end) => p.every((value, axis) =>
    value >= Math.min(start[axis], end[axis]) - tolerance &&
    value <= Math.max(start[axis], end[axis]) + tolerance);

  const abc = sign(orientation(a, b, c));
  const abd = sign(orientation(a, b, d));
  const cda = sign(orientation(c, d, a));
  const cdb = sign(orientation(c, d, b));
  return (abc * abd < 0 && cda * cdb < 0) ||
    (abc === 0 && inBounds(c, a, b)) || (abd === 0 && inBounds(d, a, b)) ||
    (cda === 0 && inBounds(a, c, d)) || (cdb === 0 && inBounds(b, c, d));
}

/**
 * Measure the simple planar boundary in selection order. Callers close the
 * last edge explicitly in the UI instead of repeating the first vertex.
 */
export function computeViewerPolygonArea(points, metersPerUnit) {
  if (!Array.isArray(points) || points.length < 3) return {status: 'TOO_FEW_POINTS'};
  if (points.length > MAX_VIEWER_AREA_POINTS) return {status: 'TOO_MANY_POINTS'};
  if (!Number.isFinite(metersPerUnit) || metersPerUnit <= 0) return {status: 'INVALID_UNIT'};
  for (const point of points) {
    if (!Array.isArray(point) || point.length !== 3 ||
        !Number.isFinite(point[0]) || !Number.isFinite(point[1]) || !Number.isFinite(point[2])) {
      return {status: 'INVALID_POINT'};
    }
  }

  // Translate before scaling so a large survey coordinate does not swamp the
  // small boundary being measured. From here on, tolerances are in metres.
  const relative = points.map(point => subtract(point, points[0]).map(value => value * metersPerUnit));
  const lengths = relative.map(lengthOf);
  const extent = Math.max(...lengths);
  if (!Number.isFinite(extent)) return {status: 'INVALID_POINT'};
  const tolerance = Math.max(1e-7, extent * 1e-10);
  for (let a = 0; a < relative.length; a++) {
    for (let b = a + 1; b < relative.length; b++) {
      if (lengthOf(subtract(relative[a], relative[b])) <= tolerance) return {status: 'DUPLICATE_POINT'};
    }
  }

  const u = divide(relative[lengths.indexOf(extent)], extent);
  const normals = relative.map(point => cross(u, point));
  const normalLengths = normals.map(lengthOf);
  const maxNormalLength = Math.max(...normalLengths);
  if (maxNormalLength <= tolerance) return {status: 'DEGENERATE'};
  const normal = divide(normals[normalLengths.indexOf(maxNormalLength)], maxNormalLength);
  const planeTolerance = Math.max(0.0005, tolerance);
  if (relative.some(point => Math.abs(dot(point, normal)) > planeTolerance)) return {status: 'NON_PLANAR'};

  const v = cross(normal, u);
  const boundary = relative.map(point => [dot(point, u), dot(point, v)]);
  const count = boundary.length;
  const crossTolerance = extent * tolerance;
  let twiceArea = 0;
  for (let index = 0; index < count; index++) {
    const start = boundary[index];
    const end = boundary[(index + 1) % count];
    const previous = boundary[(index + count - 1) % count];
    if (Math.abs(orientation(previous, start, end)) <= crossTolerance &&
        (previous[0] - start[0]) * (end[0] - start[0]) +
        (previous[1] - start[1]) * (end[1] - start[1]) > 0) return {status: 'SELF_INTERSECTING'};
    for (let other = index + 2; other < count; other++) {
      if (index === 0 && other === count - 1) continue;
      if (segmentsIntersect(start, end, boundary[other], boundary[(other + 1) % count], tolerance, crossTolerance)) {
        return {status: 'SELF_INTERSECTING'};
      }
    }
    twiceArea += start[0] * end[1] - start[1] * end[0];
  }
  const squareMeters = Math.abs(twiceArea) / 2;
  return Number.isFinite(squareMeters) && squareMeters > crossTolerance
    ? {status: 'READY', squareMeters} : {status: 'DEGENERATE'};
}

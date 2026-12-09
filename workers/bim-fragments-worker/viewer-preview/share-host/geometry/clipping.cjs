// The saved normals already include the user's flip. Three.js keeps distance >= 0.
function sectionPlanes(sections) {
  const result = [];
  for (const s of sections) {
    if (s.kind === 'box') {
      for (let i = 0; i < 3; i++) {
        const p = [0, 0, 0, -s.bounds.min[i]], q = [0, 0, 0, s.bounds.max[i]];
        p[i] = 1; q[i] = -1;
        result.push(p, q);
      }
    } else if (s.kind === 'plane' || s.kind === 'line') {
      const point = s.kind === 'plane' ? s.position : s.start.map((v, i) => (v + s.end[i]) / 2);
      result.push([...s.normal, -s.normal.reduce((sum, v, i) => sum + v * point[i], 0)]);
    } else {
      throw Error('INVALID_SECTIONS');
    }
  }
  if (result.length > 24) throw Error('INVALID_SECTIONS');
  return result;
}

function localPlanes(planes, matrix) {
  return planes.map(p => [0, 1, 2, 3].map(c => p[0] * matrix[c * 4] + p[1] * matrix[c * 4 + 1] + p[2] * matrix[c * 4 + 2] + p[3] * matrix[c * 4 + 3]));
}

const d = (p, x) => p[0] * x[0] + p[1] * x[1] + p[2] * x[2] + p[3];

function trim(poly, h) {
  const out = [];
  for (let k = 0; k < poly.length; k++) {
    const a = poly[(k + poly.length - 1) % poly.length], b = poly[k], da = d(h, a), db = d(h, b);
    if ((da < 0 && db > 0) || (da > 0 && db < 0)) {
      const t = da / (da - db);
      out.push([a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1]), a[2] + t * (b[2] - a[2])]);
    }
    if (db >= 0) out.push(b);
  }
  return out;
}

function clipSample(mesh, planes, placement) {
  const active = localPlanes(localPlanes(planes, placement), mesh.transform.elements), p = mesh.positions, indices = mesh.indices;
  if (!p || p.length < 9) return { kind: 'outside' };
  const crossing = [];
  for (const plane of active) {
    let low = Infinity, high = -Infinity;
    for (let i = 0; i < p.length; i += 3) {
      const x = plane[0] * p[i] + plane[1] * p[i + 1] + plane[2] * p[i + 2] + plane[3];
      low = Math.min(low, x); high = Math.max(high, x);
    }
    if (high < 0) return { kind: 'outside' };
    if (low < 0) crossing.push(plane);
  }
  if (!crossing.length) return { kind: 'inside' };
  const triangles = [];
  const at = i => { const j = 3 * (indices ? indices[i] : i); return [p[j], p[j + 1], p[j + 2]]; };
  const length = indices ? indices.length : p.length / 3;
  for (let i = 0; i + 2 < length; i += 3) {
    let poly = [at(i), at(i + 1), at(i + 2)];
    for (const plane of crossing) { poly = trim(poly, plane); if (poly.length < 3) break; }
    for (let j = 1; j + 1 < poly.length; j++) {
      const a = poly[0], b = poly[j], c = poly[j + 1];
      const x = b[0] - a[0], y = b[1] - a[1], z = b[2] - a[2], u = c[0] - a[0], v = c[1] - a[1], w = c[2] - a[2];
      if (Math.hypot(y * w - z * v, z * u - x * w, x * v - y * u) > 1e-16) triangles.push([a, b, c]);
    }
  }
  return triangles.length ? { kind: 'cut', triangles } : { kind: 'outside' };
}

module.exports = { sectionPlanes, clipSample, localPlanes };

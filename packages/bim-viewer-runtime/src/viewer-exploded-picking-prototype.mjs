// VCI-2 feasibility probe only. This module is not wired into the Viewer.
export const PROTOTYPE_STATUS = 'GEOMETRY_ONLY_NOT_INTEGRATED';

const subtract = (a, b) => a.map((value, index) => value - b[index]);
const dot = (a, b) => a.reduce((sum, value, index) => sum + value * b[index], 0);
const cross = (a, b) => [
  a[1] * b[2] - a[2] * b[1],
  a[2] * b[0] - a[0] * b[2],
  a[0] * b[1] - a[1] * b[0],
];

export function decodeGpuItemId(bytes) {
  if (!(bytes instanceof Uint8Array) || bytes.length !== 4) {
    throw new Error('INVALID_GPU_ID_PIXEL');
  }
  const encoded = bytes[0] * 16777216 + bytes[1] * 65536 + bytes[2] * 256 + bytes[3];
  return encoded === 0 ? null : encoded - 1;
}

function transformPoint(positions, index, matrix) {
  const x = positions[index * 3];
  const y = positions[index * 3 + 1];
  const z = positions[index * 3 + 2];
  const w = matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15];
  return [
    (matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12]) / w,
    (matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13]) / w,
    (matrix[2] * x + matrix[6] * y + matrix[10] * z + matrix[14]) / w,
  ];
}

// Möller–Trumbore, in displayed world space. Both faces are intentionally
// accepted in this probe; final material/covering policy is not claimed here.
function triangleDistance(ray, a, b, c) {
  const edge1 = subtract(b, a);
  const edge2 = subtract(c, a);
  const h = cross(ray.direction, edge2);
  const determinant = dot(edge1, h);
  const tolerance = Number.EPSILON * 32
    * Math.sqrt(dot(edge1, edge1) * dot(edge2, edge2));
  if (Math.abs(determinant) <= tolerance) return null;
  const s = subtract(ray.origin, a);
  const u = dot(s, h) / determinant;
  if (u < 0 || u > 1) return null;
  const q = cross(s, edge1);
  const v = dot(ray.direction, q) / determinant;
  if (v < 0 || u + v > 1) return null;
  const distance = dot(edge2, q) / determinant;
  return distance >= 0 && Number.isFinite(distance) ? distance : null;
}

export function pickDisplayedTriangles({ ray, mesh, worldFromGeometry }) {
  if (worldFromGeometry?.length !== 16 || ![...worldFromGeometry].every(Number.isFinite)) {
    throw new Error('INVALID_WORLD_TRANSFORM');
  }
  const length = Math.hypot(...ray.direction);
  if (!(length > 0)) throw new Error('INVALID_RAY');
  const normalizedRay = {
    origin: ray.origin,
    direction: ray.direction.map((value) => value / length),
  };
  let nearest = null;
  for (let offset = 0; offset < mesh.indices.length; offset += 3) {
    const points = [0, 1, 2].map((corner) => transformPoint(
      mesh.positions, mesh.indices[offset + corner], worldFromGeometry,
    ));
    const distance = triangleDistance(normalizedRay, ...points);
    if (distance === null || (nearest && distance >= nearest.distance)) continue;
    nearest = {
      localId: mesh.localId,
      sampleId: mesh.sampleId,
      representationId: mesh.representationId,
      point: normalizedRay.origin.map((value, index) =>
        value + normalizedRay.direction[index] * distance),
      distance,
      triangleIndex: offset / 3,
    };
  }
  return nearest;
}

export function multiplyMatrices(left, right) {
  const result = new Array(16).fill(0);
  for (let column = 0; column < 4; column += 1) {
    for (let row = 0; row < 4; row += 1) {
      for (let index = 0; index < 4; index += 1) {
        result[column * 4 + row] += left[index * 4 + row]
          * right[column * 4 + index];
      }
    }
  }
  return result;
}

// The display-to-source part binding is supplied explicitly by the caller.
// This prototype does not infer it from a bounding box or an SDK-private field.
export async function pickSdkCandidates({ ray, candidates, loadGeometry }) {
  const visibleCandidates = candidates.filter((candidate) => candidate.visible !== false);
  const ids = [...new Set(visibleCandidates.map((candidate) => candidate.localId))];
  const geometryGroups = await loadGeometry(ids);
  let nearest = null;
  for (const candidate of visibleCandidates) {
    const meshes = geometryGroups[ids.indexOf(candidate.localId)] ?? [];
    for (const mesh of meshes) {
      if (candidate.sampleId !== undefined && candidate.sampleId !== mesh.sampleId) continue;
      if (candidate.representationId !== undefined
        && candidate.representationId !== mesh.representationId) continue;
      const hit = pickDisplayedTriangles({
        ray,
        mesh,
        worldFromGeometry: multiplyMatrices(
          candidate.worldFromModel, mesh.transform.elements,
        ),
      });
      if (hit && (!nearest || hit.distance < nearest.distance)) nearest = hit;
    }
  }
  return nearest;
}

export const PROTOTYPE_LIMITS = Object.freeze({
  maxCandidates: 16,
  maxReadBytes: 8 * 1024 * 1024,
  maxCachedBytes: 4 * 1024 * 1024,
  maxConcurrent: 2,
});

function geometryBytes(groups) {
  return groups.reduce((total, meshes) => total + meshes.reduce((bytes, mesh) =>
    bytes + (mesh.positions?.byteLength ?? 0) + (mesh.indices?.byteLength ?? 0)
      + (mesh.normals?.byteLength ?? 0) + (mesh.transform?.elements?.length ?? 0) * 8,
  0), 0);
}

export function createBoundedGeometryReader({ loadGeometry, limits = {} }) {
  const budget = { ...PROTOTYPE_LIMITS, ...limits };
  const stats = { readBytes: 0, cacheBytes: 0, rpcs: 0, evictions: 0,
    inFlight: 0, peakInFlight: 0 };
  const cache = new Map();
  let disposed = false;
  return {
    get stats() { return { ...stats }; },
    async read(localIds, { signal } = {}) {
      if (disposed) throw new Error('DISPOSED');
      if (signal?.aborted) throw signal.reason ?? new Error('ABORTED');
      const ids = [...new Set(localIds)];
      if (ids.length > budget.maxCandidates) throw new Error('CANDIDATE_BUDGET');
      const available = new Map();
      for (const id of ids) {
        const entry = cache.get(id);
        if (!entry) continue;
        cache.delete(id); cache.set(id, entry);
        available.set(id, entry.meshes);
      }
      const missing = ids.filter((id) => !available.has(id));
      if (missing.length === 0) return ids.map((id) => available.get(id));
      if (stats.inFlight >= budget.maxConcurrent) throw new Error('CONCURRENCY_BUDGET');
      stats.inFlight += 1;
      stats.peakInFlight = Math.max(stats.peakInFlight, stats.inFlight);
      stats.rpcs += 1;
      let groups;
      try { groups = await loadGeometry(missing); }
      finally { stats.inFlight -= 1; }
      if (signal?.aborted) throw signal.reason ?? new Error('ABORTED');
      const bytes = geometryBytes(groups);
      stats.readBytes += bytes;
      // Public getItemsGeometry has no pre-allocation byte limit: this is a
      // post-response acceptance cap, not a claim about SDK peak allocation.
      if (bytes > budget.maxReadBytes) throw new Error('READ_BYTES_BUDGET');
      if (disposed) throw new Error('DISPOSED');
      missing.forEach((id, index) => {
        const meshes = groups[index] ?? [];
        available.set(id, meshes);
        const size = geometryBytes([meshes]);
        if (size > budget.maxCachedBytes) return;
        while (stats.cacheBytes + size > budget.maxCachedBytes) {
          const oldest = cache.keys().next().value;
          stats.cacheBytes -= cache.get(oldest).bytes;
          cache.delete(oldest); stats.evictions += 1;
        }
        cache.set(id, { meshes, bytes: size }); stats.cacheBytes += size;
      });
      return ids.map((id) => available.get(id));
    },
    dispose() { disposed = true; cache.clear(); stats.cacheBytes = 0; },
  };
}

import { Quaternion, Vector3 } from 'three';

export const ALIGNMENT_MAX_TRANSLATION = 1e6;
export const ALIGNMENT_MAX_YAW_DEG = 360;
export const ALIGNMENT_MIN_PAIR_DISTANCE = 0.01;
export const ALIGNMENT_LENGTH_WARNING_RATIO = 0.05;

const Y_AXIS = new Vector3(0, 1, 0);

const finiteNumber = (value, fallback = 0) =>
  typeof value === 'number' && Number.isFinite(value) ? (Object.is(value, -0) ? 0 : value) : fallback;

const clampFinite = (value, limit) => {
  const num = finiteNumber(value, 0);
  if (Math.abs(num) > limit) throw new RangeError(`Alignment parameter out of range: ${num}`);
  return num;
};

export function createIdentityAlignmentTransform(method = 'AUTO_SHARED_COORDS') {
  return Object.freeze({
    dx: 0,
    dy: 0,
    dz: 0,
    yawDeg: 0,
    pivot: Object.freeze([0, 0, 0]),
    method,
  });
}

export function normalizeAlignmentTransform(raw, fallbackMethod = 'MANUAL') {
  if (!raw || typeof raw !== 'object') return createIdentityAlignmentTransform(fallbackMethod);
  const dx = clampFinite(raw.dx, ALIGNMENT_MAX_TRANSLATION);
  const dy = clampFinite(raw.dy, ALIGNMENT_MAX_TRANSLATION);
  const dz = clampFinite(raw.dz, ALIGNMENT_MAX_TRANSLATION);
  const yawDeg = clampFinite(raw.yawDeg, ALIGNMENT_MAX_YAW_DEG);
  const pivotRaw = Array.isArray(raw.pivot) && raw.pivot.length === 3 ? raw.pivot : [0, 0, 0];
  const pivot = Object.freeze([
    clampFinite(pivotRaw[0], ALIGNMENT_MAX_TRANSLATION),
    clampFinite(pivotRaw[1], ALIGNMENT_MAX_TRANSLATION),
    clampFinite(pivotRaw[2], ALIGNMENT_MAX_TRANSLATION),
  ]);
  const method = typeof raw.method === 'string' && raw.method.trim() ? raw.method.trim() : fallbackMethod;
  return Object.freeze({ dx, dy, dz, yawDeg, pivot, method });
}

/**
 * Pure rigid-body placement around a vertical Y-axis pivot (no roll, pitch, or scale).
 * Maps basePlacement -> world { position, quaternion }.
 */
export function computeMemberWorldPlacement(basePlacement, transform) {
  const t = normalizeAlignmentTransform(transform);
  const basePos = new Vector3().fromArray(basePlacement.position ?? [0, 0, 0]);
  const baseQuat = new Quaternion().fromArray(basePlacement.quaternion ?? [0, 0, 0, 1]);
  const pivot = new Vector3().fromArray(t.pivot);
  const yawRad = (t.yawDeg * Math.PI) / 180;
  const yawQuat = new Quaternion().setFromAxisAngle(Y_AXIS, yawRad);

  const relative = basePos.clone().sub(pivot).applyQuaternion(yawQuat);
  const position = relative.add(pivot).add(new Vector3(t.dx, t.dy, t.dz));
  const quaternion = yawQuat.clone().multiply(baseQuat).normalize();
  return {
    position: position.toArray(),
    quaternion: quaternion.toArray(),
  };
}

export function applyMemberAlignmentToObject(object, basePlacement, transform) {
  const next = computeMemberWorldPlacement(basePlacement, transform);
  object.position.fromArray(next.position);
  object.quaternion.fromArray(next.quaternion);
  object.updateWorldMatrix(true, true);
  return next;
}

/**
 * 1-point translation alignment: shifts current targetPoint onto referencePoint
 * while preserving the current horizontal yaw angle and pivot.
 */
export function solveOnePointTranslation({ currentTransform, referencePoint, targetPoint }) {
  const t = normalizeAlignmentTransform(currentTransform);
  const ref = new Vector3().fromArray(referencePoint);
  const tgt = new Vector3().fromArray(targetPoint);
  if (![...ref.toArray(), ...tgt.toArray()].every(Number.isFinite)) {
    throw new RangeError('对齐参考点坐标无效');
  }
  return normalizeAlignmentTransform({
    ...t,
    dx: t.dx + (ref.x - tgt.x),
    dy: t.dy + (ref.y - tgt.y),
    dz: t.dz + (ref.z - tgt.z),
    method: 'ONE_POINT',
  });
}

/**
 * 2-point rigid horizontal alignment: rotates around Y-axis so vector (tgtQ1 -> tgtQ2)
 * matches (refP1 -> refP2) in the horizontal XZ plane, then translates tgtQ1 onto refP1.
 * Returns both the new transform and a length-agreement diagnostic warning if points disagree.
 */
export function solveTwoPointRigidAlignment({
  basePlacement,
  currentTransform,
  refP1,
  refP2,
  tgtQ1,
  tgtQ2,
}) {
  const t = normalizeAlignmentTransform(currentTransform);
  const p1 = new Vector3().fromArray(refP1);
  const p2 = new Vector3().fromArray(refP2);
  const q1 = new Vector3().fromArray(tgtQ1);
  const q2 = new Vector3().fromArray(tgtQ2);
  if (![...p1.toArray(), ...p2.toArray(), ...q1.toArray(), ...q2.toArray()].every(Number.isFinite)) {
    throw new RangeError('对齐特征点坐标无效');
  }
  const refVecX = p2.x - p1.x;
  const refVecZ = p2.z - p1.z;
  const tgtVecX = q2.x - q1.x;
  const tgtVecZ = q2.z - q1.z;
  const refLen = Math.hypot(refVecX, refVecZ);
  const tgtLen = Math.hypot(tgtVecX, tgtVecZ);
  if (refLen < ALIGNMENT_MIN_PAIR_DISTANCE || tgtLen < ALIGNMENT_MIN_PAIR_DISTANCE) {
    throw new RangeError('两点水平间距过近（需大于 1 cm），请重新选择相距较远的特征点');
  }

  // Angle rotating (tgtVecX, tgtVecZ) to (refVecX, refVecZ) in right-handed Three.js Y-up (X right, Z out).
  // Rotation by +theta around +Y maps (x, z) -> (x*cos + z*sin, -x*sin + z*cos).
  const refAngle = Math.atan2(refVecX, refVecZ);
  const tgtAngle = Math.atan2(tgtVecX, tgtVecZ);
  let deltaYawRad = refAngle - tgtAngle;
  while (deltaYawRad > Math.PI) deltaYawRad -= 2 * Math.PI;
  while (deltaYawRad < -Math.PI) deltaYawRad += 2 * Math.PI;

  const deltaYawDeg = (deltaYawRad * 180) / Math.PI;
  let nextYawDeg = t.yawDeg + deltaYawDeg;
  while (nextYawDeg > 180) nextYawDeg -= 360;
  while (nextYawDeg <= -180) nextYawDeg += 360;

  // Compute where q1 lands when we rotate the member's current base position around q1?
  // Exact algebra: given current world placement of q1 in member's current transform,
  // find base-local q1_0, then place with new yawDeg around [0,0,0] so q1_0 maps to p1.
  const currentPos = computeMemberWorldPlacement(basePlacement, t).position;
  const curPosV = new Vector3().fromArray(currentPos);
  const curYawInv = new Quaternion().setFromAxisAngle(Y_AXIS, -(t.yawDeg * Math.PI) / 180);
  const basePosV = new Vector3().fromArray(basePlacement.position ?? [0, 0, 0]);
  const q1RelWorld = q1.clone().sub(curPosV);
  const q1Local = q1RelWorld.applyQuaternion(curYawInv).add(basePosV);

  const nextYawQuat = new Quaternion().setFromAxisAngle(Y_AXIS, (nextYawDeg * Math.PI) / 180);
  const rotatedBasePos = basePosV.clone().applyQuaternion(nextYawQuat);
  const rotatedQ1 = q1Local.clone().applyQuaternion(nextYawQuat);
  const worldOffsetForQ1 = p1.clone().sub(rotatedQ1);
  const dx = worldOffsetForQ1.x;
  const dy = worldOffsetForQ1.y;
  const dz = worldOffsetForQ1.z;
  void rotatedBasePos;

  const ref3D = p2.distanceTo(p1);
  const tgt3D = q2.distanceTo(q1);
  const relativeError = ref3D > 0 ? Math.abs(ref3D - tgt3D) / ref3D : 0;
  const warning = relativeError > ALIGNMENT_LENGTH_WARNING_RATIO
    ? `两点间距相差 ${(relativeError * 100).toFixed(1)}%（基准 ${ref3D.toFixed(3)} m vs 目标 ${tgt3D.toFixed(3)} m），请确认是否点选了同一组结构特征点。`
    : null;

  return {
    transform: normalizeAlignmentTransform({
      dx,
      dy,
      dz,
      yawDeg: nextYawDeg,
      pivot: [0, 0, 0],
      method: 'TWO_POINT',
    }),
    diagnostic: Object.freeze({
      deltaYawDeg,
      refLength: ref3D,
      targetLength: tgt3D,
      relativeError,
      warning,
    }),
  };
}

/**
 * Coarse bring-near alignment: shifts target bounds center to reference bounds center.
 */
export function computeQuickBringNear({ referenceBounds, targetBounds, currentTransform }) {
  const t = normalizeAlignmentTransform(currentTransform);
  const refCenter = referenceBounds.getCenter(new Vector3());
  const tgtCenter = targetBounds.getCenter(new Vector3());
  return normalizeAlignmentTransform({
    ...t,
    dx: t.dx + (refCenter.x - tgtCenter.x),
    dy: t.dy + (referenceBounds.min.y - targetBounds.min.y),
    dz: t.dz + (refCenter.z - tgtCenter.z),
    method: 'BRING_NEAR',
  });
}

/**
 * Adjusts only vertical Y elevation so targetElevationY matches referenceElevationY.
 */
export function computeElevationAlignment({ referenceElevationY, targetElevationY, currentTransform }) {
  const t = normalizeAlignmentTransform(currentTransform);
  if (!Number.isFinite(referenceElevationY) || !Number.isFinite(targetElevationY)) {
    throw new RangeError('标高参数无效');
  }
  return normalizeAlignmentTransform({
    ...t,
    dy: t.dy + (referenceElevationY - targetElevationY),
    method: 'ELEVATION',
  });
}

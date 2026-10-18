const NEAR_DISTANCE_RATIO = 0.0025;
const NEAR_MODEL_FLOOR_RATIO = 0.00001;
const NEAR_MODEL_CEILING_RATIO = 0.01;
const FAR_MODEL_RATIO = 4;
const FAR_DISTANCE_MODEL_RATIO = 2;
const MIN_DISTANCE_MODEL_RATIO = 0.00025;
const PROJECTION_UPDATE_THRESHOLD = 0.02;

type CameraMeasurement = {
  cameraDistance: number;
  modelDiagonal: number;
};

type CameraClipping = {
  near: number;
  far: number;
  minDistance: number;
};

function positiveFinite(value: number): boolean {
  return Number.isFinite(value) && value > 0;
}

export function computeDynamicCameraClipping({
  cameraDistance,
  modelDiagonal
}: CameraMeasurement): CameraClipping | null {
  if (!positiveFinite(cameraDistance) || !positiveFinite(modelDiagonal)) return null;
  const near = Math.max(
    modelDiagonal * NEAR_MODEL_FLOOR_RATIO,
    Math.min(cameraDistance * NEAR_DISTANCE_RATIO, modelDiagonal * NEAR_MODEL_CEILING_RATIO)
  );
  const far = Math.max(
    modelDiagonal * FAR_MODEL_RATIO,
    cameraDistance + modelDiagonal * FAR_DISTANCE_MODEL_RATIO
  );
  const minDistance = modelDiagonal * MIN_DISTANCE_MODEL_RATIO;
  if (!positiveFinite(near) || !positiveFinite(far) || far <= near
    || !positiveFinite(minDistance)) return null;
  return { near, far, minDistance };
}

function relativeChange(current: number, next: number): number {
  return Math.abs(next - current) / Math.max(Math.abs(current), Number.EPSILON);
}

export function shouldUpdateCameraClipping({
  currentNear,
  currentFar,
  nextNear,
  nextFar
}: {
  currentNear: number;
  currentFar: number;
  nextNear: number;
  nextFar: number;
}): boolean {
  if (!positiveFinite(nextNear) || !positiveFinite(nextFar)) return false;
  if (!positiveFinite(currentNear) || !positiveFinite(currentFar)) return true;
  return relativeChange(currentNear, nextNear) >= PROJECTION_UPDATE_THRESHOLD
    || relativeChange(currentFar, nextFar) >= PROJECTION_UPDATE_THRESHOLD;
}

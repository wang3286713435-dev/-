import { Box3, PerspectiveCamera, Vector3 } from 'three';

let runtimeModelSequence = 0;

export function createRuntimeModelId(now = Date.now()): string {
  runtimeModelSequence = (runtimeModelSequence + 1) % 1_000_000;
  return `zhuoyu-viewer-${now.toString(36)}-${runtimeModelSequence.toString(36)}`;
}

export function fitCameraToBox(
  camera: PerspectiveCamera,
  target: Vector3,
  box: Box3,
  padding = 1.35
): void {
  if (box.isEmpty()) throw new Error('模型没有可显示的几何范围');
  const center = box.getCenter(new Vector3());
  const size = box.getSize(new Vector3());
  if (![...center.toArray(), ...size.toArray()].every(Number.isFinite)) {
    throw new Error('模型几何范围无效');
  }
  const radius = Math.max(size.x, size.y, size.z, 0.5) / 2;
  const distance = radius / Math.tan((camera.fov * Math.PI) / 360) * padding;
  target.copy(center);
  camera.position.copy(center).addScaledVector(new Vector3(1, 0.8, 1).normalize(), distance);
  camera.near = Math.max(distance / 10_000, 0.001);
  camera.far = Math.max(distance * 100, 1_000);
  camera.lookAt(target);
  camera.updateProjectionMatrix();
  camera.updateMatrixWorld();
}

export function normalizeRuntimeExternalId(value: unknown): string | null {
  if (typeof value !== 'string') return null;
  const normalized = value.trim();
  return normalized.length > 0 && normalized.length <= 256 ? normalized : null;
}

export function createViewerDisplayTransforms({ three, getModel, getMeshes, onChange = () => {},
  requestFrame = (callback) => requestAnimationFrame(callback),
  cancelFrame = (id) => cancelAnimationFrame(id), durationMs = 420 }) {
  if (!three?.Matrix4 || !three?.Vector3 || typeof getModel !== 'function'
    || typeof getMeshes !== 'function' || typeof requestFrame !== 'function'
    || typeof cancelFrame !== 'function' || typeof onChange !== 'function'
    || !Number.isFinite(durationMs) || durationMs <= 0) throw new TypeError('invalid display transform dependencies');
  const entries = new Map();
  let currentProgress = 0;
  let version = 0;
  let frameId = null;
  let animationGeneration = 0;
  let disposed = false;
  const requireProgress = (progress) => {
    if (!Number.isFinite(progress) || progress < 0 || progress > 1) {
      throw new TypeError('display progress must be finite and between 0 and 1');
    }
    return progress;
  };
  const cancel = () => {
    animationGeneration += 1;
    if (frameId !== null) cancelFrame(frameId);
    frameId = null;
  };

  const restore = (entry) => {
    entry.mesh.position.copy(entry.position);
    entry.mesh.quaternion.copy(entry.quaternion);
    entry.mesh.scale.copy(entry.scale);
    entry.mesh.matrix.copy(entry.baseMatrix);
    entry.mesh.matrixWorldNeedsUpdate = true;
  };
  const capture = () => {
    if (disposed) return false;
    let changed = false;
    const model = getModel();
    model?.object.updateWorldMatrix(true, true);
    const current = new Set(getMeshes());
    for (const mesh of entries.keys()) if (!current.has(mesh)) { entries.delete(mesh); changed = true; }
    for (const mesh of current) {
      if (mesh.matrixAutoUpdate) mesh.updateMatrix();
      const previous = entries.get(mesh);
      if (previous && (previous.appliedMatrix ?? previous.baseMatrix).equals(mesh.matrix)) continue;
      changed = true;
      entries.set(mesh, { mesh, position: mesh.position.clone(), quaternion: mesh.quaternion.clone(),
        scale: mesh.scale.clone(), baseMatrix: mesh.matrix.clone(), baseWorldMatrix: mesh.matrixWorld.clone() });
    }
    return changed;
  };
  const visible = (mesh) => {
    for (let object = mesh; object; object = object.parent) if (!object.visible) return false;
    return true;
  };
  const snapshot = () => Object.freeze({ version, progress: currentProgress,
    meshes: Object.freeze([...entries.values()].map((entry) => Object.freeze({ mesh: entry.mesh,
      baseMatrix: entry.baseMatrix.clone(), baseWorldMatrix: entry.baseWorldMatrix.clone(),
      worldMatrix: entry.mesh.matrixWorld.clone(), visible: visible(entry.mesh),
      worldOffset: Object.freeze(new three.Vector3().setFromMatrixPosition(entry.mesh.matrixWorld)
        .sub(new three.Vector3().setFromMatrixPosition(entry.baseWorldMatrix)).toArray()),
    }))) });
  const apply = (progress) => {
    if (disposed) return false;
    capture();
    const model = getModel();
    for (const entry of entries.values()) restore(entry);
    model.object.updateWorldMatrix(true, true);
    const center = model.box.getCenter(new three.Vector3());
    const strength = progress * model.box.getSize(new three.Vector3()).length() * 0.14;
    const ordered = [...entries.values()];
    const depth = (mesh) => { let count = 0; for (let parent = mesh.parent; parent; parent = parent.parent) count += 1; return count; };
    ordered.sort((a, b) => depth(a.mesh) - depth(b.mesh));
    // Freeze every baseline before moving a parent, otherwise a child inherits its explosion twice.
    for (const entry of ordered) entry.baseWorldMatrix.copy(entry.mesh.matrixWorld);
    for (const entry of ordered) {
      const direction = new three.Vector3().setFromMatrixPosition(entry.baseWorldMatrix).sub(center);
      if (direction.lengthSq() === 0) direction.set(0, 0, 1);
      direction.normalize().multiplyScalar(strength);
      if (progress !== 0) {
        const inverseParent = entry.mesh.parent?.matrixWorld.clone().invert() ?? new three.Matrix4();
        const targetWorld = new three.Vector3().setFromMatrixPosition(entry.baseWorldMatrix).add(direction);
        const targetLocal = targetWorld.applyMatrix4(inverseParent);
        const localOffset = targetLocal.sub(new three.Vector3().setFromMatrixPosition(entry.baseMatrix));
        entry.mesh.position.add(localOffset);
        if (entry.mesh.matrixAutoUpdate) entry.mesh.updateMatrix();
        else {
          entry.mesh.matrix.elements[12] += localOffset.x;
          entry.mesh.matrix.elements[13] += localOffset.y;
          entry.mesh.matrix.elements[14] += localOffset.z;
        }
        entry.mesh.updateWorldMatrix(false, false);
      }
    }
    model.object.updateWorldMatrix(true, true);
    for (const entry of entries.values()) entry.appliedMatrix = entry.mesh.matrix.clone();
    currentProgress = progress;
    version += 1;
    onChange({ version, progress });
    return { version, progress };
  };
  return Object.freeze({
    capture() { if (capture()) apply(currentProgress); return snapshot(); },
    apply(progress) { if (disposed) return false; requireProgress(progress); cancel(); return apply(progress); },
    animate(target) {
      if (disposed) return false;
      requireProgress(target);
      cancel();
      const generation = animationGeneration;
      const from = currentProgress;
      let startedAt = null;
      const step = (now) => {
        if (disposed || generation !== animationGeneration) return;
        frameId = null;
        startedAt ??= now;
        const elapsed = Math.max(0, Math.min(1, (now - startedAt) / durationMs));
        apply(from + (target - from) * elapsed);
        if (elapsed < 1) frameId = requestFrame(step);
      };
      frameId = requestFrame(step);
      return true;
    },
    refresh() {
      if (disposed) return false;
      return capture() ? apply(currentProgress) : { version, progress: currentProgress };
    },
    cancel,
    dispose() {
      if (disposed) return;
      cancel();
      for (const entry of entries.values()) restore(entry);
      getModel()?.object.updateWorldMatrix(true, true);
      entries.clear();
      currentProgress = 0;
      version += 1;
      disposed = true;
    },
    snapshot,
    get version() { return version; },
    get currentProgress() { return currentProgress; },
  });
}

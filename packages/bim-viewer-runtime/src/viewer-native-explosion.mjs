import { Box3, Matrix3, Vector3 } from 'three';
import { EditRequestType } from '@thatopen/fragments';

function snapshotSemanticGroups(value = new Map()) {
  if (!(value instanceof Map)) throw new TypeError('Semantic groups must be a stable-id Map');
  const used = new Set(), groups = new Map();
  for (const [stableId, ids] of value) {
    if (typeof stableId !== 'string' || !stableId.trim() || stableId.length > 4096
      || /[\u0000-\u001f\u007f]/.test(stableId) || !Array.isArray(ids) || !ids.length) {
      throw new Error('Invalid semantic component group');
    }
    for (const id of ids) {
      if (!Number.isSafeInteger(id) || id <= 0 || used.has(id)) throw new Error('Invalid or overlapping semantic geometry identity');
      used.add(id);
    }
    groups.set(stableId, Object.freeze([...ids].sort((a, b) => a - b)));
  }
  return groups;
}

function sameSemanticGroups(left, right) {
  return left.size === right.size && [...left].every(([key, ids]) => {
    const other = right.get(key);
    return other?.length === ids.length && ids.every((id, index) => id === other[index]);
  });
}

/** Native SDK edits in DEFAULT LOD. No full-model vertex extraction or saved IFC edit.
 * Source bytes and original transforms remain private immutable snapshots.
 * The caller must suspend picking while busy and await reapplying current UI state
 * in onRenderModel. Desktop timing is not mobile-device memory acceptance.
 */
export function createNativeExplosionController({
  fragments, getModel, sourceBytes, modelId, camera, semanticGroups,
  onBusy = () => {}, onRenderModel = () => {}, debounceMs = 200, referenceBounds,
}) {
  if (!(sourceBytes instanceof Uint8Array) && !(sourceBytes instanceof ArrayBuffer)) {
    throw new TypeError('Native explosion requires original fragment bytes');
  }
  const sharedBounds=referenceBounds===undefined?null:referenceBounds?.isBox3?referenceBounds.clone():new Box3(
    new Vector3().fromArray(referenceBounds?.min??[]),new Vector3().fromArray(referenceBounds?.max??[]));
  if(sharedBounds&&(sharedBounds.isEmpty()||![...sharedBounds.min.toArray(),...sharedBounds.max.toArray()].every(Number.isFinite)
    ||sharedBounds.getSize(new Vector3()).length()<=0))throw new RangeError('Invalid shared explosion reference bounds');
  const retainedSource = sourceBytes instanceof Uint8Array ? sourceBytes.slice() : new Uint8Array(sourceBytes.slice(0));
  if (!retainedSource.byteLength) throw new Error('Original fragment bytes are empty');
  let baseModel = getModel(), renderModel = baseModel, metadata, committedProgress = 0;
  let componentGroups = snapshotSemanticGroups(semanticGroups);
  let disposed = false, busy = false, queued = null, inFlight = null, timer = null, drainPromise = null;
  let committedValid = true;
  if (!Number.isFinite(debounceMs) || debounceMs < 0 || debounceMs > 1000) throw new RangeError('Invalid explosion debounce');

  async function initialize() {
    if (metadata) return metadata;
    if (!baseModel || baseModel.modelId !== modelId || baseModel.parentModelId) {
      throw new Error('Native explosion must start from the source model');
    }
    // The public boxes are already world AABBs, but the SDK does not refresh
    // matrixWorld itself. Include parent placement and unit scale before reading.
    baseModel.object.updateWorldMatrix(true, false);
    const [ids, transforms] = await Promise.all([
      baseModel.getItemsIdsWithGeometry(), baseModel.getGlobalTransforms(),
    ]);
    const boxes = await baseModel.getBoxes(ids);
    if (!ids.length || ids.length !== boxes.length || new Set(ids).size !== ids.length) {
      throw new Error('Geometry identity coverage is incomplete');
    }
    const bounds = sharedBounds ?? baseModel.box;
    const center = bounds.getCenter(new Vector3());
    const distance = bounds.getSize(new Vector3()).length() * 0.14;
    if (!Number.isFinite(distance) || distance <= 0) throw new Error('Invalid source model bounds');
    const linear = new Matrix3().setFromMatrix4(baseModel.object.matrixWorld);
    if (!Number.isFinite(linear.determinant()) || linear.determinant() === 0) throw new Error('Invalid source placement');
    const inverseLinear = linear.invert(), geometryIds = new Set(ids), groupForId = new Map();
    for (const [stableId, members] of componentGroups) for (const id of members) {
      if (!geometryIds.has(id)) throw new Error('Semantic group contains foreign geometry identity');
      groupForId.set(id, stableId);
    }
    const groupBoxes = new Map();
    ids.forEach((id, index) => {
      const box = boxes[index];
      if (!box || box.isEmpty() || ![...box.min.toArray(), ...box.max.toArray()].every(Number.isFinite)) {
        throw new Error('Invalid component bounds');
      }
      const key = groupForId.get(id) ?? id;
      if (groupBoxes.has(key)) groupBoxes.get(key).union(box);
      else groupBoxes.set(key, box.clone());
    });
    const groupDirections = new Map([...groupBoxes].map(([key, box]) => {
      const direction = box.getCenter(new Vector3()).sub(center);
      if (!direction.toArray().every(Number.isFinite)) throw new Error('Invalid component bounds');
      if (direction.lengthSq() > distance * distance * 1e-20) direction.normalize();
      else direction.set(0, 0, 0);
      direction.multiplyScalar(distance).applyMatrix3(inverseLinear);
      if (!direction.toArray().every(Number.isFinite)) throw new Error('Invalid source placement');
      return [key, direction];
    }));
    const directions = new Map(ids.map(id => [id, groupDirections.get(groupForId.get(id) ?? id).clone()]));
    const originalTransforms = [...transforms].map(([localId, data]) => {
      if (!directions.has(data.itemId) || !Number.isSafeInteger(localId)
        || ![data.position, data.xDirection, data.yDirection].every(vector => Array.isArray(vector)
          && vector.length === 3 && vector.every(Number.isFinite))) {
        throw new Error('Global transform is not bound to a geometry component');
      }
      return [localId, { itemId: data.itemId, position: data.position.slice(),
        xDirection: data.xDirection.slice(), yDirection: data.yDirection.slice() }];
    });
    const covered = new Set(originalTransforms.map(([, transform]) => transform.itemId));
    if (covered.size !== ids.length || ids.some(id => !covered.has(id))) {
      throw new Error('Semantic transform coverage is incomplete');
    }
    metadata = { ids, directions, originalTransforms };
    return metadata;
  }

  async function releaseDelta() {
    if (!baseModel || !fragments.models.list.has(modelId)) return;
    await fragments.editor.reset(modelId);
    // Public writable SDK property; reset disposes the object but leaves this stale.
    baseModel.deltaModelId = null;
    renderModel = baseModel;
  }

  async function reloadSource() {
    const parent = baseModel.object.parent;
    const placement = { position: baseModel.object.position.clone(), quaternion: baseModel.object.quaternion.clone(),
      scale: baseModel.object.scale.clone(), matrix: baseModel.object.matrix.clone(), matrixAutoUpdate: baseModel.object.matrixAutoUpdate };
    const nextCamera = baseModel.camera ?? camera;
    await releaseDelta();
    if (fragments.models.list.has(modelId)) await fragments.disposeModel(modelId);
    baseModel = await fragments.load(retainedSource.slice(), { modelId, camera: nextCamera });
    baseModel.object.position.copy(placement.position); baseModel.object.quaternion.copy(placement.quaternion);
    baseModel.object.scale.copy(placement.scale); baseModel.object.matrix.copy(placement.matrix);
    baseModel.object.matrixAutoUpdate = placement.matrixAutoUpdate;
    parent?.add(baseModel.object);
    baseModel.object.updateWorldMatrix(true, true);
    renderModel = baseModel;
    await fragments.update(true);
    return baseModel;
  }

  async function apply(progress) {
    const original = await initialize();
    if (disposed) return { model: renderModel, reloaded: false };
    if (progress === 0) {
      if (renderModel === baseModel && committedProgress === 0) return { model: baseModel, reloaded: false };
      return { model: await reloadSource(), reloaded: true };
    }
    if (renderModel !== baseModel || baseModel.deltaModelId) {
      // Release the old delta before allocating its replacement on mobile. A busy
      // state covers the short transition; requests cannot overlap this operation.
      await releaseDelta();
      await fragments.update(true);
      if (disposed) return { model: renderModel, reloaded: false };
    }
    const actions = original.originalTransforms.map(([localId, data]) => {
      const delta = original.directions.get(data.itemId);
      return { type: EditRequestType.UPDATE_GLOBAL_TRANSFORM, localId, data: {
        itemId: data.itemId, position: data.position.map((value, axis) => value + delta.getComponent(axis) * progress),
        xDirection: data.xDirection.slice(), yDirection: data.yDirection.slice(),
      } };
    });
    await fragments.editor.edit(modelId, actions, { removeRedo: true });
    const models = [...fragments.models.list.values()].filter(candidate => candidate.parentModelId === modelId);
    if (models.length !== 1) throw new Error('Expected exactly one native explosion delta');
    renderModel = models[0];
    return { model: renderModel, reloaded: false };
  }

  function schedule(immediate) {
    if (drainPromise || disposed) return;
    clearTimeout(timer);
    if (immediate) start();
    else timer = setTimeout(start, debounceMs);
  }

  function start() {
    clearTimeout(timer); timer = null;
    if (drainPromise || disposed || !queued) return;
    drainPromise = (async () => {
      busy = true;
      try {
        await onBusy(true);
        while (queued && !disposed) {
          const task = queued; queued = null; inFlight = task;
          try {
            committedValid = false;
            const result = await apply(task.progress);
            if (disposed || queued) {
              task.resolve({ status: disposed ? 'DISPOSED' : 'SUPERSEDED', progress: committedProgress });
              continue;
            }
            await onRenderModel(result.model, { baseModel, progress: task.progress, reloaded: result.reloaded });
            committedProgress = task.progress; committedValid = true;
            task.resolve({ status: 'APPLIED', progress: committedProgress });
          } catch (error) {
            if (metadata && !disposed) {
              try {
                const restored = await reloadSource();
                await onRenderModel(restored, { baseModel, progress: 0, reloaded: true, recovery: true });
                committedProgress = 0; committedValid = true;
              } catch (recoveryError) {
                task.reject(new AggregateError([error, recoveryError], 'Explosion update and source recovery failed'));
                continue;
              }
            }
            task.reject(error);
          } finally { if (inFlight === task) inFlight = null; }
        }
      } catch (error) { if (queued) { queued.reject(error); queued = null; } }
      finally {
        busy = false;
        try { await onBusy(false); } finally {
          drainPromise = null;
          if (queued && !disposed) schedule(true);
        }
      }
    })();
  }

  function request(progress, { immediate = false } = {}) {
    if (disposed) return Promise.reject(new Error('Native explosion controller is disposed'));
    if (!Number.isFinite(progress) || progress < 0 || progress > 1) return Promise.reject(new RangeError('Explosion progress must be 0..1'));
    if (queued?.progress === progress) { schedule(immediate); return queued.promise; }
    if (inFlight?.progress === progress) {
      if (queued) { queued.resolve({ status: 'SUPERSEDED', progress: committedProgress }); queued = null; }
      return inFlight.promise;
    }
    // A slider emits input and change for the same target. Once its source edit
    // and presentation are committed, it must not allocate/rebind/replay again.
    // Explicit zero requests retain their source reset/recovery contract.
    if (!queued && !inFlight && committedValid && progress > 0 && progress === committedProgress) {
      return Promise.resolve({ status: 'APPLIED', progress: committedProgress });
    }
    if (queued) queued.resolve({ status: 'SUPERSEDED', progress: committedProgress });
    let resolve, reject;
    const promise = new Promise((done, fail) => { resolve = done; reject = fail; });
    queued = { progress, resolve, reject, promise };
    schedule(immediate);
    return promise;
  }

  return {
    request,
    async setSemanticGroups(groups, { resetToZero = false } = {}) {
      if (disposed) throw new Error('Native explosion controller is disposed');
      const next = snapshotSemanticGroups(groups);
      if (sameSemanticGroups(componentGroups, next)) return { status: 'UNCHANGED', progress: committedProgress };
      const knownIds = new Set(metadata?.ids ?? await baseModel.getItemsIdsWithGeometry());
      for (const members of next.values()) for (const id of members) {
        if (!knownIds.has(id)) throw new Error('Semantic group contains foreign geometry identity');
      }
      if (resetToZero && (committedProgress !== 0 || renderModel !== baseModel || busy || queued)) {
        const result = await request(0, { immediate: true });
        await drainPromise;
        if (result.status !== 'APPLIED') throw new Error('Semantic group change requires a completed zero target');
      }
      if (disposed) throw new Error('Native explosion controller is disposed');
      if (busy || queued || drainPromise || committedProgress !== 0 || renderModel !== baseModel) {
        throw new Error('Semantic group change requires idle at zero');
      }
      componentGroups = next;
      // The old direction basis was used all the way back to source zero.
      // Re-read pristine source metadata for the next target, never a delta.
      metadata = undefined;
      return { status: 'UPDATED', progress: 0 };
    },
    getRenderModel: () => renderModel,
    getBaseModel: () => baseModel,
    getProgress: () => committedProgress,
    async getWorldOffsets() {
      if (disposed) throw new Error('Native explosion controller is disposed');
      const original = await initialize();
      baseModel.object.updateWorldMatrix(true, false);
      const linear = new Matrix3().setFromMatrix4(baseModel.object.matrixWorld);
      return new Map([...original.directions].map(([localId, direction]) => [localId,
        Object.freeze(direction.clone().applyMatrix3(linear).toArray())]));
    },
    isBusy: () => busy || Boolean(queued),
    async dispose() {
      disposed = true; clearTimeout(timer); timer = null;
      if (queued) { queued.resolve({ status: 'DISPOSED', progress: committedProgress }); queued = null; }
      await drainPromise;
      if (renderModel !== baseModel) await releaseDelta();
    },
  };
}

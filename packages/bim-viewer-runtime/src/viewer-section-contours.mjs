import { Box3, BufferAttribute, BufferGeometry, LineBasicMaterial, LineSegments, Matrix3, Matrix4, Plane, Vector3 } from 'three';

const SCOPE = 'OFFICIAL_GEOMETRY_EDGES_EXCLUDING_IFCSPACE';
const MAX_IDS = 500_000;
const failure = reason => Object.assign(new Error(reason), { contourReason: reason });
const emptyCounts = () => ({ planeCount: 0, visibleCount: 0, candidateCount: 0, segmentCount: 0, boxBatches: 0, sectionBatches: 0 });

/** Explicit, bounded extraction; never runs from the render loop and never reads fillsIndices. */
export function createViewerSectionContours({ scene, getModel, getPlanes, getGeometryIds, getHiddenIds = () => new Set(),
  getVersion, requestRender = () => {}, onState = () => {}, batchSize = 64, maxSegments = 150_000 } = {}) {
  if (!scene?.isObject3D || [getModel, getPlanes, getGeometryIds, getHiddenIds].some(value => typeof value !== 'function')) {
    throw new TypeError('Section contours require a scene and current-model getters');
  }
  if (!Number.isSafeInteger(batchSize) || batchSize < 1 || batchSize > 1024
    || !Number.isSafeInteger(maxSegments) || maxSegments < 1 || maxSegments > 1_000_000) throw new RangeError('Invalid contour budgets');
  let generation = 0, disposed = false, draining = false, activeTask = null, pendingTask = null;
  let state = Object.freeze({ status: 'IDLE', reason: null, generation, scope: SCOPE, ...emptyCounts() });
  const owned = new Set();
  function publish(status, reason = null, counts = emptyCounts()) {
    const next = Object.freeze({ status, reason, generation, scope: SCOPE, ...counts }); state = next;
    try { onState(next); } catch { /* An observer must not break resource ownership. */ }
    return next;
  }
  function clearLines() {
    const materials = new Set();
    for (const line of owned) { line.removeFromParent(); line.geometry.dispose(); materials.add(line.material); }
    owned.clear(); for (const material of materials) material.dispose();
    requestRender();
  }
  function validIds(value) {
    if (!Array.isArray(value) && !(value instanceof Set)) throw failure('GEOMETRY_IDS_UNAVAILABLE');
    const ids = [...value];
    if (ids.length > MAX_IDS || new Set(ids).size !== ids.length || ids.some(id => !Number.isSafeInteger(id) || id <= 0)) {
      throw failure('GEOMETRY_IDS_INVALID');
    }
    return ids;
  }
  function capture() {
    const model = getModel();
    if (!model?.object?.isObject3D || typeof model.getBoxes !== 'function' || typeof model.getSection !== 'function') throw failure('MODEL_UNAVAILABLE');
    const sourcePlanes = getPlanes();
    if (!Array.isArray(sourcePlanes) || sourcePlanes.length > 24) throw failure('PLANES_INVALID');
    const planes = sourcePlanes.map(value => {
      if (!value?.isPlane || ![...value.normal.toArray(), value.constant].every(Number.isFinite) || value.normal.lengthSq() === 0) throw failure('PLANES_INVALID');
      return new Plane().copy(value).normalize();
    });
    const ids = validIds(getGeometryIds()), all = new Set(ids), hidden = new Set(validIds(getHiddenIds()));
    if ([...hidden].some(id => !all.has(id))) throw failure('HIDDEN_IDS_INVALID');
    model.object.updateWorldMatrix(true, false);
    const placement = model.object.matrixWorld.clone();
    if (!placement.elements.every(Number.isFinite) || placement.determinant() === 0) throw failure('PLACEMENT_INVALID');
    return { generation, model, planes, all, version:getVersion?.(), ids: ids.filter(id => !hidden.has(id)), hidden, placement, counts: { ...emptyCounts(), planeCount: planes.length, visibleCount: ids.length - hidden.size } };
  }
  function assertCurrent(context) {
    if (disposed || context.cancelled || context.generation !== generation || getModel() !== context.model) throw failure('CANCELLED');
    context.model.object.updateWorldMatrix(true,false);
    if(!context.placement.equals(context.model.object.matrixWorld))throw failure('CANCELLED');
    // Hosts with an atomic geometry/clip/visibility epoch avoid rescanning the
    // complete model at every RPC boundary. Standalone callers get deep checks.
    if(getVersion) {if(!Object.is(context.version,getVersion()))throw failure('CANCELLED');return;}
    const currentPlanes=getPlanes();
    if(!Array.isArray(currentPlanes) || currentPlanes.length!==context.planes.length)throw failure('CANCELLED');
    for(let i=0;i<currentPlanes.length;i++) {
      const plane=currentPlanes[i]?.clone?.().normalize();
      if(!plane || plane.constant!==context.planes[i].constant || !plane.normal.equals(context.planes[i].normal))throw failure('CANCELLED');
    }
    const ids=new Set(validIds(getGeometryIds())), hidden=new Set(validIds(getHiddenIds()));
    if(ids.size!==context.all.size || [...ids].some(id=>!context.all.has(id))
      || hidden.size!==context.hidden.size || [...hidden].some(id=>!context.hidden.has(id)))throw failure('CANCELLED');
  }
  function validateBoxes(values, expected) {
    if (!Array.isArray(values) || values.length !== expected) throw failure('BOX_IDENTITY_COVERAGE');
    for (const value of values) if (!value?.isBox3 || value.isEmpty()
      || ![...value.min.toArray(), ...value.max.toArray()].every(Number.isFinite)) throw failure('BOXES_INVALID');
  }
  function readSection(result, context) {
    const buffer = result?.buffer, count = result?.index;
    if (!(buffer instanceof Float32Array) || !Number.isSafeInteger(count) || count < 0 || count % 2
      || count * 3 > buffer.length) throw failure('SECTION_RESULT_INVALID');
    if (count * 3 === buffer.length) throw failure('SECTION_CAPACITY_REACHED');
    const segments = count / 2;
    if (context.counts.segmentCount + segments > maxSegments) throw failure('SEGMENT_BUDGET_EXCEEDED');
    const positions = buffer.slice(0, count * 3);
    if (!positions.every(Number.isFinite)) throw failure('SECTION_RESULT_INVALID');
    context.counts.segmentCount += segments; return positions;
  }
  async function run(context) {
    const boxes = new Map(), worldBounds = new Box3(), boxBatch = Math.min(2048, Math.max(64, batchSize * 8));
    for (let offset = 0; offset < context.ids.length; offset += boxBatch) {
      assertCurrent(context); const ids = context.ids.slice(offset, offset + boxBatch);
      const result = await context.model.getBoxes(ids); assertCurrent(context); context.counts.boxBatches++;
      validateBoxes(result, ids.length);
      ids.forEach((id, index) => { const value = result[index].clone(); boxes.set(id, value); worldBounds.union(value); });
    }
    if (boxes.size !== context.ids.length) throw failure('BOX_IDENTITY_COVERAGE');
    const inverse = context.placement.clone().invert(), inverseLinear = new Matrix3().setFromMatrix4(inverse);
    const diagonal = worldBounds.isEmpty() ? 0 : worldBounds.getSize(new Vector3()).length();
    const epsilon = Math.max(diagonal * 1e-6, 1e-9), collected = [];
    for (const worldPlane of context.planes) {
      const candidates = context.ids.filter(id => boxes.get(id).intersectsPlane(worldPlane));
      context.counts.candidateCount += candidates.length;
      const localPlane = worldPlane.clone().applyMatrix4(inverse), shift = worldPlane.normal.clone().multiplyScalar(epsilon).applyMatrix3(inverseLinear);
      const chunks = [];
      for (let offset = 0; offset < candidates.length; offset += batchSize) {
        assertCurrent(context); const ids = candidates.slice(offset, offset + batchSize);
        const result = await context.model.getSection(localPlane.clone(), ids); assertCurrent(context); context.counts.sectionBatches++;
        const positions = readSection(result, context);
        for (let index = 0; index < positions.length; index += 3) {
          positions[index] += shift.x; positions[index + 1] += shift.y; positions[index + 2] += shift.z;
        }
        if(!positions.every(Number.isFinite))throw failure('SECTION_PRESENTATION_OVERFLOW');
        chunks.push(positions);
      }
      collected.push(chunks);
    }
    assertCurrent(context); scene.updateWorldMatrix(true, false);
    if(!scene.matrixWorld.elements.every(Number.isFinite) || scene.matrixWorld.determinant()===0)throw failure('PRESENTATION_PLACEMENT_INVALID');
    const relativePlacement = new Matrix4().copy(scene.matrixWorld).invert().multiply(context.placement);
    for (const [index, chunks] of collected.entries()) {
      const length = chunks.reduce((total, value) => total + value.length, 0); if (!length) continue;
      const positions = new Float32Array(length); let offset = 0;
      for (const chunk of chunks) { positions.set(chunk, offset); offset += chunk.length; }
      const geometry = new BufferGeometry().setAttribute('position', new BufferAttribute(positions, 3));
      const material = new LineBasicMaterial({ color: 0x244661, depthWrite: false });
      const line = new LineSegments(geometry, material); line.name = `viewer-section-contour:${context.generation}:${index}`;
      line.userData.viewerSectionContour = true; line.matrixAutoUpdate = false; line.matrix.copy(relativePlacement);
      scene.add(line); owned.add(line);
    }
    requestRender(); return publish('READY', null, context.counts);
  }
  function settle(task, result) {
    if (task.settled) return;
    task.settled = true; task.signal?.removeEventListener('abort', task.onAbort); task.resolve(result);
  }
  function finishTask(task, status, reason = status) {
    if (!task) return; task.context.cancelled = true;
    settle(task, Object.freeze({ status, reason, generation: task.context.generation, scope: SCOPE, ...task.context.counts }));
  }
  async function drain() {
    if (draining) return; draining = true;
    try {
      while (pendingTask && !disposed) {
        const task = pendingTask; pendingTask = null; activeTask = task;
        try { assertCurrent(task.context); settle(task, await run(task.context)); }
        catch (error) {
          if (task.settled) continue;
          if (disposed || task.context.generation !== generation) finishTask(task, disposed ? 'DISPOSED' : 'SUPERSEDED');
          else {
            clearLines(); const status = error?.contourReason === 'CANCELLED' ? 'CANCELLED' : 'UNAVAILABLE';
            settle(task, publish(status, error?.contourReason ?? 'OFFICIAL_SECTION_UNAVAILABLE', task.context.counts));
          }
        } finally { if (activeTask === task) activeTask = null; }
      }
    } finally { draining = false; if (pendingTask && !disposed) void drain(); }
  }
  function invalidate(status) {
    generation++; clearLines(); finishTask(activeTask, status); finishTask(pendingTask, status); pendingTask = null;
  }
  return {
    update({ signal } = {}) {
      if (disposed) return Promise.resolve(state);
      invalidate('SUPERSEDED'); let context;
      try {
        if (signal?.aborted) return Promise.resolve(publish('CANCELLED', 'ABORTED'));
        context = capture();
        let resolve; const promise = new Promise(done => { resolve = done; });
        const task = { context, resolve, settled: false, signal, onAbort: null };
        task.onAbort = () => {
          finishTask(task, 'CANCELLED', 'ABORTED');
          if (pendingTask === task) pendingTask = null;
          if (!disposed && context.generation === generation) { clearLines(); publish('CANCELLED', 'ABORTED', context.counts); }
        };
        pendingTask = task; signal?.addEventListener('abort', task.onAbort, { once: true });
        publish('UPDATING', null, context.counts); void drain(); return promise;
      }
      catch (error) {
        clearLines(); return Promise.resolve(publish('UNAVAILABLE', error?.contourReason ?? 'OFFICIAL_SECTION_UNAVAILABLE', context?.counts));
      }
    },
    cancel() { if (disposed) return; invalidate('CANCELLED'); publish('CANCELLED', 'CANCELLED'); },
    clear() { if (disposed) return; invalidate('CANCELLED'); publish('IDLE'); },
    dispose() { if (disposed) return; disposed = true; invalidate('DISPOSED'); publish('DISPOSED'); },
    getState: () => state,
  };
}

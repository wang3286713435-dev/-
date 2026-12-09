import {validateViewpointSections} from './viewer-viewpoint-state.mjs';
import { BackSide, Box3, BoxGeometry, BufferGeometry, Color, ConeGeometry, EdgesGeometry, Float32BufferAttribute, FrontSide,
  Group, LineSegments, Matrix4, Mesh, Plane, Ray, Raycaster, ShaderMaterial, SphereGeometry, Vector2, Vector3 } from 'three';
import { TransformControls, TransformControlsPlane } from 'three/examples/jsm/controls/TransformControls.js';
import { clearViewerOrbitInertia } from './viewer-orbit-inertia.mjs';

const axes = Object.freeze({ X: [1, 0, 0], Y: [0, 1, 0], Z: [0, 0, 1] });
const zAxis = new Vector3(0, 0, 1), yAxis = new Vector3(0, 1, 0);
const axisColors = Object.freeze({ X: 0xe15353, Y: 0x32a678, Z: 0x377bd6 });
function overlayMaterial(color, opacity = 1, depthTest = false) {
  // Own overlay shaders deliberately omit clipping chunks, so a control can be
  // dragged back even when another section has clipped its world-space location.
  return new ShaderMaterial({ uniforms: { sectionColor: { value: new Color(color) }, sectionOpacity: { value: opacity } },
    vertexShader: 'void main(){gl_Position=projectionMatrix*modelViewMatrix*vec4(position,1.0);}',
    fragmentShader: 'uniform vec3 sectionColor;uniform float sectionOpacity;void main(){gl_FragColor=vec4(sectionColor,sectionOpacity);}',
    transparent: opacity < 1, depthWrite: false, depthTest, toneMapped: false });
}
function disposeHelper(helper) {
  const geometries = new Set(), materials = new Set();
  helper.traverse(node => { if (node.geometry) geometries.add(node.geometry);
    for (const material of Array.isArray(node.material) ? node.material : [node.material]) if (material) materials.add(material); });
  helper.removeFromParent(); helper.clear();
  for (const geometry of geometries) geometry.dispose(); for (const material of materials) material.dispose();
}
const boxPlanes = box => [
  new Plane(new Vector3(1, 0, 0), -box.min.x), new Plane(new Vector3(-1, 0, 0), box.max.x),
  new Plane(new Vector3(0, 1, 0), -box.min.y), new Plane(new Vector3(0, -1, 0), box.max.y),
  new Plane(new Vector3(0, 0, 1), -box.min.z), new Plane(new Vector3(0, 0, -1), box.max.z),
];
const vector = (value, label) => {
  const data = value?.isVector3 ? value.toArray() : value;
  if (!Array.isArray(data) || data.length !== 3 || !data.every(Number.isFinite)) throw new TypeError(`Invalid ${label}`);
  return new Vector3().fromArray(data);
};
function readBounds(value) {
  if (!value) throw new TypeError('World bounds are required');
  const result = new Box3(vector(value.min, 'bounds minimum'), vector(value.max, 'bounds maximum'));
  if (result.isEmpty() || !result.getSize(new Vector3()).length()) throw new RangeError('World bounds must have a positive extent');
  return result;
}

/** Plane distances use the renderer convention: negative is clipped away. */
export function createViewerSectionTools({ scene, camera, canvas, controls, requestRender = () => {}, onChange = () => {} } = {}) {
  if (!scene?.isObject3D || !camera?.isCamera || !canvas?.addEventListener || !canvas?.removeEventListener || !controls) {
    throw new TypeError('Section tools require scene, camera, canvas and orbit controls');
  }
  const tools = new Map();
  let batchDepth=0;
  const root = new Group(); root.name = 'viewer-section-tools'; root.matrixAutoUpdate = false;
  root.userData.viewerSectionHelper = true; scene.add(root);
  const previousTouchAction = canvas.style.touchAction, previousCursor = canvas.style.cursor;
  const transform = new TransformControls(camera, canvas);
  // Use public pointer methods with one capture-phase owner. The stock DOM
  // wrapper captures every pointerdown, even misses, and would contend with Orbit.
  transform.disconnect(); canvas.style.touchAction = previousTouchAction;
  transform.setMode('translate'); transform.setSpace('local'); transform.setSize(.8);
  transform.showX = false; transform.showY = false; transform.showZ = true;
  const transformHelper=transform.getHelper();root.add(transformHelper);
  const dragPlane=transformHelper.children.find(object=>object instanceof TransformControlsPlane);
  if(!dragPlane)throw new Error('TransformControls drag plane is unavailable');
  dragPlane.geometry.computeBoundingBox();
  const dragSurface=new Plane(zAxis,0),dragRay=new Ray(),dragPoint=new Vector3(),dragLocalPoint=new Vector3(),dragInverse=new Matrix4();
  // The stock 100000-wide triangulated helper can miss its shared centre vertex
  // through floating-point cancellation. pointerDown still sets dragging=true
  // on that miss and retains the previous object's start rotation. Intersect
  // the same owned rectangular surface analytically through public raycast,
  // preserving its world placement, finite extent and ray near/far limits.
  dragPlane.raycast=(raycaster,intersections)=>{
    dragRay.copy(raycaster.ray).applyMatrix4(dragInverse.copy(dragPlane.matrixWorld).invert());
    const direction=dragRay.direction.z,side=dragPlane.material.side;
    if(Math.abs(direction)<=Number.EPSILON*16||side===FrontSide&&direction>=0||side===BackSide&&direction<=0)return;
    if(!dragRay.intersectPlane(dragSurface,dragLocalPoint))return;
    const bounds=dragPlane.geometry.boundingBox;
    if(!dragLocalPoint.toArray().every(Number.isFinite)||dragLocalPoint.x<bounds.min.x||dragLocalPoint.x>bounds.max.x
      ||dragLocalPoint.y<bounds.min.y||dragLocalPoint.y>bounds.max.y)return;
    dragPoint.copy(dragLocalPoint).applyMatrix4(dragPlane.matrixWorld);
    const distance=raycaster.ray.origin.distanceTo(dragPoint);
    if(!Number.isFinite(distance)||distance<raycaster.near||distance>raycaster.far)return;
    intersections.push({distance,point:dragPoint.clone(),object:dragPlane});
  };
  const hitRay = new Raycaster(), listeners = [], suppressedPointers = new Set();
  let drag = null, suppressClickUntil = 0, enabled = true;
  let serial = 0, disposed = false;
  const active = () => { if (disposed) throw new Error('Section tools are disposed'); };
  const requireTool = id => { active(); const tool = tools.get(id); if (!tool) throw new Error('Unknown section tool'); return tool; };
  const slider = tool => {
    const value = tool.baseNormal.dot(tool.position), corners = [];
    for (const x of [tool.bounds.min.x, tool.bounds.max.x]) for (const y of [tool.bounds.min.y, tool.bounds.max.y]) {
      for (const z of [tool.bounds.min.z, tool.bounds.max.z]) corners.push(tool.baseNormal.dot(new Vector3(x, y, z)));
    }
    const span = tool.bounds.getSize(new Vector3()).length();
    let min = Math.min(...corners, value), max = Math.max(...corners, value);
    if (min === max) { min -= span / 2; max += span / 2; }
    return Object.freeze({ min, max, value, step: Math.max((max - min) / 500, Number.EPSILON * Math.max(1, Math.abs(value))) });
  };
  const state = () => Object.freeze([...tools.values()].map(tool => Object.freeze({ id: tool.id, kind: tool.kind,
    label: tool.label, axis: tool.axis, position: Object.freeze(tool.position.toArray()),
    worldAnchor: Object.freeze(tool.position.toArray()),
    ...(tool.kind === 'line' ? { start: Object.freeze(tool.start.toArray()), end: Object.freeze(tool.end.toArray()) } : {}),
    ...(tool.kind === 'box' ? { bounds: Object.freeze({ min: Object.freeze(tool.bounds.min.toArray()), max: Object.freeze(tool.bounds.max.toArray()) }),
      controls: Object.freeze({ showBox: tool.helpersVisible, noRange: true }) }
      : { normal: Object.freeze(tool.planes[0].normal.toArray()), controls: Object.freeze({ ...slider(tool), showBox: tool.helpersVisible }),
        flipped: tool.planes[0].normal.dot(tool.defaultNormal ?? tool.baseNormal) < 0 }), helpersVisible: tool.helpersVisible })));
  const planes = () => [...tools.values()].flatMap(tool => tool.planes.map(plane => plane.clone()));
  function createHandle(tool, planeIndex) {
    const proxy = new Group(), color = axisColors[tool.axis] ?? 0x6a68c9;
    proxy.name = `section-handle:${tool.id}:${planeIndex}`;
    proxy.userData.sectionHandle = { id: tool.id, planeIndex };
    const targetMaterial = overlayMaterial(color, 0); targetMaterial.colorWrite = false;
    const hit = new Mesh(new SphereGeometry(1, 12, 8), targetMaterial); hit.name = 'section-drag-target';
    const knob = new Mesh(new SphereGeometry(.32, 12, 8), overlayMaterial(color)); knob.renderOrder = 10003;
    const shaft = new LineSegments(new BufferGeometry().setAttribute('position', new Float32BufferAttribute([0, 0, 0, 0, 0, 2.2], 3)), overlayMaterial(color));
    const cone = new Mesh(new ConeGeometry(.2, .6, 12), overlayMaterial(color));
    cone.quaternion.setFromUnitVectors(yAxis, zAxis); cone.position.z = 2.2;
    shaft.renderOrder = cone.renderOrder = 10002; proxy.add(hit, knob, shaft, cone);
    tool.helper.add(proxy); return { proxy, hit, planeIndex };
  }
  function register(tool) {
    if ([...tools.values()].reduce((count, item) => count + item.planes.length, tool.planes.length) > 24) {
      throw new RangeError('Section plane budget exceeded (24 planes)');
    }
    tool.helpersVisible = true; tool.helper = new Group(); tool.helper.name = `section-tool:${tool.id}`;
    tool.helper.userData.viewerSectionHelper = true;
    const color = axisColors[tool.axis] ?? 0x6a68c9;
    if (tool.kind === 'box') {
      const source = new BoxGeometry(1, 1, 1), edges = new EdgesGeometry(source); source.dispose();
      tool.frame = new LineSegments(edges, overlayMaterial(color));
    } else {
      tool.frame = new Group();
      const lines = [-.5,-.5,0,.5,-.5,0, .5,-.5,0,.5,.5,0, .5,.5,0,-.5,.5,0, -.5,.5,0,-.5,-.5,0];
      const edge = new LineSegments(new BufferGeometry().setAttribute('position', new Float32BufferAttribute(lines, 3)), overlayMaterial(color));
      // The boundary and handle locate the cut without tinting every component
      // behind the control surface. Actual cut marks belong to section caps.
      tool.frame.add(edge);
    }
    tool.frame.renderOrder = 10000; tool.helper.add(tool.frame);
    tool.handles = Array.from({ length: tool.kind === 'box' ? 6 : 1 }, (_, index) => createHandle(tool, index));
    root.add(tool.helper); tools.set(tool.id, tool); return tool.id;
  }
  function syncHelpers() {
    if (disposed) return;
    scene.updateWorldMatrix(true, false);
    if (scene.matrixWorld.determinant() === 0) throw new Error('Invalid section scene placement');
    root.matrix.copy(scene.matrixWorld).invert();
    camera.updateWorldMatrix(true, false);
    const cameraPosition = camera.getWorldPosition(new Vector3()), rect = canvas.getBoundingClientRect();
    for (const tool of tools.values()) {
      tool.helper.visible = tool.helpersVisible; tool.frame.position.copy(tool.position);
      if (tool.kind === 'box') tool.frame.scale.copy(tool.bounds.getSize(new Vector3()));
      else {
        tool.frame.quaternion.setFromUnitVectors(zAxis, tool.planes[0].normal);
        const extent = tool.bounds.getSize(new Vector3()).length() * .85;
        tool.frame.scale.set(extent, extent, 1);
      }
      for (const handle of tool.handles) {
        const position = tool.position.clone();
        if (tool.kind === 'box') {
          const axis = ['x', 'y', 'z'][Math.floor(handle.planeIndex / 2)];
          position[axis] = handle.planeIndex % 2 === 0 ? tool.bounds.min[axis] : tool.bounds.max[axis];
        }
        handle.proxy.position.copy(position);
        handle.proxy.quaternion.setFromUnitVectors(zAxis, tool.planes[handle.planeIndex].normal);
        const worldPerPixel = camera.isOrthographicCamera
          ? (camera.top - camera.bottom) / camera.zoom / Math.max(1, rect.height)
          : 2 * cameraPosition.distanceTo(position) * Math.tan(camera.fov * Math.PI / 360) / camera.zoom / Math.max(1, rect.height);
        handle.proxy.scale.setScalar(Math.max(worldPerPixel * 22, tool.bounds.getSize(new Vector3()).length() * 1e-9));
      }
    }
    root.updateMatrixWorld(true);
  }
  const changed = reason => { if(batchDepth)return;syncHelpers(); requestRender(); onChange(Object.freeze({ reason, state: state(), planes: planes(), dragging: Boolean(drag) })); };
  function own(event) { event.preventDefault?.(); event.stopImmediatePropagation?.(); event.stopPropagation?.(); }
  function screenPointer(event, button = event.button) {
    const rect = canvas.getBoundingClientRect();
    if (!(rect.width > 0 && rect.height > 0) || ![event.clientX, event.clientY].every(Number.isFinite)) return null;
    return { x: (event.clientX - rect.left) / rect.width * 2 - 1,
      y: 1 - (event.clientY - rect.top) / rect.height * 2, button };
  }
  function hitHandle(pointer) {
    syncHelpers(); hitRay.setFromCamera(new Vector2(pointer.x, pointer.y), camera);
    const handles = [...tools.values()].filter(tool => tool.helpersVisible).flatMap(tool => tool.handles.map(handle => ({ tool, handle })));
    const [hit] = hitRay.intersectObjects(handles.map(value => value.handle.hit), false);
    return hit ? handles.find(value => value.handle.hit === hit.object) : null;
  }
  function updateFromHandle() {
    if (!drag) return;
    const { tool, handle } = drag, next = handle.proxy.position.clone();
    if (tool.kind === 'box') {
      const key = ['x', 'y', 'z'][Math.floor(handle.planeIndex / 2)], minimum = tool.bounds.getSize(new Vector3()).length() * 1e-6;
      if (handle.planeIndex % 2 === 0) tool.bounds.min[key] = Math.min(next[key], tool.bounds.max[key] - minimum);
      else tool.bounds.max[key] = Math.max(next[key], tool.bounds.min[key] + minimum);
      tool.position.copy(tool.bounds.getCenter(new Vector3())); tool.planes = boxPlanes(tool.bounds);
    } else {
      if (tool.kind === 'line') { const delta = next.clone().sub(tool.position); tool.start.add(delta); tool.end.add(delta); }
      tool.position.copy(next); tool.planes[0].setFromNormalAndCoplanarPoint(tool.planes[0].normal, next);
    }
    changed('drag');
  }
  transform.addEventListener('objectChange', updateFromHandle);
  function finishDrag(cancel = false) {
    if (!drag) return false;
    const previous = drag; drag = null;
    if (cancel) {
      transform.reset();
      previous.tool.position.copy(previous.position);
      if (previous.tool.kind === 'box') { previous.tool.bounds.copy(previous.bounds); previous.tool.planes = boxPlanes(previous.bounds); }
      else {
        previous.tool.planes[0].setFromNormalAndCoplanarPoint(previous.tool.planes[0].normal, previous.position);
        if (previous.tool.kind === 'line') { previous.tool.start.copy(previous.start); previous.tool.end.copy(previous.end); }
      }
    }
    transform.pointerUp({ button: 0 }); transform.detach();
    controls.enabled = previous.orbitEnabled;
    if (canvas.hasPointerCapture?.(previous.pointerId)) { try { canvas.releasePointerCapture(previous.pointerId); } catch { /* Already cancelled. */ } }
    canvas.style.touchAction = previousTouchAction; canvas.style.cursor = previousCursor;
    suppressClickUntil = performance.now() + 500;
    changed(cancel ? 'drag-cancel' : 'drag-end'); return true;
  }
  function cancelDrag() { const result = finishDrag(true); suppressedPointers.clear(); return result; }
  function pointerDown(event) {
    if (disposed || !enabled) return;
    if (suppressedPointers.size) { suppressedPointers.add(event.pointerId); own(event); return; }
    if (drag) {
      if (event.pointerId !== drag.pointerId) {
        suppressedPointers.add(drag.pointerId); suppressedPointers.add(event.pointerId); finishDrag(true);
      }
      own(event); return;
    }
    if (event.button !== 0) return;
    const pointer = screenPointer(event); if (!pointer) return;
    const found = hitHandle(pointer); if (!found) return;
    own(event);
    const { tool, handle } = found;
    drag = { tool, handle, pointerId: event.pointerId, orbitEnabled: controls.enabled,
      position: tool.position.clone(), bounds: tool.bounds.clone(), start: tool.start?.clone(), end: tool.end?.clone() };
    controls.enabled = false; canvas.style.touchAction = 'none'; canvas.style.cursor = 'grabbing';
    transform.attach(handle.proxy); transform.axis = 'Z'; root.updateMatrixWorld(true);
    // dragging alone does not prove Three captured a fresh start state.
    hitRay.setFromCamera(new Vector2(pointer.x,pointer.y),camera);
    if(!hitRay.intersectObject(dragPlane,false).length){finishDrag(true);return;}
    transform.pointerDown(pointer);
    if (!transform.dragging) { finishDrag(true); return; }
    try { canvas.setPointerCapture?.(event.pointerId); } catch { finishDrag(true); return; }
    changed('drag-start');
    if(drag&&!disposed){try {clearViewerOrbitInertia(controls,camera);} catch {finishDrag(true);}}
  }
  function pointerMove(event) {
    if (suppressedPointers.has(event.pointerId)) { own(event); return; }
    if (drag) {
      if (event.pointerId !== drag.pointerId) return;
      own(event); const pointer = screenPointer(event, -1); if (pointer) transform.pointerMove(pointer);
    }
  }
  function pointerEnd(event) {
    if (suppressedPointers.delete(event.pointerId)) { own(event); return; }
    if (drag?.pointerId !== event.pointerId) return;
    own(event); finishDrag(event.type !== 'pointerup');
  }
  function listen(target, type, callback, options = {}) {
    if (!target?.addEventListener) return;
    target.addEventListener(type, callback, options); listeners.push(() => target.removeEventListener(type, callback, options));
  }
  for (const [type, handler] of [['pointerdown', pointerDown], ['pointermove', pointerMove],
    ['pointerup', pointerEnd], ['pointercancel', pointerEnd], ['lostpointercapture', pointerEnd]]) {
    listen(canvas, type, handler, { capture: true, passive: false });
  }
  listen(canvas, 'click', event => { if (performance.now() < suppressClickUntil) own(event); }, { capture: true });
  listen(canvas.ownerDocument, 'keydown', event => { if (event.key === 'Escape' && drag) { own(event); finishDrag(true); } }, { capture: true });
  listen(canvas.ownerDocument?.defaultView, 'blur', cancelDrag);
  listen(canvas.ownerDocument, 'visibilitychange', () => { if (canvas.ownerDocument.hidden) cancelDrag(); });
  return {
    addPlane(axis, { bounds } = {}) {
      active(); axis = String(axis).toUpperCase();
      if (!axes[axis]) throw new RangeError('Section axis must be X, Y or Z');
      const box = readBounds(bounds), position = box.getCenter(new Vector3()), baseNormal = new Vector3().fromArray(axes[axis]);
      // Keep slider values in positive world coordinates. Y sections remove the
      // upper half by default, independently of that stable height convention.
      const normal = axis === 'Y' ? new Vector3(0, -1, 0) : baseNormal.clone();
      const id = `section-${++serial}`;
      register({ id, kind: 'plane', label: `${axis}截面`, axis, position, bounds: box, baseNormal, defaultNormal: normal.clone(),
        planes: [new Plane().setFromNormalAndCoplanarPoint(normal, position)] });
      changed('add'); return id;
    },
    addBox({ bounds } = {}) {
      active(); const box = readBounds(bounds), size = box.getSize(new Vector3());
      if (Math.min(size.x, size.y, size.z) <= 0) throw new RangeError('Section box must have three positive extents');
      const id = `section-${++serial}`;
      register({ id, kind: 'box', label: '剖面框', bounds: box, position: box.getCenter(new Vector3()), planes: boxPlanes(box) });
      changed('add'); return id;
    },
    addLine({ start, end, up, bounds } = {}) {
      active(); const box = readBounds(bounds), a = vector(start, 'line start'), b = vector(end, 'line end');
      const vertical = vector(up, 'line up'), direction = b.clone().sub(a);
      if (direction.length() <= box.getSize(new Vector3()).length() * 1e-10 || vertical.lengthSq() === 0) {
        throw new RangeError('Degenerate section line');
      }
      const normal = direction.normalize().cross(vertical.normalize());
      if (normal.lengthSq() < 1e-18) throw new RangeError('Degenerate section line parallel to up');
      normal.normalize(); const position = a.clone().lerp(b, .5), id = `section-${++serial}`;
      register({ id, kind: 'line', label: '划线截面', start: a, end: b, position, bounds: box, baseNormal: normal.clone(),
        planes: [new Plane().setFromNormalAndCoplanarPoint(normal, position)] });
      changed('add'); return id;
    },
    move(id, position) {
      const tool = requireTool(id);
      if (drag?.tool === tool) finishDrag(false);
      if (tool.kind === 'box') {
        const next = vector(position, 'box position'), delta = next.clone().sub(tool.position);
        tool.bounds.translate(delta); tool.position.copy(next); tool.planes = boxPlanes(tool.bounds);
        changed('move'); return true;
      }
      const next = typeof position === 'number'
        ? (Number.isFinite(position) ? tool.position.clone().addScaledVector(tool.baseNormal, position - tool.baseNormal.dot(tool.position))
          : (() => { throw new TypeError('Invalid section position'); })())
        : vector(position, 'section position');
      if (tool.kind === 'line') { const delta = next.clone().sub(tool.position); tool.start.add(delta); tool.end.add(delta); }
      tool.position.copy(next); tool.planes[0].setFromNormalAndCoplanarPoint(tool.planes[0].normal, next);
      changed('move'); return true;
    },
    resizeBox(id, axis, min, max) {
      const tool = requireTool(id); axis = String(axis).toUpperCase();
      if (tool.kind !== 'box' || !axes[axis]) throw new TypeError('Box resize requires a box and X, Y or Z');
      if (![min, max].every(Number.isFinite) || min >= max) throw new RangeError('Invalid box extent');
      if (drag?.tool === tool) finishDrag(false);
      const key = axis.toLowerCase(); tool.bounds.min[key] = min; tool.bounds.max[key] = max;
      tool.position.copy(tool.bounds.getCenter(new Vector3())); tool.planes = boxPlanes(tool.bounds);
      changed('resize'); return true;
    },
    flip(id) {
      const tool = requireTool(id);
      if (tool.kind === 'box') throw new RangeError('Outside-box clipping cannot be expressed as an intersection of planes');
      if (drag?.tool === tool) finishDrag(false);
      tool.planes[0].negate(); changed('flip'); return true;
    },
    setHelpersVisible(id, visible) {
      const tool = requireTool(id); if (drag?.tool === tool) finishDrag(false);
      tool.helpersVisible = Boolean(visible); changed('helpers'); return true;
    },
    remove(id) {
      if (disposed || !tools.has(id)) return false;
      const tool = tools.get(id); if (drag?.tool === tool) finishDrag(true);
      tools.delete(id); disposeHelper(tool.helper); changed('remove'); return true;
    },
    replace(values,{bounds}={}) {
      active();const checked=validateViewpointSections(values),worldBounds=readBounds(bounds),previous=state();
      const apply=rows=>{
        cancelDrag();for(const value of [...tools.keys()])this.remove(value);
        for(const value of rows){let id;
          if(value.kind==='box')id=this.addBox({bounds:value.bounds});
          else if(value.kind==='plane'){id=this.addPlane(value.axis,{bounds:worldBounds});this.move(id,value.position);}
          else {const direction=new Vector3().fromArray(value.end).sub(new Vector3().fromArray(value.start)).normalize();
            const up=new Vector3().fromArray(value.normal).multiplyScalar(value.flipped?-1:1).cross(direction).normalize();id=this.addLine({start:value.start,end:value.end,up,bounds:worldBounds});}
          if(value.kind!=='box'&&tools.get(id).planes[0].normal.dot(new Vector3().fromArray(value.normal))<0)this.flip(id);
          this.setHelpersVisible(id,value.helpersVisible);
        }
      };
      batchDepth++;
      try {apply(checked);}catch(error){try{apply(previous);}finally{batchDepth--;}changed('restore-rollback');throw error;}
      batchDepth--;changed('restore');return state();
    },
    setEnabled(value) { if (disposed) return false; enabled = Boolean(value); if (!enabled) cancelDrag(); transform.enabled = enabled; return true; },
    cancelDrag,
    getPlanes: planes,
    getState: state,
    update() { syncHelpers(); },
    containsPoint(point) { const value = vector(point, 'point'); return planes().every(plane => plane.distanceToPoint(value) >= 0); },
    dispose() { if (disposed) return; cancelDrag(); for (const tool of tools.values()) disposeHelper(tool.helper);
      for (const remove of listeners) remove();
      transform.removeEventListener('objectChange', updateFromHandle); transform.detach(); transform.dispose();
      canvas.style.touchAction = previousTouchAction; canvas.style.cursor = previousCursor;
      tools.clear(); root.removeFromParent(); disposed = true; changed('dispose'); },
  };
}

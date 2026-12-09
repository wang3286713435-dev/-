import test from 'node:test';
import assert from 'node:assert/strict';
import { BackSide, Box3, DoubleSide, FrontSide, Group, PerspectiveCamera, Raycaster, Scene, Vector3 } from 'three';
import { createViewerSectionTools } from '../src/viewer-section-tools.mjs';

function fixture() {
  const scene = new Scene(), camera = new PerspectiveCamera(45, 1, .1, 1000);
  camera.position.set(12, 10, 14); camera.lookAt(0, 0, 0); camera.updateMatrixWorld(true);
  const canvas = new EventTarget(), ownerDocument = new EventTarget(), window = new EventTarget();
  const captured = new Set();
  Object.assign(canvas, { style: { touchAction: 'pan-y', cursor: 'crosshair' }, ownerDocument,
    getBoundingClientRect: () => ({ left: 0, top: 0, width: 400, height: 400 }),
    setPointerCapture: id => captured.add(id), releasePointerCapture: id => captured.delete(id),
    hasPointerCapture: id => captured.has(id) });
  ownerDocument.defaultView = window;
  const controls = { enabled: true }, changes = [];
  const tools = createViewerSectionTools({ scene, camera, canvas, controls,
    requestRender() {}, onChange: change => changes.push(change) });
  return { tools, scene, camera, canvas, controls, changes, captured, ownerDocument, window };
}
const bounds = new Box3(new Vector3(-5, -4, -3), new Vector3(5, 4, 3));
test('a section control keeps its outline and drag handle without painting a tinted surface over the model',()=>{
  const f=fixture(),id=f.tools.addPlane('Y',{bounds}),helper=f.scene.getObjectByName(`section-tool:${id}`);
  const filledPlanes=[],outlines=[],handles=[];
  helper.traverse(node=>{
    if(node.isMesh&&node.geometry?.type==='PlaneGeometry')filledPlanes.push(node);
    if(node.isLineSegments)outlines.push(node);
    if(node.userData?.sectionHandle)handles.push(node);
  });
  assert.equal(filledPlanes.length,0,'the movable control plane must not tint all components behind it');
  assert(outlines.length>0,'the control boundary remains discoverable');
  assert.equal(handles.length,1);assert.equal(f.tools.getPlanes().length,1);
  f.tools.dispose();
});

function pointer(f, type, point, { id = 1, pointerType = 'mouse', button = 0 } = {}) {
  const screen = point.clone().project(f.camera), rect=f.canvas.getBoundingClientRect(),event = new Event(type, { cancelable: true });
  for (const [name, value] of Object.entries({ clientX: rect.left+(screen.x + 1)*rect.width/2, clientY:rect.top+(1 - screen.y)*rect.height/2,
    pointerId: id, pointerType, button, buttons: type === 'pointerup' ? 0 : 1 })) {
    Object.defineProperty(event, name, { value });
  }
  f.canvas.dispatchEvent(event); return event;
}

test('one real TransformControls switches from X to Y on a long multipart extent without retaining the previous drag axis',()=>{
  const f=fixture(),center=new Vector3(51,-1.5,-.5);
  f.canvas.getBoundingClientRect=()=>({left:0,top:125.03125,width:1280,height:721.96875});
  f.camera.fov=42;f.camera.aspect=1280/722;f.camera.near=.263;f.camera.far=512;
  f.camera.position.set(103.62993094003951,72.92996212216327,-53.129930940039515);
  f.camera.lookAt(center);f.camera.updateProjectionMatrix();f.camera.updateMatrixWorld(true);
  const longBounds=new Box3(new Vector3(0,-3,-1),new Vector3(102,0,0));
  const x=f.tools.addPlane('X',{bounds:longBounds});pointer(f,'pointerdown',center);
  assert.equal(f.controls.enabled,false);
  for(let step=1;step<=8;step++)pointer(f,'pointermove',center.clone().add(new Vector3(6.026108146116705*step/8,0,0)),{button:-1});
  pointer(f,'pointerup',center.clone().add(new Vector3(6.026108146116705,0,0)));
  assert(Math.abs(f.tools.getState()[0].position[0]-57.026108146116705)<1e-6);
  f.tools.move(x,51);f.tools.remove(x);
  const y=f.tools.addPlane('Y',{bounds:longBounds});pointer(f,'pointerdown',center);
  assert.equal(f.controls.enabled,false,'the new Y handle must be captured');
  pointer(f,'pointermove',center.clone().add(new Vector3(0,1,0)),{button:-1});
  const actual=f.tools.getState().find(tool=>tool.id===y);
  assert(Math.abs(actual.position[0]-center.x)<1e-7,'a Y drag cannot reuse the old X quaternion');
  assert(Math.abs(actual.position[2]-center.z)<1e-7);
  assert(Math.abs(actual.position[1]-(center.y+1))<1e-7,'the fresh pointer-down state must move along Y');
  pointer(f,'pointerup',center.clone().add(new Vector3(0,1,0)));
  assert.equal(f.controls.enabled,true);assert.equal(f.captured.size,0);f.tools.dispose();
});

test('the owned analytical drag surface retains its rectangular extent, ray range and material-facing semantics',()=>{
  const f=fixture();f.tools.addPlane('Y',{bounds});pointer(f,'pointerdown',new Vector3());
  let plane;f.scene.traverse(object=>{if(object.isTransformControlsPlane)plane=object;});assert(plane);
  const hit=(origin,direction,{near=0,far=Infinity,side=DoubleSide}={})=>{
    plane.material.side=side;
    const ray=new Raycaster(new Vector3(...origin).applyMatrix4(plane.matrixWorld),new Vector3(...direction).transformDirection(plane.matrixWorld),near,far);
    return ray.intersectObject(plane,false);
  };
  const [front]=hit([3,5,10],[0,0,-1]);assert(front);
  assert(front.point.distanceTo(new Vector3(3,5,0).applyMatrix4(plane.matrixWorld))<1e-7);
  assert.equal(hit([3,5,10],[0,0,-1],{near:11}).length,0);
  assert.equal(hit([3,5,10],[0,0,-1],{far:9}).length,0);
  assert.equal(hit([plane.geometry.boundingBox.max.x+1,0,10],[0,0,-1]).length,0);
  assert.equal(hit([0,plane.geometry.boundingBox.max.y+1,10],[0,0,-1]).length,0);
  assert.equal(hit([0,0,-10],[0,0,-1]).length,0,'an intersection behind the ray is unavailable');
  assert.equal(hit([0,0,0],[1,0,0]).length,0,'a coplanar ray has no unique plane hit');
  assert.equal(hit([3,5,10],[0,0,-1],{side:FrontSide}).length,1);
  assert.equal(hit([3,5,-10],[0,0,1],{side:FrontSide}).length,0);
  assert.equal(hit([3,5,10],[0,0,-1],{side:BackSide}).length,0);
  assert.equal(hit([3,5,-10],[0,0,1],{side:BackSide}).length,1);
  plane.material.side=DoubleSide;f.tools.cancelDrag();f.tools.dispose();
});

test('taking a section handle clears prior orbit inertia while retaining the exact current view',()=>{
  const f=fixture(),tail=new Vector3(.4,.2,0);Object.assign(f.controls,{target:new Vector3(),enableDamping:true,autoRotate:false,
    update(){const factor=this.enableDamping?.1:1;f.camera.position.addScaledVector(tail,factor);this.target.addScaledVector(tail,factor*.1);tail.multiplyScalar(this.enableDamping?.9:0);f.camera.lookAt(this.target);f.camera.updateMatrixWorld(true);return tail.lengthSq()>0;}});
  const position=f.camera.position.clone(),quaternion=f.camera.quaternion.clone(),target=f.controls.target.clone();
  f.tools.addPlane('X',{bounds});pointer(f,'pointerdown',new Vector3());
  assert.equal(f.controls.enabled,false);assert.deepEqual(f.camera.position.toArray(),position.toArray());
  f.controls.update();assert.deepEqual(f.camera.position.toArray(),position.toArray(),'old orbit movement must not resume when another render is requested');
  assert.deepEqual(f.controls.target.toArray(),target.toArray());assert(f.camera.quaternion.angleTo(quaternion)<1e-7);
  pointer(f,'pointermove',new Vector3(1,0,0));pointer(f,'pointerup',new Vector3(1,0,0));f.controls.update();
  assert.deepEqual(f.camera.position.toArray(),position.toArray(),'releasing a handle must not resume the old orbit tail');
  assert.equal(f.controls.enabled,true);assert.equal(f.controls.enableDamping,true);assert.equal(f.controls.autoRotate,false);f.tools.dispose();
});

test('an X section is a real world Plane retaining its positive half-space', () => {
  const f = fixture(), id = f.tools.addPlane('X', { bounds });
  const [plane] = f.tools.getPlanes();
  assert.equal(typeof id, 'string'); assert.equal(plane.isPlane, true);
  assert.deepEqual(plane.normal.toArray(), [1, 0, 0]); assert(Math.abs(plane.constant) < 1e-12);
  assert.equal(f.tools.containsPoint(new Vector3(2, 0, 0)), true);
  assert.equal(f.tools.containsPoint(new Vector3(-2, 0, 0)), false);
  assert.equal(f.tools.getState()[0].axis, 'X');
  f.tools.dispose();
});

test('a Y section cuts downwards by default and reverses without moving its height or slider', () => {
  const f = fixture(), shiftedBounds = new Box3(new Vector3(-5, 10, -3), new Vector3(5, 30, 3));
  const id = f.tools.addPlane('y', { bounds: shiftedBounds });
  const read = () => f.tools.getState()[0];
  assert.deepEqual(read().normal, [0, -1, 0]);
  assert.equal(read().flipped, false);
  assert.equal(read().controls.value, 20);
  assert.equal(f.tools.containsPoint(new Vector3(0, 19, 0)), true, 'the portion below the cut remains visible');
  assert.equal(f.tools.containsPoint(new Vector3(0, 21, 0)), false, 'the portion above the cut is removed');
  f.tools.move(id, 24);
  assert.equal(read().position[1], 24, 'slider values remain world heights');
  const position = read().position, controls = read().controls;
  f.tools.flip(id);
  assert(read().normal.every((value, index) => value === [0, 1, 0][index]));
  assert.equal(read().flipped, true);
  assert.deepEqual(read().position, position);
  assert.deepEqual(read().controls, controls);
  assert.equal(f.tools.containsPoint(new Vector3(0, 23, 0)), false);
  assert.equal(f.tools.containsPoint(new Vector3(0, 25, 0)), true);
  f.tools.flip(id);
  assert.equal(read().flipped, false);
  assert.equal(f.tools.containsPoint(new Vector3(0, 23, 0)), true);
  assert.equal(f.tools.containsPoint(new Vector3(0, 25, 0)), false);
  f.tools.dispose();
});

test('moving and flipping one plane updates its world half-space without exposing mutable state', () => {
  const f = fixture(), id = f.tools.addPlane('Y', { bounds });
  f.tools.move(id, 2);
  assert.equal(f.tools.containsPoint(new Vector3(0, 1, 0)), true);
  assert.equal(f.tools.containsPoint(new Vector3(0, 3, 0)), false);
  const external = f.tools.getPlanes(); external[0].constant = 999;
  assert.equal(f.tools.containsPoint(new Vector3(0, 1, 0)), true);
  f.tools.flip(id);
  assert.equal(f.tools.containsPoint(new Vector3(0, 1, 0)), false);
  assert.equal(f.tools.containsPoint(new Vector3(0, 3, 0)), true);
  assert.equal(f.tools.getState()[0].controls.value, 2);
  assert.throws(() => f.tools.move(id, Number.NaN), /position/);
  assert.equal(f.tools.getState()[0].controls.value, 2);
  f.tools.dispose();
});

test('a section box keeps the intersection of six inward half-spaces and resizes without changing other axes', () => {
  const f = fixture(), id = f.tools.addBox({ bounds });
  assert.equal(f.tools.getPlanes().length, 6);
  assert.equal(f.tools.containsPoint(new Vector3(0, 0, 0)), true);
  for (const point of [[-6, 0, 0], [6, 0, 0], [0, -5, 0], [0, 5, 0], [0, 0, -4], [0, 0, 4]]) {
    assert.equal(f.tools.containsPoint(new Vector3(...point)), false);
  }
  f.tools.resizeBox(id, 'X', -2, 1);
  assert.equal(f.tools.containsPoint(new Vector3(2, 0, 0)), false);
  assert.deepEqual(f.tools.getState()[0].bounds, { min: [-2, -4, -3], max: [1, 4, 3] });
  assert.throws(() => f.tools.resizeBox(id, 'X', 2, 1), /extent/);
  assert.throws(() => f.tools.flip(id), /outside.*intersection/i);
  f.tools.move(id, [10, 20, 30]);
  assert.equal(f.tools.containsPoint(new Vector3(10, 20, 30)), true);
  assert.equal(f.tools.containsPoint(new Vector3(0, 0, 0)), false);
  f.tools.dispose();
});

test('a drawn line and explicit up produce a movable plane, while degenerate drawings do not create tools', () => {
  const f = fixture();
  const id = f.tools.addLine({ start: [0, 0, 0], end: [3, 0, 0], up: [0, 0, 1], bounds });
  const [plane] = f.tools.getPlanes();
  assert.deepEqual(plane.normal.toArray(), [0, -1, 0]);
  assert(Math.abs(plane.distanceToPoint(new Vector3(0, 0, 8))) < 1e-12);
  assert.equal(f.tools.containsPoint(new Vector3(0, -1, 0)), true);
  assert.equal(f.tools.containsPoint(new Vector3(0, 1, 0)), false);
  f.tools.move(id, 2);
  assert.equal(f.tools.containsPoint(new Vector3(0, -3, 0)), true);
  assert.equal(f.tools.containsPoint(new Vector3(0, -1, 0)), false);
  for (const input of [
    { start: [0, 0, 0], end: [0, 0, 0], up: [0, 0, 1] },
    { start: [0, 0, 0], end: [0, 0, 1], up: [0, 0, 1] },
    { start: [0, 0, 0], end: [1, 0, 0], up: [0, 0, 0] },
  ]) assert.throws(() => f.tools.addLine({ ...input, bounds }), /degenerate/i);
  assert.equal(f.tools.getState().length, 1); f.tools.dispose();
});

test('helper visibility is independent of clipping and closing one tool disposes only its own overlay', () => {
  const f = fixture(), unrelated = new Group(); f.scene.add(unrelated);
  const planeId = f.tools.addPlane('X', { bounds }), boxId = f.tools.addBox({ bounds });
  const helper = f.scene.getObjectByName(`section-tool:${planeId}`);
  assert(helper?.isObject3D, 'each live section needs a real scene helper');
  let disposedGeometry = 0;
  helper.traverse(node => node.geometry?.addEventListener('dispose', () => disposedGeometry++));
  f.tools.setHelpersVisible(planeId, false);
  assert.equal(helper.visible, false); assert.equal(f.tools.getPlanes().length, 7);
  assert.equal(f.tools.getState().find(item => item.id === planeId).helpersVisible, false);
  f.tools.setHelpersVisible(planeId, true); assert.equal(helper.visible, true);
  assert.equal(f.tools.remove(planeId), true); assert.equal(helper.parent, null); assert(disposedGeometry > 0);
  assert.equal(f.tools.getPlanes().length, 6); assert.equal(f.tools.getState()[0].id, boxId);
  assert.equal(f.tools.remove(planeId), false);
  f.tools.dispose(); f.tools.dispose();
  assert.equal(unrelated.parent, f.scene); assert.deepEqual(f.tools.getState(), []);
  assert.throws(() => f.tools.addPlane('X', { bounds }), /disposed/);
});

test('mouse and touch use the same normal-only TransformControls drag and never forward owned input to orbit/picking', () => {
  for (const pointerType of ['mouse', 'touch']) {
    const f = fixture(), id = f.tools.addPlane('X', { bounds }); f.tools.update();
    let forwarded = 0;
    for (const type of ['pointerdown', 'pointermove', 'pointerup', 'click']) f.canvas.addEventListener(type, () => forwarded++);
    pointer(f, 'pointerdown', new Vector3(), { pointerType });
    assert.equal(f.controls.enabled, false); assert.equal(f.captured.has(1), true);
    assert.equal(f.changes.at(-1).dragging, true);
    pointer(f, 'pointermove', new Vector3(2, 0, 0), { pointerType, button: -1 });
    assert(Math.abs(f.tools.getState()[0].position[0] - 2) < 1e-7);
    assert(Math.abs(f.tools.getState()[0].position[1]) < 1e-7);
    pointer(f, 'pointerup', new Vector3(2, 0, 0), { pointerType });
    assert.equal(f.controls.enabled, true); assert.equal(f.captured.size, 0);
    f.canvas.dispatchEvent(new Event('click', { cancelable: true }));
    assert.equal(forwarded, 0);
    assert.equal(f.changes.at(-1).dragging, false);
    assert.equal(f.tools.getState()[0].id, id); f.tools.dispose();
  }
});

test('public cancellation and disabled interaction release ownership, restore the starting plane and preserve clipping', () => {
  const f = fixture(), id = f.tools.addPlane('X', { bounds });
  pointer(f, 'pointerdown', new Vector3()); pointer(f, 'pointermove', new Vector3(2, 0, 0), { button: -1 });
  assert.equal(f.tools.cancelDrag(), true);
  assert(Math.abs(f.tools.getState()[0].position[0]) < 1e-9);
  assert.equal(f.controls.enabled, true); assert.equal(f.captured.size, 0);
  f.tools.setEnabled(false); pointer(f, 'pointerdown', new Vector3());
  assert.equal(f.controls.enabled, true); assert.equal(f.captured.size, 0); assert.equal(f.tools.getPlanes().length, 1);
  f.tools.setEnabled(true); pointer(f, 'pointerdown', new Vector3());
  assert.equal(f.controls.enabled, false);
  f.window.dispatchEvent(new Event('blur'));
  assert.equal(f.controls.enabled, true); assert.equal(f.captured.size, 0);
  assert.equal(f.tools.getState()[0].id, id); assert.equal(f.canvas.style.touchAction, 'pan-y');
  f.tools.dispose();
});

test('the clipping budget counts all six faces of a box and refuses growth before allocating another helper', () => {
  const f = fixture(), ids = [];
  for (let i = 0; i < 24; i++) ids.push(f.tools.addPlane('Z', { bounds }));
  assert.throws(() => f.tools.addPlane('X', { bounds }), /budget/i);
  assert.equal(f.tools.getPlanes().length, 24);
  for (const id of ids.slice(0, 6)) f.tools.remove(id);
  f.tools.addBox({ bounds }); assert.equal(f.tools.getPlanes().length, 24);
  assert.throws(() => f.tools.addBox({ bounds }), /budget/i);
  assert.equal(f.tools.getState().length, 19); f.tools.dispose();
});

test('a box face drag changes that world limit and a second touch cancels ownership without starting orbit', () => {
  const f = fixture(), id = f.tools.addBox({ bounds }); f.tools.update();
  pointer(f, 'pointerdown', new Vector3(5, 0, 0), { pointerType: 'touch' });
  assert.equal(f.controls.enabled, false);
  pointer(f, 'pointermove', new Vector3(3, 0, 0), { pointerType: 'touch', button: -1 });
  assert(Math.abs(f.tools.getState()[0].bounds.max[0] - 3) < 1e-7);
  assert.equal(f.tools.containsPoint(new Vector3(4, 0, 0)), false);
  pointer(f, 'pointerdown', new Vector3(0, 4, 0), { id: 2, pointerType: 'touch' });
  assert.equal(f.controls.enabled, true); assert.equal(f.captured.size, 0);
  assert.deepEqual(f.tools.getState()[0].bounds, { min: [-5, -4, -3], max: [5, 4, 3] });
  pointer(f, 'pointerup', new Vector3(5, 0, 0), { pointerType: 'touch' });
  pointer(f, 'pointerup', new Vector3(0, 4, 0), { id: 2, pointerType: 'touch' });
  pointer(f, 'pointerdown', new Vector3(5, 0, 0), { id: 3, pointerType: 'touch' });
  assert.equal(f.controls.enabled, false);
  f.tools.remove(id); assert.equal(f.controls.enabled, true); assert.equal(f.captured.size, 0);
  assert.equal(f.tools.getPlanes().length, 0); f.tools.dispose();
});

test('disposing mid-drag preserves the original disabled orbit state and removes owned listeners and helpers', () => {
  const f = fixture(); f.controls.enabled = false;
  f.tools.addPlane('X', { bounds }); pointer(f, 'pointerdown', new Vector3());
  assert.equal(f.captured.size, 1);
  f.tools.dispose(); assert.equal(f.controls.enabled, false); assert.equal(f.captured.size, 0);
  assert.equal(f.canvas.style.touchAction, 'pan-y'); assert.equal(f.canvas.style.cursor, 'crosshair');
  assert.equal(f.scene.getObjectByName('viewer-section-tools'), undefined);
  let forwarded = 0; f.canvas.addEventListener('pointerdown', () => forwarded++);
  pointer(f, 'pointerdown', new Vector3()); assert.equal(forwarded, 1);
  assert.deepEqual(f.tools.getPlanes(), []); assert.equal(f.tools.cancelDrag(), false);
});

test('world-space sections and their helper anchors are independent of a transformed scene parent', () => {
  const f = fixture(); f.scene.position.set(100, -50, 20); f.scene.rotation.z = .3; f.scene.scale.set(2, 3, .001);
  const id = f.tools.addPlane('Z', { bounds }); f.tools.move(id, [1, 2, 1]); f.tools.update();
  const anchor = f.scene.getObjectByName(`section-handle:${id}:0`).getWorldPosition(new Vector3());
  assert(anchor.distanceTo(new Vector3(1, 2, 1)) < 1e-8);
  assert(Math.abs(f.tools.getPlanes()[0].distanceToPoint(new Vector3(1, 2, 1))) < 1e-12);
  assert.equal(f.tools.containsPoint(new Vector3(1, 2, 0)), false);
  f.tools.dispose();
});

test('restoring semantic sections commits once and preserves exact cut planes without runtime IDs',()=>{
 const f=fixture(),id=f.tools.addPlane('Y',{bounds});f.tools.move(id,2);f.tools.flip(id);f.tools.setHelpersVisible(id,false);
 const old=f.tools.getState()[0],snapshot=[{kind:'plane',axis:'Y',position:old.position,normal:old.normal,flipped:old.flipped,helpersVisible:false}];
 const before=f.changes.length;f.tools.replace(snapshot,{bounds});const restored=f.tools.getState()[0];
 assert.notEqual(restored.id,id);assert.deepEqual(restored.normal,old.normal);assert.deepEqual(restored.position,old.position);assert.equal(restored.helpersVisible,false);assert.equal(f.changes.length,before+1);
 assert.throws(()=>f.tools.replace([{...snapshot[0],position:[NaN,0,0]}],{bounds}));assert.deepEqual(f.tools.getState()[0],restored);f.tools.dispose();
});

test('restoring a flipped line keeps its direction flag as well as its physical cut',()=>{
 const f=fixture(),id=f.tools.addLine({start:[-2,0,0],end:[2,0,0],up:[0,1,0],bounds});f.tools.flip(id);const old=f.tools.getState()[0];
 f.tools.replace([{kind:'line',start:old.start,end:old.end,normal:old.normal,flipped:old.flipped,helpersVisible:old.helpersVisible}],{bounds});const current=f.tools.getState()[0];
 assert.equal(current.flipped,true);assert(new Vector3().fromArray(current.normal).distanceTo(new Vector3().fromArray(old.normal))<1e-12);f.tools.dispose();
});

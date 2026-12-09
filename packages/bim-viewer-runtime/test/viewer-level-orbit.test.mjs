import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {runInNewContext} from 'node:vm';
import {PerspectiveCamera, TOUCH, Vector3} from 'three';
import {OrbitControls} from 'three/examples/jsm/controls/OrbitControls.js';
import {createViewerLevelOrbit} from '../src/viewer-level-orbit.mjs';
import {createPointerTapGuard} from '../src/viewer-touch-guard.mjs';

// Execute the real mount options and orbit wiring without the renderer or DOM shell.
const source = await readFile(new URL('../src/main.js', import.meta.url), 'utf8');
const mountStart = source.indexOf('export function mountViewer(');
const policyEnd = source.indexOf('\nif(sampleFetch', mountStart);
const wiringStart = source.indexOf('\nlevelOrbit = createViewerLevelOrbit(', policyEnd);
const wiringEnd = source.indexOf('\nlifetime.signal.addEventListener(', wiringStart);
assert(mountStart >= 0 && policyEnd > mountStart && wiringStart > policyEnd && wiringEnd > wiringStart);
const mountOrbitWiring = source.slice(mountStart + 'export '.length, policyEnd)
  + '\nlet levelOrbit;' + source.slice(wiringStart, wiringEnd) + '\nreturn levelOrbit;\n}';

class Surface extends EventTarget {
  constructor(document) {
    super();
    this.ownerDocument = document;
    this.style = {};
    this.clientWidth = 390;
    this.clientHeight = 844;
  }
  getRootNode() { return this.ownerDocument; }
  getBoundingClientRect() { return {left:0, top:0, width:390, height:844}; }
  setPointerCapture() {}
  releasePointerCapture() {}
}

function pointer(target, type, id, x, y, pointerType = 'touch') {
  const event = new Event(type, {cancelable:true});
  Object.assign(event, {pointerId:id, pointerType, isPrimary:id===1, clientX:x, clientY:y,
    pageX:x, pageY:y, button:0, buttons:type==='pointerup'?0:1, ctrlKey:false, metaKey:false, shiftKey:false});
  target.dispatchEvent(event);
}

function fixture(options={}, entry) {
  const document = new EventTarget();
  const canvas = new Surface(document);
  const camera = new PerspectiveCamera(42, 390/844, .01, 1000);
  camera.position.set(3, 7, 14);
  const controls = new OrbitControls(camera, canvas);
  controls.enableDamping = false;
  controls.screenSpacePanning = true;
  controls.zoomToCursor = true;
  controls.touches.ONE = TOUCH.ROTATE;
  controls.touches.TWO = TOUCH.DOLLY_PAN;
  controls.update();
  camera.updateMatrixWorld(true);
  const frames = new Map();
  const tapGuard = createPointerTapGuard({now:()=>0});
  let serial = 0;
  const createOrbit = settings => createViewerLevelOrbit({...settings,
    requestFrame:callback=>{const id=++serial; frames.set(id,callback);return id;},
    cancelFrame:id=>frames.delete(id)});
  const yaw = entry ? runInNewContext(mountOrbitWiring+'\nmountViewer(mountOptions);', {
    canvas, document, camera, controls, tapGuard, mountOptions: entry.mountOptions, model: entry.model,
    loading: {hidden: true}, viewerDisposed: false, graphicsRecovery: null, reviewRestoring: false,
    sectionDragging: false, sectionCameraResetting: false, cancelLineSection: null, explosionBusy: false,
    roamControls: null, focusDiagonal: 0, modelDiagonal: 250, geometryUnitBinding: {},
    stopSectionOrbitMotion() {}, createViewerLevelOrbit: createOrbit, performance: {now: () => 0},
    suppressDoubleClickUntil: 0,
  }) : createOrbit({canvas,document,camera,controls,...options});
  const down = (id, x, y) => {
    tapGuard.down({pointerId: id, clientX: x, clientY: y, pointerType: 'touch'});
    pointer(canvas, 'pointerdown', id, x, y);
  };
  const move = (id, x, y) => {
    tapGuard.move({pointerId: id, clientX: x, clientY: y});
    pointer(document, 'pointermove', id, x, y);
  };
  const up = (id, x, y) => {
    tapGuard.up({pointerId: id, clientX: x, clientY: y});
    pointer(document, 'pointerup', id, x, y);
  };
  const flush = ()=>{const pending=[...frames.values()];frames.clear();for(const callback of pending)callback();};
  return {camera,controls,canvas,document,yaw,down,move,up,flush,tapGuard,dispose(){yaw.dispose();controls.dispose();}};
}

const worldUp = new Vector3(0,1,0);
const elevation = offset => Math.atan2(offset.y, Math.hypot(offset.x,offset.z));

function placeNearOrbitTarget(f, distance) {
  f.controls.minDistance=.063;
  f.camera.position.set(0,0,distance);
  f.controls.update();
  f.camera.updateMatrixWorld(true);
}

test('the mounted viewer applies the same gestures to employee and share single models and overlays',async t=>{
  for (const [name,mountOptions,model] of [
    ['employee single',{mode:'session'},{}],
    ['employee overlay',{mode:'session'},{federation:true}],
    ['share single',{mode:'sample'},{}],
    ['share overlay',{mode:'sample',sampleFederation:true},{federation:true}],
  ]) await t.test(name,()=>{
    const f=fixture({}, {mountOptions,model});
    try {
      const {camera,controls,down,move,up,flush,tapGuard}=f;
      const initialTarget=controls.target.clone();
      down(1,75,300);down(2,155,300);
      move(1,45,300);move(2,185,300);flush();
      assert(controls.target.distanceTo(initialTarget)>.1,'off-center pinch preserves native pan and updates the orbit target');
      move(1,115,230);move(2,115,370);
      const target=controls.target.clone(),before=camera.position.clone().sub(target);
      flush();
      const after=camera.position.clone().sub(target);
      assert(after.distanceTo(before.clone().applyAxisAngle(worldUp,Math.PI/2))<1e-8,'twist rotates horizontally around the updated target');
      assert(Math.abs(elevation(after)-elevation(before))<1e-9,'twist holds pitch');
      assert(controls.target.distanceTo(target)<1e-9,'twist leaves the native pan target fixed');
      up(1,115,230);up(2,115,370);
      assert.equal(tapGuard.consumeTap(),false,'pinch and twist cannot pick a component');
      down(1,115,230);up(1,115,230);
      assert.equal(tapGuard.consumeTap(),true,'a fresh short tap still picks a component');

      controls.target.set(0,0,0);
      placeNearOrbitTarget(f,.063);
      down(1,145,422);down(2,245,422);
      for(let step=1;step<=10;step++){move(1,145-step,422);move(2,245+step,422);flush();}
      assert(camera.position.z < controls.minDistance-.05,'close pinch still advances past the native orbit floor');
      up(1,135,422);up(2,255,422);
      assert.equal(tapGuard.consumeTap(),false,'close pinch cannot pick a component');
    } finally { f.dispose(); }
  });
});

test('an explicit horizontal orbit opt-out preserves native pan and close pinch', () => {
  const f = fixture({}, {mountOptions: {mode: 'sample', sampleFederation: true, enableLevelOrbit: false}, model: {}});
  try {
    const {camera, controls, down, move, up, flush} = f;
    const initialTarget = controls.target.clone();
    down(1,75,300);down(2,155,300);
    move(1,45,300);move(2,185,300);flush();
    assert(controls.target.distanceTo(initialTarget) > .1);
    move(1,115,230);move(2,115,370);
    const beforeFrame = camera.position.clone();
    flush();
    assert(camera.position.distanceTo(beforeFrame) < 1e-8);
    up(1,115,230);up(2,115,370);

    controls.target.set(0,0,0);
    placeNearOrbitTarget(f,.063);
    down(1,145,422);down(2,245,422);
    for(let step=1;step<=10;step++){move(1,145-step,422);move(2,245+step,422);flush();}
    assert(camera.position.z < controls.minDistance - .05);
    up(1,135,422);up(2,255,422);
  } finally { f.dispose(); }
});

test('a slow outward pinch keeps enlarging visible geometry at the orbit distance floor',()=>{
  const f = fixture({enableYaw:false,getNearPinchDistance:()=>.75});
  try {
    const {camera,controls,down,move,up,flush}=f;
    placeNearOrbitTarget(f,.063);
    const pointBehindTheOrbitTarget = new Vector3(.15,0,-5);
    const initial = pointBehindTheOrbitTarget.clone().project(camera).x;
    down(1,145,422);down(2,245,422);
    for (let step=1; step<=10; step++) {
      move(1,145-step,422);move(2,245+step,422);flush();
    }
    assert(camera.position.z < controls.minDistance-.05, `camera stopped at z=${camera.position.z}`);
    assert(pointBehindTheOrbitTarget.clone().project(camera).x > initial*1.01);
    const closerZ = camera.position.z;
    move(1,150,422);move(2,240,422);flush();
    assert(camera.position.z > closerZ+.05, 'inward pinch should back the camera away');
    up(1,150,422);up(2,240,422);
  } finally { f.dispose(); }
});

test('close two-finger pan and an equal-span twist match the original orbit behavior',()=>{
  const extended = fixture({getNearPinchDistance:()=>.75});
  const native = fixture();
  try {
    for (const f of [native,extended]) {
      placeNearOrbitTarget(f,.1);
      // Deliberately report each contact in a different animation frame. The
      // leading finger can briefly look like an outward pinch during a pan.
      f.down(1,145,422);f.down(2,245,422);
      f.move(2,265,422);f.flush();
      f.move(1,165,422);f.flush();
      f.up(1,165,422);f.up(2,265,422);
      f.down(1,145,422);f.down(2,245,422);
      f.move(1,195,372);f.move(2,195,472);f.flush();
      f.up(1,195,372);f.up(2,195,472);
    }
    assert(extended.camera.position.distanceTo(native.camera.position)<1e-8);
    assert(extended.controls.target.distanceTo(native.controls.target)<1e-8);
  } finally { extended.dispose();native.dispose(); }
});

test('twisting after an off-center native pinch turns around the new screen center and holds pitch',()=>{
  const f = fixture();
  try {
    const {camera,controls,down,move,up,flush}=f;
    const initialTarget=controls.target.clone(),initialDistance=camera.position.distanceTo(initialTarget);
    down(1,75,300);down(2,155,300);
    move(1,45,300);move(2,185,300);flush();
    assert(camera.position.distanceTo(controls.target)<initialDistance);
    assert(controls.target.distanceTo(initialTarget)>.1);
    move(1,115,230);move(2,115,370);

    // Native input has run. The queued yaw may change only the view's azimuth.
    const target=controls.target.clone(), before=camera.position.clone().sub(target), upVector=camera.up.clone();
    flush();
    const after=camera.position.clone().sub(target);
    assert(after.distanceTo(before.clone().applyAxisAngle(worldUp,Math.PI/2))<1e-8);
    assert(Math.abs(elevation(after)-elevation(before))<1e-9);
    assert(controls.target.distanceTo(target)<1e-9);
    assert(camera.up.distanceTo(upVector)<1e-9);
    const projected=target.clone().project(camera);
    assert(Math.hypot(projected.x,projected.y)<1e-9);
    up(1,115,230);up(2,115,370);
    const released=camera.position.clone();controls.update();flush();
    assert(camera.position.distanceTo(released)<1e-8);
  } finally { f.dispose(); }
});

test('an unfinished touch that lost capture cannot apply queued yaw or prevent a later gesture',async()=>{
  const f=fixture();
  try {
    const {camera,canvas,down,move,up,flush}=f;
    down(1,95,400);down(2,255,400);
    move(1,175,320);move(2,175,480);
    const before=camera.position.clone();
    pointer(canvas,'lostpointercapture',1,175,320);
    await Promise.resolve();
    flush();
    assert(camera.position.distanceTo(before)<1e-9);
    up(1,175,320);up(2,175,480);

    down(1,95,400);down(2,255,400);
    move(1,175,320);move(2,175,480);
    const second=camera.position.clone();
    flush();
    assert(camera.position.distanceTo(second)>1);
  } finally { f.dispose(); }
});

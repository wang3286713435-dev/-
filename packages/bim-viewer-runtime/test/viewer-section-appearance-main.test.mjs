import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';
import { createViewerFloorFilter } from '../src/viewer-floor-filter.mjs';
import { Box3, Group, Plane, Scene, Vector3 } from 'three';
import { createViewerSectionContours } from '../src/viewer-section-contours.mjs';

const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
const section=(start,end)=>{const first=source.indexOf(start),last=source.indexOf(end,first+start.length);assert(first>=0&&last>first);return source.slice(first,last);};
const flush=async()=>{for(let index=0;index<40;index++)await Promise.resolve();};
const deferred=()=>{let resolve;const promise=new Promise(done=>{resolve=done;});return {promise,resolve};};

function harness({slow=false}={}) {
  let now=0,serial=0,boxes=0,capUpdates=0;const timers=new Map(),errors=[],gate=deferred();
  const scene=new Scene(),object=new Group();scene.add(object);
  const model={object,async getBoxes(ids){boxes++;if(slow)await gate.promise;return ids.map(()=>new Box3(new Vector3(-1,-1,-1),new Vector3(1,1,1)));},
    async getSection(){return {buffer:new Float32Array([0,-1,0,0,1,0,0,0,0,0,0,0]),index:2};}};
  const context=vm.createContext({floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,reviewMeasurements:null,scene,model,createViewerSectionContours,displayVersion:0,viewerDisposed:false,explosionBusy:false,
    geometryLocalIds:new Set([1]),hiddenLocalIds:new Set(),sectionTools:{getPlanes:()=>[new Plane(new Vector3(1,0,0),0)]},
    componentTools:null,sectionCaps:{update(){capUpdates++;},clear(){}},renderLoop:{request(){}},emitViewerState(){},
    window:{setTimeout(fn,delay){const id=++serial;timers.set(id,{due:now+delay,fn});return id;},clearTimeout(id){timers.delete(id);}}});
  const helperStart=source.indexOf('function clearSectionContours('),schedulerStart=source.indexOf('function scheduleSectionAppearance(');
  const first=helperStart>=0?Math.min(helperStart,schedulerStart):schedulerStart;
  vm.runInContext(`${section('let sectionAppearanceTimer =','\nconst toolAnchors')}
    ${section('const sectionContours =','\nconst sectionTools =')}
    ${source.slice(first,source.indexOf('\nfunction scheduleClipRefresh(',first))}
    globalThis.schedule=scheduleSectionAppearance;globalThis.contours=sectionContours;
    globalThis.unrelatedView=()=>{displayVersion++;scheduleSectionAppearance();};
    globalThis.invalidate=()=>clearSectionContours();`,context);
  const advance=async duration=>{
    const target=now+duration;
    while(true){const next=[...timers].filter(([,value])=>value.due<=target).sort((a,b)=>a[1].due-b[1].due)[0];if(!next)break;
      now=next[1].due;timers.delete(next[0]);Promise.resolve(next[1].fn()).catch(error=>errors.push(error));await flush();}
    now=target;await flush();
  };
  return {context,gate,advance,errors,get boxes(){return boxes;},get capUpdates(){return capUpdates;}};
}

test('unrelated SDK view events retain READY contours, preserve a slow RPC, and do not postpone the first contour timer',async()=>{
  const ready=harness(),slow=harness({slow:true}),queued=harness();
  try {
    ready.context.schedule();slow.context.schedule();await ready.advance(201);await slow.advance(201);
    assert.equal(ready.context.contours.getState().status,'READY');assert.equal(slow.context.contours.getState().status,'UPDATING');
    const readyGeneration=ready.context.contours.getState().generation,slowGeneration=slow.context.contours.getState().generation;
    for(let index=0;index<15;index++){ready.context.unrelatedView();slow.context.unrelatedView();await ready.advance(350);await slow.advance(350);}
    slow.gate.resolve();await flush();
    queued.context.schedule();await queued.advance(100);queued.context.unrelatedView();await queued.advance(100);
    const actual={ready:{status:ready.context.contours.getState().status,generation:ready.context.contours.getState().generation,boxes:ready.boxes},
      slow:{status:slow.context.contours.getState().status,generation:slow.context.contours.getState().generation,boxes:slow.boxes},
      queued:queued.context.contours.getState().status};
    assert.deepEqual(actual,{ready:{status:'READY',generation:readyGeneration,boxes:1},slow:{status:'READY',generation:slowGeneration,boxes:1},queued:'READY'});
    assert(ready.capUpdates>1,'caps continue to follow SDK view/LOD refreshes');
    assert.deepEqual([...ready.errors,...slow.errors,...queued.errors],[]);
  } finally {slow.gate.resolve();for(const value of [ready,slow,queued])value.context.contours.dispose();}
});

test('a READY observer cannot reschedule the same context before the active promise settles',async()=>{
  const h=harness();
  h.context.emitViewerState=()=>{if(h.context.contours?.getState().status==='READY')h.context.unrelatedView();};
  try {h.context.schedule();await h.advance(201);assert.equal(h.context.contours.getState().status,'READY');
    const generation=h.context.contours.getState().generation;await h.advance(1000);
    assert.equal(h.boxes,1);assert.equal(h.context.contours.getState().generation,generation);
  } finally {h.context.contours.dispose();}
});

test('model identity, world placement and explicit geometry epochs each rebuild once',async()=>{
  const h=harness();
  try {
    h.context.schedule();await h.advance(201);let generation=h.context.contours.getState().generation;
    h.context.model.object.position.x=2;h.context.schedule();await h.advance(201);
    assert.equal(h.context.contours.getState().status,'READY');assert(h.context.contours.getState().generation>generation);assert.equal(h.boxes,2);
    generation=h.context.contours.getState().generation;
    h.context.model={...h.context.model,object:new Group()};h.context.schedule();await h.advance(201);
    assert.equal(h.context.contours.getState().status,'READY');assert(h.context.contours.getState().generation>generation);assert.equal(h.boxes,3);
    generation=h.context.contours.getState().generation;
    h.context.invalidate();h.context.schedule();await h.advance(201);
    assert.equal(h.context.contours.getState().status,'READY');assert(h.context.contours.getState().generation>generation);assert.equal(h.boxes,4);
    generation=h.context.contours.getState().generation;
    h.context.unrelatedView();await h.advance(350);assert.equal(h.context.contours.getState().generation,generation);assert.equal(h.boxes,4);
  } finally {h.context.contours.dispose();}
});

test('IDLE, CANCELLED, UNAVAILABLE and thrown updates retry while cap failures preserve READY contours',async()=>{
  const h=harness();
  try {
    h.context.schedule();await h.advance(201);
    for(const method of ['clear','cancel']) {
      h.context.contours[method]();h.context.schedule();await h.advance(201);assert.equal(h.context.contours.getState().status,'READY');
    }
    const getSection=h.context.model.getSection;h.context.model.getSection=async()=>{throw new Error('temporary RPC failure');};
    h.context.invalidate();h.context.schedule();await h.advance(201);assert.equal(h.context.contours.getState().status,'UNAVAILABLE');
    const failedBoxes=h.boxes;await h.advance(1000);assert.equal(h.boxes,failedBoxes,'an unchanged failed context never spins its own retry timer');
    h.context.model.getSection=getSection;h.context.schedule();await h.advance(201);assert.equal(h.context.contours.getState().status,'READY');
    const update=h.context.contours.update;h.context.invalidate();h.context.contours.update=async()=>{throw new Error('unexpected update failure');};
    h.context.schedule();await h.advance(201);assert.equal(h.context.contours.getState().status,'IDLE');
    h.context.contours.update=update;h.context.schedule();await h.advance(201);assert.equal(h.context.contours.getState().status,'READY');
    const generation=h.context.contours.getState().generation,boxes=h.boxes;
    h.context.sectionCaps.update=()=>{throw new Error('independent cap update failure');};h.context.schedule();await h.advance(201);
    assert.equal(h.context.contours.getState().status,'READY');assert.equal(h.context.contours.getState().generation,generation);assert.equal(h.boxes,boxes);
    assert.deepEqual(h.errors,[]);
  } finally {h.context.contours.dispose();}
});

test('an old cancelled RPC cannot clear the replacement job marker or postpone its timer',async()=>{
  const h=harness({slow:true});
  try {
    h.context.schedule();await h.advance(201);assert.equal(h.boxes,1);
    h.context.invalidate();h.context.schedule();await flush();await h.advance(100);h.context.unrelatedView();await h.advance(100);
    assert.equal(h.context.contours.getState().status,'UPDATING');const generation=h.context.contours.getState().generation;
    h.gate.resolve();await flush();assert.equal(h.context.contours.getState().status,'READY');assert.equal(h.boxes,2);
    h.context.unrelatedView();await h.advance(350);
    assert.equal(h.context.contours.getState().generation,generation);assert.equal(h.boxes,2);assert.deepEqual(h.errors,[]);
  } finally {h.gate.resolve();h.context.contours.dispose();}
});

test('committed Hide and Show invalidate contours while an unchanged visibility diff leaves READY intact',async()=>{
  const h=harness();let hidden=[1];
  Object.assign(h.context,{componentTools:{hiddenIds:()=>hidden},componentInteractions:null,componentPanels:{setHiddenLocalIds(){}}});
  h.context.model.setVisible=async()=>{};
  vm.runInContext(section('async function applyEffectiveVisibility(','\nasync function applyGhostIsolation(')+'\nglobalThis.applyVisibility=applyEffectiveVisibility;',h.context);
  try {
    h.context.schedule();await h.advance(201);let generation=h.context.contours.getState().generation;
    await h.context.applyVisibility();await h.advance(201);
    assert.equal(h.context.contours.getState().status,'READY');assert.equal(h.context.contours.getState().visibleCount,0);assert(h.context.contours.getState().generation>generation);
    hidden=[];await h.context.applyVisibility();await h.advance(201);
    assert.equal(h.context.contours.getState().visibleCount,1);generation=h.context.contours.getState().generation;
    await h.context.applyVisibility();await h.advance(350);
    assert.equal(h.context.contours.getState().status,'READY');assert.equal(h.context.contours.getState().generation,generation);
  } finally {h.context.contours.dispose();}
});

test('plane movement and drag ownership invalidate geometry while helper-only changes preserve READY',async()=>{
  const h=harness();Object.assign(h.context,{renderer:{clippingPlanes:h.context.sectionTools.getPlanes()},componentInteractions:null,syncToolOverlay(){},scheduleClipRefresh(){},
    stopSectionOrbitMotion(){},cancelComponentFocus(){},tapGuard:{cancelAll(){}}});
  const changeStart=source.indexOf('requestRender:()=>renderLoop.request(), onChange:change=>{');
  assert(changeStart>=0);const first=changeStart+'requestRender:()=>renderLoop.request(), onChange:change=>{'.length;
  h.context.change=vm.runInContext(`(change=>{${source.slice(first,source.indexOf('\n  }});',first))}\n})`,h.context);
  try {
    h.context.schedule();await h.advance(201);let generation=h.context.contours.getState().generation;
    h.context.change({reason:'helpers',dragging:false});await h.advance(350);assert.equal(h.context.contours.getState().generation,generation);
    h.context.sectionTools.getPlanes=()=>[new Plane(new Vector3(1,0,0),.25)];h.context.change({reason:'move',dragging:false});await h.advance(201);
    assert.equal(h.context.contours.getState().status,'READY');assert(h.context.contours.getState().generation>generation);generation=h.context.contours.getState().generation;
    h.context.change({reason:'drag-start',dragging:true});await h.advance(350);assert.equal(h.context.contours.getState().status,'IDLE');
    h.context.change({reason:'drag-end',dragging:false});await h.advance(201);assert.equal(h.context.contours.getState().status,'READY');assert(h.context.contours.getState().generation>generation);
  } finally {h.context.contours.dispose();}
});

test('placement changes during a queued timer or slow RPC rebuild without requiring another SDK view event',async()=>{
  const queued=harness(),slow=harness({slow:true});
  try {
    queued.context.schedule();await queued.advance(100);queued.context.model.object.position.x=2;await queued.advance(401);
    slow.context.schedule();await slow.advance(201);slow.context.model.object.position.x=2;slow.gate.resolve();await flush();await slow.advance(401);
    assert.deepEqual({queued:queued.context.contours.getState().status,queuedBoxes:queued.boxes,slow:slow.context.contours.getState().status,slowBoxes:slow.boxes},
      {queued:'READY',queuedBoxes:1,slow:'READY',slowBoxes:2});
  } finally {slow.gate.resolve();queued.context.contours.dispose();slow.context.contours.dispose();}
});

test('the actual display callback ignores zero-progress LOD captures but invalidates real geometry motion',async()=>{
  const h=harness();Object.assign(h.context,{explosion:0,explosionTarget:0,componentInteractions:null,focusPreparationCount:0,focusDestination:null,
    precisionMode:false,precisionDesired:false,invalidatePendingComponentWork(){},cancelComponentFocus(){},document:{documentElement:{dataset:{}}}});
  const marker='    onChange: ({ progress }) => {',first=source.indexOf(marker)+marker.length;
  assert(first>=marker.length);h.context.capture=vm.runInContext(`(({progress})=>{${source.slice(first,source.indexOf('\n    } });',first))}\n})`,h.context);
  try {
    h.context.schedule();await h.advance(201);const generation=h.context.contours.getState().generation,boxes=h.boxes;
    for(let index=0;index<4;index++){h.context.capture({progress:0});h.context.schedule();await h.advance(350);}
    assert.equal(h.context.contours.getState().generation,generation);assert.equal(h.boxes,boxes);
    h.context.capture({progress:.5});await h.advance(201);
    assert.equal(h.context.contours.getState().status,'READY');assert(h.context.contours.getState().generation>generation);assert.equal(h.boxes,boxes+1);
  } finally {h.context.contours.dispose();}
});

test('a roaming presentation pause prevents both queued and repeated section helper extraction',async()=>{
 const h=harness();
 try{
  h.context.schedule();vm.runInContext('sectionPresentationPaused=true;',h.context);
  await h.advance(300);assert.equal(h.boxes,0);assert.equal(h.capUpdates,0);
  for(let i=0;i<5;i++){h.context.unrelatedView();await h.advance(300);}assert.equal(h.boxes,0);assert.equal(h.capUpdates,0);
  vm.runInContext('sectionPresentationPaused=false;',h.context);h.context.schedule();await h.advance(201);
  assert.equal(h.context.contours.getState().status,'READY');assert.equal(h.boxes,1);assert.equal(h.capUpdates,1);
 }finally{h.context.contours.dispose();}
});

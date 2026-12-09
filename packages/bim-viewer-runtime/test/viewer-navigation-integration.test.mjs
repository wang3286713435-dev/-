import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
const extract=(name,end)=>source.slice(source.indexOf(`function ${name}(`),source.indexOf(end,source.indexOf(`function ${name}(`)));

test('legacy view.reset uses the same current-viewport overview operation as view.fit',()=>{
  const calls=[];
  const context=vm.createContext({fitModel(){calls.push('overview');return true;},invalidatePendingScreenPick(){},status:{textContent:''},mobileViewport:()=>false,
    cancelComponentFocus(){},focusDiagonal:null,explosion:0,precisionMode:false,homeView:null});
  vm.runInContext(extract('resetView','\nfunction captureTileTransforms')+'\nglobalThis.reset=resetView;',context);
  assert.equal(context.reset(),true);assert.deepEqual(calls,['overview']);
});

test('overview drains orbit inertia and recomputes framing for the current viewport',async()=>{
  const {Box3,Vector3,PerspectiveCamera}=await import('three');
  const {computeDefaultHomeView}=await import('../src/viewer-home-view.mjs');
  const camera=new PerspectiveCamera(42),target=new Vector3(),box=new Box3(new Vector3(-30,0,-10),new Vector3(30,40,10));
  let drains=0,forces=0,renders=0,pendingOrbit=true;
  const context=vm.createContext({model:{box},wrap:{clientWidth:320,clientHeight:700},camera,
    controls:{target,update(){if(pendingOrbit)camera.position.x+=30;}},focusDiagonal:5,explosion:0,precisionMode:false,
    stopSectionOrbitMotion(){drains++;pendingOrbit=false;},computeDefaultHomeView,
    document:{documentElement:{dataset:{}}},status:{textContent:''},syncDynamicCameraClipping(){},
    fragmentsRefresh:{force(){forces++;}},renderLoop:{restart(){renders++;}}});
  vm.runInContext(extract('fitModel','\nfunction setCameraOrientation')+'\nglobalThis.fit=fitModel;',context);
  assert.equal(context.fit(),true);const first=camera.position.length();
  context.wrap.clientWidth=1280;context.wrap.clientHeight=800;pendingOrbit=true;
  camera.position.set(-10,3,90);assert.equal(context.fit(),true);
  const expected=computeDefaultHomeView({bounds:{min:box.min.toArray(),max:box.max.toArray()},verticalFovDegrees:42,viewportWidth:1280,viewportHeight:800});
  assert.deepEqual(camera.position.toArray(),expected.position);
  assert.deepEqual(target.toArray(),expected.target);assert(camera.position.length()<first);
  assert.equal(drains,2);assert.equal(forces,2);assert.equal(renders,2);
});

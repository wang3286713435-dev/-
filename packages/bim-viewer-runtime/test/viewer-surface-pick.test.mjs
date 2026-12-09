import test from 'node:test';
import assert from 'node:assert/strict';
import {PerspectiveCamera,Vector3,Plane,Group,Matrix4} from 'three';
import {pickViewerSurface} from '../src/viewer-surface-pick.mjs';

test('surface picker uses actual world hit and refuses clipped, hidden and stale results',async()=>{
 const camera=new PerspectiveCamera(50,1,.1,100);camera.position.set(0,0,10);camera.lookAt(0,0,0);camera.updateMatrixWorld();
 const canvas={getBoundingClientRect:()=>({left:0,top:0,width:200,height:200})};
 const object=new Group();object.updateMatrixWorld();
 const model={raycast:async config=>({localId:7,point:new Vector3(config.mouse.x===100?0:.01,0,0),representationClass:1,object,facePoints:new Float64Array([-1,-1,0,1,-1,0,0,1,0]),faceIndices:new Uint16Array([0,1,2])}),
  raycastWithSnapping:async()=>[{localId:7,point:new Vector3(.01,0,0),snappingClass:0,representationClass:1}]};
 const options={model,camera,canvas,clientX:100,clientY:100,isCurrent:()=>true};
 assert.equal((await pickViewerSurface(options)).snap,'POINT');
 assert.equal(await pickViewerSurface({...options,hiddenIds:new Set([7])}),null);
 assert.equal(await pickViewerSurface({...options,planes:[new Plane(new Vector3(0,0,1),-1)]}),null);
 assert.equal(await pickViewerSurface({...options,isCurrent:()=>false}),null);
 model.raycastWithSnapping=async()=>[{localId:7,point:new Vector3(100,0,0),snappingClass:0,representationClass:1}];
 assert.deepEqual((await pickViewerSurface(options)).point,[0,0,0],'distant snap must not replace actual surface');
});

test('non-surface hits and occluded same-component endpoints cannot become measurement points',async()=>{
 const camera=new PerspectiveCamera(50,1,.1,1000);camera.position.set(0,0,10);camera.lookAt(0,0,0);camera.updateMatrixWorld();
 const canvas={getBoundingClientRect:()=>({left:0,top:0,width:200,height:200})},hit={localId:7,point:new Vector3(0,0,1),representationClass:0};
 const model={raycast:async()=>hit,raycastWithSnapping:async()=>[{localId:7,point:new Vector3(0,0,-100),snappingClass:0,representationClass:1}]};
 const config={camera,canvas,model,clientX:100,clientY:100};assert.equal(await pickViewerSurface(config),null);
 hit.representationClass=1;assert.deepEqual((await pickViewerSurface(config)).point,[0,0,1]);
});


test('visible endpoint wins over a closer line and an occluded endpoint does not prevent the next valid endpoint',async()=>{
 const camera=new PerspectiveCamera(50,1,.1,100);camera.position.set(0,0,10);camera.lookAt(0,0,0);camera.updateMatrixWorld();
 const canvas={getBoundingClientRect:()=>({left:0,top:0,width:200,height:200})},object=new Group();object.updateMatrixWorld();
 const facePoints=new Float64Array([-1,-1,0,1,-1,0,0,1,0]),faceIndices=new Uint16Array([0,1,2]);
 const screen=x=>new Vector3(x,0,0).project(camera).x*100+100;
 const hit={localId:7,point:new Vector3(0,0,0),representationClass:1,object,facePoints,faceIndices};
 const model={raycast:async c=>({...hit,point:new Vector3(c.mouse.x===100?0:.01,0,0)}),raycastWithSnapping:async()=>[{...hit,point:new Vector3(0,0,0),snappingClass:1},{...hit,point:new Vector3(.01,0,0),snappingClass:0}]};
 const options={model,camera,canvas,clientX:100,clientY:100};assert.equal((await pickViewerSurface(options)).snap,'POINT');
 model.raycastWithSnapping=async()=>[{...hit,point:new Vector3(.005,0,0),snappingClass:0},{...hit,point:new Vector3(.01,0,0),snappingClass:0}];
 model.raycast=async c=>Math.abs(c.mouse.x-screen(.005))<1e-6?{...hit,localId:8}:Math.abs(c.mouse.x-screen(.01))<1e-6?{...hit,point:new Vector3(.01,0,0)}:hit;
 assert.deepEqual((await pickViewerSurface(options)).point,[.01,0,0]);
});

test('an exact finite-face corner miss may use an inward visible face witness',async()=>{
 const camera=new PerspectiveCamera(50,1,.1,100);camera.position.set(0,0,10);camera.lookAt(0,0,0);camera.updateMatrixWorld();const object=new Group();object.updateMatrixWorld();
 const canvas={getBoundingClientRect:()=>({left:0,top:0,width:200,height:200})};const hit={localId:7,point:new Vector3(0,0,0),representationClass:1,object,facePoints:new Float64Array([-.01,-1,0,.01,0,0,-.01,1,0]),faceIndices:new Uint16Array([0,1,2])};
 const xToScreen=x=>new Vector3(x,0,0).project(camera).x*100+100;
 const model={raycast:async c=>Math.abs(c.mouse.x-xToScreen(.01))<1e-6?null:{...hit,point:new Vector3(c.mouse.x===100?0:.0075,0,0)},raycastWithSnapping:async()=>[{...hit,point:new Vector3(.01,0,0),snappingClass:0}]};
 assert.equal((await pickViewerSurface({model,camera,canvas,clientX:100,clientY:100})).snap,'POINT');
});

test('SDK native analytic object-class zero needs a real LOD0 surface witness, not an axis-center guess',async()=>{
 const camera=new PerspectiveCamera(50,1,.1,100);camera.position.set(0,0,10);camera.lookAt(0,0,0);camera.updateMatrixWorld();const object=new Group();object.updateMatrixWorld();
 const canvas={getBoundingClientRect:()=>({left:0,top:0,width:200,height:200})};
 const model={object,raycast:async()=>({localId:7,point:new Vector3(0,0,.1),representationClass:0}),getItemsGeometry:async()=>[[{localId:7,positions:new Float32Array([-1,-1,0,1,-1,0,0,1,0]),indices:new Uint16Array([0,1,2]),transform:new Matrix4()}]]};
 const point=await pickViewerSurface({model,camera,canvas,clientX:100,clientY:100});assert.deepEqual(point.point,[0,0,0]);assert.equal(point.snap,'FACE');
});

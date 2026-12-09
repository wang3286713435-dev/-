import test from 'node:test';
import assert from 'node:assert/strict';
import {existsSync} from 'node:fs';
import {Group,Matrix4,PerspectiveCamera,Plane,Vector3} from 'three';
const file=new URL('../src/viewer-surface-witness.mjs',import.meta.url);
const api=existsSync(file)?await import(file):{};

test('a public hit face applies only its root transform and preserves a real hole in the finite surface',()=>{
  assert.equal(typeof api.createViewerHitFaceWitness,'function');
  const object=new Group();object.position.set(10,20,30);object.scale.set(2,3,4);object.updateWorldMatrix(true,false);
  // Public facePoints have already baked in a sample translation of +5 on X.
  const points=[[-2,-2],[2,-2],[2,2],[-2,2],[-1,-1],[1,-1],[1,1],[-1,1]].flatMap(([x,y])=>[x+5,y,0]);
  const indices=[0,1,5,0,5,4,1,2,6,1,6,5,2,3,7,2,7,6,3,0,4,3,4,7];
  const witness=api.createViewerHitFaceWitness({object,facePoints:new Float64Array(points),faceIndices:new Uint16Array(indices)});
  assert(witness);assert.equal(witness.triangleCount,8);
  assert.equal(witness.contains([23,20,30]),true);assert.equal(witness.contains(new Vector3(20,24.5,30)),true);
  assert.equal(witness.contains([20,20,30]),false,'the profile hole is not a surface');
  assert.equal(witness.contains([30,20,30]),false,'the infinite supporting plane is not a surface');
  assert.equal(witness.contains([23,20,30.01]),false);
  assert.deepEqual(witness.normal,[0,0,1]);
});

test('actual witness reads all parts and raycasts root-times-part world triangles rather than an axis centre',async()=>{
  assert.equal(typeof api.readViewerActualSurfaceWitness,'function');
  const object=new Group();object.position.set(10,20,30);object.scale.set(2,3,4);object.updateWorldMatrix();
  const native=new Float32Array([0,0,0,2,0,0,0,2,0]),indices=new Uint16Array([0,1,2]);let requested;
  const model={object,async getItemsGeometry(ids,lod){requested={ids,lod};return [[
    {localId:7,positions:native,indices,transform:new Matrix4().makeTranslation(50,0,0)},
    {localId:7,positions:native,indices,transform:new Matrix4().makeTranslation(1,0,0).multiply(new Matrix4().makeRotationZ(Math.PI/2))},
  ]];}};
  const camera=new PerspectiveCamera(50,1,.1,100);camera.position.set(10,22,40);camera.lookAt(10,22,30);camera.updateMatrixWorld();
  const canvas={getBoundingClientRect:()=>({left:0,top:0,width:100,height:100})};
  const witness=await api.readViewerActualSurfaceWitness({model,localId:7,camera,canvas,clientX:50,clientY:50});
  assert(witness);assert.deepEqual(requested,{ids:[7],lod:0});assert.equal(witness.triangleCount,2);
  assert(witness.point.every((v,i)=>Math.abs(v-[10,22,30][i])<1e-9));
  assert.equal(witness.contains([10,22,30]),true);assert.equal(witness.contains([111,21,30]),true,'the unclicked part is included');
  assert.equal(witness.contains([10,22,29]),false,'an axis/interior point is not a triangle surface');
  assert.equal(witness.raycast(0,0),null);assert.equal(native.length,9);assert.deepEqual([...indices],[0,1,2]);
});

test('actual triangle rays are double-sided, choose the nearest real surface and exclude clipped hits',async()=>{
  const object=new Group(),positions=new Float32Array([-1,-1,0,0,1,0,1,-1,0]),indices=new Uint16Array([0,1,2]);
  const model={object,getItemsGeometry:async()=>[[{localId:7,positions,indices,transform:new Matrix4().makeTranslation(0,0,2)},
    {localId:7,positions,indices,transform:new Matrix4()}]]};
  const camera=new PerspectiveCamera(50,1,.1,100);camera.position.z=10;camera.lookAt(0,0,0);camera.updateMatrixWorld();
  const canvas={getBoundingClientRect:()=>({left:10,top:20,width:100,height:100})},base={model,localId:7,camera,canvas,clientX:60,clientY:70};
  const first=await api.readViewerActualSurfaceWitness(base);assert(first);assert.deepEqual(first.point,[0,0,2]);
  const clipped=await api.readViewerActualSurfaceWitness({...base,planes:[new Plane(new Vector3(0,0,-1),1)]});
  assert(clipped);assert.deepEqual(clipped.point,[0,0,0]);assert.equal(clipped.contains([0,0,2]),false);
});

test('pending actual geometry reads abort immediately and never accept a late SDK value',async()=>{
  const object=new Group(),controller=new AbortController();let release;
  const model={object,getItemsGeometry:()=>new Promise(resolve=>{release=resolve;})};
  const camera=new PerspectiveCamera(50,1,.1,100);camera.position.z=10;camera.lookAt(0,0,0);camera.updateMatrixWorld();
  const canvas={getBoundingClientRect:()=>({left:0,top:0,width:100,height:100})};
  const pending=api.readViewerActualSurfaceWitness({model,localId:7,camera,canvas,clientX:50,clientY:50,signal:controller.signal});
  const rejected=assert.rejects(pending,{name:'AbortError'});assert.equal(typeof release,'function');controller.abort();await rejected;
  release([[{localId:7,positions:new Float32Array([-1,-1,0,0,1,0,1,-1,0]),indices:[0,1,2],transform:new Matrix4()}]]);
  await new Promise(setImmediate);
});

test('actual witnesses reject stale pose, root placement and caller ownership after copying',async()=>{
  const object=new Group(),positions=new Float32Array([-1,-1,0,0,1,0,1,-1,0]);let current=true;
  const model={object,getItemsGeometry:async()=>[[{localId:7,positions,indices:[0,1,2],transform:new Matrix4()}]]};
  const camera=new PerspectiveCamera(50,1,.1,100);camera.position.z=10;camera.lookAt(0,0,0);camera.updateMatrixWorld();
  const canvas={getBoundingClientRect:()=>({left:0,top:0,width:100,height:100})},options={model,localId:7,camera,canvas,clientX:50,clientY:50,isCurrent:()=>current};
  const first=await api.readViewerActualSurfaceWitness(options);assert(first);camera.position.x=1;
  assert.equal(first.raycast(50,50),null);assert.equal(first.contains([0,0,0]),false);
  camera.position.x=0;const second=await api.readViewerActualSurfaceWitness(options);assert(second);object.position.x=1;
  assert.equal(second.raycast(50,50),null);assert.equal(second.contains([0,0,0]),false);
  object.position.x=0;const third=await api.readViewerActualSurfaceWitness(options);assert(third);current=false;
  assert.equal(third.raycast(50,50),null);assert.equal(third.contains([0,0,0]),false);
});

test('a finite face refuses disconnected empty space, corrupt indices, sparse arrays and degenerate triangles',()=>{
  const object=new Group(),facePoints=new Float64Array([-3,-1,0,-1,-1,0,-2,1,0,1,-1,0,3,-1,0,2,1,0]),faceIndices=new Uint16Array([0,1,2,3,4,5]);
  const witness=api.createViewerHitFaceWitness({object,facePoints,faceIndices});assert(witness);
  assert.equal(witness.contains([-2,0,0]),true);assert.equal(witness.contains([2,0,0]),true);assert.equal(witness.contains([0,0,0]),false);
  assert.equal(api.createViewerHitFaceWitness({object,facePoints,faceIndices:[0,1,99]}),null);
  const sparse=[-1,-1,0,1,-1,0,0,1,0];delete sparse[0];assert.equal(api.createViewerHitFaceWitness({object,facePoints:sparse,faceIndices:[0,1,2]}),null);
  assert.equal(api.createViewerHitFaceWitness({object,facePoints:[0,0,0,1,0,0,2,0,0],faceIndices:[0,1,2]}),null);
  assert.equal(api.createViewerHitFaceWitness({object,facePoints,faceIndices},{maxTriangles:1}),null);
});

test('actual witness rejects unreferenced sparse data and copy budgets before publishing a surface',async()=>{
  const object=new Group(),camera=new PerspectiveCamera(50,1,.1,100);camera.position.z=10;camera.lookAt(0,0,0);camera.updateMatrixWorld();
  const canvas={getBoundingClientRect:()=>({left:0,top:0,width:100,height:100})},base={localId:7,camera,canvas,clientX:50,clientY:50};
  const native=[-1,-1,0,0,1,0,1,-1,0],sparse=[...native,0,0,0];delete sparse[9];
  const modelFor=positions=>({object,getItemsGeometry:async()=>[[{localId:7,positions,indices:[0,1,2],transform:new Matrix4()}]]});
  assert.equal(await api.readViewerActualSurfaceWitness({...base,model:modelFor(sparse)}),null);
  assert.equal(await api.readViewerActualSurfaceWitness({...base,model:modelFor([...native,NaN,0,0])}),null);
  assert.equal(await api.readViewerActualSurfaceWitness({...base,model:modelFor(native),maxBytes:10}),null);
  const two={object,getItemsGeometry:async()=>[[{localId:7,positions:native,indices:[0,1,2],transform:new Matrix4()},
    {localId:7,positions:native,indices:[0,1,2],transform:new Matrix4().makeTranslation(0,0,1)}]]};
  assert.equal(await api.readViewerActualSurfaceWitness({...base,model:two,maxTriangles:1}),null);
});

test('actual reads have a real deadline and discard geometry when ownership changes while awaiting the SDK',async()=>{
  const object=new Group(),camera=new PerspectiveCamera(50,1,.1,100);camera.position.z=10;camera.lookAt(0,0,0);camera.updateMatrixWorld();
  const canvas={getBoundingClientRect:()=>({left:0,top:0,width:100,height:100})},base={localId:7,camera,canvas,clientX:50,clientY:50};
  let release;const pendingModel={object,getItemsGeometry:()=>new Promise(resolve=>{release=resolve;})};
  const expired=await api.readViewerActualSurfaceWitness({...base,model:pendingModel,maxReadMilliseconds:5});assert.equal(expired,null);
  release([]);await new Promise(setImmediate);
  let current=true;
  const pending=api.readViewerActualSurfaceWitness({...base,model:pendingModel,isCurrent:()=>current});current=false;
  release([[{localId:7,positions:[-1,-1,0,0,1,0,1,-1,0],indices:[0,1,2],transform:new Matrix4()}]]);
  assert.equal(await pending,null);
});

test('actual surface rays respect the rendered camera near and far clipping range',async()=>{
  const object=new Group(),positions=new Float32Array([-1,-1,0,0,1,0,1,-1,0]);
  const model={object,getItemsGeometry:async()=>[[{localId:7,positions,indices:[0,1,2],transform:new Matrix4().makeTranslation(0,0,9.95)},
    {localId:7,positions,indices:[0,1,2],transform:new Matrix4()}]]};
  const camera=new PerspectiveCamera(50,1,.1,100);camera.position.z=10;camera.lookAt(0,0,0);camera.updateMatrixWorld();
  const canvas={getBoundingClientRect:()=>({left:0,top:0,width:100,height:100})},base={model,localId:7,camera,canvas,clientX:50,clientY:50};
  const witness=await api.readViewerActualSurfaceWitness(base);assert(witness);assert.deepEqual(witness.point,[0,0,0]);
  camera.far=5;camera.updateProjectionMatrix();assert.equal(await api.readViewerActualSurfaceWitness(base),null);
});

import test from 'node:test';
import assert from 'node:assert/strict';
import {Box3,Group,Matrix4,PerspectiveCamera,Plane,Vector2,Vector3} from 'three';
import {createExplosionGeometryView} from '../src/viewer-explosion-geometry-view.mjs';
import {createRealSdkGeometryFixture} from './fixtures/exploded-picking-fixture.mjs';

function fixtureModel(partsById,{object=new Group(),raycast=async()=>null,getSection=async()=>({buffer:new Float32Array(6),index:0,fillsIndices:[]})}={}){
 const ids=[...partsById.keys()],visible=new Map(ids.map(id=>[id,true]));let reads=0;
 const boxes=()=>{object.updateWorldMatrix(true,false);return ids.map(id=>{const box=new Box3();for(const part of partsById.get(id))for(let i=0;i<part.positions.length;i+=3)box.expandByPoint(new Vector3().fromArray(part.positions,i).applyMatrix4(part.transform).applyMatrix4(object.matrixWorld));return box;});};
 const model={object,modelId:'fixture',tiles:new Map(),onViewUpdated:{add(){},remove(){}},getItemsIdsWithGeometry:async()=>ids,
  getBoxes:async requested=>{const all=boxes();return requested.map(id=>all[ids.indexOf(id)]);},
  getItemsGeometry:async requested=>{reads++;return requested.map(id=>partsById.get(id));},getVisible:async requested=>requested.map(id=>visible.get(id)),
  setVisible:async(requested,state)=>requested.forEach(id=>visible.set(id,state)),getSection,raycast,getClippingPlanesEvent:()=>[]};
 Object.defineProperty(model,'box',{get:()=>boxes().reduce((all,box)=>all.union(box),new Box3())});
 return{model,get reads(){return reads;}};
}

test('world offsets move real converted boxes and part frames without copying vertices or rewriting original placement',async()=>{
 const fixture=await createRealSdkGeometryFixture();let progress=.5,view;
 try{
  const raw=fixture.model.getItemsGeometry([16])[0],original=raw[0].transform.clone(),object=new Group();object.position.set(10,20,30);object.rotation.z=Math.PI/2;object.scale.set(2,3,4);
  const {model}=fixtureModel(new Map([[16,raw]]),{object}),before=(await model.getBoxes([16]))[0];
  view=await createExplosionGeometryView({model,worldOffsets:new Map([[16,[6,8,10]]]),getProgress:()=>progress});
  assert.equal(view.object,object);assert.equal(view.modelId,model.modelId);
  const moved=(await view.getBoxes([16]))[0];assert(moved.min.equals(before.min.clone().add(new Vector3(3,4,5))));
  const part=(await view.getItemsGeometry([16],0))[0][0];assert.equal(part.positions,raw[0].positions);assert.equal(part.indices,raw[0].indices);assert.notEqual(part.transform,raw[0].transform);assert(raw[0].transform.equals(original));
  const point=new Vector3().fromArray(part.positions,0).applyMatrix4(part.transform).applyMatrix4(object.matrixWorld),expected=new Vector3().fromArray(raw[0].positions,0).applyMatrix4(raw[0].transform).applyMatrix4(object.matrixWorld).add(new Vector3(3,4,5));assert(point.distanceTo(expected)<1e-10);
  assert((await view.getMergedBox([16])).equals(moved));assert(view.box.equals(moved));
  progress=0;assert((await view.getBoxes([16]))[0].equals(before));assert((await model.getBoxes([16]))[0].equals(before));
 }finally{view?.dispose();fixture.model.dispose();}
});

test('expanded rays use exact translated triangles, nearest depth, visibility and world clipping rather than source boxes',async()=>{
 let progress=1;const triangle=id=>({localId:id,transform:new Matrix4(),positions:new Float32Array([0,0,0,1,0,0,0,1,0]),indices:new Uint16Array([0,1,2])});
 const {model}=fixtureModel(new Map([[11,[triangle(11)]],[12,[triangle(12)]]])),camera=new PerspectiveCamera(42,1,.01,100);
 const configAt=(x,y)=>{camera.position.set(x,y,10);camera.lookAt(x,y,0);camera.updateMatrixWorld(true);return{camera,mouse:new Vector2(50,50),dom:{getBoundingClientRect:()=>({left:0,top:0,width:100,height:100})}};};
 const view=await createExplosionGeometryView({model,worldOffsets:new Map([[11,[5,0,0]],[12,[5,0,-2]]]),getProgress:()=>progress});
 try{
  assert.equal(await view.raycast(configAt(5.9,.9)),null,'An AABB-only corner is not a triangle hit');
  const front=await view.raycast(configAt(5.2,.2));assert.equal(front.localId,11);assert(front.point.distanceTo(new Vector3(5.2,.2,0))<1e-6);assert(Math.abs(front.distance-10)<1e-6);
  await view.setVisible([11],false);const back=await view.raycast(configAt(5.2,.2));assert.equal(back.localId,12);assert(Math.abs(back.point.z+2)<1e-6);
  model.getClippingPlanesEvent=()=>[new Plane(new Vector3(0,0,1),1)];assert.equal(await view.raycast(configAt(5.2,.2)),null,'The remaining z=-2 face is on the clipped side');
  progress=0;assert.equal(await view.raycast(configAt(5.2,.2)),null,'Zero delegates unchanged source raycast');
 }finally{view.dispose();}
});

test('expanded sections shift the native plane and returned contour without losing fill indices or source identity',async()=>{
 const fixture=await createRealSdkGeometryFixture();let view,progress=.5;const calls=[];
 try{
  const raw=fixture.model.getItemsGeometry([16])[0],object=new Group();object.rotation.z=Math.PI/2;object.scale.set(2,3,4);object.position.set(10,20,30);
  const {model}=fixtureModel(new Map([[16,raw]]),{object,getSection:async(plane,ids)=>{calls.push({plane:plane.clone(),ids:[...ids]});return{buffer:new Float32Array([0,-3,0,0,-2,0,0,0,0,0,0,0]),index:2,fillsIndices:[0]};}});
  view=await createExplosionGeometryView({model,worldOffsets:new Map([[16,[4,0,0]]]),getProgress:()=>progress});
  const localPlane=new Plane(new Vector3(0,1,0),7/3),result=await view.getSection(localPlane,[16]);
  assert.equal(calls.length,1);assert.deepEqual(calls[0].ids,[16]);assert(Math.abs(calls[0].plane.constant-5/3)<1e-8);
  assert.equal(result.index,2);assert.deepEqual(result.fillsIndices,[0]);assert(result.buffer.length>result.index*3);
  assert(Math.abs(result.buffer[1]+11/3)<1e-6);assert(Math.abs(result.buffer[4]+8/3)<1e-6);
  assert.equal(localPlane.constant,7/3);await model.setVisible([16],false);assert.equal((await view.getSection(localPlane,[16])).index,0);
  progress=0;await view.getSection(localPlane,[16]);assert.equal(calls.at(-1).plane.constant,localPlane.constant,'Zero passes original plane through');
 }finally{view?.dispose();fixture.model.dispose();}
});

test('budgets reject incomplete ray/section results, while hidden candidates do not spend the ray budget',async()=>{
 const triangle=id=>({localId:id,transform:new Matrix4(),positions:new Float32Array([0,0,0,1,0,0,0,1,0]),indices:new Uint16Array([0,1,2])}),{model}=fixtureModel(new Map([[11,[triangle(11)]],[12,[triangle(12)]]])),camera=new PerspectiveCamera(42,1,.01,100);
 camera.position.set(5.2,.2,10);camera.lookAt(5.2,.2,0);camera.updateMatrixWorld(true);const config={camera,mouse:new Vector2(50,50),dom:{getBoundingClientRect:()=>({left:0,top:0,width:100,height:100})}},offsets=new Map([[11,[5,0,0]],[12,[5,0,-2]]]);
 const view=await createExplosionGeometryView({model,worldOffsets:offsets,getProgress:()=>1,maxRayCandidates:1,maxSectionGroups:1});
 try{
  // Both boxes intersect this ray but the first triangle misses. With only one
  // exact candidate budget the remaining box cannot be proved irrelevant.
  camera.position.set(5.9,.9,10);camera.lookAt(5.9,.9,0);camera.updateMatrixWorld(true);
  await assert.rejects(view.raycast(config),{code:'EXPLOSION_RAY_CANDIDATE_BUDGET_EXCEEDED'});
  camera.position.set(5.2,.2,10);camera.lookAt(5.2,.2,0);camera.updateMatrixWorld(true);
  await model.setVisible([12],false);assert.equal((await view.raycast(config)).localId,11);
  await assert.rejects(view.getBoxes([999]),{code:'EXPLOSION_FOREIGN_GEOMETRY'});
  await model.setVisible([12],true);
  const plane=new Plane(new Vector3(1,0,0),-5.2);await assert.rejects(view.getSection(plane,[11,12]),{code:'EXPLOSION_SECTION_GROUP_BUDGET_EXCEEDED'});
 }finally{view.dispose();}
 const limited=await createExplosionGeometryView({model,worldOffsets:offsets,getProgress:()=>1,maxRayVertices:1});
 try{await assert.rejects(limited.raycast(config),{code:'EXPLOSION_RAY_VERTEX_BUDGET_EXCEEDED'});}finally{limited.dispose();}
});

test('pending source geometry cannot resolve into a successor progress, invalidation or disposed view',async()=>{
 const positions=new Float32Array([0,0,0,1,0,0,0,1,0]),part={localId:11,transform:new Matrix4(),positions,indices:new Uint16Array([0,1,2])};let progress=.5,finish;
 const {model}=fixtureModel(new Map([[11,[part]]]));model.getItemsGeometry=()=>new Promise(resolve=>{finish=resolve;});
 const view=await createExplosionGeometryView({model,worldOffsets:new Map([[11,[5,0,0]]]),getProgress:()=>progress});
 const pending=view.getItemsGeometry([11],0);await Promise.resolve();progress=.6;finish([[part]]);await assert.rejects(pending,{name:'AbortError'});
 const second=view.getItemsGeometry([11],0);await Promise.resolve();view.invalidate();finish([[part]]);await assert.rejects(second,{name:'AbortError'});
 view.dispose();await assert.rejects(view.getBoxes([11]),{name:'AbortError'});assert.equal(model.object.isObject3D,true,'View disposal must not dispose its source');
});

test('two real SDK sources keep colliding raw IDs separately pickable after independent display offsets',async()=>{
 const {createFederationNativeStage}=await import('./fixtures/federation-native-stage.mjs');const stage=await createFederationNativeStage();let view;
 try{
  const {facade,camera}=stage,a=facade.toRuntimeId('A',16),b=facade.toRuntimeId('B',16);
  view=await createExplosionGeometryView({model:facade,worldOffsets:new Map([[a,[5,0,0]],[b,[-5,0,-6]]]),getProgress:()=>1});
  const target=stage.a.box.getCenter(new Vector3()).add(new Vector3(5,0,0));camera.position.copy(target).add(new Vector3(0,0,20));camera.lookAt(target);camera.updateMatrixWorld(true);
  const config={camera,mouse:new Vector2(450,280),dom:{getBoundingClientRect:()=>({left:0,top:0,width:900,height:560})}};
  const first=await view.raycast(config);assert(first);assert.equal(first.localId,a);assert.equal(first.sourceModelKey,'A');assert.equal(first.sourceLocalId,16);
  await facade.setVisible([a],false);const back=await view.raycast(config);assert(back);assert.equal(back.localId,b);assert.equal(back.sourceModelKey,'B');assert.equal(back.sourceLocalId,16);
  assert.equal(stage.a.object.position.x,0);assert.equal(stage.b.object.position.x,10,'Neither source object moves to manufacture displayed geometry');
 }finally{view?.dispose();await stage.close();}
});

test('repeated indexed faces cannot bypass the exact-ray work budget with a tiny vertex buffer',async()=>{
 const part={localId:11,transform:new Matrix4(),positions:new Float32Array([0,0,0,1,0,0,0,1,0]),indices:new Uint16Array([0,1,2,0,1,2])},{model}=fixtureModel(new Map([[11,[part]]]));
 const view=await createExplosionGeometryView({model,worldOffsets:new Map([[11,[5,0,0]]]),getProgress:()=>1,maxRayTriangles:1}),camera=new PerspectiveCamera(42,1,.01,100);
 try{
  camera.position.set(5.2,.2,10);camera.lookAt(5.2,.2,0);camera.updateMatrixWorld(true);
  await assert.rejects(view.raycast({camera,mouse:new Vector2(50,50),dom:{getBoundingClientRect:()=>({left:0,top:0,width:100,height:100})}}),{code:'EXPLOSION_RAY_TRIANGLE_BUDGET_EXCEEDED'});
 }finally{view.dispose();}
});

test('zero-progress native delegation is also fenced against a later display progress',async()=>{
 const part={localId:11,transform:new Matrix4(),positions:new Float32Array([0,0,0,1,0,0,0,1,0]),indices:new Uint16Array([0,1,2])};let progress=0,finish;
 const {model}=fixtureModel(new Map([[11,[part]]]),{raycast:()=>new Promise(resolve=>{finish=resolve;})}),view=await createExplosionGeometryView({model,worldOffsets:new Map([[11,[5,0,0]]]),getProgress:()=>progress});
 try{const pending=view.raycast({});await Promise.resolve();progress=.5;finish({localId:11});await assert.rejects(pending,{name:'AbortError'});}finally{view.dispose();}
});

test('an exact near hit proves the nearest result without charging over a thousand farther broadphase boxes',async()=>{
 const parts=new Map(),offsets=new Map(),reads=[];
 for(let id=1;id<=1025;id++){parts.set(id,[{localId:id,transform:new Matrix4(),positions:new Float32Array([0,0,0,1,0,0,0,1,0]),indices:new Uint16Array([0,1,2])}]);offsets.set(id,[5,0,1-id]);}
 const {model}=fixtureModel(parts),read=model.getItemsGeometry;model.getItemsGeometry=async ids=>{reads.push([...ids]);return read(ids);};
 const view=await createExplosionGeometryView({model,worldOffsets:offsets,getProgress:()=>1,maxRayCandidates:1,batchSize:32}),camera=new PerspectiveCamera(42,1,.01,2000);
 try{
  camera.position.set(5.2,.2,10);camera.lookAt(5.2,.2,0);camera.updateMatrixWorld(true);
  const result=await view.raycast({camera,mouse:new Vector2(50,50),dom:{getBoundingClientRect:()=>({left:0,top:0,width:100,height:100})}});
  assert.equal(result.localId,1);assert(Math.abs(result.distance-10)<1e-6);assert.deepEqual(reads,[[1]],'No farther geometry fetch is needed once its lower bound proves it cannot win');
 }finally{view.dispose();}
});

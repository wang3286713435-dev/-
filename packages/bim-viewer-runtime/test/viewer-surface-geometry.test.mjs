import test from 'node:test';
import assert from 'node:assert/strict';
import {existsSync} from 'node:fs';
import {Matrix4} from 'three';
import {computeViewerClearance} from '../src/viewer-clearance-kernel.mjs';
const url=new URL('../src/viewer-surface-geometry.mjs',import.meta.url);
const api=existsSync(url)?await import(url):{};
const positions=new Float32Array([1,0,0,0,1,0,0,0,0]),indices=new Uint16Array([0,1,2]);
const part=(localId,transform=new Matrix4())=>({localId,positions,indices,transform});
test('reader copies every semantic part and applies root times part transform exactly once',async()=>{
  assert.equal(typeof api.readViewerSurfaceGeometry,'function');
  let called;
  const root=new Matrix4().makeTranslation(10,20,30).multiply(new Matrix4().makeScale(2,3,4));
  const model={object:{matrixWorld:root,updateWorldMatrix(){}},async getItemsGeometry(ids,lod){called={ids,lod};return [[part(11,new Matrix4().makeTranslation(1,2,3).multiply(new Matrix4().makeRotationZ(Math.PI/2))),part(11)],[part(12)]];}};
  const geometry=await api.readViewerSurfaceGeometry({model,localIds:[11,12],geometryLocalIds:new Set([11,12])});
  assert.deepEqual(called,{ids:[11,12],lod:0});assert.equal(geometry.triangleCount,3);assert.equal(geometry.partCount,3);
  const expected=[12,29,42,10,26,42,12,26,42];
  for(let i=0;i<9;i++)assert(Math.abs(geometry.trianglePositions[i]-expected[i])<1e-12);
  assert(geometry.trianglePositions instanceof Float64Array);assert.equal(geometry.complete,true);
  assert.deepEqual([...positions],[1,0,0,0,1,0,0,0,0]);assert.notEqual(geometry.trianglePositions.buffer,positions.buffer);
});

test('reader rejects an over-budget number of parts before copying partial geometry',async()=>{
  const identity=new Matrix4(),part={localId:7,positions:new Float32Array([0,0,0,1,0,0,0,1,0]),indices:[0,1,2],transform:identity};
  const model={object:{matrixWorld:identity},getItemsGeometry:async()=>[[part,part]]};
  await assert.rejects(api.readViewerSurfaceGeometry({model,localIds:[7],geometryLocalIds:new Set([7]),maxParts:1}),{code:'PART_BUDGET'});
});

test('reader rejects missing rows, wrong semantic identity, corrupt indices, nonfinite vertices and exhausted copy budgets',async()=>{
  const identity=new Matrix4(),valid=()=>part(7),options={localIds:[7],geometryLocalIds:new Set([7])};
  const read=(rows,extra={})=>api.readViewerSurfaceGeometry({...options,...extra,model:{object:{matrixWorld:identity},getItemsGeometry:async()=>rows}});
  for(const [rows,code]of [[[],'INCOMPLETE_GEOMETRY_ROWS'],[[[]],'MISSING_COMPONENT_GEOMETRY'],[[[part(8)]],'INVALID_COMPONENT_TRIANGLES'],
    [[[{...valid(),indices:[0,1,99]}]],'INVALID_TRIANGLE_INDEX'],[[[{...valid(),positions:new Float32Array([NaN,0,0,1,0,0,0,1,0])}]],'NONFINITE_GEOMETRY']]){
    await assert.rejects(read(rows),{code});
  }
  await assert.rejects(read([[valid(),valid()]],{maxTriangles:1}),{code:'TRIANGLE_BUDGET'});
  await assert.rejects(read([[valid()]],{maxBytes:1}),{code:'GEOMETRY_BYTE_BUDGET'});
});

test('copying yields to cancellation and fixed geometry changes rather than returning partial triangles',async()=>{
  const identity=new Matrix4(),options={localIds:[7],geometryLocalIds:new Set([7]),yieldEveryTriangles:1};
  const model={object:{matrixWorld:identity},getItemsGeometry:async()=>[[part(7),part(7)]]},controller=new AbortController();let yields=0;
  await assert.rejects(api.readViewerSurfaceGeometry({...options,model,signal:controller.signal,yieldControl:async()=>{yields++;controller.abort();}}),{name:'AbortError'});
  assert.equal(yields,1);
  let current=true;
  await assert.rejects(api.readViewerSurfaceGeometry({...options,model,isCurrent:()=>current,yieldControl:async()=>{current=false;}}),{code:'GEOMETRY_CHANGED'});
  const relocated={object:{matrixWorld:new Matrix4()},getItemsGeometry:async()=>[[part(7)]]};
  await assert.rejects(api.readViewerSurfaceGeometry({...options,model:relocated,yieldControl:async()=>{relocated.object.matrixWorld.makeTranslation(1,0,0);}}),{code:'GEOMETRY_PLACEMENT_CHANGED'});
});

test('clearance uses the nearest of all semantic parts under one rotated scaled world placement',async()=>{
  const vertices=new Float32Array([0,0,0,1,0,0,1,1,0,0,1,0,0,0,1,1,0,1,1,1,1,0,1,1]);
  const faces=new Uint16Array([0,2,1,0,3,2,4,5,6,4,6,7,0,1,5,0,5,4,3,7,6,3,6,2,0,4,7,0,7,3,1,2,6,1,6,5]);
  const cubePart=(id,x)=>({localId:id,positions:vertices,indices:faces,transform:new Matrix4().makeTranslation(x,0,0)});
  const root=new Matrix4().makeTranslation(1000,-300,7).multiply(new Matrix4().makeRotationZ(.37)).multiply(new Matrix4().makeScale(2,2,2));
  const model={object:{matrixWorld:root},getItemsGeometry:async ids=>ids.map(id=>id===1?[cubePart(1,0),cubePart(1,10)]:[cubePart(2,13)])};
  const options={model,geometryLocalIds:new Set([1,2])},a=await api.readViewerSurfaceGeometry({...options,localIds:[1]}),b=await api.readViewerSurfaceGeometry({...options,localIds:[2]});
  const result=computeViewerClearance({a,b});assert.equal(result.status,'CLEAR');assert(Math.abs(result.distanceWorld-4)<1e-9);
  assert.equal(a.partCount,2);assert.equal(vertices.length,24);assert.equal(faces.length,36);
});

test('pending native reads can be cancelled, and only a copied surface can be consumed once for transfer',async()=>{
  const controller=new AbortController();let release;
  const model={object:{matrixWorld:new Matrix4()},getItemsGeometry:()=>new Promise(resolve=>{release=resolve;})};
  const promise=api.readViewerSurfaceGeometry({model,localIds:[7],geometryLocalIds:new Set([7]),signal:controller.signal});
  const rejected=assert.rejects(promise,{name:'AbortError'});controller.abort();await rejected;release([[part(7)]]);
  const raw=part(7),validModel={object:{matrixWorld:new Matrix4()},getItemsGeometry:async()=>[[raw]]};
  const copied=await api.readViewerSurfaceGeometry({model:validModel,localIds:[7],geometryLocalIds:new Set([7])});
  assert.throws(()=>api.takeViewerSurfaceForWorker({...copied}),{code:'SURFACE_NOT_OWNED_OR_ALREADY_CONSUMED'});
  const taken=api.takeViewerSurfaceForWorker(copied),received=structuredClone(taken.payload,{transfer:taken.transfer});
  assert.equal(copied.trianglePositions.length,0);assert.equal(received.trianglePositions.length,9);assert.equal(raw.positions.length,9);
  assert.throws(()=>api.takeViewerSurfaceForWorker(copied),{code:'SURFACE_NOT_OWNED_OR_ALREADY_CONSUMED'});
});

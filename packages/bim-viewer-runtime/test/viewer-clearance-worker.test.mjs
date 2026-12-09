import test from 'node:test';
import assert from 'node:assert/strict';
import {existsSync} from 'node:fs';
import {readViewerSurfaceGeometry,takeViewerSurfaceForWorker} from '../src/viewer-surface-geometry.mjs';
const url=new URL('../src/viewer-clearance-worker.mjs',import.meta.url);
const api=existsSync(url)?await import(url):{};
test('worker protocol rejects missing part coverage instead of returning a usable distance',()=>{
  assert.equal(typeof api.handleViewerClearanceWorkerMessage,'function');
  const incomplete={schemaVersion:'viewer-surface-geometry/1',complete:true,trianglePositions:new Float64Array([0,0,0,1,0,0,0,1,0]),triangleCount:1,partCount:1,partRanges:[]};
  const reply=api.handleViewerClearanceWorkerMessage({type:'COMPUTE',jobId:1,a:incomplete,b:incomplete});
  assert.equal(reply.type,'ERROR');assert.equal(reply.jobId,1);assert.equal(reply.code,'INCOMPLETE_SURFACE_METADATA');
});

test('worker rejects a missing first semantic part even when triangle range lengths add up',()=>{
  const partial={schemaVersion:'viewer-surface-geometry/1',complete:true,trianglePositions:new Float64Array([0,0,0,1,0,0,0,1,0]),triangleCount:1,partCount:1,
    partRanges:[{localId:1,partIndex:1,triangleStart:0,triangleCount:1}]};
  const reply=api.handleViewerClearanceWorkerMessage({type:'COMPUTE',jobId:9,a:partial,b:partial});
  assert.equal(reply.type,'ERROR');assert.equal(reply.code,'INCOMPLETE_SURFACE_METADATA');
});

test('a valid reader-owned payload roundtrips the worker protocol without promoting open surface distance to clearance',async()=>{
  const identity={elements:[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1]};
  const model={object:{matrixWorld:identity},getItemsGeometry:async ids=>ids.map(id=>[{localId:id,positions:new Float32Array([0,0,(id-1)*2,1,0,(id-1)*2,0,1,(id-1)*2]),indices:[0,1,2],transform:identity}])};
  const surfaces=[];
  for(const id of [1,2])surfaces.push(takeViewerSurfaceForWorker(await readViewerSurfaceGeometry({model,localIds:[id],geometryLocalIds:new Set([1,2])})).payload);
  const reply=api.handleViewerClearanceWorkerMessage({type:'COMPUTE',jobId:42,a:surfaces[0],b:surfaces[1]});
  assert.equal(reply.type,'RESULT');assert.equal(reply.jobId,42);assert.equal(reply.result.status,'UNRELIABLE');assert.equal(reply.result.distanceWorld,null);assert.equal(reply.result.diagnostics.surfaceDistanceWorld,2);
});

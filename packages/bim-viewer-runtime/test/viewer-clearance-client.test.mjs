import test from 'node:test';
import assert from 'node:assert/strict';
import {existsSync} from 'node:fs';
import {readViewerSurfaceGeometry} from '../src/viewer-surface-geometry.mjs';
const url=new URL('../src/viewer-clearance-client.mjs',import.meta.url);
const api=existsSync(url)?await import(url):{};
class WorkerFake {
  constructor(){this.listeners=new Map();this.terminated=0;}
  addEventListener(type,listener){this.listeners.set(type,listener);}
  removeEventListener(type,listener){if(this.listeners.get(type)===listener)this.listeners.delete(type);}
  postMessage(message,transfer){this.message=structuredClone(message,{transfer});}
  terminate(){this.terminated++;}
  emit(data){this.listeners.get('message')?.({data});}
}
async function surface(localId=1){
  const raw=new Float32Array([0,0,0,1,0,0,0,1,0]),identity={elements:[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1]};
  const model={object:{matrixWorld:identity},async getItemsGeometry(){return [[{localId,positions:raw,indices:[0,1,2],transform:identity}]];}};
  return {geometry:await readViewerSurfaceGeometry({model,localIds:[localId],geometryLocalIds:new Set([localId])}),raw};
}
test('a job transfers only reader-owned copies, resolves a matching result and terminates its worker',async()=>{
  assert.equal(typeof api.createViewerClearanceClient,'function');
  const a=await surface(),b=await surface(2),worker=new WorkerFake();
  const client=api.createViewerClearanceClient({createWorker:()=>worker,isCurrent:key=>key==='fixed-binding'});
  const promise=client.compute({a:a.geometry,b:b.geometry,binding:'fixed-binding'});
  assert.equal(a.raw.length,9);assert.equal(a.geometry.trianglePositions.length,0);
  assert.equal(worker.message.a.trianglePositions.length,9);
  worker.emit({type:'RESULT',jobId:worker.message.jobId,result:{status:'CLEAR',distanceWorld:2,points:[[0,0,0],[0,0,2]],diagnostics:{}}});
  assert.equal((await promise).distanceWorld,2);assert.equal(worker.terminated,1);assert.equal(client.getState().status,'IDLE');
  client.dispose();
});

test('cancellation hard-stops a worker and ignores its late response after a new job starts',async()=>{
  const workers=[],controller=new AbortController(),client=api.createViewerClearanceClient({createWorker:()=>{const worker=new WorkerFake();workers.push(worker);return worker;}});
  const first=client.compute({a:(await surface()).geometry,b:(await surface(2)).geometry,binding:'one',signal:controller.signal});
  const rejected=assert.rejects(first,{name:'AbortError',code:'CANCELLED'}),oldCallback=workers[0].listeners.get('message'),oldId=workers[0].message.jobId;
  controller.abort();await rejected;assert.equal(workers[0].terminated,1);
  const second=client.compute({a:(await surface()).geometry,b:(await surface(2)).geometry,binding:'two'});
  oldCallback({data:{type:'RESULT',jobId:oldId,result:{status:'CLEAR',distanceWorld:999,points:[[0,0,0],[0,0,999]],diagnostics:{}}}});
  assert.equal(client.getState().status,'RUNNING');assert.equal(workers[1].terminated,0);
  workers[1].emit({type:'RESULT',jobId:workers[1].message.jobId+99,result:{status:'CLEAR',distanceWorld:999,points:[[0,0,0],[0,0,999]],diagnostics:{}}});
  assert.equal(client.getState().status,'RUNNING');
  workers[1].emit({type:'RESULT',jobId:workers[1].message.jobId,result:{status:'UNRELIABLE',distanceWorld:null,points:null,diagnostics:{reason:'OPEN_OR_INVALID_SOLID'}}});
  assert.equal((await second).distanceWorld,null);assert.equal(workers[1].terminated,1);client.dispose();
});

test('a changed fixed binding or a malformed usable result is rejected and its worker released',async()=>{
  for(const stale of [true,false]){
    const worker=new WorkerFake();let current=true;
    const client=api.createViewerClearanceClient({createWorker:()=>worker,isCurrent:()=>current});
    const promise=client.compute({a:(await surface()).geometry,b:(await surface(2)).geometry,binding:'fixed'});
    const rejected=assert.rejects(promise,{code:stale?'GEOMETRY_CHANGED':'INVALID_CLEARANCE_RESULT'});
    if(stale)current=false;
    worker.emit({type:'RESULT',jobId:worker.message.jobId,result:{status:'CLEAR',distanceWorld:stale?2:null,points:[[0,0,0],[0,0,2]],diagnostics:{}}});
    await rejected;assert.equal(worker.terminated,1);assert.equal(client.getState().status,'IDLE');client.dispose();
  }
});

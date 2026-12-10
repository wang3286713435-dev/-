import test from 'node:test';
import assert from 'node:assert/strict';
import {createViewerGpuCacheBudget} from '../src/viewer-gpu-cache-budget.mjs';

class Event {listeners=new Set();add(fn){this.listeners.add(fn);}remove(fn){this.listeners.delete(fn);}trigger(value){for(const fn of this.listeners)fn(value);}}
class Models extends Map {onItemSet=new Event();onItemDeleted=new Event();set(k,v){super.set(k,v);this.onItemSet.trigger({key:k,value:v});return this;}delete(k){const had=super.delete(k);if(had)this.onItemDeleted.trigger(k);return had;}}

test('registered view requests get a native inactive-tile budget without changing camera, payload or unrelated RPCs',async()=>{
 const list=new Models(),calls=[],connection={fetch(...args){calls.push({owner:this,args});return Promise.resolve('native');}};
 const original=connection.fetch,cache=createViewerGpuCacheBudget({models:list,getBytesPerWorker:()=>32*1024*1024});
 list.set('A',{modelId:'A',threads:connection});const camera={},content=[new ArrayBuffer(4)],request={class:5,modelId:'A',seq:9,cameraFrustum:camera,view:{graphicThreshold:592488000,clippingPlanes:[]}};
 assert.equal(await connection.fetch(request,content),'native');const passed=calls[0].args[0];assert.equal(passed.view.graphicThreshold,33554432);
 assert.equal(request.view.graphicThreshold,592488000);assert.equal(passed.cameraFrustum,camera);assert.equal(passed.seq,9);assert.equal(calls[0].args[1],content);assert.equal(calls[0].owner,connection);
 const rpc={class:2,modelId:'A',method:'getItemsData'};await connection.fetch(rpc);assert.equal(calls[1].args[0],rpc);
 assert.equal(cache.getState().models,1);assert.equal(cache.getState().limitedRequests,1);cache.dispose();assert.equal(connection.fetch,original);
});

test('native GPU rebuilds rebind replacement connections and removed model requests remain untouched',async()=>{
 const list=new Models(),calls=[],old={fetch:r=>calls.push(r)},next={fetch:r=>calls.push(r)},original=old.fetch;
 list.set('A',{modelId:'A',threads:old});let bytes=33554432;
 const budget=createViewerGpuCacheBudget({models:list,getBytesPerWorker:()=>bytes});
 const request={class:5,modelId:'A',view:{graphicThreshold:592488000}};
 list.delete('A');await old.fetch(request);assert.equal(calls.at(-1),request);
 list.set('A',{modelId:'A',threads:next});await next.fetch(request);assert.equal(calls.at(-1).view.graphicThreshold,33554432);
 bytes=134217728;await next.fetch(request);assert.equal(calls.at(-1).view.graphicThreshold,134217728);
 budget.dispose();assert.equal(old.fetch,original);assert.equal(list.onItemSet.listeners.size,0);assert.equal(list.onItemDeleted.listeners.size,0);
});

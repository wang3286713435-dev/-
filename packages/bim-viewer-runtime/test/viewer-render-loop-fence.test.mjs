import test from 'node:test';
import assert from 'node:assert/strict';
import {ViewerRenderLoop} from '../src/viewer-render-loop.mjs';

test('coalesced animation warmup resolves only after the actual shared draw completes',async()=>{
 const callbacks=new Map(),events=[];let next=0;
 const loop=new ViewerRenderLoop({requestFrame:callback=>{callbacks.set(++next,callback);return next;},cancelFrame:id=>callbacks.delete(id),
  update:()=>false,render:()=>events.push('real-draw'),onError:error=>{throw error;}});
 let settled=0;
 const a=loop.afterNextRender().then(value=>{events.push('source-A-ready');settled++;return value;});
 const b=loop.afterNextRender().then(value=>{events.push('source-B-ready');settled++;return value;});
 await Promise.resolve();assert.equal(settled,0);assert.equal(callbacks.size,1);
 callbacks.values().next().value();assert.deepEqual(events,['real-draw']);
 assert.deepEqual(await Promise.all([a,b]),[true,true]);
 assert.deepEqual(events,['real-draw','source-A-ready','source-B-ready']);loop.dispose();
});

test('lost graphics suspend drawing until explicit restoration even when tile callbacks request frames',async()=>{
 const frames=new Map();let id=0,draws=0;
 const loop=new ViewerRenderLoop({requestFrame:fn=>{frames.set(++id,fn);return id;},cancelFrame:id=>frames.delete(id),update:()=>false,render:()=>draws++,onError:error=>{throw error;}});
 const pending=loop.afterNextRender();loop.suspend();assert.equal(await pending,false);
 assert.equal(frames.size,0);assert.equal(loop.request(),false);assert.equal(await loop.afterNextRender(),false);
 loop.restart();assert.equal(frames.size,0,'ordinary restart cannot bypass graphics suspension');
 loop.resume();assert.equal(frames.size,1);frames.values().next().value();assert.equal(draws,1);loop.dispose();
});

import test from 'node:test';
import assert from 'node:assert/strict';
import {createViewerGraphicsRecovery} from '../src/viewer-graphics-recovery.mjs';

test('native graphics restoration waits for the existing scene redraw without restarting a model session',async()=>{
 const canvas=new EventTarget(),events=[];let finish;
 const recovery=createViewerGraphicsRecovery({canvas,onLost:()=>events.push('pause'),onRestore:({isCurrent})=>new Promise(resolve=>{assert(isCurrent());events.push('draw-existing-scene');finish=resolve;})});
 const lost=new Event('webglcontextlost',{cancelable:true});canvas.dispatchEvent(lost);assert(lost.defaultPrevented);assert.equal(recovery.getState().status,'LOST');
 let ready=false;const wait=recovery.waitUntilReady().then(()=>{ready=true;});
 canvas.dispatchEvent(new Event('webglcontextrestored'));await Promise.resolve();assert.equal(recovery.getState().status,'RECOVERING');assert.equal(ready,false);
 finish(true);await wait;assert.equal(recovery.getState().status,'READY');assert.equal(recovery.getState().lossCount,1);assert.deepEqual(events,['pause','draw-existing-scene']);recovery.dispose();
});

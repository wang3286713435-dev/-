import test from 'node:test';
import assert from 'node:assert/strict';
import {createViewerFragments} from '../src/viewer-fragments-factory.mjs';
test('pinned SDK tile acknowledgements drain bounded local work without submitting another global view',async()=>{
 const frames=new Map(),timers=new Set();let key=0,renders=0;
 class SDK{
  constructor(){this.settings={maxUpdateRate:100};this.views=0;this.disposed=false;const updated=this.newUpdateEvent();
   this.pending=[];this.models={requests:{get arePending(){return sdk.pending.length>0;}},update:()=>{if(this.pending.length){this.pending.shift();updated();}}};this.updated=updated;}
  newUpdateEvent(){return()=>{const timer=setTimeout(()=>{this.update();},this.settings.maxUpdateRate+1);timers.add(timer);};}
  update(){this.views++;}
  async dispose(){this.disposed=true;for(const timer of timers)clearTimeout(timer);}
 }
 const sdk=createViewerFragments(SDK,'worker',{requestFrame:callback=>{frames.set(++key,callback);return key;},cancelFrame:id=>frames.delete(id),onLocalUpdate:()=>renders++});
 try{
  sdk.pending.push(1,2,3);sdk.updated();sdk.updated();assert.equal(frames.size,1);
  for(let i=0;i<4;i++){const batch=[...frames.values()];frames.clear();batch.forEach(callback=>callback());}
  assert.equal(sdk.pending.length,0);assert.equal(sdk.views,0);assert.equal(frames.size,0);assert(renders>0);
  sdk.updated();assert.equal(frames.size,1);await sdk.dispose();assert.equal(frames.size,0);
 }finally{await sdk.dispose();}
});

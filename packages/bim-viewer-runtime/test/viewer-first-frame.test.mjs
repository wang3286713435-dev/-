import test from 'node:test';
import assert from 'node:assert/strict';
import {waitForViewerFirstFrame} from '../src/viewer-first-frame.mjs';

test('first-frame readiness waits for every source and retries a context-interrupted draw',async()=>{
 const model={isBusy:true};let ready=false,draws=0,refreshes=0;
 const pending=waitForViewerFirstFrame({getModels:()=>[model],refresh:async()=>refreshes++,render:async()=>++draws>1,waitForGraphics:async()=>true}).then(()=>{ready=true;});
 await new Promise(resolve=>setTimeout(resolve,30));assert.equal(ready,false);assert.equal(draws,0);model.isBusy=false;
 await pending;assert.equal(ready,true);assert.equal(draws,2);assert(refreshes>=1);
});

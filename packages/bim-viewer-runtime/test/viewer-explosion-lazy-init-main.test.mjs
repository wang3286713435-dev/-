import test from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import {readFile} from 'node:fs/promises';
const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');

test('explosion publishes tool offsets during its explicit source preparation instead of requiring eager startup preparation',async()=>{
 const sourceModel={modelId:'source'},basis={getWorldOffsets:async()=>new Map([[11,[2,0,0]]])};
 const context=vm.createContext({viewerAbort:new AbortController(),model:sourceModel,federatedModel:null,toolWorldOffsets:new Map(),
  createInteractiveExplosionController:options=>options,setNativeExplosionBusy(){}});
 const start=source.indexOf('async function wrapInteractiveExplosion('),end=source.indexOf('\nfunction exactCategoryPattern(',start);
 vm.runInContext(source.slice(start,end)+'\nglobalThis.wrap=wrapInteractiveExplosion;',context);
 const options=await context.wrap(basis,sourceModel);assert.equal(context.toolWorldOffsets.size,0);
 const prepared=await options.sources();assert.equal(prepared.length,1);assert.equal(context.toolWorldOffsets.size,1);assert.deepEqual(context.toolWorldOffsets.get(11),[2,0,0]);
});

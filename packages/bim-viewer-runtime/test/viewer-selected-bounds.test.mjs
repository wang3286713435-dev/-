import test from 'node:test';
import assert from 'node:assert/strict';
import { readUnexplodedComponentBounds } from '../src/viewer-selected-bounds.mjs';

test('large-model focus asks only selected visible IDs and keeps the official SDK world box unchanged', async()=>{
 const calls=[];
 const model={object:{updateMatrixWorld:(force)=>calls.push(['matrix',force])},getMergedBox:async(ids)=>{calls.push(['bounds',...ids]);return {isEmpty:()=>false,min:{toArray:()=>[100,200,300]},max:{toArray:()=>[101,202,303]}};}};
 const result=await readUnexplodedComponentBounds({model,localIds:[11,12],hiddenLocalIds:new Set([12]),geometryLocalIds:new Set([11,12]),explosion:0,explosionTarget:0});
 assert.deepEqual(calls,[['matrix',true],['bounds',11]]);
 assert.deepEqual(result.bounds,{min:[100,200,300],max:[101,202,303]});
 assert.equal(result.source,'CONSERVATIVE_ITEM_BOX');
});

test('exploded views and over-budget semantic groups never read SDK boxes', async()=>{
 const model={object:{updateMatrixWorld:()=>assert.fail('must reject before model access')},getMergedBox:()=>assert.fail('must not read all boxes')};
 assert.equal(await readUnexplodedComponentBounds({model,localIds:[11],geometryLocalIds:new Set([11]),explosion:0.1,explosionTarget:0.1}),null);
 await assert.rejects(readUnexplodedComponentBounds({model,localIds:Array.from({length:257},(_,i)=>i+1),geometryLocalIds:new Set(),explosion:0,explosionTarget:0}),/有界定位/);
});

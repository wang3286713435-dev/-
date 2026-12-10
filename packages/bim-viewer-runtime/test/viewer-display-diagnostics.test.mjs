import test from 'node:test';
import assert from 'node:assert/strict';
import { readDisplayedMaterialSnapshot } from '../src/viewer-display-diagnostics.mjs';

test('bounded sample diagnostics reports only used visible draw material values and leaks no mutable SDK objects', async () => {
  const material={color:{getHexString:()=> '11aabb'},opacity:.72,transparent:true,uniforms:{opacity:{value:.498},lod:{value:2},map:{value:{secret:true}}}};
  const mesh={visible:true,geometry:{groups:[{start:0,count:6,materialIndex:0},{start:6,count:6,materialIndex:1}]},material:[material,{opacity:1}]};
  const model={modelId:'delta',parentModelId:'base',tiles:new Map([[7,mesh]]),getItemDrawChunks:async ids=>{assert.deepEqual(ids,[11]);return[{tileId:7,position:[0],size:[6]}]}};
  const result=await readDisplayedMaterialSnapshot({model,localIds:[11],geometryIds:new Set([11])});
  assert.equal(result.modelId,'delta');assert.equal(result.parentModelId,'base');
  assert.deepEqual(result.samples,[{localId:11,tileId:7,materialIndex:0,color:'#11AABB',opacity:.72,transparent:true,lodGeometry:false,uniforms:{opacity:.498,lod:2}}]);
  assert(Object.isFrozen(result.samples[0].uniforms));
  assert.throws(()=>{result.samples[0].opacity=1});
  assert.equal(material.opacity,.72);
});

test('diagnostics rejects unknown or unbounded IDs before querying the model', async () => {
  const model={getItemDrawChunks(){assert.fail('invalid diagnostics must not reach the SDK')}};
  for(const ids of [[11,11],[],[99],Array.from({length:9},(_,i)=>i+1)]) {
    await assert.rejects(readDisplayedMaterialSnapshot({model,localIds:ids,geometryIds:new Set([11])}),/有界/);
  }
});

test('unloaded draw tiles still report the bounded public SDK alpha override separately from rendered samples',async()=>{
 const model={tiles:new Map(),getItemDrawChunks:async()=>[],getHighlight:async ids=>{assert.deepEqual(ids,[11]);return[{opacity:.35,color:{privateObject:true}}];}};
 const result=await readDisplayedMaterialSnapshot({model,localIds:[11],geometryIds:new Set([11])});
 assert.deepEqual(result.samples,[]);assert.equal(result.items[0].assignedOpacity,.35);assert(!JSON.stringify(result).includes('privateObject'));
});

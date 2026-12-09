import test from 'node:test';
import assert from 'node:assert/strict';
import { compareSemanticCoverage, shardProperties, sha256 } from './mac-native-preview-core.mjs';

test('semantic comparison lists missing/extra without claiming independent tessellation', () => {
  const source = {products:[
    {expressId:16,globalId:'a',ifcClass:'IfcWall',semanticMeshCandidate:true,pickableCandidate:true,hasRepresentation:true},
    {expressId:17,globalId:'b',ifcClass:'IfcWall',semanticMeshCandidate:true,pickableCandidate:true,hasRepresentation:true},
    {expressId:18,globalId:'c',ifcClass:'IfcAnnotation',semanticMeshCandidate:false,pickableCandidate:false,hasRepresentation:true},
  ]};
  const result = compareSemanticCoverage(source,[{localId:16,sourceStableId:'a',ifcClass:'IfcWall'},{localId:18,sourceStableId:'c',ifcClass:'IfcAnnotation'}]);
  assert.deepEqual(result.missingCandidates.map(x=>x.expressId),[17]);
  assert.deepEqual(result.extraGeometry.map(x=>x.expressId),[18]);
  assert.equal(result.independentTessellationVerified,false);
  assert.equal(result.independentGeometryValidation,'NOT_COMPLETED');
  assert.equal(result.sourceRepresentationCoverage,'NOT_VERIFIED_BY_INDEPENDENT_TESSELLATION');
  assert.equal(Object.hasOwn(result,'complete'),false);
  assert.throws(()=>compareSemanticCoverage(source,[{localId:99,sourceStableId:'a',ifcClass:'IfcWall'}]),/identity/i);
});

test('property sharding preserves complete nested records and a scalar-only summary at any size', () => {
  const record={localId:16,sourceStableId:'a',attributes:{Name:'测试',Nested:{value:[1,2]},Empty:null},propertySets:[{localId:30,name:'P',attributes:{Name:'P'},properties:[{localId:31,name:'尺寸',value:1000,attributes:{NominalValue:1000}}]}]};
  const writes=new Map(),encode=x=>Buffer.from(JSON.stringify(x));
  const result=shardProperties({schemaVersion:'bim-lw-properties/1',records:[record]},[{localId:16,sourceStableId:'a',ifcClass:'IfcWall'}],encode,(p,b)=>writes.set(p,b));
  assert.deepEqual(JSON.parse(writes.get('properties/component-16.json')).record,record);
  assert.deepEqual(result.summary.records[0].attributes,{Name:'测试',Empty:null});
  assert.equal(result.summary.complete,false);
  assert.equal(result.shards.length,1);
  assert.equal(result.originalPropertiesJsonBytes,encode({schemaVersion:'bim-lw-properties/1',records:[record]}).byteLength);
  assert.throws(()=>shardProperties({records:[{...record,sourceStableId:'b'}]},[{localId:16,sourceStableId:'a'}],encode,()=>{}),/identity/);
});

test('original property digest streams canonical records instead of serializing the entire collection', () => {
  const properties={schemaVersion:'bim-lw-properties/1',records:[1,2].map(localId=>({localId,sourceStableId:String(localId),attributes:{value:'x]"',n:1e-7},propertySets:[]}))};
  // Recursive canonical serializer matching the pinned jsonBytes contract.
  const sort=x=>Array.isArray(x)?x.map(sort):x&&typeof x==='object'?Object.fromEntries(Object.keys(x).sort().map(k=>[k,sort(x[k])])):x;
  const encode=x=>Buffer.from(JSON.stringify(sort(x),null,2)+'\n');
  let largestCollection=0;
  const bounded=x=>{if(Array.isArray(x.records)){largestCollection=Math.max(largestCollection,x.records.length);assert.ok(x.records.length<=1,'whole properties collection must never be encoded');}return encode(x);};
  const result=shardProperties(properties,properties.records.map(x=>({...x,ifcClass:'IfcWall'})),bounded,()=>{});
  assert.equal(largestCollection,1);
  assert.equal(result.originalPropertiesJsonBytes,encode(properties).byteLength);
  assert.equal(result.originalPropertiesJsonSha256,sha256(encode(properties)));
});

test('streaming accepts the pinned jsonBytes Uint8Array return type', () => {
  const properties={schemaVersion:'bim-lw-properties/1',records:[{localId:16,sourceStableId:'a',attributes:{Name:'探针'},propertySets:[]}]};
  const encode=x=>new TextEncoder().encode(JSON.stringify(x));
  const result=shardProperties(properties,[{localId:16,sourceStableId:'a',ifcClass:'IfcWall'}],encode,()=>{});
  assert.equal(result.originalPropertiesJsonSha256,sha256(encode(properties)));
  assert.equal(result.originalPropertiesJsonBytes,encode(properties).byteLength);
});

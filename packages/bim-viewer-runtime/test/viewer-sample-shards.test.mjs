import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { createViewerComponentData } from '../src/viewer-component-data.mjs';
import { readSampleComponentRecords, applySampleSummary, readSamplePropertySummary } from '../src/viewer-sample-properties.mjs';
import { readSampleRequest } from '../src/viewer-sample-source.mjs';
const hash = (bytes) => createHash('sha256').update(bytes).digest('hex');
const encode = (value) => new TextEncoder().encode(JSON.stringify(value));
export function fixture() {
  const record = { localId: 11, sourceStableId: 'stable-A', attributes: {Name:'供水管'}, propertySets:[{localId:21,name:'尺寸',attributes:{},properties:[{localId:22,name:'Length',value:3.4,attributes:{}}]}] };
  const bytes = encode({schemaVersion:'bim-lw-local-component-properties/1',record});
  const summary = encode({schemaVersion:'bim-lw-properties/1',contentScope:'SUMMARY_ONLY',complete:false,records:[{localId:11,sourceStableId:'stable-A',ifcType:'IfcPipeSegment',attributes:{Name:'供水管'},propertySets:[]}]});
  const artifacts = [['FRAGMENTS_MODEL','model.frag'],['COMPONENT_INDEX','component-index.json'],['RELATIONS','relations.json'],['MODEL_METADATA','model-metadata.json']].map(([slot,path])=>({slot,path,sizeBytes:10,checksum:'a'.repeat(64)}));
  artifacts.push({slot:'LOCAL_PROPERTIES_SUMMARY',path:'properties.json',sizeBytes:summary.byteLength,checksum:hash(summary)});
  const descriptor={localId:11,sourceStableId:'stable-A',path:'properties/component-11.json',checksum:hash(bytes),sizeBytes:bytes.byteLength};
  const manifest={manifestSchemaVersion:'bim-lw-local-preview-artifact-set/1',profile:'MAC_PREVIEW_SHARDED',publicationState:'LOCAL_PREVIEW_ONLY',readyForBimView:false,standardCandidateCompliant:false,source:{checksum:'b'.repeat(64),sizeBytes:100},artifacts,localPreview:{properties:{layout:'PER_COMPONENT',summary:{path:'properties.json',checksum:hash(summary),sizeBytes:summary.byteLength},originalPropertiesJsonBytes:200_000_000,standardPropertiesBudgetBytes:134217728,shardSchemaVersion:'bim-lw-local-component-properties/1',recordCount:1,maxShardSizeBytes:bytes.byteLength,totalShardBytes:bytes.byteLength,shards:[descriptor]}}};
  return {manifest,record,bytes,summary,descriptor};
}
test('explicit local sharded profile remains visibly outside the standard candidate contract', async()=>{
 const {manifest}=fixture();
 const request=await readSampleRequest(async()=>Response.json(manifest));
 assert.equal(request.localPreviewProperties.layout,'PER_COMPONENT');
 assert.equal(request.profile,'MAC_PREVIEW_SHARDED');
 assert.equal(request.standardCandidateCompliant,false);
});

test('a missing numeric property shard fails without using the summary as a detail fallback', async()=>{
 const {manifest}=fixture();
 const request=await readSampleRequest(async()=>Response.json(manifest));
 const paths=[];
 await assert.rejects(readSampleComponentRecords(request,{stableId:'stable-A',localIds:[11]},{fetchArtifact:async(path)=>{paths.push(path);return new Response(null,{status:404});}}),/分片/);
 assert.deepEqual(paths,['/assets/properties/component-11.json']);
});

test('summary failures keep a bounded machine-readable reason and original cause without exposing a signed URL',async()=>{
 const {manifest}=fixture(),request=await readSampleRequest(async()=>Response.json(manifest));
 const error=await readSamplePropertySummary(request,{fetchArtifact:async()=>new Response(null,{status:403})}).catch(error=>error);
 assert.equal(error.code,'SAMPLE_PROPERTY_READ_FAILED');assert.equal(error.reasonCode,'INSPECTION_FETCH_FAILED');
 assert.equal(error.cause.status,403);assert(!error.message.includes('http'));
});

test('a hash-valid shard belonging to another stable identity is rejected', async()=>{
 const {manifest,record}=fixture();
 const wrong=encode({schemaVersion:'bim-lw-local-component-properties/1',record:{...record,sourceStableId:'stable-B'}});
 const layout=manifest.localPreview.properties;
 layout.shards[0].checksum=hash(wrong);layout.shards[0].sizeBytes=wrong.byteLength;
 layout.totalShardBytes=wrong.byteLength;layout.maxShardSizeBytes=wrong.byteLength;
 const request=await readSampleRequest(async()=>Response.json(manifest));
 await assert.rejects(readSampleComponentRecords(request,{stableId:'stable-A',localIds:[11]},{fetchArtifact:async()=>new Response(wrong)}),/不一致/);
});

test('an unplaced component remains searchable by its validated scalar summary name', async()=>{
 const {manifest,summary}=fixture();
 const request=await readSampleRequest(async()=>Response.json(manifest));
 const parsed=await readSamplePropertySummary(request,{fetchArtifact:async()=>new Response(summary)});
 const sources=applySampleSummary({componentIndex:{schemaVersion:'bim-lw-component-index/1',sourceSystem:'IFC_GLOBAL_ID',components:[{localId:11,sourceStableId:'stable-A',ifcClass:'IfcPipeSegment'}]},relations:{schemaVersion:'bim-lw-relations/1',spatialTree:[]},errors:[]},parsed);
 const data=createViewerComponentData({...sources,geometryLocalIds:new Set([11])});
 assert.equal(data.getComponent('stable-A').name,'供水管');
 assert.equal(data.search('供水').total,1);
});

test('complete records are read on an insecure origin without WebCrypto and corrupted bytes are refused', async()=>{
 const {manifest,bytes,record}=fixture();
 const request=await readSampleRequest(async()=>Response.json(manifest));
 const cryptoDescriptor=Object.getOwnPropertyDescriptor(globalThis,'crypto');
 Object.defineProperty(globalThis,'crypto',{configurable:true,value:undefined});
 try {
   const result=await readSampleComponentRecords(request,{stableId:'stable-A',localIds:[11]},{fetchArtifact:async()=>new Response(bytes)});
   assert.deepEqual(JSON.parse(new TextDecoder().decode(result.buffer)).records,[record]);
   const corrupt=bytes.slice();corrupt[corrupt.length-2]^=1;
   await assert.rejects(readSampleComponentRecords(request,{stableId:'stable-A',localIds:[11]},{fetchArtifact:async()=>new Response(corrupt)}),/校验失败/);
 } finally { if(cryptoDescriptor)Object.defineProperty(globalThis,'crypto',cryptoDescriptor);else delete globalThis.crypto; }
});

test('cancelled shard reads settle as AbortError and never substitute another component', async()=>{
 const {manifest,bytes}=fixture();
 const request=await readSampleRequest(async()=>Response.json(manifest));
 const controller=new AbortController();
 const result=readSampleComponentRecords(request,{stableId:'stable-A',localIds:[11]},{signal:controller.signal,fetchArtifact:async()=>{controller.abort();return new Response(bytes);}});
 await assert.rejects(result,{name:'AbortError'});
 await assert.rejects(readSampleComponentRecords(request,{stableId:'stable-A',localIds:[12]},{fetchArtifact:async()=>assert.fail('unknown localId must not fetch')}),/不一致/);
});

test('standard candidate flags cannot be forged on the explicit sharded profile', async()=>{
 for(const key of ['readyForBimView','standardCandidateCompliant']){
   const {manifest}=fixture();manifest[key]=true;
   await assert.rejects(readSampleRequest(async()=>Response.json(manifest)),/状态无效/);
 }
 const {manifest}=fixture();manifest.localPreview.properties.shards[0].path='properties/../model.frag';
 await assert.rejects(readSampleRequest(async()=>Response.json(manifest)),/分片描述无效/);
});

test('native feature-preview shards support small inputs without claiming independent geometry validation',async()=>{
 const {manifest}=fixture();manifest.profile='MAC_NATIVE_PREVIEW';manifest.localPreview.properties.originalPropertiesJsonBytes=1000;
 manifest.localPreview.independentGeometryValidation='NOT_COMPLETED';manifest.localPreview.validationProfile='SEMANTIC_REPRESENTATION_COVERAGE';
 const request=await readSampleRequest(async()=>Response.json(manifest));
 assert.equal(request.profile,'MAC_NATIVE_PREVIEW');assert.equal(request.independentGeometryValidation,'NOT_COMPLETED');assert.equal(request.standardCandidateCompliant,false);
 delete manifest.localPreview.independentGeometryValidation;
 await assert.rejects(readSampleRequest(async()=>Response.json(manifest)),/验证状态/);
});

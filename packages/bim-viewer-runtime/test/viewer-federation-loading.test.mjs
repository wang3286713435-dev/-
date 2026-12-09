import test from 'node:test';
import assert from 'node:assert/strict';
import {Box3,Group,Matrix4,Vector3} from 'three';
import {createHash} from 'node:crypto';
import {loadFederationMember,validateFederationCoordinates} from '../src/viewer-federation-loading.mjs';
import {createFederatedModel} from '../src/viewer-federation-model.mjs';
import * as federationLoading from '../src/viewer-federation-loading.mjs';

test('a system data retry validates against loaded component and geometry IDs without changing that model', async () => {
 const snapshotChecksum='a'.repeat(64),baseArtifactManifestSha256='b'.repeat(64),componentIndexSha256='c'.repeat(64);
 const membership={schemaVersion:'bim-lw-ifc-system-membership/1',sourceSha256:snapshotChecksum,sourceSizeBytes:40,
  sourceIfcSchema:'IFC4',baseArtifactManifestSha256,componentIndexSha256,
  systems:[{systemId:3,systemGlobalId:'0'+'a'.repeat(21),systemName:'Fixture System',memberLocalIds:[7]}]};
 const classification={classificationVersion:'fixture'};
 const loaded={request:{surface:'sample',fragmentSizeBytes:4,allowedActions:['VIEW_MODEL','VIEW_COMPONENT_LIST'],
  snapshotChecksum,sourceSizeBytes:40,sourceIfcSchema:'IFC4',baseArtifactManifestSha256,componentIndexSha256},
  componentIndex:{schemaVersion:'bim-lw-component-index/1',sourceSystem:'IFC_GLOBAL_ID',components:[{localId:7},{localId:8}]},
  geometryIds:[7],engineeringClassification:classification,systemMembershipError:{action:'retry'},
  retrySystemMembership:async()=>membership};
 const recovered=await federationLoading.retryFederationSystemMembership({member:loaded});
 assert.equal(recovered.systemMembershipError,null);
 assert.equal(recovered.engineeringClassification.classificationVersion,'fixture');
 assert.equal(recovered.engineeringClassification.systemMembership.systemsById.get(3).instanceCount,1);
 assert.equal(loaded.engineeringClassification,classification);
 membership.systems[0].memberLocalIds=[8];
 const invalid=await federationLoading.retryFederationSystemMembership({member:loaded});
 assert.equal(invalid.systemMembershipError.kind,'integrity');
 assert.equal(invalid.engineeringClassification,classification);
});

const member=(key,coordinates,placement,linear=new Matrix4())=>({key,coordinates,placement,coordinationMatrix:linear.clone().setPosition(...coordinates).toArray(),unitBinding:{status:'BOUND',unit:{symbol:'m',metersPerUnit:1}}});
test('different per-file temporary origins recover their relative position in one shared reference frame',()=>{
 const a=member('A',[100,0,0],[0,0,0]),b=member('B',[-30,0,0],[130,0,0]);
 const result=validateFederationCoordinates({members:[a,b],baseCoordinates:[100,0,0]});
 assert.equal(result.status,'COORDINATED');assert.deepEqual(result.members[1].placement,[130,0,0]);
 assert.deepEqual(b.placement,[130,0,0]);
 assert.throws(()=>validateFederationCoordinates({members:[a,{...b,placement:[0,0,0]}],baseCoordinates:[100,0,0]}),/恢复不一致/);
 assert.throws(()=>validateFederationCoordinates({members:[a,member('rotated',[-30,0,0],[130,0,0],new Matrix4().makeRotationZ(.5))],baseCoordinates:[100,0,0]}),/旋转不一致/);
});
test('SDK coordinate records carry position and two basis vectors, not just a position tuple',()=>{
 const a=member('A',[1,-3,-.5],[0,0,0]),b=member('B',[-18,-2,-.5],[19,-1,0]);
 a.coordinates.push(1,0,0,0,1,0);b.coordinates.push(1,0,0,0,1,0);
 const baseCoordinates=new Float64Array(a.coordinates);
 const result=validateFederationCoordinates({members:[a,b],baseCoordinates});
 assert.equal(result.status,'COORDINATED');assert.deepEqual(result.baseCoordinates,[1,-3,-.5]);
 assert.deepEqual(result.members[1].coordinates,b.coordinates,'full source basis evidence is retained');
 assert.throws(()=>validateFederationCoordinates({members:[a,{...b,coordinates:[1,2,3,4,5,6]}],baseCoordinates}),/坐标/);
 assert.throws(()=>validateFederationCoordinates({members:[a,{...b,coordinates:[1,2,3,0,0,0,0,1,0]}],baseCoordinates}),/坐标/);
});

test('a source without an optional unit digest still requires a bounded geometry stream',async()=>{
 for(const body of [null,{cancel(){this.cancelled=true;}}]){
  let fallbackCalled=false,loadCalled=false;
  const response={ok:true,headers:new Headers(),body,arrayBuffer(){fallbackCalled=true;return Promise.resolve(new ArrayBuffer(32));}};
  const member={key:'unbound-unit',request:{fragment:'/fragment',fragmentSizeBytes:4,allowedActions:['VIEW_MODEL']},fetchArtifact:async()=>response};
  const fragments={models:{list:new Map()},async load(){loadCalled=true;throw Error('Unbounded bytes reached SDK');}};
  await assert.rejects(loadFederationMember({member,fragments,modelId:'bounded-source'}),{code:'GEOMETRY_STREAM_UNAVAILABLE'});
  assert.equal(fallbackCalled,false);assert.equal(loadCalled,false);
  if(body)assert.equal(body.cancelled,true);
 }
});

const deferred=()=>{let resolve;const promise=new Promise(done=>{resolve=done;});return {promise,resolve};};
const flush=async()=>{for(let index=0;index<40;index++)await Promise.resolve();};
function loadingFixture({delayedPaths=[]}={}){
 const pending=new Map(delayedPaths.map(path=>[path,deferred()])),requests=[];
 const files=new Map([['/fragment',new Uint8Array([1,2,3,4])],['/index','{"components":[]}'],['/relations','{"spatialTree":[]}'],['/metadata','{}']]);
 const source={key:'slow-source',request:{fragment:'/fragment',fragmentSizeBytes:4,componentIndex:'/index',relations:'/relations',metadata:'/metadata',metadataSizeBytes:2,
  allowedActions:['VIEW_MODEL','VIEW_COMPONENT_LIST']},fetchArtifact:async(path,options)=>{
   requests.push({path,options});if(pending.has(path))await pending.get(path).promise;
   options.signal?.throwIfAborted();return new Response(files.get(path));
  }};
 let loaded=0;
 const rawModel={object:{position:{toArray:()=>[0,0,0]},updateWorldMatrix(){}},getItemsIdsWithGeometry:async()=>[1],getCoordinates:async()=>[0,0,0],getCoordinationMatrix:async()=>new Matrix4()};
 const fragments={models:{list:new Map()},async load(){loaded++;return rawModel;}};
 return {source,fragments,pending,requests,files,get loaded(){return loaded;}};
}

test('source-bound building translation changes only the sample model placement after SDK consumption',async()=>{
 const fixture=loadingFixture(),sha=value=>createHash('sha256').update(value).digest('hex'),digest=sha(fixture.files.get('/fragment'));
 Object.assign(fixture.source.request,{surface:'sample',snapshotChecksum:'b'.repeat(64),fragmentSha256:digest,componentIndexSha256:sha(fixture.files.get('/index')),relationsSha256:sha(fixture.files.get('/relations'))});
 fixture.source.geometryUnit={evidence:'CONVERTER_GEOMETRY_FRAME',symbol:'m',metersPerUnit:1,fragmentSha256:digest};
 const matrix=(x,y)=>[1,0,0,x,0,1,0,y,0,0,1,0,0,0,0,1],building=(x,y)=>({globalId:'0'+'A'.repeat(21),matrixMeters:matrix(x,y)});
 fixture.source.sourceFrame={schemaVersion:'viewer-building-frame/1',evidence:'SOURCE_IFC_BUILDING_PLACEMENT',axisConvention:'IFC_Z_UP_TO_VIEWER_Y_UP',sourceSha256:'b'.repeat(64),fragmentSha256:digest,referenceSourceSha256:'a'.repeat(64),auditSha256:'d'.repeat(64),sourceBuilding:building(0,0),referenceBuilding:building(10,20)};
 const original=fixture.fragments.load;fixture.fragments.load=async(...args)=>{const m=await original(...args);m.object.position={x:0,y:0,z:0,toArray(){return [this.x,this.y,this.z];}};return m;};
 const result=await loadFederationMember({member:fixture.source,fragments:fixture.fragments,modelId:'building-frame'});
 assert.deepEqual(result.placement,[10,0,-20]);assert.deepEqual(result.coordinates,[0,0,0]);
 const validated=validateFederationCoordinates({members:[result],baseCoordinates:[0,0,0]});assert.deepEqual(validated.members[0].buildingFrameTranslation,[10,0,-20]);
});


test('a consumed federation member retains SDK geometry order without an identical worker reread',async()=>{
 const fixture=loadingFixture(),sdkIds=[9,5];let reads=0;
 const model={
  object:new Group(),box:new Box3(new Vector3(0,0,0),new Vector3(1,1,1)),
  async getItemsIdsWithGeometry(){reads++;return sdkIds;},
  async getCoordinates(){return [0,0,0];},
  async getCoordinationMatrix(){return new Matrix4();},
 };
 fixture.fragments.load=async()=>model;
 const loaded=await loadFederationMember({member:fixture.source,fragments:fixture.fragments,modelId:'coverage-base'});
 const aggregate=await createFederatedModel({members:[loaded]});
 try{
  assert.equal(reads,1,'the loaded SDK model has already supplied its geometry IDs');
  assert.deepEqual(await aggregate.getItemsIdsWithGeometry(),[1,2]);
  assert.equal(aggregate.toRuntimeId(loaded.key,9),1);
  assert.equal(aggregate.toRuntimeId(loaded.key,5),2);
  assert(Object.isFrozen(loaded.geometryIds));
 }finally{aggregate.dispose();}

 // A caller-created member or previously consumed result must query live geometry.
 sdkIds.splice(0,2,7,2);
 for(const external of [{...loaded,geometryIds:[99]},loaded]){
  const second=await createFederatedModel({members:[external]});
  try{
   assert.equal(second.toRuntimeId(external.key,7),1);
   assert.equal(second.toRuntimeId(external.key,2),2);
   assert.throws(()=>second.toRuntimeId(external.key,99),/Unknown federation source ID/);
  }finally{second.dispose();}
 }
 assert.equal(reads,3);
 assert.deepEqual(loaded.geometryIds,[9,5],'a subsequent SDK read cannot modify the admitted snapshot');

 // Even an unconsumed genuine load result cannot authorize a different model.
 const pending=await loadFederationMember({member:fixture.source,fragments:fixture.fragments,modelId:'coverage-fresh'});
 let replacementReads=0;
 pending.model={...model,object:new Group(),async getItemsIdsWithGeometry(){replacementReads++;return [12];}};
 const replacement=await createFederatedModel({members:[pending]});
 try{
  assert.equal(replacementReads,1);
  assert.equal(replacement.toRuntimeId(pending.key,12),1);
 }finally{replacement.dispose();}
});

test('preparing a source validates its bytes and directories without touching SDK, then consumes once without refetch',async()=>{
 const fixture=loadingFixture();
 assert.equal(typeof federationLoading.prepareFederationMember,'function');
 const prepared=await federationLoading.prepareFederationMember({member:fixture.source});
 assert.equal(fixture.loaded,0);assert.equal(prepared.sourceBytes.byteLength,4);assert.deepEqual(prepared.metadata,{});
 assert.deepEqual(fixture.requests.map(r=>r.path).sort(),['/fragment','/index','/metadata','/relations']);
 const loaded=await loadFederationMember({member:fixture.source,fragments:fixture.fragments,modelId:'prepared-source',prepared});
 assert.equal(fixture.requests.length,4);assert.equal(fixture.loaded,1);assert.equal(loaded.sourceBytes,prepared.sourceBytes);
 assert.deepEqual(loaded.geometryIds,[1]);
});

test('prepared bytes cannot be reused for another source or a replacement request',async()=>{
 const fixture=loadingFixture(),prepared=await federationLoading.prepareFederationMember({member:fixture.source});
 await assert.rejects(loadFederationMember({member:{...fixture.source,key:'other'},fragments:fixture.fragments,modelId:'wrong-source',prepared}),/来源不一致/);
 fixture.source.request={...fixture.source.request,revisionId:'replacement'};
 await assert.rejects(loadFederationMember({member:fixture.source,fragments:fixture.fragments,modelId:'wrong-revision',prepared}),/来源不一致/);
 assert.equal(fixture.loaded,0);
});

test('initial federation tree reads retain their bounded request past the single-model 15-second deadline',async t=>{
 t.mock.timers.enable({apis:['setTimeout']});
 const fixture=loadingFixture({delayedPaths:['/index','/relations']});let state='pending';
 const loading=loadFederationMember({member:fixture.source,fragments:fixture.fragments,modelId:'slow-source'})
  .then(value=>{state='resolved';return value;},error=>{state='rejected';throw error;});
 const observed=loading.catch(error=>error);
 await flush();t.mock.timers.tick(15_001);await flush();
 assert.equal(state,'pending','federation must use its explicit 120s initial transport deadline');
 assert(fixture.requests.filter(item=>['/index','/relations'].includes(item.path)).every(item=>!item.options.signal.aborted));
 for(const task of fixture.pending.values())task.resolve();
 const result=await observed;assert.equal(result.modelId,undefined);assert.equal(result.key,'slow-source');assert.equal(fixture.loaded,1);
});

test('initial federation metadata has the same finite 120-second deadline without changing byte validation',async t=>{
 t.mock.timers.enable({apis:['setTimeout']});
 const fixture=loadingFixture({delayedPaths:['/metadata']});let state='pending';
 const observed=loadFederationMember({member:fixture.source,fragments:fixture.fragments,modelId:'metadata-source'})
  .then(value=>{state='resolved';return value;},error=>{state='rejected';return error;});
 await flush();t.mock.timers.tick(30_001);await flush();
 assert.equal(state,'pending','federation metadata must not inherit the short inspection 30s default');
 t.mock.timers.tick(90_000);const error=await observed;
 assert.equal(error.message,'INSPECTION_READ_TIMEOUT');assert.equal(fixture.loaded,0);
 assert(fixture.requests.find(item=>item.path==='/metadata').options.signal.aborted);
 fixture.pending.get('/metadata').resolve();await flush();
});

test('initial federation scalar summaries use 120 seconds while retaining checksum and content validation',async t=>{
 t.mock.timers.enable({apis:['setTimeout']});
 const fixture=loadingFixture({delayedPaths:['/assets/properties.json']});
 const summary=JSON.stringify({schemaVersion:'bim-lw-properties/1',contentScope:'SUMMARY_ONLY',complete:false,records:[
  {localId:1,sourceStableId:'pipe',ifcType:'IfcPipeSegment',attributes:{Name:'真实名称'},propertySets:[]}]});
 fixture.files.set('/assets/properties.json',summary);fixture.files.set('/index',JSON.stringify({components:[{localId:1,sourceStableId:'pipe',ifcClass:'IfcPipeSegment'}]}));
 fixture.source.request.localPreviewProperties={summary:{sizeBytes:Buffer.byteLength(summary),checksum:createHash('sha256').update(summary).digest('hex')},
  recordCount:1,shards:[{localId:1,sourceStableId:'pipe'}]};let state='pending';
 const observed=loadFederationMember({member:fixture.source,fragments:fixture.fragments,modelId:'summary-source'})
  .then(value=>{state='resolved';return value;},error=>{state='rejected';return error;});
 await flush();t.mock.timers.tick(30_001);await flush();
 assert.equal(state,'pending','federation summary must explicitly opt into the finite 120s transport deadline');
 fixture.pending.get('/assets/properties.json').resolve();
 const result=await observed;assert.equal(result.componentIndex.components[0].name,'真实名称');assert.equal(fixture.loaded,1);
});

test('the 120-second federation tree deadline rejects with exact source codes and never reaches the SDK',async t=>{
 t.mock.timers.enable({apis:['setTimeout']});
 const fixture=loadingFixture({delayedPaths:['/index','/relations']});
 const observed=loadFederationMember({member:fixture.source,fragments:fixture.fragments,modelId:'deadline-source'}).catch(error=>error);
 await flush();t.mock.timers.tick(120_000);const error=await observed;
 assert.equal(error.code,'FEDERATION_TREE_READ_FAILED');
 assert.deepEqual(error.treeSourceErrors,['COMPONENT_INDEX_TIMEOUT','RELATIONS_TIMEOUT']);
 assert.match(error.message,/COMPONENT_INDEX_TIMEOUT/);assert.match(error.message,/RELATIONS_TIMEOUT/);assert.equal(fixture.loaded,0);
 assert(fixture.requests.every(item=>item.options.signal.aborted));
 for(const task of fixture.pending.values())task.resolve();await flush();
});

test('caller abort cancels pending initial federation reads before the extended deadline and never loads SDK geometry',async()=>{
 const fixture=loadingFixture(),controller=new AbortController(),baseFetch=fixture.source.fetchArtifact,waiting=[];let abortedModel=null;
 fixture.fragments.abort=async modelId=>{abortedModel=modelId;};
 fixture.source.fetchArtifact=(path,options)=>['/index','/relations'].includes(path)?new Promise((_,reject)=>{
  waiting.push(options.signal);options.signal.addEventListener('abort',()=>reject(options.signal.reason),{once:true});
 }):baseFetch(path,options);
 const observed=loadFederationMember({member:fixture.source,fragments:fixture.fragments,modelId:'cancelled-source',signal:controller.signal}).catch(error=>error);
 await flush();controller.abort();const error=await observed;
 assert.equal(error.name,'AbortError');assert(waiting.every(signal=>signal.aborted));assert.equal(abortedModel,'cancelled-source');assert.equal(fixture.loaded,0);
});

test('the longer initial transport deadline cannot bypass source tree checksums or metadata byte limits',async()=>{
 const fixture=loadingFixture();fixture.source.request.surface='sample';
 fixture.source.request.componentIndexSha256='a'.repeat(64);
 fixture.source.request.relationsSha256=createHash('sha256').update(fixture.files.get('/relations')).digest('hex');
 const error=await loadFederationMember({member:fixture.source,fragments:fixture.fragments,modelId:'corrupt-source'}).catch(value=>value);
 assert.equal(error.code,'FEDERATION_TREE_READ_FAILED');assert.deepEqual(error.treeSourceErrors,['COMPONENT_INDEX_CHECKSUM_MISMATCH']);assert.equal(fixture.loaded,0);
 const oversized=loadingFixture();oversized.source.request.metadataSizeBytes=2_097_153;
 await assert.rejects(loadFederationMember({member:oversized.source,fragments:oversized.fragments,modelId:'oversized-metadata'}),/INSPECTION_SIZE_INVALID/);
 assert.equal(oversized.loaded,0);
});

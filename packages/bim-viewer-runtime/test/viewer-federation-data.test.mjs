import test from 'node:test';
import assert from 'node:assert/strict';
import { createFederatedComponentData, projectFederatedDetail } from '../src/viewer-federation-data.mjs';

const index = components => ({schemaVersion:'bim-lw-component-index/1',sourceSystem:'IFC_GLOBAL_ID',components});
const member = (key, overrides={}) => ({key,name:key==='A'?'建筑':'结构',discipline:key,fileName:`${key}.ifc`,
  request:{revisionId:`revision-${key}`,allowedActions:['VIEW_MODEL','VIEW_COMPONENT_LIST','VIEW_COMPONENT_PROPERTIES']},
  componentIndex:index([{localId:16,sourceStableId:'same-guid',ifcClass:'IfcWall',name:`${key}墙`}]),
  relations:{schemaVersion:'bim-lw-relations/1',spatialTree:[],relations:[]},
  metadata:{schemaVersion:'bim-lw-model-metadata/1',ifcSchema:'IFC4',lengthUnit:'MILLI_METRE'},geometryIds:[16],...overrides});
const model = {toRuntimeId:(key,id)=>id===16?key==='A'?101:201:undefined,
  resolveId:id=>id===101?{modelKey:'A',sourceLocalId:16}:id===201?{modelKey:'S',sourceLocalId:16}:null};

test('equal source GUID and local IDs remain independent with honest source identities',()=>{
  const members=[member('A'),member('S')],before=JSON.stringify(members);
  const data=createFederatedComponentData({members,model});
  const a=data.resolveLocalId(101),s=data.resolveLocalId(201);
  assert.notEqual(a.stableId,s.stableId);assert.deepEqual(a.localIds,[101]);assert.deepEqual(s.localIds,[201]);
  assert.equal(a.source.sourceStableId,'same-guid');assert.deepEqual(a.source.localIds,[16]);assert.equal(a.source.modelName,'建筑');
  assert.equal(a.identifiers.sourceStableId,'same-guid');assert.deepEqual(a.identifiers.geometryLocalIds,[16]);assert.deepEqual(a.identifiers.runtimeLocalIds,[101]);
  assert.equal(data.getSourceComponent(a.stableId).component.stableId,'same-guid');
  assert.equal(data.getSourceComponent(a.stableId).request,members[0].request);
  assert.equal(data.getSourceComponent(s.stableId).metadata,members[1].metadata);
  assert.deepEqual(data.semanticIndex.stableIdToLocalIds.get(a.stableId),[101]);
  assert.equal(data.semanticIndex.localIdToStableId.get(201),s.stableId);
  assert.equal(JSON.stringify(members),before);assert(Object.isFrozen(a.source));
});

test('the default tree has professional model roots and scoped category, type and leaf paths',()=>{
  const data=createFederatedComponentData({members:[member('A'),member('S')],model}),view=data.getBrowseView();
  assert.equal(view.hierarchicalSearch,true);
  const roots=view.getRoots().items;assert.deepEqual(roots.map(root=>root.name),['建筑','结构']);
  assert(roots.every(root=>root.groupKind==='model'&&root.componentCount===1&&root.geometryCount===1&&!root.ifcClass));
  const paths=roots.map(root=>{const category=view.getChildren(root.nodeId).items[0];const type=view.getChildren(category.nodeId).items[0];const leaf=view.getChildren(type.nodeId).items[0];return{category,type,leaf};});
  assert.notEqual(paths[0].category.nodeId,paths[1].category.nodeId);assert.notEqual(paths[0].type.nodeId,paths[1].type.nodeId);
  assert.equal(paths[0].category.groupKind,'category');assert.equal(paths[0].type.groupKind,'type');
  assert.equal(paths[0].leaf.sourceStableId,'same-guid');assert.equal(paths[0].leaf.stableId,data.resolveLocalId(101).stableId);
  assert.deepEqual(view.groupLocalIds(roots[0].nodeId),[101]);assert.deepEqual(view.groupLocalIds(paths[1].category.nodeId),[201]);
  assert.deepEqual(view.ancestors(paths[0].leaf.stableId).map(n=>n.nodeId),[roots[0].nodeId,paths[0].category.nodeId,paths[0].type.nodeId]);
  assert.equal(view.getNode(paths[1].leaf.nodeId).stableId,paths[1].leaf.stableId);
  assert.equal(view.getNode('node:["foreign","category:ARCHITECTURE"]'),null);
});

const spatial=(name)=>({schemaVersion:'bim-lw-relations/1',relations:[],spatialTree:[{localId:100,sourceStableId:'same-building-guid',ifcClass:'IfcBuilding',name:'厂房',children:[{localId:200,sourceStableId:'same-floor-guid',ifcClass:'IfcBuildingStorey',name,children:[{localId:16,sourceStableId:'same-guid',ifcClass:'IfcWall',name:'墙',children:[]}]}]}]});
const engineering=()=>({byLocalId:new Map([[16,{systemIds:[7]}]]),systemsById:new Map([[7,{systemName:'同编号系统'}]])});
test('same raw floor and system identities stay scoped without flattening source elevations',()=>{
 const data=createFederatedComponentData({members:[member('A',{relations:spatial('B1 (-6.200 m)'),engineeringClassification:engineering()}),member('S',{relations:spatial('S_B1 (-6.250 m)'),engineeringClassification:engineering()})],model});
 assert.equal(data.floorOptions.length,2);assert.notEqual(data.floorOptions[0].id,data.floorOptions[1].id);
 assert(data.floorOptions[0].name.includes('-6.200'));assert(data.floorOptions[1].name.includes('-6.250'));
 assert.equal(data.systemOptions.length,2);assert.notEqual(data.systemOptions[0].id,data.systemOptions[1].id);
 const floors=data.getBrowseView({floorId:data.floorOptions[0].id});assert.deepEqual(floors.getRoots().items.map(n=>n.modelKey),['A']);assert.equal(floors.componentCount,1);
 const systems=data.getBrowseView({systemId:data.systemOptions[1].id});assert.deepEqual(systems.getRoots().items.map(n=>n.modelKey),['S']);
 assert.equal(data.getBrowseView({floorId:data.floorOptions[0].id,systemId:data.systemOptions[1].id}).componentCount,0);
 const spatialView=data.getBrowseView({mode:'spatial',floorId:data.floorOptions[1].id});
 const modelRoot=spatialView.getRoots().items[0];assert.equal(modelRoot.modelKey,'S');assert.equal(spatialView.getChildren(modelRoot.nodeId).items[0].ifcClass,'IfcBuilding');
});

test('global hierarchical search paginates leaves across models and keeps each source path',async()=>{
 const make=key=>member(key,{componentIndex:index(Array.from({length:230},(_,i)=>({localId:i+1,sourceStableId:`same-${i}`,ifcClass:'IfcPipeSegment',name:`管段${i}`}))),geometryIds:Array.from({length:230},(_,i)=>i+1)});
 const adapter={toRuntimeId:(key,id)=>(key==='A'?1000:2000)+id};
 const data=createFederatedComponentData({members:[make('A'),make('S')],model:adapter}),view=data.getBrowseView();
 const first=await view.searchAsync('管段',{limit:100000});assert.equal(first.items.length,200);assert.equal(first.total,460);assert.equal(first.nextOffset,200);
 const second=await view.searchAsync('管段',{offset:first.nextOffset,limit:200});assert.equal(second.items.length,200);assert.equal(second.total,460);
 const last=view.search('管段',{offset:400,limit:200});assert.equal(last.items.length,60);assert.equal(last.hasMore,false);
 const all=[...first.items,...second.items,...last.items];assert.equal(new Set(all.map(node=>node.stableId)).size,460);
 const left=all.find(node=>node.sourceStableId==='same-0'&&node.modelKey==='A'),right=all.find(node=>node.sourceStableId==='same-0'&&node.modelKey==='S');assert(left&&right);
 const path=view.ancestors(right.stableId,{query:'管段'});assert.equal(path[0].groupKind,'model');assert.equal(path[0].modelKey,'S');assert.equal(path[0].matchCount,230);assert.equal(path[1].matchCount,230);
 const one=await data.searchAsync('same-229');assert.equal(one.total,2);assert.equal(data.getBrowseView(),view);
 view.clearSearch();assert.equal((await view.searchAsync('does-not-exist')).total,0);
});

test('covering relations are mapped inside each source and never join equal IDs from another model',()=>{
 const make=key=>member(key,{componentIndex:index([{localId:16,sourceStableId:'cover-guid',ifcClass:'IfcCovering'},{localId:17,sourceStableId:'pipe-guid',ifcClass:'IfcPipeSegment'}]),geometryIds:[16,17],relations:{schemaVersion:'bim-lw-relations/1',spatialTree:[],relations:[{type:'DECOMPOSES',fromLocalId:16,toLocalIds:[17,201]},{type:'IS_DECOMPOSED_BY',fromLocalId:17,toLocalIds:[16]}]}});
 const data=createFederatedComponentData({members:[make('A'),make('S')],model:{toRuntimeId:(key,id)=>(key==='A'?1000:2000)+id}});
 assert.equal(data.relationIndex.state,'READY');assert.deepEqual([...data.relationIndex.prioritizedCoveringIds],[1016,2016]);
 assert.deepEqual(data.relationIndex.coveredByCovering.get(1016),[1017]);assert.deepEqual(data.relationIndex.coveredByCovering.get(2016),[2017]);
 assert(data.relationIndex.diagnostics.some(message=>message.startsWith('A:')&&message.includes('outside current geometry')));
});

test('a member without an exact component-list grant is never inspected or included in the tree',()=>{
 let reads=0;const restricted=allowedActions=>({key:allowedActions==='NO_VIEW_COMPONENT_LIST'?'X':'S',name:'受限专业',request:{allowedActions},get componentIndex(){reads++;throw new Error('restricted source read');},get relations(){reads++;throw new Error('restricted relations read');},get metadata(){reads++;throw new Error('restricted metadata read');}});
 const data=createFederatedComponentData({members:[member('A'),restricted(['VIEW_MODEL','VIEW_COMPONENT_PROPERTIES']),restricted('NO_VIEW_COMPONENT_LIST')],model});
 assert.equal(reads,0);assert.deepEqual(data.getRoots().items.map(node=>node.modelKey),['A']);assert.equal(data.resolveLocalId(201),null);
 assert.equal(data.getSourceComponent(JSON.stringify(['S','same-guid'])),null);assert.equal(data.semanticIndex.stableIdToLocalIds.size,1);
});

test('filter replacement cancels old yielded search and cannot poison the new scoped result',async()=>{
 const count=900,source=member('A',{componentIndex:index(Array.from({length:count},(_,i)=>({localId:i+1,sourceStableId:`guid-${i}`,ifcClass:'IfcPipeSegment',name:`管段${i}`}))),geometryIds:Array.from({length:count},(_,i)=>i+1)});
 const data=createFederatedComponentData({members:[source],model:{toRuntimeId:(_key,id)=>id+1000}});
 const old=data.getBrowseView(),pending=old.searchAsync('not-present-anywhere');
 const next=data.getBrowseView({floorId:'unassigned'});assert.notEqual(next,old);assert.equal(await pending,null);
 const hit=await next.searchAsync('guid-899');assert.equal(hit.total,1);assert.equal(hit.items[0].sourceStableId,'guid-899');
 const abort=new AbortController();abort.abort();assert.equal(await next.searchAsync('IfcPipeSegment',{signal:abort.signal}),null);
 const pendingClear=next.searchAsync('new-not-present');next.clearSearch();assert.equal(await pendingClear,null);
 assert.equal((await next.searchAsync('guid-0')).total,1);
});

test('a broken runtime adapter cannot collapse two parts of one source component',()=>{
 const source=member('A',{componentIndex:index([{localId:16,sourceStableId:'same-guid',ifcClass:'IfcWall'},{localId:17,sourceStableId:'same-guid',ifcClass:'IfcWall'}]),geometryIds:[16,17]});
 assert.throws(()=>createFederatedComponentData({members:[source],model:{toRuntimeId:()=>101}}),/missing or ambiguous/);
 assert.throws(()=>createFederatedComponentData({members:[member('A')],model:{toRuntimeId:()=>101,resolveId:()=>({modelKey:'S',sourceLocalId:16})}}),/missing or ambiguous/);
 assert.throws(()=>createFederatedComponentData({members:[member('A'),member('A')],model}),/unique/);
});

test('multi-part components expose deterministic runtime ID order while preserving source part IDs',()=>{
 const source=member('A',{componentIndex:index([{localId:16,sourceStableId:'same-guid',ifcClass:'IfcWall'},{localId:17,sourceStableId:'same-guid',ifcClass:'IfcWall'}]),geometryIds:[16,17]});
 const data=createFederatedComponentData({members:[source],model:{toRuntimeId:(_key,id)=>id===16?201:101}}),component=data.resolveLocalId(201);
 assert.deepEqual(component.localIds,[101,201]);assert.deepEqual(component.source.localIds,[16,17]);
 assert.deepEqual(data.semanticIndex.stableIdToLocalIds.get(component.stableId),[101,201]);assert.deepEqual(data.getSourceComponent(component.stableId).component.localIds,[16,17]);
});

test('source properties are projected to the current UI identity without replacing the original IFC identity',()=>{
 const guid='same-guid',raw={stableId:guid,identifiers:{sourceStableId:guid,geometryLocalIds:[16]},groups:[{name:'源属性',items:[{name:'Description',value:'A only'}]}]};
 const component={stableId:JSON.stringify(['A',guid]),localIds:[1001],source:{modelKey:'A',modelName:'甲',sourceStableId:guid,localIds:[16]}};
 const projected=projectFederatedDetail(raw,component);
 assert.equal(projected.stableId,component.stableId);assert.equal(projected.identifiers.sourceStableId,guid);assert.deepEqual(projected.identifiers.geometryLocalIds,[16]);
 assert.equal(raw.stableId,guid);assert.equal(projected.groups,raw.groups);assert.notEqual(projected,raw);
 assert.throws(()=>projectFederatedDetail({...raw,stableId:'other-guid'},component),/来源/);
});

test('a shared IFC building and storey identity filters every professional source in one floor choice',()=>{
 const members=[member('A',{relations:spatial('F3（2栋）')}),member('S',{relations:spatial('F3（2栋）')})];
 const before=JSON.stringify(members),data=createFederatedComponentData({members,model});
 assert.equal(data.floorOptions.length,1,'one real source storey shared by professionals must not become model-only floor choices');
 const floor=data.floorOptions[0];assert.equal(floor.name,'F3（2栋）');assert.equal(floor.count,2);
 assert.equal(floor.matchEvidence,'IFC_BUILDING_AND_STOREY_GUID');
 assert.deepEqual(floor.sourceFloors.map(source=>source.modelKey),['A','S']);
 assert.deepEqual(data.getFloorLocalIds(floor.id),[101,201]);
 const view=data.getBrowseView({floorId:floor.id});assert.deepEqual(view.getRoots().items.map(root=>root.modelKey),['A','S']);
 assert.equal(view.componentCount,2);assert.deepEqual(view.groupLocalIds(view.getRoots().items[1].nodeId),[201]);
 assert.equal(JSON.stringify(members),before);
});

test('equal storey labels or GUIDs cannot join different buildings, conflicting labels or missing building identities',()=>{
 const cases=[
  ['different-building',relations=>{relations.spatialTree[0].sourceStableId='another-building';}],
  ['conflicting-label',relations=>{relations.spatialTree[0].children[0].name='F3（另一栋）';}],
  ['missing-building-guid',relations=>{delete relations.spatialTree[0].sourceStableId;}],
 ];
 for(const [label,modify]of cases){
  const right=spatial('F3');modify(right);
  const data=createFederatedComponentData({members:[member('A',{relations:spatial('F3')}),member('S',{relations:right})],model});
  assert.equal(data.floorOptions.length,2,label);
  assert.deepEqual(data.getFloorLocalIds(data.floorOptions[0].id),[101],label);
  assert.deepEqual(data.getBrowseView({floorId:data.floorOptions[0].id}).getRoots().items.map(root=>root.modelKey),['A'],label);
 }
});

test('invalid non-string floor identities cannot accidentally select every federated source',()=>{
 const data=createFederatedComponentData({members:[member('A'),member('S')],model});
 assert.deepEqual(data.getFloorLocalIds(0),[]);assert.deepEqual(data.getFloorLocalIds(false),[]);
 assert.deepEqual(data.getFloorLocalIds('unassigned'),[101,201]);assert.deepEqual(data.getFloorLocalIds('unknown'),[]);
});

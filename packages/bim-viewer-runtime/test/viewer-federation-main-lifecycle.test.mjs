import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
import {createFederatedPropertiesRouter} from '../src/viewer-federation-properties.mjs';
import {describeViewerLoadError} from '../src/viewer-load-recovery.mjs';

const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
const section=(start,end)=>{
 const first=source.indexOf(start),last=source.indexOf(end,first+start.length);
 assert(first>=0&&last>first,`main lifecycle section exists: ${start}`);
 return source.slice(first,last);
};
const tick=()=>new Promise(resolve=>setImmediate(resolve));
const deferred=()=>{let resolve;const promise=new Promise(done=>{resolve=done;});return {promise,resolve};};

function inspectionHarness({blocked=false}={}){
 const gate=deferred(),fetches=[],clients=[],details=[];
 const bytes=new TextEncoder().encode('{}');
 const createClient=()=>{
  const client={disposed:0,cancelled:0,async initialize(){},async query(stableId,{localIds}){return {detail:{stableId,localIds,name:stableId}};},cancel(){this.cancelled++;},dispose(){this.disposed++;}};
  clients.push(client);return client;
 };
 const member=(key,allowedActions)=>({key,request:{projectId:'p',modelId:key,revisionId:'fixed',allowedActions,properties:`/${key}/properties`,propertiesSizeBytes:bytes.byteLength},
  async fetchArtifact(path,{signal}){fetches.push({key,path,signal});if(blocked)await gate.promise;return new Response(bytes);}});
 const members=[member('a',['VIEW_MODEL','VIEW_COMPONENT_LIST','VIEW_COMPONENT_PROPERTIES']),member('b',['VIEW_MODEL','VIEW_COMPONENT_LIST'])];
 const component=(key,id)=>({stableId:JSON.stringify([key,`raw-${id}`]),localIds:[id],pickedLocalId:id});
 const components=new Map([[16,component('a',16)],[17,component('a',17)],[22,component('b',22)]]);
 const context=vm.createContext({refreshInteractiveAppearance:async()=>{},wrapInteractiveExplosion:async basis=>basis,inspectionGeneration:0,dimensionPropertyRead:null,propertiesClient:null,inspectionPending:false,
  federatedProperties:null,viewerDisposed:false,viewerAbort:new AbortController(),federationMembers:members,
  employeePropertyReadState:null,employeeFederatedPropertiesDeadline:false,isSample:false,review:null,viewerConnection:null,
  createFederatedPropertiesRouter,createPropertiesWorkerClient:createClient,hiddenLocalIds:new Set(),
  componentData:{resolveLocalId:id=>components.get(id)??null,getSourceComponent:id=>{
   const [key,stableId]=JSON.parse(id),raw=[...components.values()].find(item=>item.stableId===id);
   return {modelKey:key,request:members.find(item=>item.key===key).request,component:{stableId,localIds:raw.localIds}};
  }},
  componentPanels:{select(){},setDetail:detail=>details.push(detail),setLoading(){},setError(){}},
  activeViewerRequest:{allowedActions:['VIEW_COMPONENT_PROPERTIES']},projectFederatedDetail:detail=>detail,
 });
 vm.runInContext(section('async function inspectSelection(','\nasync function selectTreeComponent(')
  +section('async function inspectFederatedComponent(','\nfunction updateFederationMetadata(')
  +'\nglobalThis.inspect=inspectSelection;globalThis.boundEmployeeMember=isBoundEmployeeFederatedMember;',context);
 return {context,gate,fetches,clients,details,async dispose(){context.viewerDisposed=true;context.federatedProperties?.dispose();gate.resolve();await tick();}};
}

test('selecting a source without property permission retires the old source read without fetching the denied source',async()=>{
 const h=inspectionHarness({blocked:true});
 try{
  const old=h.context.inspect({pickedLocalId:16});await tick();
  assert.equal(h.fetches[0].signal.aborted,false);
  await h.context.inspect({pickedLocalId:22});
  assert.equal(h.fetches[0].signal.aborted,true,'changing to a restricted source releases the old source capability/cache');
  await old;assert.deepEqual(h.fetches.map(item=>item.key),['a']);assert.equal(h.clients.length,0);
 }finally{await h.dispose();}
});

test('clearing selection retires its source, while another component in the same source reuses the standard cache',async()=>{
 const h=inspectionHarness();
 try{
  await h.context.inspect({pickedLocalId:16});await h.context.inspect({pickedLocalId:17});
  assert.equal(h.fetches.length,1);assert.equal(h.clients.length,1);assert.equal(h.clients[0].disposed,0);
  await h.context.inspect(null);assert.equal(h.clients[0].disposed,1);
  await h.context.inspect({pickedLocalId:16});assert.equal(h.fetches.length,2);assert.equal(h.clients.length,2);
  assert.deepEqual(h.details.filter(Boolean).map(detail=>detail.stableId),['raw-16','raw-17','raw-16']);
 }finally{await h.dispose();}
});

test('the employee extension follows only the selected member capability and its exact roster references',async()=>{
 const h=inspectionHarness();
 try{
  const {context}=h,[a,b]=context.federationMembers;
  for(const member of [a,b])Object.assign(member.request,{surface:'collaboration',session:`session-${member.key}`});
  const payload={surface:'collaboration',projectId:'p',session:a.request.session,
    modelSources:[a,b].map(member=>({key:member.key,bootstrap:{...member.request}}))};
  context.viewerConnection={payload};
  context.activeViewerRequest={...a.request,federation:{members:[a,b]},allowedActions:a.request.allowedActions};
  assert.equal(context.boundEmployeeMember(a),false,'ordinary hosts have no opt-in');
  context.employeeFederatedPropertiesDeadline=true;
  assert.equal(context.boundEmployeeMember({...a,model:{}}),true,'the loaded wrapper preserves the capability and fetch refs');
  assert.equal(context.boundEmployeeMember(b),false,'an aggregate or reference-member grant cannot authorize a different member');
  assert.equal(context.boundEmployeeMember({...a,request:{...a.request}}),false);
  assert.equal(context.boundEmployeeMember({...a,fetchArtifact:a.fetchArtifact.bind(a)}),false);
  context.viewerConnection={payload:{...payload,surface:'datahub'}};
  assert.equal(context.boundEmployeeMember(a),false);
  context.viewerConnection={payload:{...payload,modelSources:undefined}};
  assert.equal(context.boundEmployeeMember(a),false);
  context.viewerConnection={payload};context.isSample=true;
  assert.equal(context.boundEmployeeMember(a),false);
  context.isSample=false;context.review={projectId:'p'};
  assert.equal(context.boundEmployeeMember(a),false);
 }finally{await h.dispose();}
});

function retryHarness({appearanceFailures=0,disposeFailure=false,loadingGate=null,appearanceGate=null,recoveryFailures=0}={}){
 const counts={loads:0,adds:0,created:0,sourceDisposed:0},loaded={key:'b',name:'B',request:{revisionId:'b-fixed'},model:{modelId:'b-model'}};
 const registered=new Map([['a',{key:'a',ids:[11]}]]),controllers=[];
 const makeController=()=>{
  const controller={disposed:false,isBusy:()=>false,async dispose(){this.disposed=true;if(disposeFailure){disposeFailure=false;throw new Error('native cleanup rejected');}},async getWorldOffsets(){return new Map();}};
  controllers.push(controller);return controller;
 };
 const aggregate={getMembers:()=>[...registered.values()],getItemsIdsWithGeometry:async()=>[...registered.values()].flatMap(member=>member.ids),
  async addMember(member){counts.adds++;assert(!registered.has(member.key),'a retry cannot register an existing member twice');registered.set(member.key,{...member,ids:[22]});}};
 const selection={stableId:'a-raw-guid',localIds:[11]},hidden=new Set([11]),tools=['existing-hide','existing-dimensions'];
 const geometryCacheClient={};
 const context=vm.createContext({wrapInteractiveExplosion:async basis=>basis,federatedModel:aggregate,federationRetrying:false,
  federationSystemRetries:new Set(),nativeExplosion:makeController(),geometryCacheClient,describeViewerLoadError,
  federationStates:new Map([['a',{status:'ready'}],['b',{status:'failed'}]]),activeViewerRequest:{federation:{members:[loaded]}},
  federationPanel:{setBusy(){}},syncFederationPanel(){},explosion:0,setNativeExplosionBusy:async()=>{},
  loadFederationMember:async({geometryCache})=>{
   assert.equal(geometryCache,geometryCacheClient,'professional recovery reuses the authorized geometry cache');
   counts.loads++;if(loadingGate)await loadingGate.promise;return loaded;
  },
  fragments:{baseCoordinates:[0,0,0],disposeModel:async()=>{counts.sourceDisposed++;}},camera:{},viewerAbort:new AbortController(),
  assertActive(){if(context.viewerDisposed||context.viewerAbort.signal.aborted)throw new DOMException('disposed','AbortError');},
  federationMembers:[{key:'a'}],validateFederationCoordinates:()=>({status:'COORDINATED'}),federationAlignment:null,
  model:aggregate,componentTools:{extendGeometry(){}},
  selectedComponent:selection,hiddenLocalIds:hidden,tools,toolWorldOffsets:new Map(),
  updateFederationMetadata(){},setComponentData(){},modelMaterialStyle:null,ghostIsolation:null,coveringDepthController:null,
  prepareModelAppearance:async()=>{if(appearanceGate)await appearanceGate.promise;if(appearanceFailures-->0)throw new Error('appearance source read failed');},buildModelCategoryIndex:async()=>{},
  applyPaletteToModel:async()=>{},renderColorPanel(){},rebindNativeRenderModel:async()=>{},inspectSelection:async()=>{},
  createFederatedExplosionController:()=>{counts.created++;if(recoveryFailures-->0)throw new Error('recovery controller unavailable');return makeController();},semanticComponentIndex:{stableIdToLocalIds:new Map()},
  viewerDisposed:false,status:{},emitViewerState(){},componentCount:{textContent:'1'},document:{documentElement:{dataset:{componentCount:'1'}}},
 });
 vm.runInContext(section('function setFederationMemberFailure(','\nasync function retryFederationSystems(')
  +'\n'+section('async function retryFederationMember(','\nasync function init(')+'\nglobalThis.retry=retryFederationMember;',context);
 return {context,counts,registered,controllers,selection,hidden,tools,loaded};
}

test('successful source retry reconciles the header and diagnostic geometry count with the live aggregate',async()=>{
 const h=retryHarness();assert.equal(await h.context.retry('b'),true);
 assert.equal(h.context.componentCount.textContent,'2');assert.equal(h.context.document.documentElement.dataset.componentCount,'2');
 assert.equal(h.context.geometryLocalIds.size,2);
});

test('post-append appearance failure stays retryable and reinitializes the same registered member without loading or renumbering it',async()=>{
 const h=retryHarness({appearanceFailures:1});
 assert.equal(await h.context.retry('b'),false);
 assert.equal(h.context.federationStates.get('b').status,'failed','append is not completion of material/view initialization');
 assert.equal(h.registered.has('b'),true);assert.equal(h.counts.adds,1);assert.equal(h.counts.sourceDisposed,0);
 assert.equal(await h.context.retry('b'),true);
 assert.equal(h.context.federationStates.get('b').status,'ready');assert.equal(h.counts.loads,1);assert.equal(h.counts.adds,1);
 assert.deepEqual(h.registered.get('a').ids,[11]);assert.equal(h.context.selectedComponent,h.selection);
 assert.equal(h.context.hiddenLocalIds,h.hidden);assert.deepEqual([...h.hidden],[11]);assert.deepEqual(h.tools,['existing-hide','existing-dimensions']);
});

test('rejected native controller disposal never leaves the disposed controller live and keeps the failed source retryable',async()=>{
 const h=retryHarness({disposeFailure:true}),old=h.context.nativeExplosion;
 assert.equal(await h.context.retry('b'),false);assert.equal(old.disposed,true);
 assert.notEqual(h.context.nativeExplosion,old);assert.equal(h.context.nativeExplosion.disposed,false);
 assert.equal(h.counts.created,1);assert.equal(h.counts.sourceDisposed,1);assert.equal(h.registered.has('b'),false);
 assert.equal(h.context.federationStates.get('a').status,'ready');assert.equal(h.context.federationStates.get('b').status,'failed');
 assert.equal(await h.context.retry('b'),true);assert.equal(h.counts.adds,1);
});

test('unmount during source retry releases its unregistered source and cannot repopulate released Viewer state',async()=>{
 const gate=deferred(),h=retryHarness({loadingGate:gate});
 const pending=h.context.retry('b');await tick();assert.equal(h.counts.loads,1);
 h.context.viewerDisposed=true;h.context.viewerAbort.abort();h.context.nativeExplosion=null;h.context.federatedModel=null;
 h.context.fragments=null;h.context.federationMembers=[];h.context.federationStates.clear();
 gate.resolve();assert.equal(await pending,false);
 assert.equal(h.context.federationStates.size,0);assert.equal(h.context.federationMembers.length,0);
 assert.equal(h.counts.sourceDisposed,1);assert.equal(h.counts.adds,0);assert.equal(h.counts.created,0);
});

test('unmount during registered-member appearance initialization fences late state and controller writes',async()=>{
 const gate=deferred(),h=retryHarness({appearanceGate:gate});
 const pending=h.context.retry('b');await tick();assert.equal(h.counts.adds,1);
 h.context.viewerDisposed=true;h.context.viewerAbort.abort();h.context.nativeExplosion=null;h.context.federatedModel=null;
 h.context.fragments=null;h.context.federationMembers=[];h.context.federationStates.clear();
 gate.resolve();assert.equal(await pending,false);
 assert.equal(h.context.federationStates.size,0);assert.equal(h.context.federationMembers.length,0);
 assert.equal(h.counts.sourceDisposed,0,'the registered source belongs to manager teardown');assert.equal(h.counts.created,0);
});

test('failed controller recovery settles safely and the same source can retry after recovery becomes available',async()=>{
 const h=retryHarness({disposeFailure:true,recoveryFailures:1});
 assert.equal(await h.context.retry('b'),false);assert.equal(h.context.nativeExplosion,null);
 assert.equal(h.context.federationStates.get('b').status,'failed');assert.equal(h.context.federationRetrying,false);
 assert.equal(await h.context.retry('b'),true);assert.equal(h.counts.adds,1);
});

function visibilityHarness(){
 const gate=deferred(),rows=new Map([['E',{key:'E',name:'电气',visible:false}]]),synced=[],emitted=[];
 const aggregate={getMembers:()=>[...rows.values()].map(row=>({...row})),setMemberVisible(key,visible){rows.get(key).visible=visible;}};
 const renderModel={box:{getSize:()=>({length:()=>10})}};
 const context=vm.createContext({federatedModel:aggregate,model:renderModel,viewerDisposed:false,nativeExplosion:{isBusy:()=>false},federationRetrying:false,explosion:0,
  componentTools:{list:()=>[]},selectedSourceIdentity:()=>null,selectedComponent:{stableId:'new-B'},selectionController:{clear:async()=>true},
  actionGeneration:0,beginComponentAction(){return ++context.actionGeneration;},clearSectionContours(){},displayVersion:0,componentInteractions:null,
  fragmentsRefresh:{force:()=>gate.promise},THREE:{Vector3:class{}},modelDiagonal:0,scheduleSectionAppearance(){},syncDynamicCameraClipping(){},
  syncFederationPanel(){synced.push(context.federatedModel.getMembers());},emitViewerState(){emitted.push(context.federatedModel);},renderLoop:{request(){}},status:{textContent:'original'},
 });
 vm.runInContext(section('async function setFederationVisibility(','\nasync function retryFederationMember(')+'\nglobalThis.visibility=setFederationVisibility;',context);
 return {context,gate,rows,synced,emitted,aggregate,renderModel};
}

test('a professional visibility mutation keeps its checkbox synchronized when a newer action supersedes refresh completion',async()=>{
 const h=visibilityHarness(),operation=h.context.visibility('E',true);await tick();
 assert.equal(h.rows.get('E').visible,true,'the real professional root is already enabled before refresh completes');
 h.context.actionGeneration++;const newerSelection={stableId:'B'};h.context.selectedComponent=newerSelection;h.context.status.textContent='newer-selection';
 h.gate.resolve();assert.equal(await operation,false,'stale action work still must stop after refresh');
 assert(h.synced.length>=1,'committed professional visibility must reach the panel despite an unrelated newer action');
 assert.equal(h.synced.at(-1).find(row=>row.key==='E').visible,true);
 assert(h.emitted.length>=1);assert(h.emitted.every(owner=>owner===h.aggregate));
 assert.equal(h.context.selectedComponent,newerSelection);assert.equal(h.context.status.textContent,'newer-selection');
});

test('a late professional visibility refresh cannot synchronize or write status onto a replacement model',async()=>{
 const h=visibilityHarness(),operation=h.context.visibility('E',true);await tick();
 const replacement={getMembers:()=>[{key:'N',name:'新专业',visible:false}]};h.context.federatedModel=replacement;
 h.context.model={box:{getSize:()=>({length:()=>999})}};h.context.status.textContent='new-model';const previousSyncs=h.synced.length,previousEmits=h.emitted.length;
 h.gate.resolve();assert.equal(await operation,false);
 assert.equal(h.synced.length,previousSyncs);assert.equal(h.emitted.length,previousEmits);
 assert.equal(h.context.status.textContent,'new-model');assert.equal(h.context.modelDiagonal,0);
});

test('a rejected professional refresh still reconciles the already-mutated root without overwriting action status',async()=>{
 const h=visibilityHarness();h.context.fragmentsRefresh.force=async()=>{throw new Error('refresh rejected');};
 await assert.rejects(h.context.visibility('E',true),/refresh rejected/);
 assert.equal(h.rows.get('E').visible,true);assert.equal(h.synced.length,2,'mutation and finally both reconcile the current actual member state');
 assert(h.synced.every(rows=>rows[0].visible===true));assert.equal(h.context.status.textContent,'original');
});

test('replacement while a professional tool is closing fences the root mutation before it can begin',async()=>{
 const h=visibilityHarness();h.rows.get('E').visible=true;
 h.context.componentTools={list:()=>[{id:'dimensions',kind:'dimensions',target:{localIds:[11]}}]};
 h.aggregate.resolveId=()=>({modelKey:'E'});h.context.dispatchToolCommand=()=>h.gate.promise;
 const operation=h.context.visibility('E',false);await tick();
 const replacement={getMembers:()=>[{key:'N',visible:true}]};h.context.federatedModel=replacement;h.context.model={};h.context.status.textContent='new-model';
 h.gate.resolve();assert.equal(await operation,false);assert.equal(h.rows.get('E').visible,true);
 assert.equal(h.synced.length,0);assert.equal(h.emitted.length,0);assert.equal(h.context.status.textContent,'new-model');
});

test('a synchronous host state listener replacing the Viewer cannot trigger refresh on the replacement model',async()=>{
 const h=visibilityHarness();let refreshed=false;
 h.context.emitViewerState=()=>{h.context.federatedModel={getMembers:()=>[{key:'N',visible:true}]};h.context.model={};};
 h.context.fragmentsRefresh.force=async()=>{refreshed=true;};
 assert.equal(await h.context.visibility('E',true),false);assert.equal(refreshed,false);
});


test('revealing a hidden discipline during expansion does not mutate its native scene',async()=>{
 const h=visibilityHarness();h.context.explosion=.5;
 assert.equal(await h.context.visibility('E',true),false);
 assert.equal(h.rows.get('E').visible,false);assert.match(h.context.status.textContent,/归零/);
});

import assert from 'node:assert/strict';
import test from 'node:test';
import vm from 'node:vm';
import {readFileSync} from 'node:fs';
const src=readFileSync(new URL('../src/main.js',import.meta.url),'utf8');
const body=src.slice(src.indexOf('async function inspectSelection('),src.indexOf('\nasync function selectTreeComponent('));
function runtime(overrides={}){
  const selected={stableId:'item',localIds:[7]};
  const base={}, detail={stableId:'item',groups:[{name:'Pset_Test'}]};
  const state={inspectionGeneration:0,inspectionPending:false,employeePropertyReadState:null,dimensionPropertyRead:null,
    propertiesClient:null, federatedProperties:null,componentData:{resolveLocalId:()=>selected}, hiddenLocalIds:new Set(),
    componentPanels:{select(){},setLoading(){},setError(){state.failed=true},setDetail(value){state.shown=value}},
    activeViewerRequest:{surface:'collaboration',properties:'fixed/slot',allowedActions:['VIEW_COMPONENT_PROPERTIES'],propertyRecordProof:{}},
    useEmployeePropertiesDeadline:()=>true,viewerAbort:new AbortController(),viewerDisposed:false,
    AbortController,AbortSignal,selectedPropertyAbort:null,retainedSourceBuffer:new ArrayBuffer(2),viewerFetch(){},
    nativeExplosion:{getBaseModel:()=>base},model:{},isSample:false,
    canReadSelectedPropertyRecords:async()=>true,
    readSelectedFragmentPropertyRecords:async(m,selection)=>{assert.equal(m,base);assert.equal(selection.stableId,'item');return {records:[{}]};},
    detailFor:()=>detail, ensureProperties:async()=>{state.fullRead=true},
    ...overrides};
  const inspect=vm.runInNewContext(body+'\ninspectSelection',state);
  return {inspect,state,detail};
}
test('accepted single-source selection uses immutable base geometry and publishes real detail without starting the full download',async()=>{
  const {inspect,state,detail}=runtime();
  await inspect({pickedLocalId:7});
  assert.equal(state.shown,detail);
  assert.equal(state.fullRead,undefined);
});
test('an unsupported representation takes the canonical path; a denied check never reads local or full properties',async()=>{
  for(const supported of [false,true]){
    const {state,inspect}=runtime({canReadSelectedPropertyRecords:async()=>{if(supported)throw new Error('denied');return false;},
      employeePropertyFailure:(_stage,error)=>error,readSelectedFragmentPropertyRecords:()=>assert.fail('data read after denial')});
    await inspect({pickedLocalId:7});
    assert.equal(state.fullRead,supported?undefined:true);
    assert.equal(state.failed,supported?true:undefined);
  }
});
test('a later deselection cancels SDK readback and prevents stale detail on screen',async()=>{
  let start,finish;
  const started=new Promise(r=>{start=r;});
  const {state,inspect}=runtime({readSelectedFragmentPropertyRecords:(_model,{signal})=>new Promise(r=>{
    start(signal);finish=()=>r({records:[{}]});})});
  const old=inspect({pickedLocalId:7}), signal=await started;
  await inspect(null);
  assert.equal(signal.aborted,true);
  finish();await old;
  assert.equal(state.shown,undefined);
});
test('a legacy native relation lookup failure falls back to the authorized sidecar, not an empty synthetic detail',async()=>{
  const {state,inspect}=runtime({readSelectedFragmentPropertyRecords:async()=>{throw new Error('unsupported native relation representation');}});
  await inspect({pickedLocalId:7});
  assert.equal(state.fullRead,true);
  assert.equal(state.failed,undefined);
});
test('the mounted transport sends only bytes=0-0 for this bound property witness with no ambient credentials or redirects',async()=>{
  const {buildViewerArtifactRequest}=await import('../src/viewer-session-transport.mjs');
  const part=src.slice(src.indexOf('function viewerFetch('),src.indexOf('\nfunction parseStoredPreferenceKey(')!==-1?
    src.indexOf('\nfunction parseStoredPreferenceKey('):src.indexOf('\nfunction parseStoredPreference('));
  const seen=[], request={surface:'collaboration',properties:'/fixed/p',session:'bimsession_fixture',allowedActions:['VIEW_COMPONENT_PROPERTIES']};
  const fn=vm.runInNewContext(part+'\nviewerFetch',{activeViewerRequest:request,AbortSignal,viewerAbort:new AbortController(),
    buildViewerArtifactRequest,isSample:false,fetch:(path,opts)=>{seen.push([path,opts]);return Promise.resolve(new Response());}});
  await fn('/fixed/p',{propertyWitness:true});
  const [[path,opts]]=seen;
  assert.equal(path,request.properties);assert.equal(opts.method??'GET','GET');assert.equal(opts.headers.Range,'bytes=0-0');assert.equal(opts.credentials,'omit');
  assert.equal(opts.redirect,'error');assert.equal(opts.cache,'no-store');assert.equal(opts.headers['X-Zhuoyu-BIM-Viewer-Session'],request.session);
  assert.throws(()=>fn('/unrelated',{propertyWitness:true}));
  request.allowedActions=[];
  assert.throws(()=>fn('/fixed/p',{propertyWitness:true}));
  assert.equal(seen.length,1);
});

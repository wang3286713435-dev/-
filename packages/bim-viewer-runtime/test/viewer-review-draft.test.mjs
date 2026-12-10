import test from 'node:test';
import assert from 'node:assert/strict';
import {existsSync} from 'node:fs';
import {resolveViewerStyle} from '../src/viewer-colors.mjs';
const url=new URL('../src/viewer-review-draft.mjs',import.meta.url),api=existsSync(url)?await import(url):{};
function viewpoint(){return {schemaVersion:'bim-viewer-viewpoint/1',binding:{projectId:'503',sources:[{modelId:'m',revisionId:'r',fragmentSha256:'a'.repeat(64),placement:[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1],geometryScale:1}]},camera:{position:[1,2,3],target:[0,0,0],up:[0,1,0],fov:50,zoom:1},appearance:resolveViewerStyle(),visibility:{models:[{modelId:'m',revisionId:'r',visible:true}],manualHidden:[],tools:[]},floor:{kind:'all'},sections:[]};}
function annotation(){return {schemaVersion:'bim-viewer-annotation/1',viewpoint:viewpoint(),description:'原说明',marks:[]};}
const image=()=>new Blob(['original PNG'],{type:'image/png'});
const conflict=()=>Object.assign(new Error('记录版本冲突'),{status:409});
/** An isolated transport fixture: mirrors server commit/receipt ordering and drops selected responses. */
function serviceFixture({initialRecord=null}={}){
 let record=initialRecord?structuredClone(initialRecord):null,serial=0;
 const receipts=new Map(),calls=[],lose={};
 const returned=(op,value)=>{if(lose[op]){lose[op]--;throw new Error(`${op} response lost`);}return structuredClone(value);};
 const createRecord=input=>({id:'record-1',...structuredClone(input),version:1,createdBy:'1001',updatedBy:'1001',createdAt:'2026-11-16T01:00:00Z',updatedAt:'2026-11-16T01:00:00Z',deletedAt:null,imageAvailable:false});
 const change=changes=>{record={...record,...structuredClone(changes),version:record.version+1,updatedBy:'1001',updatedAt:`2026-11-16T01:00:${String(++serial).padStart(2,'0')}Z`};return record;};
 const store={
  async create(input,options){
   calls.push({op:'create',input:structuredClone(input),options});const encoded=JSON.stringify(input),previous=receipts.get(options.idempotencyKey);
   if(previous){if(previous.encoded!==encoded)throw conflict();return returned('create',previous.record);}
   record=createRecord(input);receipts.set(options.idempotencyKey,{encoded,record:structuredClone(record)});return returned('create',record);
  },
  async get(id,binding,options){calls.push({op:'get',id,binding,options});return returned('get',record);},
  async update(id,input,options){
   calls.push({op:'update',id,input:structuredClone(input),options});if(options.expectedVersion!==record.version)throw conflict();
   change(input);return returned('update',record);
  },
  async attachImage(id,blob,options){
   calls.push({op:'image',id,blob,options});const key=options.idempotencyKey,encoded=JSON.stringify([id,options.expectedVersion,blob.size]),previous=receipts.get(key);
   if(previous){if(previous.encoded!==encoded)throw conflict();return returned('image',previous.record);}
   if(options.expectedVersion!==record.version||record.imageAvailable)throw conflict();
   change({imageAvailable:true});receipts.set(key,{encoded,record:structuredClone(record)});return returned('image',record);
  },
 };
 return {store,calls,lose,get record(){return structuredClone(record);},createRecord,
  otherEdit(changes){change(changes);record.updatedBy='2002';},
 };
}

test('a committed create with a lost response replays the frozen original request before applying new name and marks',async()=>{
 assert.equal(typeof api.createViewerReviewDraft,'function');
 const f=serviceFixture();f.lose.create=1;const original=annotation(),png=image();
 const draft=api.createViewerReviewDraft({store:f.store,kind:'annotation',binding:original.viewpoint.binding,idempotencyKey:'operation-create-1',image:png});
 await assert.rejects(draft.save({name:'初稿',payload:original}),/response lost/);
 const latest=annotation();latest.description='修改说明';latest.marks=[{id:'text-A',type:'text',color:'#112233',position:[.2,.3],text:'复查',fontSize:.03}];
 const saved=await draft.save({name:'修改后的名称',payload:latest});
 const creates=f.calls.filter(call=>call.op==='create');assert.equal(creates.length,2);assert.deepEqual(creates[0].input,creates[1].input);assert.equal(creates[0].options.idempotencyKey,creates[1].options.idempotencyKey);
 assert.equal(saved.name,'修改后的名称');assert.equal(saved.payload.marks[0].id,'text-A');assert.equal(saved.imageAvailable,true);
 assert.equal(f.calls.filter(call=>call.op==='update').length,1);assert.equal(f.calls.filter(call=>call.op==='image').length,1);draft.dispose();
});

test('a committed PNG with a lost response is reconciled by GET before editing the new name or marks',async()=>{
 const f=serviceFixture();f.lose.image=1;const original=annotation();
 const draft=api.createViewerReviewDraft({store:f.store,kind:'annotation',binding:original.viewpoint.binding,idempotencyKey:'operation-image-1',image:image()});
 await assert.rejects(draft.save({name:'原名',payload:original}),/image response lost/);assert.equal(f.record.imageAvailable,true);assert.equal(draft.getState().pendingImage,true);
 const boundary=f.calls.length,latest=annotation();latest.description='上传后编辑';
 const saved=await draft.save({name:'重试新名',payload:latest});
 assert.equal(f.calls[boundary].op,'get');assert.equal(saved.name,'重试新名');assert.equal(saved.payload.description,'上传后编辑');
 assert.equal(f.calls.filter(call=>call.op==='image').length,1);assert.equal(f.calls.at(-1).options.expectedVersion,2);assert.equal(draft.getState().pendingImage,false);draft.dispose();
});

test('a committed PATCH with a lost response is recognized before a newer edit is patched using the new version',async()=>{
 const seed=serviceFixture(),base={...seed.createRecord({kind:'annotation',name:'原名',binding:viewpoint().binding,payload:annotation()}),imageAvailable:true};
 const f=serviceFixture({initialRecord:base});f.lose.update=1;
 const draft=api.createViewerReviewDraft({store:f.store,kind:'annotation',binding:base.binding,initialRecord:base});
 const first=annotation();first.description='第一次修改';await assert.rejects(draft.save({name:'第一次',payload:first}),/update response lost/);assert.equal(draft.getState().pendingPatch,true);
 const latest=annotation();latest.description='第二次修改';const boundary=f.calls.length;
 const saved=await draft.save({name:'第二次',payload:latest});assert.equal(f.calls[boundary].op,'get');assert.equal(saved.version,3);assert.equal(saved.name,'第二次');assert.equal(saved.payload.description,'第二次修改');
 assert.equal(f.calls.filter(call=>call.op==='create'||call.op==='image').length,0);assert.equal(draft.getState().pendingPatch,false);draft.dispose();
});

test('another member editing after an unknown PATCH or PNG outcome is surfaced as a conflict without overwriting them',async()=>{
 for(const op of ['update','image']){
  const seed=serviceFixture(),base={...seed.createRecord({kind:'annotation',name:'原名',binding:viewpoint().binding,payload:annotation()}),imageAvailable:true};
  const f=serviceFixture(op==='update'?{initialRecord:base}:{});f.lose[op]=1;
  const draft=api.createViewerReviewDraft({store:f.store,kind:'annotation',binding:base.binding,...(op==='update'?{initialRecord:base}:{image:image()})});
  const first=annotation();first.description='本人的第一次修改';await assert.rejects(draft.save({name:'本人初稿',payload:first}),/response lost/);
  const other=annotation();other.description='其他成员的意见';f.otherEdit({name:'其他成员名称',payload:other});
  const mutationCount=f.calls.filter(call=>call.op==='update'||call.op==='image').length;
  await assert.rejects(draft.save({name:'本人重试',payload:annotation()}),error=>error.code==='VIEWER_REVIEW_DRAFT_CONFLICT'&&error.status===409);
  assert.equal(f.calls.filter(call=>call.op==='update'||call.op==='image').length,mutationCount);assert.equal(f.record.name,'其他成员名称');assert.equal(f.record.payload.description,'其他成员的意见');draft.dispose();
 }
});

test('if an uncertain PATCH never reached the service its exact original body is retried before a newer edit',async()=>{
 const seed=serviceFixture(),base={...seed.createRecord({kind:'annotation',name:'原名',binding:viewpoint().binding,payload:annotation()}),imageAvailable:true};
 const f=serviceFixture({initialRecord:base}),ordinaryUpdate=f.store.update;let first=true;
 f.store.update=async(...args)=>{if(first){first=false;throw new Error('request did not arrive');}return ordinaryUpdate(...args);};
 const draft=api.createViewerReviewDraft({store:f.store,kind:'annotation',binding:base.binding,initialRecord:base}),original=annotation();original.description='第一次';
 await assert.rejects(draft.save({name:'第一次名称',payload:original}),/did not arrive/);
 const latest=annotation();latest.description='最新修改';const saved=await draft.save({name:'最新名称',payload:latest});
 const patches=f.calls.filter(call=>call.op==='update');assert.equal(patches.length,2);assert.equal(patches[0].input.name,'第一次名称');assert.equal(patches[1].input.name,'最新名称');assert.equal(saved.version,3);draft.dispose();
});

test('disposing a draft aborts transport and forbids any follow-up mutation after a committed response arrives late',async()=>{
 const f=serviceFixture(),ordinaryCreate=f.store.create;let release,received;
 f.store.create=async(...args)=>{received=await ordinaryCreate(...args);await new Promise(resolve=>release=resolve);return received;};
 const original=annotation(),draft=api.createViewerReviewDraft({store:f.store,kind:'annotation',binding:original.viewpoint.binding,image:image()});
 const saving=draft.save({name:'待保存',payload:original});await new Promise(setImmediate);draft.dispose();release();
 await assert.rejects(saving,error=>error.name==='AbortError');assert.equal(f.calls[0].options.signal.aborted,true);assert.deepEqual(f.calls.map(call=>call.op),['create']);assert.equal(draft.getState().disposed,true);
 await assert.rejects(draft.save({name:'重试',payload:original}),error=>error.name==='AbortError');
});

import test from 'node:test';
import assert from 'node:assert/strict';
import {existsSync} from 'node:fs';
import {resolveViewerStyle} from '../src/viewer-colors.mjs';

const url=new URL('../src/viewer-review-contract.mjs',import.meta.url);
const api=existsSync(url)?await import(url):{};
const binding=()=>({projectId:'503',sources:[{modelId:'model-A',revisionId:'revision-A',fragmentSha256:'a'.repeat(64),placement:[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1],geometryScale:null}]});
function viewpoint(){return {schemaVersion:'bim-viewer-viewpoint/1',binding:binding(),camera:{position:[1,2,3],target:[0,0,0],up:[0,1,0],fov:50,zoom:1},appearance:resolveViewerStyle(),visibility:{models:[{modelId:'model-A',revisionId:'revision-A',visible:true}],manualHidden:[],tools:[]},floor:{kind:'all'},sections:[]};}
const mark=()=>({id:'mark-A',type:'circle',color:'#aa33ee',strokeWidth:.002,center:[.5,.5],radius:[.2,.1]});
const annotation=()=>({schemaVersion:'bim-viewer-annotation/1',viewpoint:viewpoint(),description:'楼板检查\n保留原始截图',marks:[mark()]});
const create=()=>({kind:'annotation',name:'地下室检查',binding:binding(),payload:annotation()});
const record=()=>({id:'review-A',...create(),version:1,createdBy:'1001',updatedBy:'1001',createdAt:'2026-11-15T01:00:00Z',updatedAt:'2026-11-15T01:00:00Z',deletedAt:null,imageAvailable:true});

test('review create owns an inline immutable viewpoint and editable normalized marks without client actors or image locations',()=>{
 assert.equal(typeof api.validateReviewCreateInput,'function');
 const input=create(),saved=api.validateReviewCreateInput(input);
 assert.equal(saved.payload.viewpoint.binding.projectId,'503');
 assert.equal(saved.payload.marks[0].color,'#AA33EE');
 assert(Object.isFrozen(saved.payload.viewpoint)&&Object.isFrozen(saved.payload.marks[0].center));
 input.payload.marks[0].center[0]=.1;
 assert.equal(saved.payload.marks[0].center[0],.5);
 for(const field of ['createdBy','actor','token','imageId','objectKey'])assert.throws(()=>api.validateReviewCreateInput({...create(),[field]:'forbidden'}));
 const mismatch=create();mismatch.payload.viewpoint.binding.sources[0].geometryScale=1;
 assert.throws(()=>api.validateReviewCreateInput(mismatch),/binding/);
});

test('review records validate authoritative response fields and exact bindings without inventing author identity',()=>{
 assert.equal(typeof api.validateReviewRecord,'function');
 const input=record(),saved=api.validateReviewRecord(input,{expectedBinding:binding()});
 assert.equal(saved.createdBy,'1001');assert.equal(saved.imageAvailable,true);assert(Object.isFrozen(saved));
 for(const replacement of [{version:0},{version:1.5},{createdBy:1001},{createdAt:'2026-02-30T01:00:00Z'},{updatedAt:'2026-11-14T01:00:00Z'},{imageAvailable:'true'},{token:'secret'}])assert.throws(()=>api.validateReviewRecord({...record(),...replacement}));
 const current=binding();current.sources[0].revisionId='revision-B';
 assert.throws(()=>api.validateReviewRecord(record(),{expectedBinding:current}),/binding/);
 assert.equal(api.validateReviewRecord({...record(),updatedAt:'2026-11-15T01:00:00.123456789Z'}).updatedAt,'2026-11-15T01:00:00.123456789Z');
});

test('annotation updates edit marks and prose while preserving the exact original embedded viewpoint and lineage',()=>{
 assert.equal(typeof api.validateReviewUpdateInput,'function');
 const current=record();current.payload.viewpointId='viewpoint-origin';
 const next=structuredClone(current.payload);next.description='复查';next.marks.push({id:'text-A',type:'text',color:'#112233',position:[.2,.3],text:'净高 2.500 m',fontSize:.03});
 const update=api.validateReviewUpdateInput({name:'复查结果',payload:next},current);
 assert.equal(update.payload.marks.length,2);assert.equal(update.payload.viewpointId,'viewpoint-origin');
 assert.deepEqual(api.validateReviewUpdateInput({name:'新名称'},current),{name:'新名称'});
 const moved=structuredClone(next);moved.viewpoint.camera.position[0]=2;
 assert.throws(()=>api.validateReviewUpdateInput({payload:moved},current),/immutable/);
 const relinked=structuredClone(next);delete relinked.viewpointId;
 assert.throws(()=>api.validateReviewUpdateInput({payload:relinked},current),/immutable/);
 for(const input of [{},{name:'x',createdBy:'1002'},{name:'x',binding:binding()}])assert.throws(()=>api.validateReviewUpdateInput(input,current));
});

test('annotation mark discriminators never invoke object accessors',()=>{
 let calls=0;const value=annotation(),tag={};
 Object.defineProperty(tag,'type',{enumerable:true,get(){calls++;return 'text';}});value.marks=[tag];
 assert.throws(()=>api.validateAnnotationPayload(value));assert.equal(calls,0);
});

test('authority response DTOs retain an opaque binding digest and explicit capabilities without inferring external-share access',()=>{
 assert.equal(typeof api.validateReviewAuthorization,'function');
 const input={projectId:'503',userId:'1001',memberId:'member-A',principalKind:'INTERNAL',authVersion:1,expiresAt:'2026-11-15T02:00:00Z',bindingDigest:'a'.repeat(64),capabilities:{read:true,create:true,edit:true,delete:true,restore:true,attachImage:true}};
 const saved=api.validateReviewAuthorization(input,{expectedProjectId:'503'});
 assert.equal(saved.capabilities.edit,true);assert(Object.isFrozen(saved.capabilities));
 assert.deepEqual(Object.values(api.NO_REVIEW_CAPABILITIES),[false,false,false,false,false,false]);
 assert.throws(()=>api.validateReviewAuthorization({...input,capabilities:{...input.capabilities,edit:'yes'}}));
 assert.throws(()=>api.validateReviewAuthorization(input,{expectedProjectId:'504'}));
 assert.throws(()=>api.validateReviewAuthorization({...input,principalKind:'EXTERNAL_SHARE'}));
 assert.equal(api.validateReviewRecord({...record(),bindingDigest:'a'.repeat(64)}).bindingDigest,'a'.repeat(64));
});

test('all four normalized mark types survive editing while malformed geometry, image references and excess budgets fail',()=>{
 const input=annotation();input.marks.push(
  {id:'freehand-A',type:'freehand',color:'#001122',strokeWidth:.01,points:[[0,0],[1,1]]},
  {id:'arrow-A',type:'arrow',color:'#001122',strokeWidth:.01,start:[0,0],end:[1,1]},
  {id:'text-A',type:'text',color:'#001122',fontSize:.03,position:[0,1],text:'净高 2.500 m'});
 assert.equal(api.validateAnnotationPayload(input).marks.length,4);
 for(const mutate of [v=>v.marks.push(mark()),v=>v.marks[0].radius=[.9,.9],v=>v.marks[1].points=[[,0],[1,1]],v=>v.marks[2].end=[0,0],v=>v.marks[3].fontSize=0,v=>v.imageId='foreign',v=>v.marks=Array.from({length:501},(_,i)=>({...mark(),id:`m-${i}`})),v=>v.marks[0].type={toString(){throw Error('must not be called');}}]){
  const value=structuredClone(input);mutate(value);assert.throws(()=>api.validateAnnotationPayload(value));
 }
 const points=annotation();points.marks=Array.from({length:6},(_,i)=>({id:`m-${i}`,type:'freehand',color:'#001122',strokeWidth:.01,points:Array.from({length:2000},()=>[0,0])}));
 assert.throws(()=>api.validateAnnotationPayload(points),/point budget/);
});

test('record projectId response metadata agrees with the immutable payload binding',()=>{
 assert.equal(api.validateReviewRecord({...record(),projectId:'503'}).projectId,'503');
 assert.throws(()=>api.validateReviewRecord({...record(),projectId:'504'}),/project/);
});

test('list summaries own only bounded metadata and reject snapshot injection or a different project and binding digest',()=>{
 assert.equal(typeof api.validateReviewSummary,'function');
 const {binding:ignoredBinding,payload:ignoredPayload,...metadata}=record();
 const input={...metadata,projectId:'503',bindingDigest:'a'.repeat(64)};
 const saved=api.validateReviewSummary(input,{expectedProjectId:'503',expectedBindingDigest:'a'.repeat(64)});
 assert.equal(saved.kind,'annotation');assert.equal(saved.projectId,'503');assert(Object.isFrozen(saved));
 assert.equal(Object.hasOwn(saved,'binding'),false);assert.equal(Object.hasOwn(saved,'payload'),false);
 input.name='改动输入';assert.equal(saved.name,'地下室检查');
 for(const field of ['binding','payload'])assert.throws(()=>api.validateReviewSummary({...input,[field]:field==='binding'?ignoredBinding:ignoredPayload}),/unknown/);
 assert.throws(()=>api.validateReviewSummary(input,{expectedProjectId:'504'}),/project/);
 assert.throws(()=>api.validateReviewSummary(input,{expectedBindingDigest:'b'.repeat(64)}),/bindingDigest/);
 for(const replacement of [{version:0},{version:1.5},{createdBy:1001},{kind:'other'},{imageAvailable:'true'},{bindingDigest:'A'.repeat(64)},{updatedAt:'2026-11-14T01:00:00Z'}])assert.throws(()=>api.validateReviewSummary({...input,...replacement}));
});

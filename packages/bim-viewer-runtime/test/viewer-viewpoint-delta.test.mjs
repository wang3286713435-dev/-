import test from 'node:test';
import assert from 'node:assert/strict';
import {resolveViewerStyle} from '../src/viewer-colors.mjs';
import {applyViewerViewpointDelta} from '../src/viewer-viewpoint-delta.mjs';

const state=()=>({camera:{position:[1,2,3],target:[0,0,0]},appearance:resolveViewerStyle(),
 visibility:{models:[{modelId:'m',revisionId:'r',visible:true}],manualHidden:[],tools:[]},floor:{kind:'all'},sections:[]});
function operations(log){return Object.fromEntries(['camera','selection','tools','models','floor','sections','palette','covering','materials','visibility','display'].map(name=>[name,async()=>{log.push(name);} ]));}

test('a camera-only saved viewpoint moves first and avoids unchanged whole-model display writes',async()=>{
 const previous=state(),next=structuredClone(previous),log=[];next.camera.position=[4,5,6];
 const result=await applyViewerViewpointDelta(previous,next,operations(log));
 assert.deepEqual(log,['camera','selection','display']);
 assert.equal(result.cameraOnly,true);
});

test('changed display state is fully applied, while rollback always restores every display owner',async()=>{
 const previous=state(),next=structuredClone(previous),log=[];
 next.appearance.palette.PIPE='#112233';next.appearance.opacity=.4;
 next.visibility.models[0].visible=false;next.visibility.manualHidden=[{modelId:'m',revisionId:'r',sourceStableId:'wall'}];
 next.floor={kind:'unassigned'};next.sections=[{kind:'plane',axis:'Y',position:[0,1,0]}];
 await applyViewerViewpointDelta(previous,next,operations(log));
 assert.deepEqual(log,['camera','selection','tools','models','floor','sections','palette','materials','visibility','display']);
 const rollback=[];await applyViewerViewpointDelta(previous,previous,operations(rollback),{force:true});
 assert.deepEqual(rollback,['camera','selection','tools','models','floor','sections','palette','covering','materials','visibility','display']);
});

test('revoking access during restoration stops later writes and display commit',async()=>{
 const previous=state(),next=structuredClone(previous),abort=new AbortController(),log=[],ops=operations(log);
 next.appearance.opacity=.5;ops.materials=async()=>{log.push('materials');abort.abort();};
 await assert.rejects(applyViewerViewpointDelta(previous,next,ops,{signal:abort.signal}),{name:'AbortError'});
 assert.deepEqual(log,['camera','selection','materials']);
});

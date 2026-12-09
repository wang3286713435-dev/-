import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { resolveViewerStyle } from '../src/viewer-colors.mjs';

const url=new URL('../src/viewer-viewpoint-state.mjs',import.meta.url);
const api=existsSync(url)?await import(url):{};
const placement=[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1];
const source=(modelId='model-A',revisionId='revision-A')=>({modelId,revisionId,fragmentSha256:'a'.repeat(64),placement:[...placement],geometryScale:1});
const ref=(id='wall-A',modelId='model-A',revisionId='revision-A')=>({modelId,revisionId,sourceStableId:id});
function snapshot(){return {
 schemaVersion:'bim-viewer-viewpoint/1',binding:{projectId:'project-A',sources:[source('model-Z','revision-Z'),source()]},
 camera:{position:[1,2,3],target:[0,0,0],up:[0,1,0],fov:50,zoom:1},appearance:resolveViewerStyle(),
 visibility:{models:[{modelId:'model-Z',revisionId:'revision-Z',visible:false},{modelId:'model-A',revisionId:'revision-A',visible:true}],manualHidden:[ref()],tools:[{kind:'hide',scope:'similar',targets:[ref('wall-B'),ref()]}]},
 floor:{kind:'all'},sections:[{kind:'plane',axis:'Y',position:[0,1,0],normal:[0,-1,0],flipped:false,helpersVisible:true}],
};}

test('viewpoint snapshots preserve owned semantic visibility and canonical fixed sources without mutable input aliases',()=>{
 assert.equal(typeof api.createViewpointSnapshot,'function');
 const input=snapshot(),saved=api.createViewpointSnapshot(input);
 assert.equal(saved.binding.sources[0].modelId,'model-A');
 assert.deepEqual(saved.visibility.manualHidden,[ref()]);
 assert.equal(saved.visibility.tools[0].scope,'similar');
 assert.equal(saved.visibility.tools[0].targets.length,2);
 assert(!('measurements' in saved));assert(!('id' in saved.sections[0]));
 assert(Object.isFrozen(saved)&&Object.isFrozen(saved.visibility.tools[0].targets));
 input.camera.position[0]=999;input.binding.sources[0].placement[12]=999;
 assert.equal(saved.camera.position[0],1);assert.equal(saved.binding.sources[1].placement[12],0);
});

test('similar selection isolation preserves its exact full semantic set without pretending to be one component',()=>{
 const input=snapshot();input.visibility.tools=[{kind:'isolate',scope:'similar',targets:[ref('wall-B'),ref()]}];
 const saved=api.createViewpointSnapshot(input);
 assert.equal(saved.visibility.tools[0].scope,'similar');
 assert.deepEqual(saved.visibility.tools[0].targets,[ref(),ref('wall-B')]);
 input.visibility.tools[0].scope='component';
 assert.throws(()=>api.createViewpointSnapshot(input),/exact semantic target/);
});

test('a shared floor resolves by exact source GUID tuples after aliases, labels and source order change',()=>{
 assert.equal(typeof api.captureFloorBinding,'function');assert.equal(typeof api.resolveFloorId,'function');
 const identities={A:{modelId:'model-A',revisionId:'r-A'},S:{modelId:'model-S',revisionId:'r-S'},X:{modelId:'model-S',revisionId:'r-S'},Y:{modelId:'model-A',revisionId:'r-A'}};
 const entry=modelKey=>({modelKey,spatialIdentity:{buildingGuid:'building-guid',storeyGuid:'storey-guid',source:'IFC_RELATIONS'}});
 const before={floorOptions:[{id:'old-node-key',name:'B1',sourceFloors:[entry('S'),entry('A')]}]};
 const saved=api.captureFloorBinding('old-node-key',before,key=>identities[key]);
 assert.deepEqual(saved,{kind:'storey',sources:[{...identities.A,buildingGuid:'building-guid',storeyGuid:'storey-guid'},{...identities.S,buildingGuid:'building-guid',storeyGuid:'storey-guid'}]});
 const after={floorOptions:[{id:'new-runtime-key',name:'renamed floor',sourceFloors:[entry('Y'),entry('X')]}]};
 assert.equal(api.resolveFloorId(saved,after,key=>identities[key]),'new-runtime-key');
 assert(Object.isFrozen(saved.sources));
});

test('sparse geometry arrays and temporary measurement tools cannot become portable viewpoint state',()=>{
 const sparse=snapshot();sparse.camera.position=[,2,3];
 assert.throws(()=>api.createViewpointSnapshot(sparse),/camera.position/);
 const translation=snapshot();delete translation.binding.sources[0].placement[12];
 assert.throws(()=>api.createViewpointSnapshot(translation),/placement/);
 const cuts=snapshot();cuts.sections=new Array(1);
 assert.throws(()=>api.createViewpointSnapshot(cuts),/sections/);
 const dimensions=snapshot();dimensions.visibility.tools=[{kind:'dimensions',scope:'component',targets:[ref()]}];
 assert.throws(()=>api.createViewpointSnapshot(dimensions),/tool/);
 const measurements=snapshot();measurements.measurements=[];
 assert.throws(()=>api.createViewpointSnapshot(measurements,{validateMeasurements:v=>v}),/unknown/);
});

test('tagged section and floor DTOs reject accessor discriminators without invoking them',()=>{
 let calls=0;
 for(const field of ['sections','floor']){
  const value=snapshot(),tag={};Object.defineProperty(tag,'kind',{enumerable:true,get(){calls++;return 'plane';}});
  value[field]=field==='sections'?[tag]:tag;
  assert.throws(()=>api.createViewpointSnapshot(value));
 }
 assert.equal(calls,0);
});

test('source ordering is locale independent and preserves opaque identifier case',()=>{
 const saved=api.validateViewpointBinding({projectId:'503',sources:[source('model-a'),source('model-A')]});
 assert.deepEqual(saved.sources.map(v=>v.modelId),['model-A','model-a']);
});

test('opaque source identities reject whitespace instead of rewriting the bound identity',()=>{
 assert.throws(()=>api.validateViewpointBinding({projectId:' 503',sources:[source()]}));
 assert.throws(()=>api.validateViewpointBinding({projectId:'503',sources:[source('model-A ')]}));
});

test('fixed geometry facts, complete styles and independent visibility are strict rather than silently repaired',()=>{
 const unknown=snapshot();unknown.binding.sources[0].geometryScale=null;
 const saved=api.createViewpointSnapshot(unknown);assert.equal(api.assertViewpointBinding(saved,unknown.binding),true);
 const calibrated=structuredClone(unknown.binding);calibrated.sources[0].geometryScale=1;
 assert.throws(()=>api.assertViewpointBinding(saved,calibrated),error=>error.code==='VIEWPOINT_BINDING_MISMATCH');
 for(const mutate of [v=>v.camera.position.fill(Infinity),v=>v.camera.up=[0,0,0],v=>delete v.appearance.palette.PIPE,v=>v.appearance.categoryOpacity.PIPE=1.1,v=>v.appearance.paletteVersion=2,v=>v.visibility.models.pop(),v=>v.visibility.manualHidden[0].modelId='foreign',v=>v.binding.sources.push(structuredClone(v.binding.sources[0]))]){
  const input=snapshot();mutate(input);assert.throws(()=>api.createViewpointSnapshot(input));
 }
});

test('sections enforce the aggregate plane budget and never persist runtime ids or control ranges',()=>{
 const box={kind:'box',bounds:{min:[0,0,0],max:[1,1,1]},helpersVisible:false};
 const atLimit=snapshot();atLimit.sections=Array.from({length:4},()=>structuredClone(box));
 assert.equal(api.createViewpointSnapshot(atLimit).sections.length,4);
 atLimit.sections.push(structuredClone(box));assert.throws(()=>api.createViewpointSnapshot(atLimit),/24/);
 for(const field of ['id','controls','worldAnchor']){
  const input=snapshot();input.sections[0][field]='runtime-only';assert.throws(()=>api.createViewpointSnapshot(input));
 }
 const line=snapshot();line.sections=[{kind:'line',start:[0,0,0],end:[1,0,0],normal:[1,0,0],flipped:false,helpersVisible:false}];
 assert.throws(()=>api.createViewpointSnapshot(line),/perpendicular/);
});

test('floor capture and restoration reject missing GUIDs or ambiguous tuples instead of guessing names',()=>{
 const model={modelId:'m',revisionId:'r'},spatialIdentity={buildingGuid:'building',storeyGuid:'storey',source:'IFC_RELATIONS'};
 const data={floorOptions:[{id:'node-1',name:'B1',spatialIdentity}]};
 const saved=api.captureFloorBinding('node-1',data,()=>model);
 assert.equal(api.resolveFloorId(saved,{floorOptions:[{id:'node-2',name:'not B1',spatialIdentity}]},()=>model),'node-2');
 const missing={floorOptions:[{id:'node-1',name:'B1',spatialIdentity:{...spatialIdentity,storeyGuid:null}}]};
 assert.throws(()=>api.captureFloorBinding('node-1',missing,()=>model),error=>error.code==='VIEWPOINT_FLOOR_UNAVAILABLE');
 assert.throws(()=>api.resolveFloorId(saved,missing,()=>model),error=>error.code==='VIEWPOINT_FLOOR_UNAVAILABLE');
 assert.throws(()=>api.resolveFloorId(saved,{floorOptions:[...data.floorOptions,{id:'node-2',spatialIdentity}]},()=>model),error=>error.code==='VIEWPOINT_FLOOR_AMBIGUOUS');
});

test('transactional section restoration can validate section semantics without a fabricated camera or model snapshot',()=>{
 assert.equal(typeof api.validateViewpointSections,'function');
 const input=snapshot().sections,sections=api.validateViewpointSections(input);
 assert(Object.isFrozen(sections)&&Object.isFrozen(sections[0].normal));
 input[0].position[0]=999;assert.equal(sections[0].position[0],0);
 assert.throws(()=>api.validateViewpointSections([{...sections[0],id:'section-1'}]));
});

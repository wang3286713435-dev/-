import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
import {resolveViewerStyle} from '../src/viewer-colors.mjs';
import {createViewpointSnapshot,assertViewpointBinding} from '../src/viewer-viewpoint-state.mjs';
import {compileViewerVisibility} from '../src/viewer-live-viewpoint.mjs';
import {applyViewerViewpointDelta} from '../src/viewer-viewpoint-delta.mjs';

const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
const body=source.slice(source.indexOf('function measureReviewSync('),source.indexOf('function captureReviewImage('));
const snapshot=()=>createViewpointSnapshot({schemaVersion:'bim-viewer-viewpoint/1',binding:{projectId:'503',sources:[{modelId:'m',revisionId:'r',fragmentSha256:'a'.repeat(64),placement:[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1],geometryScale:1}]},
 camera:{position:[1,2,3],target:[0,0,0],up:[0,1,0],fov:50,zoom:1},appearance:resolveViewerStyle(),
 visibility:{models:[{modelId:'m',revisionId:'r',visible:true}],manualHidden:[],tools:[]},floor:{kind:'all'},sections:[]});
function fixture(){
 const previous=snapshot(),log=[],vector=initial=>({value:[...initial],fromArray(value){this.value=[...value];},toArray(){return [...this.value];}}),camera={position:vector(previous.camera.position),up:vector(previous.camera.up),lookAt(){log.push('camera');},updateProjectionMatrix(){},updateMatrixWorld(){}},root={inert:false},controls={enabled:true,target:vector(previous.camera.target)};
 let failMaterial=false;
 const env={performance,AbortController,AbortSignal,DOMException,createViewpointSnapshot,assertViewpointBinding,compileViewerVisibility,applyViewerViewpointDelta,resolveViewerStyle,
  reviewRestoring:false,reviewRestoreDone:null,graphicsPhaseAbort:new AbortController(),lifetime:new AbortController(),viewerAbort:new AbortController(),reviewLiveContext:()=>({binding:previous.binding,sources:[{binding:previous.binding.sources[0],key:null,object:{visible:true}}]}),resolveFloorId:()=>'',componentData:{},
  reviewMeasurements:{getState:()=>({hasMeasurements:false}),setMode(){},clear(){log.push('measurements.clear');}},componentTools:{find:()=>null,checkpoint:()=>()=>log.push('tools.rollback'),list:()=>[],setManualHidden(){log.push('tools');},activate(){},close(){}},
  window:{confirm:()=>true,clearTimeout(){}},captureReviewViewpointFrom:()=>previous,dimensionBounds:null,model:{box:{isEmpty:()=>false}},toolRevisionKey:()=> 'fixed',
  root,camera,controls,clearViewerOrbitInertia(){},syncDynamicCameraClipping(){},renderLoop:{request(){},async afterNextRender(){return true;}},selectionController:{async clear(){log.push('selection');}},selectedComponent:null,inspectSelection(){},toolOverlay:{closeMenu(){}},federatedModel:null,
  levelOrbit:null,idleWarmup:null,roamStreaming:{async settled(){await env.handoff;},getState:()=>({status:'EXITING'})},
  roamWarmup:{cancel(){},async drain(){return true;}},ambientOcclusion:{suspend(){}},graphicsRecovery:null,document:{hidden:false},
  syncRoamButton(){},
  componentPanels:{getBrowseFilters:()=>env.filters??{},setBrowseFilters(filters){log.push('floor');env.appliedFilters=filters;}},
  floorSceneFilter:{setFilter(){}},geometryLocalIds:new Set(),sectionTools:{replace(value){log.push('sections');env.appliedSections=value;}},
  async applyPaletteToModel(){log.push('palette');},coveringDepthController:{apply(){log.push('covering');}},async applyModelMaterialStyle(){log.push('materials');await env.materialGate;if(failMaterial){failMaterial=false;throw new Error('controlled material failure');}},
  async applyEffectiveVisibility(options){log.push('visibility');env.visibilityOptions=options;return true;},async waitReviewDisplay(){},fragmentsRefresh:{async forceSettled(){log.push('fragments');await env.nativeIdle;return true;}},modelOpacityInput:{},modelOpacityValue:{},renderColorPanel(){},syncFederationPanel(){},syncToolOverlay(){},scheduleSectionAppearance(){},emitViewerState(){},
  viewerStyle:previous.appearance,appearanceGeneration:0,roamControls:{exit(){}},cancelLineSection:null,cancelComponentFocus(){},beginComponentAction(){},groupColorTimers:new Map(),selectionColorTimer:null,modelOpacityTimer:null,modelOpacityDirty:false,modelOpacityVersion:0,
  groupPaintQueue:Promise.resolve(),groupVisibilityQueue:Promise.resolve(),toolQueue:Promise.resolve(),fragments:{models:{list:new Map()}},axisDimensions:{clear(){}},status:{textContent:''},viewerDisposed:false,
 };
 const context=vm.createContext(env);vm.runInContext(body,context);
 return {previous,log,camera,root,controls,env,restore:context.restoreReviewViewpoint,failNextMaterial(){failMaterial=true;}};
}

test('the actual main restore moves a camera-only saved view without whole-model material or visibility writes',async()=>{
 const f=fixture(),next=structuredClone(f.previous);next.camera.position=[9,8,7];
 assert.equal(await f.restore(next),true);assert.deepEqual(f.camera.position.value,[9,8,7]);
 assert.deepEqual(f.log,['camera','selection','fragments','measurements.clear']);assert.equal(f.root.inert,false);assert.equal(f.controls.enabled,true);
});

test('a real main restore failure restores the previous camera, appearance and sections before releasing input',async()=>{
 const f=fixture(),next=structuredClone(f.previous);next.camera.position=[9,8,7];next.appearance.opacity=.5;f.failNextMaterial();
 await assert.rejects(f.restore(next),/controlled material failure/);
 assert.deepEqual(f.camera.position.value,f.previous.camera.position);assert.equal(f.env.viewerStyle.opacity,1);
 assert.equal(JSON.stringify(f.env.appliedSections),'[]');assert(f.log.includes('tools.rollback'));assert(f.log.includes('visibility'));assert(f.log.includes('fragments'));assert(!f.log.includes('measurements.clear'));
 assert.equal(f.root.inert,false);assert.equal(f.controls.enabled,true);assert.equal(f.env.reviewRestoring,false);
});

test('opening a saved view with the same floor explicitly clears transient filters', async () => {
 const f=fixture();
 f.env.filters={floorId:'',sourceKey:'A',systemId:'system:["A",7]'};
 assert.equal(await f.restore(f.previous),true);
 assert.deepEqual(JSON.parse(JSON.stringify(f.env.appliedFilters)),{floorId:''});
 assert(f.log.includes('visibility'));
});

test('a failed saved view restore returns the current temporary filter to the panel', async () => {
 const f=fixture(),next=structuredClone(f.previous);
 f.env.filters={floorId:'',sourceKey:'A',systemId:'system:["A",7]'};
 next.appearance.opacity=.5;f.failNextMaterial();
 await assert.rejects(f.restore(next),/controlled material failure/);
 assert.deepEqual(JSON.parse(JSON.stringify(f.env.appliedFilters)),f.env.filters);
});


test('saved viewpoint waits for the roam handoff and holds input until restored sources are idle', async () => {
 const f=fixture(),next=structuredClone(f.previous);next.camera.position=[9,8,7];
 const handoff=Promise.withResolvers(),idle=Promise.withResolvers();f.env.handoff=handoff.promise;f.env.nativeIdle=idle.promise;
 const restoring=f.restore(next);let finished=false;restoring.then(()=>{finished=true;});
 await new Promise(resolve=>setImmediate(resolve));
 assert.deepEqual(f.camera.position.value,f.previous.camera.position);assert.equal(f.root.inert,true);
 handoff.resolve();await new Promise(resolve=>setImmediate(resolve));
 assert.deepEqual(f.camera.position.value,[9,8,7]);assert.equal(f.root.inert,true);assert.equal(finished,false);
 idle.resolve();assert.equal(await restoring,true);assert.equal(f.root.inert,false);
});


test('a graphics loss during saved-view writes cancels further activity and releases input ownership before rebuild', async () => {
 const f=fixture(),next=structuredClone(f.previous);next.appearance.opacity=.5;
 const gate=Promise.withResolvers();f.env.materialGate=gate.promise;
 const restoring=f.restore(next);const cancelled=assert.rejects(restoring,{name:'AbortError'});
 await new Promise(resolve=>setImmediate(resolve));assert(f.log.includes('materials'));
 f.env.graphicsRecovery={isUnavailable:()=>true};f.env.graphicsPhaseAbort.abort();gate.resolve();
 await cancelled;
 assert(!f.log.includes('fragments'));assert(!f.log.includes('tools.rollback'));
 assert.equal(f.controls.enabled,false);assert.equal(f.env.reviewRestoreDone,null);
});


test('changing a loaded discipline in a saved viewpoint only reconciles the changed component mask', async () => {
 const f=fixture(),next=structuredClone(f.previous);next.visibility.models[0].visible=false;
 assert.equal(await f.restore(next),true);
 assert.equal(f.env.visibilityOptions.force,false);
});

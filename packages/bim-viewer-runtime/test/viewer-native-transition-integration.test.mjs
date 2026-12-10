import {installDisplayOpacityHarness} from './fixtures/display-opacity-harness.mjs';
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';
import { createViewerFloorFilter } from '../src/viewer-floor-filter.mjs';

const source = await readFile(new URL('../src/main.js', import.meta.url), 'utf8');

test('native transition keeps the old frame through target preparation and retains selection, user opacity and hidden intent', async () => {
 const events = [], target = {}, hidden = new Set([13]);
 const context = vm.createContext({floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,geometryUnitBinding:{unit:null},bindGeometryUnit:()=>({unit:null}),closeTools(){},mobileViewport:()=>false,revealFocusedMobileCanvas(){},canvas:{},
 displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},

  federatedModel:null, ghostIsolation:null, viewerDisposed: false, model: target, explosion: 0, semanticTransition: null, semanticTransitionAbort: null, AbortController,
  document: { hidden: false, documentElement: { dataset: {} } }, matchMedia: () => ({ matches: false }),
  nativeExplosion: { getWorldOffsets: async () => new Map([[11, [1, 2, 3]]]) },
  verifiedMaterialOpacity: { sourceOpacityGroups: [{ opacity: 1, localIds: [11] }, { opacity: .3, localIds: [12] }] },
  selectedComponent: { localIds: [11] }, viewerStyle: { selectionColor: '#FFD400' },
  hiddenLocalIds: hidden, baseColorForLocalId: () => '#123456',
  fragments: { update: async () => events.push('update'), models: { forceUpdateFinish: async () => events.push('drain') } },
  renderer: { render: () => events.push('render') }, scene: {}, camera: {}, preparationFrame: { clear: () => events.push('uncover') },
  createSemanticExplosionAnimation: async options => {
   assert.equal(options.model, target);
   assert.equal(options.styleFor(11, {}).color, '#FFD400'); assert.equal(options.styleFor(11, {}).opacity, 1);
   assert.equal(options.styleFor(12, {}).color, '#123456'); assert.equal(options.styleFor(12, {}).opacity, 1);
   assert.equal(options.isVisible(13), false);
   await options.settle();
   assert.equal(events.includes('uncover'), false, 'target preparation must remain covered');
   return { async play({ fromProgress, targetProgress, onStart }) {
    assert.equal(fromProgress, 0); assert.equal(targetProgress, .5);
    options.requestRender(); onStart(); events.push('motion');
    return { status: 'COMPLETED', frameCount: 25, actualDurationMs: 430, timelineElapsedMs: 420, restored: true };
   }, dispose() { events.push('dispose'); } };
  },
 });
 const start = source.indexOf('async function playNativeExplosionTransition(');
 assert(start >= 0, 'native rebind must have a semantic transition adapter');
 installDisplayOpacityHarness(context);
 vm.runInContext('function renderViewerFrame(){renderer.render(scene,camera);}'+source.slice(start, source.indexOf('\nasync function rebindNativeRenderModel(', start)) + '\nglobalThis.play = playNativeExplosionTransition;', context);
 await context.play(.5);
 assert.deepEqual(events.slice(0, 5), ['update', 'drain', 'render', 'uncover', 'motion']);
 assert(events.includes('dispose')); assert.equal(events.at(-1), 'uncover');
 assert.equal(context.semanticTransition, null, 'temporary transition ownership must be released');
 assert.equal(context.document.documentElement.dataset.explosionAnimationFrames, '25');
});

test('releasing a model during preparation aborts its factory and fences late UI/frame writes', async () => {
 const events = []; let finishPreparation, captured;
 const roamButton={disabled:false};
 const context = vm.createContext({reviewMeasurements:null,roamControls:{exit(){events.push('roam-exit');}},floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,geometryUnitBinding:{unit:null},bindGeometryUnit:()=>({unit:null}),closeTools(){},mobileViewport:()=>false,revealFocusedMobileCanvas(){},canvas:{},
 displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},
 federatedModel:null, ghostIsolation:null, viewerDisposed: false, model: {},
  window:{clearTimeout(){}},sectionAppearanceTimer:null,sectionCardAnchors:new Map(),cancelLineSection:null,selectionAnchorGeneration:0,componentTools:null,axisDimensions:{clear(){}},dimensionBounds:null,toolAnchors:new Map(),toolWorldOffsets:new Map(),
  toolOverlay:{setSelection(){},setTools(){}},sectionTools:{getState:()=>[]}, explosion: 0, semanticTransition: null,
  semanticTransitionAbort: null, AbortController, document: { hidden: false, documentElement: { dataset: {} },querySelector:()=>roamButton },
  matchMedia: () => ({ matches: false }), nativeExplosion: { getWorldOffsets: async () => new Map([[11, [1, 0, 0]]]) },
  verifiedMaterialOpacity: { sourceOpacityGroups: [{ opacity: 1, localIds: [11] }] },
  selectedComponent: null, viewerStyle: {}, hiddenLocalIds: new Set(), baseColorForLocalId: () => '#123456',
  fragments: {}, renderer: { render: () => events.push('render') }, scene: {}, camera: {},
  preparationFrame: { clear: () => events.push('clear') },
  createSemanticExplosionAnimation: options => { captured = options; return new Promise(resolve => { finishPreparation = resolve; }); },
 });
 const start = source.indexOf('async function playNativeExplosionTransition(');
 const releaseStart = source.indexOf('async function releaseModel() {');
 const releaseEnd = source.indexOf('  await nativeExplosion?.dispose()', releaseStart);
 assert(releaseStart >= 0 && releaseEnd > releaseStart, 'release preparation ends before native controller disposal');
 installDisplayOpacityHarness(context);
 vm.runInContext('function renderViewerFrame(){renderer.render(scene,camera);}'+source.slice(start, source.indexOf('\nasync function rebindNativeRenderModel(', start))
  + '\nglobalThis.play=playNativeExplosionTransition;\n' + source.slice(releaseStart, releaseEnd)
  + '\n}\nglobalThis.releasePreparation=releaseModel;', context);
 const operation = context.play(.5); for (let i = 0; i < 12; i++) await Promise.resolve();
 assert(captured?.signal, 'the mounted Viewer must expose its preparation cancellation to the factory');
 await context.releasePreparation(); assert.equal(captured.signal.aborted, true);assert.equal(roamButton.disabled,true);assert(events.includes('roam-exit'));
 context.model = {}; context.document.documentElement.dataset.explosionAnimationState = 'new-model';
 const clearCount = events.filter(x => x === 'clear').length;
 finishPreparation({ play() { throw new Error('stale animation must not play'); }, cancel() { events.push('cancel'); }, dispose() { events.push('dispose'); } });
 await operation;
 assert.equal(context.document.documentElement.dataset.explosionAnimationState, 'new-model');
 assert.equal(events.filter(x => x === 'clear').length, clearCount, 'old finally must not clear a successor frame hold');
 assert.equal(context.semanticTransition, null); assert(events.includes('dispose'));
});

test('dimension anchors follow visible semantic explosion progress without starting another frame loop', async()=>{
 const moves=[], model={};let saved;
 const context=vm.createContext({floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,federatedModel:null,viewerDisposed:false,model,explosion:0,semanticTransition:null,semanticTransitionAbort:null,AbortController,
  document:{hidden:false,documentElement:{dataset:{}}},matchMedia:()=>({matches:false}),
  nativeExplosion:{getWorldOffsets:async()=>new Map([[11,[4,0,0]]])},verifiedMaterialOpacity:{sourceOpacityGroups:[]},selectedComponent:null,
  componentTools:{find:()=>({target:{localIds:[11,12]}})},toolWorldOffsets:new Map([[11,[4,0,0]],[12,[4,0,0]]]),
  axisDimensions:{setOffset:(offset,options)=>moves.push({offset:[...offset],render:options.render})},
  fragments:{},viewerStyle:{},ghostIsolation:null,hiddenLocalIds:new Set(),baseColorForLocalId:()=> '#123456',
  renderer:{render(){}},scene:{},camera:{},preparationFrame:{clear(){}},
  createSemanticExplosionAnimation:async options=>{saved=options;return {async play(){for(const coefficient of [-.5,-.25,0])options.onFrame({coefficient});return {status:'COMPLETED'};},dispose(){}};},
 });
 const start=source.indexOf('async function playNativeExplosionTransition('),offset=source.indexOf('function offsetFor(');
 installDisplayOpacityHarness(context);
 vm.runInContext(source.slice(offset,source.indexOf('\nfunction anchorFor(',offset))+source.slice(start,source.indexOf('\nasync function rebindNativeRenderModel(',start))+'\nglobalThis.play=playNativeExplosionTransition;',context);
 await context.play(.5);
 assert.deepEqual(moves,[{offset:[0,0,0],render:false},{offset:[1,0,0],render:false},{offset:[2,0,0],render:false}]);
 context.model={};saved.onFrame({coefficient:0});assert.equal(moves.length,3,'old animation cannot move the new model annotation');
});

test('temporary Wire style uses the current user opacity consistently for all source and template alpha values',async()=>{
 let style,ghostTarget=null;
 const context=vm.createContext({floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,federatedModel:null,viewerDisposed:false,model:{},explosion:0,semanticTransition:null,semanticTransitionAbort:null,AbortController,
  document:{hidden:false,documentElement:{dataset:{}}},matchMedia:()=>({matches:false}),
  nativeExplosion:{getWorldOffsets:async()=>new Map()},verifiedMaterialOpacity:{sourceOpacityGroups:[{opacity:.3,localIds:[10]}],
   sourceMinimumOpacityGroups:[{opacity:.3,localIds:[10]},{opacity:.2,localIds:[11]},{opacity:0,localIds:[12]},{opacity:.02,localIds:[13]}]},
  selectedComponent:null,componentTools:null,fragments:{},viewerStyle:{selectionColor:'#ffd400',opacity:.45},
  ghostIsolation:{target:()=>ghostTarget},hiddenLocalIds:new Set(),baseColorForLocalId:()=> '#123456',
  renderer:{render(){}},scene:{},camera:{},preparationFrame:{clear(){}},
  createSemanticExplosionAnimation:async options=>{style=options.styleFor;return {async play(){return {status:'COMPLETED'};},dispose(){}};},
 });
 const start=source.indexOf('async function playNativeExplosionTransition(');
 installDisplayOpacityHarness(context);
 vm.runInContext('function renderViewerFrame(){renderer.render(scene,camera);}'+source.slice(start,source.indexOf('\nasync function rebindNativeRenderModel(',start))+'\nglobalThis.play=playNativeExplosionTransition;',context);
 await context.play(.5);
 for(const templateAlpha of [.8,1]){
  const template={uniforms:{lodOpacity:{value:templateAlpha}}};
  for(const id of [10,11,12,13])assert.equal(style(id,template).opacity,.45);
  ghostTarget=[10];assert.equal(style(10,template).opacity,.45);for(const id of [11,12,13])assert.equal(style(id,template).opacity,.06);ghostTarget=null;
 }
});

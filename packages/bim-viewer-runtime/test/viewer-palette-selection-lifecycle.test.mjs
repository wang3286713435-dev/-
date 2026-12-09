import {installDisplayOpacityHarness} from './fixtures/display-opacity-harness.mjs';
import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
import * as THREE from 'three';
import {NativeSelectionController} from '../src/native-selection-controller.mjs';
import {DEFAULT_PALETTE,resolveViewerStyle} from '../src/viewer-colors.mjs';
const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
const section=(start,end)=>{const at=source.indexOf(start);return at<0?'':source.slice(at,source.indexOf(end,at+start.length))};
async function harness(){
 const colors=new Map(),alpha=new Map([[11,.72],[12,.72]]),colorSnapshots=[];
 const model={async setColor(ids,color){ids.forEach(id=>colors.set(id,color.getHexString()))}};
 let context;
 const controller=new NativeSelectionController({model,fragments:{update:async()=>{}},
  resolveBaseColor:()=>context.viewerStyle.palette.PIPE,createColor:value=>new THREE.Color(value)});
 context=vm.createContext({refreshInteractiveAppearance:async()=>{}, displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},
THREE,model,selectionController:controller,appliedBaseColors:new Map(),componentPanels:{refreshColors(){colorSnapshots.push(new Map(context.appliedBaseColors));}},
  viewerStyle:resolveViewerStyle({palette:{...DEFAULT_PALETTE,PIPE:'#123456'},selectionColor:'#FFD500'}),
  DEFAULT_PALETTE,resolveViewerStyle,nativeExplosion:null,viewerDisposed:false,selectedComponent:{stableId:'B',localIds:[12]},
  categoryIndex:{groups:new Map([['PIPE',[11,12]]])},groupPaintQueue:Promise.resolve(),appearanceGeneration:0,
  groupLabel:()=> '管道',status:{},persistViewerStyle(){},renderColorPanel(){},coveringDepthController:{async apply(){},scanCurrentMaterials(){}},
  applyModelMaterialStyle:async()=>{},fragmentsRefresh:{force:async()=>{}},renderLoop:{request(){}},
 });
 installDisplayOpacityHarness(context);
 vm.runInContext(`${section('async function reapplyCurrentSelection(', '\nasync function applyCurrentSelectionColor(')}
 ${section('async function applyPaletteToModel(', '\nfunction updatePalettePreference(')}
 ${section('function applyGroupColor(', '\nfunction scheduleGroupColor(')}
 ${section('async function resetAllColors(', '\nfunction renderColorPanel(')}
 globalThis.group=applyGroupColor;globalThis.reset=resetAllColors;`,context);
 await controller.select({stableId:'B',localIds:[12],color:'#FFD500'});
 return{context,controller,model,colors,alpha,colorSnapshots};
}

test('updating the selected category keeps B highlighted and clear restores its new category base',async()=>{
 const{context,controller,colors,alpha,colorSnapshots}=await harness();
 await context.group('PIPE');
 assert.equal(colors.get(12),'ffd500','category RGB cannot overwrite the current B highlight');
 assert.equal(colors.get(11),'123456');
 assert.equal(context.appliedBaseColors.get(12),'#123456','the tree color records the committed category base rather than the B highlight');
 assert.equal(colorSnapshots.at(-1).get(11),'#123456','the tree is refreshed after the category paint commits');
 await controller.clear();
 assert.equal(colors.get(12),'123456','clear must restore the latest palette, not its previous color');
 assert.equal(alpha.get(12),.72);
});

test('resetting all colors keeps B selected in the default highlight and clear restores default category RGB',async()=>{
 const{context,controller,colors}=await harness();
 await context.reset();
 assert.equal(controller.current.stableId,'B');
 assert.equal(colors.get(12),'ffd400');
 assert.equal(context.appliedBaseColors.get(12),DEFAULT_PALETTE.PIPE,'reset commits the default base independently from the current highlight');
 await controller.clear();
 assert.equal(colors.get(12),DEFAULT_PALETTE.PIPE.slice(1).toLowerCase());
});

test('a failed category paint leaves its tree color unknown instead of showing a stale or uncommitted preference',async()=>{
 const{context,controller,model,colors,alpha,colorSnapshots}=await harness();
 await context.group('PIPE');
 assert.equal(context.appliedBaseColors.get(11),'#123456');
 context.viewerStyle.palette.PIPE='#654321';
 model.setColor=async()=>{throw new Error('native color write failed');};
 await context.group('PIPE');
 assert.match(context.status.textContent,/颜色更新失败/);
 assert.equal(context.appliedBaseColors.has(11),false,'a failed write cannot retain a misleading committed tree color');
 assert.equal(context.appliedBaseColors.has(12),false,'selected owners use the same unknown base-color state');
 assert.equal(colorSnapshots.at(-1).has(11),false,'the tree is notified that the color is unknown');
 assert.equal(colors.get(11),'123456','the failed preference was not painted onto the native model');
 assert.equal(colors.get(12),'ffd500','the already committed B highlight survives the failed base-color write');
 assert.equal(controller.current.stableId,'B');assert.equal(alpha.get(12),.72);
});

test('native rebind rechecks appearance changes during its final visible refresh rounds', async () => {
 const painted = [];
 let context, refreshes = 0;
 const next = { modelId: 'delta', getItemsIdsWithGeometry: async () => [11],
  useCamera() {}, object: { updateMatrixWorld() {} }, box: new THREE.Box3(new THREE.Vector3(), new THREE.Vector3(1, 1, 1)),
  resetVisible: async () => {}, onViewUpdated: { add() {} } };
 context = vm.createContext({refreshInteractiveAppearance:async()=>{}, displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},
 THREE, appliedBaseColors:new Map(),componentPanels:{refreshColors(){}},sectionTools:{getPlanes:()=>[]},componentTools:null,axisDimensions:{},syncToolOverlay(){},syncSelectionMenu(){},viewerDisposed: false, geometryLocalIds: new Set([11]),
  model: null, modelViewRenderListener: null, coveringDepthController: null,
  modelMaterialStyle: null, selectionController: null, camera: {}, modelDiagonal: 0,
  precisionMode: false, precisionDesired: false, document: { documentElement: { dataset: {} } },
  hiddenLocalIds: new Set(), verifiedMaterialOpacity: { sourceOpacityGroups: [], skippedMixedIds: [] },
  createModelMaterialStyleController: () => ({}), CoveringDepthPriorityController: class { async apply() {} scanCurrentMaterials() {} },
  coveringPriorityLocalIds: () => [], RenderedFaces: { ONE: 1 }, NativeSelectionController: class {},
  baseColorForLocalId() {}, appearanceGeneration: 0, viewerStyle: { palette: { PIPE: '#111111', COVERING: '#222222' } },
  applyPaletteToModel: async () => painted.push(context.viewerStyle.palette.PIPE),
  applyModelMaterialStyle: async () => {}, selectedComponent: null,
  fragmentsRefresh: { async force() { if (++refreshes === 1) {
   context.viewerStyle.palette.PIPE = '#ABCDEF'; context.appearanceGeneration++;
  } } }, playNativeExplosionTransition: async () => {}, preparationFrame: { capture() {} },
  explosion: 0, displayVersion: 0, syncDynamicCameraClipping() {}, renderLoop: { request() {} },
 });
 installDisplayOpacityHarness(context);
 vm.runInContext(`${section('async function rebindNativeRenderModel(', '\nasync function animateExplosion(')}
 globalThis.rebind = rebindNativeRenderModel;`, context);
 await context.rebind(next, { progress: .5 });
 assert.equal(painted.at(-1), '#ABCDEF', 'busy rebind must commit the newest appearance before becoming idle');
 assert.equal(painted.length, 2);
 assert.equal(refreshes, 4);
});

test('native rebind animates once after target appearance settles and catches a preference changed during motion', async () => {
 const events = [];
 let context;
 const next = { modelId: 'delta', getItemsIdsWithGeometry: async () => [11], useCamera() {},
  object: { updateMatrixWorld() {} }, box: new THREE.Box3(new THREE.Vector3(), new THREE.Vector3(1, 1, 1)),
  resetVisible: async () => {}, onViewUpdated: { add() {} } };
 context = vm.createContext({refreshInteractiveAppearance:async()=>{}, displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},
 THREE, appliedBaseColors:new Map(),componentPanels:{refreshColors(){}},sectionTools:{getPlanes:()=>[]},componentTools:null,axisDimensions:{},syncToolOverlay(){},syncSelectionMenu(){},viewerDisposed: false, geometryLocalIds: new Set([11]),
  model: null, modelViewRenderListener: null, coveringDepthController: null, modelMaterialStyle: null,
  selectionController: null, camera: {}, modelDiagonal: 0, precisionMode: false, precisionDesired: false,
  document: { documentElement: { dataset: {} } }, hiddenLocalIds: new Set(),
  verifiedMaterialOpacity: { sourceOpacityGroups: [], skippedMixedIds: [] },
  createModelMaterialStyleController: () => ({}), CoveringDepthPriorityController: class { async apply() {} scanCurrentMaterials() {} },
  coveringPriorityLocalIds: () => [], RenderedFaces: { ONE: 1 }, NativeSelectionController: class {},
  baseColorForLocalId() {}, appearanceGeneration: 0, viewerStyle: { palette: { PIPE: '#111111', COVERING: '#222222' } },
  applyPaletteToModel: async () => events.push(context.viewerStyle.palette.PIPE), applyModelMaterialStyle: async () => {},
  selectedComponent: null, fragmentsRefresh: { force: async () => events.push('refresh') },
  explosion: 0, displayVersion: 0, syncDynamicCameraClipping() {}, renderLoop: { request() {} },
  preparationFrame: { capture: () => events.push('hold') },
  playNativeExplosionTransition: async target => { events.push(['motion', target]);
   context.viewerStyle.palette.PIPE = '#ABCDEF'; context.appearanceGeneration++; },
 });
 installDisplayOpacityHarness(context);
 vm.runInContext(`${section('async function rebindNativeRenderModel(', '\nasync function animateExplosion(')}
 globalThis.rebind = rebindNativeRenderModel;`, context);
 await context.rebind(next, { progress: .5 });
 assert.equal(events.filter(x => Array.isArray(x)).length, 1, 'real motion must run once per committed target');
 assert.deepEqual(events.slice(0, 4), ['#111111', 'refresh', 'refresh', ['motion', .5]]);
 assert(events.indexOf('#ABCDEF') > 3, 'late palette must be applied after animation before becoming idle');
 assert.equal(events.at(-1), 'hold', 'hold the committed real frame if another native request is queued');
});

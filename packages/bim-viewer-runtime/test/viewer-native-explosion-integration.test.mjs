import {installDisplayOpacityHarness} from './fixtures/display-opacity-harness.mjs';
import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
import * as THREE from 'three';
import {NativeSelectionController} from '../src/native-selection-controller.mjs';
import {createModelMaterialStyleController} from '../src/viewer-material-style.mjs';
const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
const section=(start,end)=>source.slice(source.indexOf(start),source.indexOf(end,source.indexOf(start)+start.length));

test('native exploded picking resolves against the current delta through public raycast without a GPU picker',async()=>{
 const calls=[];
 const context=vm.createContext({refreshInteractiveAppearance:async()=>{}, displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},
clipRefreshPromise:Promise.resolve(),nativeExplosion:{},explosion:.5,gpuPicker:null,camera:{},canvas:{},THREE,
   model:{raycast:async args=>{calls.push(args);return{localId:12}}}});
 const pick=section('    pick: async (point) =>', '\n    resolveLocalId:').trim().replace(/^pick:/,'').replace(/,$/,'');
 installDisplayOpacityHarness(context);
 const fn=vm.runInContext('('+pick+')',context);
 assert.equal((await fn({clientX:11,clientY:22})).localId,12);
 assert.equal(calls.length,1);assert.deepEqual(calls[0].mouse.toArray(),[11,22]);
});

test('rebinding a delta and zero-reloaded base preserves current B, category colors, user opacity and hidden state',async()=>{
 const makeModel=id=>{
  const colors=new Map(),opacity=new Map([[11,1],[12,1],[13,.3]]),visible=new Map();
  return{modelId:id,parentModelId:id==='delta'?'base':null,colors,opacity,visible,
   object:{updateMatrixWorld(){}},box:new THREE.Box3(new THREE.Vector3(),new THREE.Vector3(10,20,30)),
   useCamera(){},getItemsIdsWithGeometry:async()=>[11,12,13],
   resetVisible:async()=>[11,12,13].forEach(id=>visible.set(id,true)),
   setVisible:async(ids,value)=>ids.forEach(id=>visible.set(id,value)),
   setColor:async(ids,color)=>ids.forEach(id=>colors.set(id,color.getHexString())),
   setOpacity:async(ids,value)=>ids.forEach(id=>opacity.set(id,value)),
   onViewUpdated:{add(){},remove(){}},};
 };
 const initial=makeModel('base');
 const context=vm.createContext({refreshInteractiveAppearance:async()=>{}, displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},
THREE,NativeSelectionController,createModelMaterialStyleController,appliedBaseColors:new Map(),componentPanels:{refreshColors(){}},
  sectionTools:{getPlanes:()=>[]},componentTools:null,axisDimensions:{},syncToolOverlay(){},syncSelectionMenu(){},applyGhostIsolation:async()=>{},
  CoveringDepthPriorityController:class{constructor({model,localIds}){this.model=model;this.localIds=localIds}dispose(){}async apply(){await this.model.setOpacity(this.localIds,1)}scanCurrentMaterials(){}},
  RenderedFaces:{ONE:1},camera:{},hiddenLocalIds:new Set([11]),geometryLocalIds:new Set([11,12,13]),
  verifiedMaterialOpacity:{sourceOpacityGroups:[{opacity:1,localIds:[11,12]}],skippedMixedIds:[13]},
  viewerRelationIndex:{prioritizedCoveringIds:new Set([11,13])},
  categoryIndex:{groups:new Map([['OTHER',[11,12,13]]])},viewerStyle:{palette:{OTHER:'#8195A3',COVERING:'#6FA493'},selectionColor:'#FFD400'},
  DEFAULT_PALETTE:{OTHER:'#8195A3'},initial,document:{documentElement:{dataset:{}}},
  baseColorForLocalId:()=> '#8195A3',fragmentsRefresh:{force:async()=>{}},syncDynamicCameraClipping(){},renderLoop:{request(){}},
  playNativeExplosionTransition:async()=>{},preparationFrame:{capture(){}},
 });
 installDisplayOpacityHarness(context);
 vm.runInContext(`let model=initial,selectedComponent={stableId:'latest-B',pickedLocalId:12,localIds:[12]};
 let viewerDisposed=false,modelViewRenderListener=null,coveringDepthController=null,modelMaterialStyle=null,selectionController=null;
 let modelDiagonal=0,precisionMode=false,precisionDesired=false,appearanceGeneration=1,explosion=0,displayVersion=0;
 ${section('function coveringPriorityLocalIds(', '\nasync function buildModelCategoryIndex(')}
 ${section('async function applyPaletteToModel(', '\nfunction updatePalettePreference(')}
 ${section('async function rebindNativeRenderModel(', '\nasync function animateExplosion(')}
 globalThis.rebind=rebindNativeRenderModel;globalThis.getSelection=()=>selectedComponent;`,context);
 for(const[model,progress]of[[makeModel('delta'),.5],[makeModel('base'),0]]){
  await context.rebind(model,{progress});
  assert.equal(context.getSelection().stableId,'latest-B');
  assert.equal(model.colors.get(12),'ffd400');assert.equal(model.colors.get(11),'8195a3');
  assert.equal(context.appliedBaseColors.get(12),'#8195A3','the current rebind commits category base for the tree while B stays highlighted');
  assert.equal(model.opacity.get(11),1);assert.equal(model.opacity.get(12),1);
  assert.equal(model.opacity.get(13),1,'mixed source materials follow the current display opacity');
  assert.equal(model.visible.get(11),false);assert.equal(model.visible.get(12),true);
 }
});

test('disposing while target identity is pending prevents any late model or DOM rebind',async()=>{
 let release;const gate=new Promise(resolve=>{release=resolve;});const calls=[];
 const context=vm.createContext({refreshInteractiveAppearance:async()=>{}, displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},
viewerDisposed:false,geometryLocalIds:new Set([11]),model:null,modelViewRenderListener:null,
  coveringDepthController:null,modelMaterialStyle:null,selectionController:null,camera:{},
  document:{documentElement:{dataset:{}}}});
 installDisplayOpacityHarness(context);
 vm.runInContext(section('async function rebindNativeRenderModel(','\nasync function animateExplosion(')+'\nglobalThis.rebind=rebindNativeRenderModel;',context);
 const next={getItemsIdsWithGeometry:()=>gate,useCamera(){calls.push('camera');throw new Error('released model must not rebind');}};
 const operation=context.rebind(next,{progress:.5});operation.catch(()=>{});
 context.viewerDisposed=true;release([11]);await operation;
 assert.equal(context.model,null);assert.deepEqual(calls,[]);
 assert.deepEqual(Object.keys(context.document.documentElement.dataset),[]);
});

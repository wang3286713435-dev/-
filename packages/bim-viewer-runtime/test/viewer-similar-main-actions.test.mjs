import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {createViewerSimilarSelection,getViewerSelectionToolTarget} from '../src/viewer-similar-selection.mjs';
import {createViewerToolState} from '../src/viewer-tool-state.mjs';

test('main commits real similar selection then applies isolate and hide to the same complete parts, with cancel restoring the anchor',async()=>{
 const source=readFileSync(new URL('../src/main.js',import.meta.url),'utf8');
 const actions=source.slice(source.indexOf('function commitQueuedSelection('),source.indexOf('\nfunction modelToolBounds()'));
 const anchor={stableId:'a',pickedLocalId:1,localIds:[1,2]},group={key:'b2:slabs',stableIds:['a','b','c'],componentCount:3,localIds:[1,2,3,4,5]};
 const tools=createViewerToolState({revisionKey:'fixed',geometryIds:[1,2,3,4,5,6]});tools.setManualHidden([6]);
 const ctx={model:{},viewerDisposed:false,explosionBusy:false,selectedComponent:anchor,similarSelectionTask:null,actionGeneration:0,
  toolQueue:Promise.resolve(),groupVisibilityQueue:Promise.resolve(),dimensionBounds:null,nativeExplosion:{isBusy:()=>false},graphicsRecovery:{isUnavailable:()=>false},
  componentData:{getSimilarGroup:()=>group,getComponent:()=>({source:{modelName:'B2机电'}}),resolveLocalId:()=>({source:{modelName:'B2机电'}})},
  componentPanels:{getBrowseFilters:()=>({floorId:'B2'}),collapseHiddenGroups:ids=>{ctx.collapsed=ids;}},
  activeViewerRequest:{allowedActions:['VIEW_MODEL','VIEW_COMPONENT_LIST']},viewerStyle:{selectionColor:'#FFD400'},
  selectionController:{select:async value=>{ctx.paint=value;return{accepted:true,mode:'NATIVE_COLOR'};},clear:async()=>true},
  componentTools:tools,toolRevisionKey:()=> 'fixed',federatedModel:null,createViewerSimilarSelection,
  currentToolTarget:()=>getViewerSelectionToolTarget(ctx.selectedComponent,{singleLabel:'A'}),
  beginComponentAction:()=>++ctx.actionGeneration,refreshInteractiveAppearance:async()=>{},inspectSelection:()=>{},
  toolOverlay:{setBusy:v=>{ctx.busy=v;}},status:{textContent:''},document:{documentElement:{dataset:{}}},
  coveringDepthController:{scanCurrentMaterials(){}},syncSelectionMenu(){},renderLoop:{request(){}},emitViewerState(){},syncToolOverlay(){},
  closeTools(){},revealFocusedMobileCanvas(){},mobileViewport:()=>false,canvas:{},
  fragmentsRefresh:{force:async()=>{}},applyEffectiveVisibility:async()=>{ctx.hidden=[...tools.hiddenIds()].sort();},
  applyGhostIsolation:async()=>{ctx.isolated=[...tools.find('isolate').target.localIds];return true;},
 };
 const api=new Function('ctx',`with(ctx){${actions};return{selectSimilarComponents,cancelSimilarSelection,dispatchToolCommand};}`)(ctx);
 assert.equal(await api.selectSimilarComponents(),true);
 assert.deepEqual(ctx.paint.localIds,[1,2,3,4,5]);assert.equal(ctx.selectedComponent.componentCount,3);assert.match(ctx.selectedComponent.label,/B2机电.*3/);
 assert.equal(await api.cancelSimilarSelection(),true);assert.deepEqual(ctx.paint.localIds,[1,2]);assert.equal(ctx.selectedComponent.scope,undefined);
 await api.selectSimilarComponents();await api.dispatchToolCommand({type:'isolate'});assert.deepEqual(ctx.isolated,[1,2,3,4,5]);
 await api.dispatchToolCommand({type:'hide'});assert.deepEqual(ctx.hidden,[1,2,3,4,5,6]);assert.deepEqual(ctx.collapsed,['a','b','c']);assert.equal(ctx.selectedComponent,null);assert.equal(ctx.busy,false);
 ctx.selectedComponent=anchor;let first=true;
 ctx.selectionController.select=async value=>{ctx.paint=value;if(first){first=false;ctx.componentPanels.getBrowseFilters=()=>({floorId:'B1'});}return{accepted:true,mode:'NATIVE_COLOR'};};
 assert.equal(await api.selectSimilarComponents(),false);
 assert.equal(ctx.selectedComponent,anchor);assert.deepEqual(ctx.paint.localIds,[1,2],'a filter change after native paint restores the previous single selection');
});

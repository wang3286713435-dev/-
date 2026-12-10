import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
import {NativeSelectionController} from '../src/native-selection-controller.mjs';
import {createViewerToolState} from '../src/viewer-tool-state.mjs';
import {createGhostIsolationController} from '../src/viewer-ghost-isolation.mjs';
import {createViewerFloorFilter} from '../src/viewer-floor-filter.mjs';
import {resolveViewerStyle,resolveItemDisplayOpacity} from '../src/viewer-colors.mjs';

const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
function section(start,end){const first=source.indexOf(start),last=source.indexOf(end,first+start.length);assert(first>=0&&last>first);return source.slice(first,last);}
const deferred=()=>{let resolve;const promise=new Promise(done=>resolve=done);return {promise,resolve};};
function harness(){
 const ids=[1,2,3,4],colors=new Map(ids.map(id=>[id,'#123456'])),opacity=new Map(ids.map(id=>[id,.8])),events=[];
 let blockB=false;const paintStarted=deferred(),paintGate=deferred();
 const model={
  async setColor(localIds,color){for(const id of localIds)colors.set(id,color);if(blockB&&localIds.includes(2)&&color==='#FFD400'){paintStarted.resolve();await paintGate.promise;}},
  async setOpacity(localIds,value){events.push(['opacity',[...localIds],value]);for(const id of localIds)opacity.set(id,value);},
  async setVisible(){},
 };
 const componentTools=createViewerToolState({revisionKey:'p/m/r',geometryIds:ids});
 const context=vm.createContext({model,componentTools,geometryLocalIds:new Set(ids),viewerStyle:resolveViewerStyle({opacity:.8}),
  resolveItemDisplayOpacity,categoryIndex:{itemToGroup:new Map()},selectedComponent:{stableId:'A',pickedLocalId:1,localIds:[1]},componentData:null,federatedModel:null,
  viewerDisposed:false,activeViewerRequest:{projectId:'p',modelId:'m',revisionId:'r',allowedActions:['VIEW_MODEL']},
  toolQueue:Promise.resolve(),groupVisibilityQueue:Promise.resolve(),nativeExplosion:null,selectionController:null,
  hiddenLocalIds:new Set(),floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,displayVersion:0,componentInteractions:null,
  geometryUnitBinding:{unit:null},dimensionBounds:null,status:{},componentPanels:{setHiddenLocalIds(){}},
  refreshInteractiveAppearance:async()=>{},scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},
  closeTools(){},mobileViewport:()=>false,revealFocusedMobileCanvas(){},canvas:{},
  axisDimensions:{clear(){},show(){}},sectionTools:{remove(){}},fragmentsRefresh:{force:async()=>{}},
  inspectSelection(){},syncSelectionMenu(){},syncToolOverlay(){events.push(['tools',componentTools.list().map(value=>value.id)]);},emitViewerState(){},
 });
 context.ghostIsolation=createGhostIsolationController({getModel:()=>model,geometryIds:ids,sourceOpacityGroups:[{opacity:1,localIds:ids}]});
 const selection=new NativeSelectionController({model,fragments:{update:async()=>{}},resolveBaseColor:()=> '#123456',createColor:value=>value,
  resolveOpacity:(id,options)=>context.displayOpacityForLocalId(id,options)});context.selectionController=selection;
 vm.runInContext(`${section('function toolRevisionKey(', '\nfunction emitViewerState(')}
 ${section('async function applyEffectiveVisibility(', '\nfunction modelToolBounds(')}
 globalThis.dispatch=dispatchToolCommand;`,context);
 return {context,selection,componentTools,colors,opacity,events,paintStarted,
  blockB(){blockB=true;},releaseB(){blockB=false;paintGate.resolve();},
  select:(stableId,id)=>selection.select({stableId,localIds:[id],pickedLocalId:id,color:'#FFD400'}),
 };
}

test('an isolation close superseded by a new selection retains a retryable owner and never reports a ghosted scene as closed',async()=>{
 const h=harness();await h.select('A',1);assert.equal(await h.context.dispatch({type:'isolate'}),true);
 const owner=h.componentTools.find('isolate');assert(owner);assert.equal(h.opacity.get(4),.06);
 h.blockB();const b=h.select('B',2);await h.paintStarted.promise;
 const appearanceQueued=deferred(),run=h.selection.runAppearance;
 h.selection.runAppearance=function(...args){const value=run.apply(this,args);appearanceQueued.resolve();return value;};
 const closing=h.context.dispatch({type:'close',id:owner.id});await appearanceQueued.promise;
 h.selection.cancelPending();const c=h.select('C',3);h.releaseB();
 const [closed,bResult,cResult]=await Promise.all([closing,b,c]);
 assert.equal(closed,false,'a cancelled alpha write must not commit removal of the isolation owner');
 assert.equal(bResult.accepted,false);assert.equal(cResult.accepted,true);assert.equal(h.selection.current.stableId,'C');
 assert.equal(h.colors.get(2),'#123456');assert.equal(h.colors.get(3),'#FFD400');assert.equal(h.opacity.get(4),.06);
 assert.equal(h.componentTools.get(owner.id),owner,'the same visible X must remain available for retry');
 assert.equal(await h.context.dispatch({type:'close',id:owner.id}),true);assert.equal(h.componentTools.get(owner.id),null);
 assert.equal(h.opacity.get(4),.8,'closing retries restore D to the user opacity rather than opaque 1 or ghost .06');
 assert.equal(h.selection.current.stableId,'C');assert.equal(h.colors.get(3),'#FFD400');assert.equal(h.colors.get(2),'#123456');
});

test('cancellation after an alpha RPC has already written restores both the owner and its isolation effect before retry',async()=>{
 const h=harness();await h.select('A',1);assert.equal(await h.context.dispatch({type:'isolate'}),true);
 const owner=h.componentTools.find('isolate'),started=deferred(),gate=deferred(),setOpacity=h.context.model.setOpacity;let hold=true;
 h.context.model.setOpacity=async(ids,value)=>{await setOpacity(ids,value);if(hold&&ids.includes(4)&&value===.8){hold=false;started.resolve();await gate.promise;}};
 const closing=h.context.dispatch({type:'close',id:owner.id});await started.promise;assert.equal(h.opacity.get(4),.8,'the cancelled write really reached D before its response settled');
 h.selection.cancelPending();const c=h.select('C',3);gate.resolve();
 assert.equal(await closing,false);assert.equal((await c).accepted,true);assert.equal(h.componentTools.get(owner.id),owner);assert.equal(h.opacity.get(4),.06,'rollback must repaint the retained owner effect rather than only restoring its UI metadata');
 assert.equal(await h.context.dispatch({type:'close',id:owner.id}),true);assert.equal(h.opacity.get(4),.8);assert.equal(h.componentTools.get(owner.id),null);assert.equal(h.selection.current.stableId,'C');assert.equal(h.colors.get(3),'#FFD400');
});

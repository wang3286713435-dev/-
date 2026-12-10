import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
import { createViewerFloorFilter } from '../src/viewer-floor-filter.mjs';
import {partitionIsolation} from '../src/viewer-visibility.mjs';
import {createViewerToolState} from '../src/viewer-tool-state.mjs';
const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
function harness(actions=['VIEW_MODEL'],initialHidden=[]){
 const start=source.indexOf('async function applyComponentGroupAction('),end=source.indexOf('\nasync function retryComponentTree(',start);
 assert(start>=0&&end>start,'main must bind model-local group visibility actions');
 const calls=[],hidden=new Set(initialHidden),componentTools=createViewerToolState({revisionKey:'p/m/r',geometryIds:[11,12,21]});
 componentTools.setManualHidden(initialHidden);
 const visible=new Map([11,12,21].map(id=>[id,!hidden.has(id)]));
 const context=vm.createContext({floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,geometryUnitBinding:{unit:null},bindGeometryUnit:()=>({unit:null}),closeTools(){},mobileViewport:()=>false,revealFocusedMobileCanvas(){},canvas:{},
 displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},
partitionIsolation,viewerDisposed:false,nativeExplosion:null,componentTools,
  groupVisibilityQueue:Promise.resolve(),activeViewerRequest:{allowedActions:actions},geometryLocalIds:new Set([11,12,21]),hiddenLocalIds:hidden,actionGeneration:1,
  beginComponentAction:()=>1,model:{setVisible:async(ids,value)=>{calls.push(['visible',[...ids],value]);for(const id of ids)visible.set(id,value);}},
  selectionController:{clear:async()=>{calls.push(['clear']);return true}},selectedComponent:{stableId:'B',localIds:[21]},
  hideButton:{},fragmentsRefresh:{force:async()=>{}},componentPanels:{setHiddenLocalIds:ids=>calls.push(['hidden',[...ids]])},
  inspectSelection:component=>calls.push(['inspect',component?.stableId??null]),status:{},renderLoop:{request(){}},
  syncSelectionMenu:()=>calls.push(['menu']),
  syncToolOverlay:()=>calls.push(['tools']),emitViewerState:()=>calls.push(['state']),
 });
 const visibilityStart=source.indexOf('async function applyEffectiveVisibility('),visibilityEnd=source.indexOf('\nasync function applyGhostIsolation(',visibilityStart);
 vm.runInContext(source.slice(visibilityStart,visibilityEnd)+'\n'+source.slice(start,end)+'\nglobalThis.apply=applyComponentGroupAction;',context);
 return{apply:context.apply,calls,hidden,context,visible,componentTools};
}
test('a model-local group isolates complete member geometry and clears a selected component that becomes hidden',async()=>{
 // One group member is initially hidden: the real diff writer must both hide
 // the outside selection and reveal that member while keeping every group ID.
 const h=harness(['VIEW_MODEL'],[11]);await h.apply({action:'isolate',localIds:[11,12],name:'商业给水管'});
 assert.deepEqual(h.calls.filter(c=>c[0]==='visible'),[['visible',[21],false],['visible',[11],true]]);
 assert.deepEqual([...h.visible],[[11,true],[12,true],[21,false]]);
 assert.deepEqual([...h.hidden],[21]);assert(h.calls.some(c=>c[0]==='clear'));
 assert.equal(h.context.selectedComponent,null);
 assert(h.calls.some(c=>c[0]==='inspect'&&c[1]===null),'a group visibility action keeps the tree open instead of showing hidden B details');
});

test('group actions require VIEW_MODEL and refuse foreign geometry before reaching the SDK',async()=>{
 const denied=harness(['VIEW_COMPONENT_LIST']);await denied.apply({action:'hide',localIds:[11],name:'管道'});assert.deepEqual(denied.calls,[]);
 const foreign=harness();await foreign.apply({action:'hide',localIds:[999],name:'管道'});assert.deepEqual(foreign.calls,[]);
});

test('group Show preserves a separately owned component Hide while restoring its other members',async()=>{
 const h=harness(['VIEW_MODEL'],[11,12]);
 const owner=h.componentTools.activate('hide',{key:'A',label:'A',localIds:[11]});
 await h.apply({action:'show',localIds:[11,12],name:'给水管道'});
 assert.deepEqual([...h.hidden],[11]);
 assert.deepEqual([...h.visible],[[11,false],[12,true],[21,true]]);
 assert.ok(h.componentTools.get(owner.id),'group Show cannot close an independent Hide tool');
 assert.deepEqual(h.componentTools.manualHiddenIds(),[]);
});

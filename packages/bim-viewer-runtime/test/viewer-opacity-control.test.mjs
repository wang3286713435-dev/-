import test from 'node:test';
import assert from 'node:assert/strict';
import {buildMaterialOpacityPlan,DEFAULT_MODEL_MATERIAL_STYLE} from '../src/viewer-material-style.mjs';

test('100% display opacity overrides translucent and mixed source materials without changing source facts',()=>{
 const facts=[{opacity:.2,localIds:[1]},{opacity:0,localIds:[2]}],before=JSON.stringify(facts);
 const plan=buildMaterialOpacityPlan(facts,[1,2,3],undefined,[3]);
 assert.equal(DEFAULT_MODEL_MATERIAL_STYLE.opacityCeiling,1);
 assert.deepEqual(plan.groups,[{opacity:1,localIds:[1,2,3]}]);
 assert.deepEqual(plan.skippedMixedIds,[]);
 assert.equal(JSON.stringify(facts),before);
});

test('queued opacity changes keep only the newest whole-model value, including zero and mixed items',async()=>{
 const {createModelMaterialStyleController}=await import('../src/viewer-material-style.mjs');
 const writes=[],controller=createModelMaterialStyleController({model:{setOpacity:async(ids,a)=>writes.push([ids,a])},
  geometryIds:[1,2],sourceOpacityGroups:[{opacity:.1,localIds:[1]}],skippedMixedIds:[2]});
 const a=controller.apply({opacityCeiling:.4,overrideSourceOpacity:true});
 const b=controller.apply({opacityCeiling:0,overrideSourceOpacity:true});
 await Promise.all([a,b]);
 assert.deepEqual(writes,[[[1,2],0]]);
 assert.equal(controller.snapshot().opacityCeiling,0);
 const snapshot=controller.configure({opacityCeiling:1,overrideSourceOpacity:true});
 assert.equal(snapshot.opacityCeiling,1);assert.equal(writes.length,1,'configuration itself does not duplicate the ghost controller SDK write');
 await controller.apply();assert.deepEqual(writes.at(-1),[[1,2],1]);
 controller.dispose();assert.equal((await controller.apply()).applied,false);
});

test('isolation composes with the current user opacity and closing restores mixed and originally transparent items',async()=>{
 const {createGhostIsolationController}=await import('../src/viewer-ghost-isolation.mjs');
 const state=new Map();
 const model={setOpacity:async(ids,a)=>ids.forEach(id=>state.set(id,a))};
 const stable=createGhostIsolationController({getModel:()=>model,geometryIds:[1,2,3],
  sourceOpacityGroups:[{opacity:.1,localIds:[1]},{opacity:0,localIds:[2]}],sourceMinimumOpacityGroups:[{opacity:.02,localIds:[3]}],skippedMixedIds:[3]});
 await stable.setTarget([1],{baseCeiling:.4,overrideSourceOpacity:true});
 assert.deepEqual([...state],[[2,.06],[3,.06],[1,.4]]);
 await stable.setTarget(null,{baseCeiling:.4,overrideSourceOpacity:true});
 assert.deepEqual([...state.values()],[.4,.4,.4]);
 await stable.setTarget([1],{baseCeiling:0,overrideSourceOpacity:true});assert([...state.values()].every(a=>a===0));
 await stable.setTarget(null,{baseCeiling:1,overrideSourceOpacity:true});assert([...state.values()].every(a=>a===1));
 stable.dispose();
});

test('opacity preferences default to 100%, retain valid zero/fractions, and reject corrupt stored values',async()=>{
 const {resolveViewerStyle,resolveStoredViewerStyle}=await import('../src/viewer-colors.mjs');
 assert.equal(resolveViewerStyle().opacity,1);
 for(const opacity of [0,.35,1])assert.equal(resolveStoredViewerStyle({opacity,paletteVersion:3}).opacity,opacity);
 for(const opacity of [NaN,Infinity,-.1,1.1,'0.5',null])assert.equal(resolveStoredViewerStyle({opacity}).opacity,1);
});

test('slider input coalesces rapid updates into one SDK application and keeps its latest preference',async()=>{
 const vm=await import('node:vm'),{readFile}=await import('node:fs/promises');
 const {resolveViewerStyle}=await import('../src/viewer-colors.mjs');
 const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
 const start=source.indexOf('function updateModelOpacityPreference('),end=source.indexOf('\nfunction updatePalettePreference(',start);
 assert(start>=0,'the shared runtime needs an opacity preference and bounded slider drain');
 const timers=new Map(),writes=[];let next=0;
 const context=vm.createContext({resolveViewerStyle,viewerStyle:resolveViewerStyle(),appearanceGeneration:0,
  modelOpacityInput:{},modelOpacityValue:{},modelOpacityTimer:null,modelOpacityVersion:0,modelOpacityDirty:false,
  persistViewerStyle(){},window:{clearTimeout:id=>timers.delete(id),setTimeout:fn=>{timers.set(++next,fn);return next;}},
  model:{},nativeExplosion:null,viewerDisposed:false,groupPaintQueue:Promise.resolve(),
  applyModelMaterialStyle:async()=>writes.push(context.viewerStyle.opacity),fragmentsRefresh:{force:async()=>{}},renderLoop:{request(){}},status:{}});
 vm.runInContext(source.slice(start,end)+'\nglobalThis.schedule=scheduleModelOpacity;',context);
 context.schedule(.2);context.schedule(.3);context.schedule(.65);
 assert.equal(timers.size,1);assert.equal(context.viewerStyle.opacity,.65);assert.equal(context.modelOpacityValue.value,'65%');
 for(const callback of timers.values())callback();timers.clear();await context.groupPaintQueue;
 assert.deepEqual(writes,[.65]);assert.equal(context.modelOpacityDirty,false);
 context.schedule(0,{immediate:true});await context.groupPaintQueue;assert.deepEqual(writes,[.65,0]);
 context.nativeExplosion={isBusy:()=>true};context.schedule(.8,{immediate:true});await context.groupPaintQueue;
 assert.equal(context.modelOpacityDirty,true);assert.deepEqual(writes,[.65,0]);
});

import test from 'node:test';
import assert from 'node:assert/strict';
import {createInteractiveExplosionController} from '../src/viewer-interactive-explosion.mjs';

const deferred=()=>{let resolve,reject;const promise=new Promise((done,fail)=>{resolve=done;reject=fail;});return{promise,resolve,reject};};
const flush=async()=>{for(let i=0;i<40;i++)await Promise.resolve();};
function fixture(overrides={}){
 let time=0,nextId=0;const frames=new Map(),calls=[],layers=[],base={modelId:'base'},view={modelId:'display',invalidate(){calls.push(['invalidate']);},dispose(){calls.push(['view-dispose']);}};
 const offsets=new Map([[10,[1,0,0]],[20,[-1,0,0]]]);
 const basis={async request(){throw Error('A display target must never rebuild source geometry');},getBaseModel:()=>base,
  async getWorldOffsets(){calls.push(['offsets']);return offsets;},async setSemanticGroups(){return{status:'UPDATED',progress:0};},async dispose(){calls.push(['basis-dispose']);}};
 const sources=[{key:'A',model:{modelId:'A'},worldOffsets:new Map([[1,[1,0,0]]]),runtimeIdFor:id=>id+9},
  {key:'B',model:{modelId:'B'},worldOffsets:new Map([[1,[-1,0,0]]]),runtimeIdFor:id=>id+19}];
 const options={basis,model:base,sources:async()=>sources,now:()=>time,
  requestFrame:callback=>{const id=++nextId;frames.set(id,callback);return id;},cancelFrame:id=>frames.delete(id),
  async createLayer(options){const row={source:options.model.modelId,options,progress:0,warmup(progress){calls.push(['warmup',row.source,progress]);},async refresh(){calls.push(['refresh',row.source]);},setProgress(progress){row.progress=progress;calls.push(['progress',row.source,progress]);},dispose(){calls.push(['layer-dispose',row.source]);},stats:{}};layers.push(row);return row;},
  async createView(options){view.progress=options.getProgress;return view;},
  onBusy:busy=>calls.push(['busy',busy]),onRenderModel:(model,info)=>calls.push(['commit',model.modelId,info.progress]),
  onFrame:info=>calls.push(['frame',info.progress]),onStart:()=>calls.push(['start']),
  requestRender:async()=>{calls.push(['render']);return true;},styleFor:(id,template)=>({id,template}),isVisible:()=>true,...overrides};
 return{options,basis,base,view,calls,layers,frames,async tick(timestamp){time=timestamp;const pending=[...frames.values()];frames.clear();for(const callback of pending)callback(timestamp);await flush();},setTime(value){time=value;}};
}

test('budget rejection happens before busy UI or any explosion work',async()=>{
 const admission=deferred(),f=fixture({beforePrepare:({progress,signal})=>{
  assert.equal(progress,.5);assert.equal(signal.aborted,false);return admission.promise;
 }});
 const controller=await createInteractiveExplosionController(f.options);
 const pending=controller.request(.5);
 const denied=Object.assign(new Error('above safe scale'),{code:'EXPLOSION_BUDGET_EXCEEDED'});
 const rejection=assert.rejects(pending,error=>error===denied);
 await flush();assert.deepEqual(f.calls,[]);assert.equal(f.layers.length,0);
 admission.reject(denied);await rejection;
 assert.deepEqual(f.calls,[]);assert.equal(controller.getProgress(),0);assert.equal(controller.getRenderModel(),f.base);
 assert.equal(controller.isBusy(),false);await controller.dispose();
});

test('a synchronous budget refusal does not block a later allowed request',async()=>{
 let allow=false;const f=fixture({reducedMotion:()=>true,beforePrepare(){if(!allow)throw Error('above safe scale');}});
 const controller=await createInteractiveExplosionController(f.options);
 await assert.rejects(controller.request(.5),/above safe scale/);
 assert.deepEqual(f.calls,[]);assert.equal(controller.isBusy(),false);
 allow=true;assert.equal((await controller.request(.5)).status,'APPLIED');
 await controller.dispose();
});

test('unchanged appearance acknowledgements do not invalidate immutable displayed geometry queries',async()=>{
 const f=fixture({reducedMotion:()=>true});const controller=await createInteractiveExplosionController(f.options);
 await controller.request(.5);const before=f.calls.filter(row=>row[0]==='invalidate').length;
 await controller.refresh({appearance:false});
 assert.equal(f.calls.filter(row=>row[0]==='invalidate').length,before);
 await controller.dispose();
});

test('two source layers share one scalar frame loop and paint warmup before the animation clock without any native edit',async()=>{
 const warm=deferred(),f=fixture({requestRender:()=>{f.calls.push(['render']);return warm.promise;}});
 const controller=await createInteractiveExplosionController(f.options);
 const pending=controller.request(.5,{immediate:true});await flush();
 assert.equal(f.layers.length,2);assert.equal(f.frames.size,0,'no animation frame before actual initial paint');
 assert.deepEqual(f.calls.filter(call=>call[0]==='warmup'),[['warmup','A',0],['warmup','B',0]],'patched zero-pose materials must compile before the animation clock');
 assert(!f.calls.some(call=>call[0]==='start'));
 f.setTime(1000);warm.resolve(true);await flush();assert.equal(f.frames.size,1);
 await f.tick(1210);assert(f.layers.every(layer=>Math.abs(layer.progress-.25)<1e-10));assert.equal(f.frames.size,1);
 await f.tick(1420);const result=await pending;assert.equal(result.status,'APPLIED');assert.equal(result.progress,.5);
 assert(f.layers.every(layer=>layer.progress===.5));assert.equal(controller.getProgress(),.5);assert.equal(controller.getRenderModel(),f.view);
 assert.deepEqual(f.calls.filter(call=>call[0]==='commit'),[['commit','display',.5]]);
 assert.deepEqual(f.calls.filter(call=>call[0]==='busy'),[['busy',true],['busy',false]]);
 await controller.dispose();
});

test('abort cancels a pending lazy layer and a late layer cannot attach or leak after disposal',async()=>{
 const late=deferred(),signal=new AbortController(),f=fixture({signal:signal.signal,createLayer:()=>late.promise});
 const controller=await createInteractiveExplosionController(f.options);
 const pending=controller.request(.7,{immediate:true});await flush();assert.equal(f.calls.filter(call=>call[0]==='commit').length,0);
 let closed=false;const closing=controller.dispose().then(()=>{closed=true;});await flush();
 assert.equal(closed,true,'a factory that ignores AbortSignal must not hold Viewer disposal hostage');
 assert.equal((await pending).status,'DISPOSED');
 let lateDisposed=0;late.resolve({setProgress(){throw Error('Late layer must never be activated');},dispose(){lateDisposed++;}});await flush();
 assert.equal(lateDisposed,1);assert.equal(f.frames.size,0);assert.equal(f.calls.filter(call=>call[0]==='commit').length,0);
 await closing;await controller.dispose();assert.equal(f.calls.filter(call=>call[0]==='basis-dispose').length,1);
});

test('positive targets reuse the same layers and zero returns to the source and releases them',async()=>{
 const f=fixture(),controller=await createInteractiveExplosionController(f.options);
 let start=0;
 for(const target of [.5,.8]){
  const pending=controller.request(target,{immediate:true});await flush();
  await f.tick(start+210);await f.tick(start+420);assert.equal((await pending).status,'APPLIED');start+=420;
 }
 assert.equal(f.layers.length,2);assert.equal(controller.stats.preparationCount,1);
 assert.equal(f.calls.filter(call=>call[0]==='offsets').length,1);
 assert.equal(f.layers[0].options.styleFor(1,{}).id,10);assert.equal(f.layers[1].options.styleFor(1,{}).id,20);
 assert.equal(await controller.refresh(),true);assert.equal(f.calls.filter(call=>call[0]==='refresh').length,2);
 const zero=controller.request(0,{immediate:true});await flush();await f.tick(start+420);assert.equal((await zero).status,'APPLIED');start+=420;
 assert.equal(controller.getRenderModel(),f.base);assert.equal(controller.stats.sourceCount,0);
 assert(f.layers.every(layer=>layer.progress===0));
 assert.deepEqual(f.calls.filter(call=>call[0]==='commit').at(-1),['commit','base',0]);
 assert.equal(f.calls.filter(call=>call[0]==='layer-dispose').length,2);
 assert.equal(f.calls.filter(call=>call[0]==='view-dispose').length,1);
 assert.equal(await controller.refresh(),false);
 const next=controller.request(.3,{immediate:true});await flush();await f.tick(start+420);await next;
 assert.equal(f.layers.length,4);assert.equal(controller.stats.preparationCount,2);
 assert.equal(f.calls.filter(call=>call[0]==='offsets').length,2);
 await controller.dispose();assert.equal(f.calls.filter(call=>call[0]==='basis-dispose').length,1);
});

test('returning to the in-flight target supersedes the middle target and continues from its visible scalar',async()=>{
 const f=fixture(),controller=await createInteractiveExplosionController(f.options);
 const first=controller.request(.8,{immediate:true});await flush();
 assert.equal(controller.request(.8,{immediate:true}),first,'duplicate input/change must share one task');
 await f.tick(210);assert(Math.abs(controller.getProgress()-.4)<1e-10);
 const middle=controller.request(.2,{immediate:true});
 const latest=controller.request(.8,{immediate:true});assert.equal(latest,first);
 assert.equal((await middle).status,'SUPERSEDED');await flush();
 await f.tick(420);await f.tick(630);
 assert.equal((await latest).status,'APPLIED');assert.equal(controller.getProgress(),.8);
 assert.deepEqual(f.calls.filter(call=>call[0]==='commit'),[['commit','display',.8]]);
 assert.equal(controller.stats.preparationCount,1);assert.equal(f.frames.size,0);
 await controller.dispose();
});

test('first presentation failure restores the native display and releases temporary resources before retry',async()=>{
 let fail=true;const commits=[],f=fixture({onRenderModel:(model,info)=>{commits.push({model,...info});if(fail&&!info.recovery){fail=false;throw Error('presentation failed');}}});
 const controller=await createInteractiveExplosionController(f.options),pending=controller.request(.5);
 const rejected=assert.rejects(pending,/presentation failed/);await flush();await f.tick(420);await rejected;
 assert.equal(controller.getProgress(),0);assert(f.layers.every(layer=>layer.progress===0));assert.equal(commits.at(-1).recovery,true);
 assert.equal(controller.getRenderModel(),f.base);assert.equal(commits.at(-1).model,f.base);
 assert.equal(f.calls.filter(call=>call[0]==='layer-dispose').length,2);
 assert.equal(f.calls.filter(call=>call[0]==='view-dispose').length,1);
 const next=controller.request(.7);await flush();await f.tick(840);assert.equal((await next).status,'APPLIED');
 assert.equal(controller.getProgress(),.7);assert.equal(controller.stats.preparationCount,2);assert.equal(f.layers.length,4);
 await controller.dispose();await assert.rejects(controller.request(.2),/disposed/);
});

test('a failed update and rollback fall back to the original display and free expanded resources',async()=>{
 const commits=[],diagnostics=[],f=fixture({reducedMotion:()=>true,
  onRenderModel:(model,info)=>{
   commits.push([model.modelId,info.progress,info.recovery]);
   if(info.progress===.8)throw Error('update failed');
   if(info.progress===.4&&info.recovery)throw Error('rollback failed');
  },onError:error=>diagnostics.push(error.message)});
 const controller=await createInteractiveExplosionController(f.options);
 assert.equal((await controller.request(.4)).status,'APPLIED');
 await assert.rejects(controller.request(.8),{message:'update failed'});
 assert.deepEqual(commits,[['display',.4,false],['display',.8,false],['display',.4,true],['base',0,true]]);
 assert.deepEqual(diagnostics,['rollback failed']);
 assert.equal(controller.getProgress(),0);assert.equal(controller.getRenderModel(),f.base);
 assert.equal(controller.stats.sourceCount,0);assert.equal(await controller.refresh(),false);
 assert.equal(f.calls.filter(call=>call[0]==='layer-dispose').length,2);
 await controller.dispose();
});

test('cancelling the queued successor resumes the active target and disposal removes the one pending frame',async()=>{
 const f=fixture(),controller=await createInteractiveExplosionController(f.options);
 const active=controller.request(.8);await flush();await f.tick(210);
 const queued=controller.request(.2);controller.cancelPending();assert.equal((await queued).status,'CANCELLED');
 await flush();await f.tick(420);await f.tick(630);assert.equal((await active).status,'APPLIED');assert.equal(controller.getProgress(),.8);
 const last=controller.request(.1);await flush();assert.equal(f.frames.size,1);
 await controller.dispose();assert.equal((await last).status,'DISPOSED');assert.equal(f.frames.size,0);
 assert.equal(f.calls.filter(call=>call[0]==='layer-dispose').length,2);assert.equal(f.calls.filter(call=>call[0]==='view-dispose').length,1);
});

test('reduced motion retains actual warmup and final paint while applying the source-aware target without RAF animation',async()=>{
 const f=fixture({reducedMotion:()=>true}),controller=await createInteractiveExplosionController(f.options);
 const pending=controller.request(.6,{immediate:true});await flush();
 assert.equal(f.frames.size,0,'reduced motion must not schedule an interpolation loop');
 assert.equal((await pending).status,'APPLIED');assert.equal(controller.getProgress(),.6);
 assert(f.layers.every(layer=>layer.progress===.6));assert.equal(controller.getRenderModel(),f.view);
 assert.deepEqual(f.calls.filter(call=>call[0]==='warmup'),[['warmup','A',0],['warmup','B',0]]);
 assert.equal(f.calls.filter(call=>call[0]==='render').length,2,'starting and final poses still await actual rendering');
 assert.deepEqual(f.calls.filter(call=>call[0]==='frame'),[['frame',.6]]);
 assert.deepEqual(f.calls.filter(call=>call[0]==='commit'),[['commit','display',.6]]);
 assert.equal(controller.stats.lastReceipt.actualDurationMs,0);assert.equal(controller.stats.lastReceipt.reducedMotion,true);
 await controller.dispose();
});

test('each prepare generation drains the scene once across source layers and reports only real completed members',async()=>{
 const progress=[],settles=[],f=fixture();let drains=0;
 const create=f.options.createLayer;
 f.options.createLayer=async options=>{settles.push(options.settle);await options.settle();return create(options);};
 f.options.settle=async()=>{drains++;};
 f.options.onProgress=info=>{progress.push({...info});if(info.completed===1)throw Error('Progress observer failure');};
 const controller=await createInteractiveExplosionController(f.options);
 const first=controller.request(.5);await flush();await f.tick(420);await first;
 assert.equal(drains,1,'independent layers must share the same full-scene drain');
 assert.equal(settles[0],settles[1]);
 assert.deepEqual(progress,[{phase:'PREPARING_VIEW',completed:0,total:2},{phase:'PREPARING_SOURCES',completed:1,total:2},{phase:'PREPARING_SOURCES',completed:2,total:2}]);
 const zero=controller.request(0);await flush();await f.tick(840);await zero;await controller.setSemanticGroups(new Map());
 await assert.rejects(settles[0](),{name:'AbortError'});assert.equal(drains,1,'a stale generation cannot drain its successor scene');
 const next=controller.request(.3);await flush();await f.tick(1260);await next;
 assert.equal(drains,2);assert.equal(progress.length,6);assert.notEqual(settles[0],settles[2]);
 await controller.dispose();await assert.rejects(settles[2](),{name:'AbortError'});assert.equal(drains,2);
});

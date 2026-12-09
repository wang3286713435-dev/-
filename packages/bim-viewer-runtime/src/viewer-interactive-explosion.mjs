const aborted=()=>new DOMException('构件展开已取消','AbortError');
const defaultCreateLayer=async options=>(await import('./viewer-live-explosion-layer.mjs')).createLiveExplosionLayer(options);
const defaultCreateView=async options=>(await import('./viewer-explosion-geometry-view.mjs')).createExplosionGeometryView(options);
function offsetsSnapshot(value){
 if(!(value instanceof Map))throw new TypeError('Explosion offsets must be a Map');
 const result=new Map();
 for(const[id,offset]of value){const xyz=Array.isArray(offset)?offset:offset?.toArray?.();
  if(!Number.isSafeInteger(id)||id<=0||!xyz||xyz.length!==3||!xyz.every(Number.isFinite))throw new Error('Invalid component explosion offset');
  result.set(id,Object.freeze([...xyz]));
 }return result;
}

/** A retained display layer over immutable source geometry. One scalar animation
 * drives every source. Native Editor/binary reconstruction is never requested.
 * Source-aware geometry queries are supplied by the matching display view.
 */
export async function createInteractiveExplosionController({
 basis,model,sources,onBusy=()=>{},onRenderModel=()=>{},onFrame=()=>{},onStart=()=>{},
 styleFor,isVisible,beforePrepare=()=>{},settle=async()=>{},requestRender=()=>{},signal,onError=()=>{},onProgress=()=>{},durationMs=420,reducedMotion=()=>false,
 createLayer=defaultCreateLayer,createView=defaultCreateView,
 requestFrame=callback=>requestAnimationFrame(callback),cancelFrame=id=>cancelAnimationFrame(id),now=()=>performance.now(),
}={}){
 if(!basis||typeof basis.getWorldOffsets!=='function'||typeof basis.getBaseModel!=='function'||!model||typeof sources!=='function')throw new TypeError('Interactive explosion requires a source basis and members');
 if(!Number.isFinite(durationMs)||durationMs<300||durationMs>450)throw new RangeError('Interactive animation duration must be 300..450ms');
 if([onBusy,onRenderModel,onFrame,onStart,beforePrepare,settle,requestRender,createLayer,createView,requestFrame,cancelFrame,now,reducedMotion,onProgress].some(value=>typeof value!=='function'))throw new TypeError('Invalid interactive explosion dependency');
 signal?.throwIfAborted();
 const lifetime=new AbortController();
 let disposed=false,busy=false,configuring=false,queued=null,inFlight=null,drainPromise=null,disposal=null;
 let currentProgress=0,committedProgress=0,committedValid=true,cache=null,preparing=null,offsets=null,epoch=0,animation=null;
 let preparationCount=0,frameCount=0,lastReceipt=null;
 const live=()=>{if(disposed||lifetime.signal.aborted)throw aborted();};
 const notifyError=error=>{try{onError(error);}catch{/* Diagnostics cannot own model lifetime. */}};
 const waitFor=(operation,onLate)=>{
  const pending=Promise.resolve(operation),signal=lifetime.signal;
  const releaseLate=value=>{try{void Promise.resolve(onLate?.(value)).catch(notifyError);}catch(error){notifyError(error);}};
  if(signal.aborted){pending.then(releaseLate,()=>{});return Promise.reject(aborted());}
  return new Promise((resolve,reject)=>{
   let done=false;
   const cancel=()=>{if(done)return;done=true;signal.removeEventListener('abort',cancel);reject(aborted());};
   signal.addEventListener('abort',cancel,{once:true});
   pending.then(value=>{if(done){releaseLate(value);return;}done=true;signal.removeEventListener('abort',cancel);resolve(value);},error=>{if(done)return;done=true;signal.removeEventListener('abort',cancel);reject(error);});
  });
 };
 const releaseCache=async value=>{
  if(!value)return;
  const errors=[];
  for(const row of value.layers){try{await row.layer.dispose();}catch(error){errors.push(error);}}
  try{await value.view?.dispose?.();}catch(error){errors.push(error);}
  if(errors.length)throw new AggregateError(errors,'Interactive display cleanup failed');
 };
 const discardPrepared=()=>{
  const previous=cache;cache=null;offsets=null;epoch++;
  return releaseCache(previous);
 };
 const applyProgress=progress=>{
  live();const changed=progress!==currentProgress;currentProgress=progress;
  if(cache){for(const row of cache.layers)row.layer.setProgress(progress);if(changed)cache.view.invalidate?.();}
 };
 const paint=async()=>{
  live();const result=await waitFor(requestRender());live();
  if(result===false)throw new Error('构件展开首帧绘制未完成');
 };
 const rebind=(display,progress,recovery=false)=>waitFor(onRenderModel(display,
  {progress,interactive:true,baseModel:basis.getBaseModel(),recovery}));
 async function restoreOriginal(){
  const errors=[];
  try{applyProgress(0);}catch(error){errors.push(error);}
  try{await discardPrepared();}catch(error){errors.push(error);}
  committedProgress=0;committedValid=false;lastReceipt=null;
  // Release patched materials and buffers before any rendering-dependent
  // recovery. A lost context can temporarily prevent a successful paint.
  live();
  try{await rebind(model,0,true);live();committedValid=true;}catch(error){errors.push(error);}
  if(errors.length)throw new AggregateError(errors,'Interactive source recovery failed');
 }
 async function recoverCommitted(){
  if(committedProgress===0)return restoreOriginal();
  try{
   applyProgress(committedProgress);await paint();
   await rebind(cache.view,committedProgress,true);live();committedValid=true;
  }catch(rollbackError){
   try{await restoreOriginal();}
   catch(sourceError){throw new AggregateError([rollbackError,sourceError],'Interactive source recovery failed');}
   notifyError(rollbackError);
  }
 }
 async function prepare(){
  live();if(cache)return cache;if(preparing)return preparing;
  const generation=epoch;
  preparing=(async()=>{
   const value={layers:[],view:null};
   const current=()=>{live();if(generation!==epoch)throw aborted();};
   let drain;
   const sharedSettle=()=>{
    try{current();}catch(error){return Promise.reject(error);}
    return drain??=Promise.resolve().then(()=>{current();return waitFor(settle());}).then(()=>{current();});
   };
   const progress=(phase,completed,total)=>{current();try{onProgress({phase,completed,total});}catch{/* A progress observer does not own the display lifecycle. */}};
   try{
    offsets??=offsetsSnapshot(await waitFor(basis.getWorldOffsets()));live();
    const members=await waitFor(sources());live();
    if(!Array.isArray(members)||!members.length||members.length>12)throw new Error('Invalid interactive source collection');
    const seen=new Set();
    progress('PREPARING_VIEW',0,members.length);
    value.view=await waitFor(createView({model,worldOffsets:offsets,getProgress:()=>currentProgress,signal:lifetime.signal}),view=>view.dispose?.());live();
    for(const source of members){
     const raw=source.model??source.renderModel;
     if(!raw||seen.has(raw))throw new Error('Duplicate or missing interactive source');seen.add(raw);
     const runtimeIdFor=source.runtimeIdFor??(source.key==null?id=>id:id=>model.toRuntimeId(source.key,id));
     const layer=await waitFor(createLayer({model:raw,worldOffsets:offsetsSnapshot(source.worldOffsets),signal:lifetime.signal,settle:sharedSettle,requestRender,
      styleFor:styleFor?(id,template)=>styleFor(runtimeIdFor(id),template):undefined,
      isVisible:isVisible?id=>isVisible(runtimeIdFor(id)):undefined,onError:notifyError}),layer=>layer.dispose());
     value.layers.push({key:source.key,model:raw,layer});live();progress('PREPARING_SOURCES',value.layers.length,members.length);
    }
    if(generation!==epoch)throw aborted();
    cache=value;preparationCount++;
    for(const row of value.layers)row.layer.setProgress(currentProgress);
    return value;
   }catch(error){await releaseCache(value).catch(notifyError);throw error;}
  })();
  try{return await preparing;}finally{preparing=null;}
 }
 function stopAnimation(status){
  const active=animation;if(!active)return;
  animation=null;if(active.frame!==null)cancelFrame(active.frame);
  active.resolve({status,frameCount:active.frameCount,progress:currentProgress});
 }
 async function animate(task){
  const from=currentProgress;
  // Compile/paint the actual starting pose before starting the 420ms clock.
  // All source uniforms are installed before this one shared render fence.
  applyProgress(from);
  if(from!==task.progress&&cache)await waitFor(Promise.all(cache.layers.map(row=>row.layer.warmup?.(from))));
  await paint();
  if(task.superseded||disposed)return{status:disposed?'DISPOSED':'SUPERSEDED',progress:currentProgress};
  await waitFor(onStart({fromProgress:from,targetProgress:task.progress}));live();
  if(task.superseded)return{status:'SUPERSEDED',progress:currentProgress};
  if(from===task.progress)return{status:'COMPLETED',frameCount:0,progress:currentProgress};
  if(reducedMotion()){
   applyProgress(task.progress);frameCount++;
   onFrame({progress:currentProgress,frameCount:1,elapsedMs:0});
   return{status:'COMPLETED',frameCount:1,progress:currentProgress,actualDurationMs:0,reducedMotion:true};
  }
  const startedAt=now();
  return new Promise((resolve,reject)=>{
   const active={frame:null,frameCount:0,resolve,reject};animation=active;
   const fail=error=>{if(animation!==active)return;animation=null;if(active.frame!==null)cancelFrame(active.frame);reject(error);};
   const tick=timestamp=>{
    if(animation!==active)return;active.frame=null;
    try{
     live();if(task.superseded){stopAnimation('SUPERSEDED');return;}
     const fraction=Math.max(0,Math.min(1,(timestamp-startedAt)/durationMs)),eased=fraction*fraction*(3-2*fraction);
     applyProgress(from+(task.progress-from)*eased);active.frameCount++;frameCount++;
     onFrame({progress:currentProgress,frameCount:active.frameCount,elapsedMs:Math.max(0,timestamp-startedAt)});
     const rendering=requestRender();Promise.resolve(rendering).catch(fail);
     if(fraction===1){animation=null;resolve({status:'COMPLETED',frameCount:active.frameCount,progress:currentProgress,actualDurationMs:Math.max(0,now()-startedAt)});}
     else active.frame=requestFrame(tick);
    }catch(error){fail(error);}
   };
   active.frame=requestFrame(tick);
  });
 }
 const result=(status)=>({status,progress:currentProgress});
 const schedule=()=>{
  if(disposed||drainPromise||!queued)return;
  busy=true;
  drainPromise=Promise.resolve().then(async()=>{
   let enteredBusy=false;
   try{
    while(queued&&!disposed){
     const task=queued;queued=null;inFlight=task;
     let startedWork=false;
     try{
      if(task.progress>0&&!cache){await waitFor(beforePrepare({progress:task.progress,signal:lifetime.signal}));live();}
      if(task.superseded){task.resolve(result('SUPERSEDED'));continue;}
      if(!enteredBusy){enteredBusy=true;await waitFor(onBusy(true));live();}
      startedWork=true;
      if(task.progress!==0||cache||preparing)await prepare();live();
      if(task.superseded){task.resolve(result('SUPERSEDED'));continue;}
      committedValid=false;
      let receipt;
      do{receipt=await animate(task);live();}while(receipt.status==='SUPERSEDED'&&!task.superseded);
      if(task.superseded||receipt.status==='SUPERSEDED'){task.resolve(result('SUPERSEDED'));continue;}
      await paint();live();
      if(task.superseded){task.resolve(result('SUPERSEDED'));continue;}
      const display=task.progress===0?model:cache.view;
      await rebind(display,task.progress);live();
      committedProgress=task.progress;committedValid=true;lastReceipt=receipt;
      if(committedProgress===0)await discardPrepared();
      live();task.resolve(result('APPLIED'));
     }catch(error){
      if(disposed){task.resolve(result('DISPOSED'));continue;}
      if(!startedWork){
       if(task.superseded)task.resolve(result('SUPERSEDED'));else task.reject(error);
       if(enteredBusy)break;
       continue;
      }
      try{await recoverCommitted();}
      catch(recoveryError){
       if(disposed)task.resolve(result('DISPOSED'));
       else task.reject(new AggregateError([error,recoveryError],'构件展开与显示恢复失败'));
       continue;
      }
      task.reject(error);
     }finally{if(inFlight===task)inFlight=null;}
    }
   }catch(error){if(queued){queued.reject(error);queued=null;}}
   finally{
    busy=false;
    if(enteredBusy){try{await waitFor(onBusy(false));}catch(error){if(!disposed)notifyError(error);}}
    drainPromise=null;if(queued&&!disposed)schedule();
   }
  });
  void drainPromise.catch(notifyError);
 };
 function request(progress,_options={}){
  if(disposed)return Promise.reject(new Error('Interactive explosion controller is disposed'));
  if(configuring)return Promise.reject(new Error('Semantic explosion groups are changing'));
  if(!Number.isFinite(progress)||progress<0||progress>1)return Promise.reject(new RangeError('Explosion progress must be 0..1'));
  if(queued?.progress===progress)return queued.promise;
  if(inFlight?.progress===progress){if(queued){queued.resolve(result('SUPERSEDED'));queued=null;}inFlight.superseded=false;return inFlight.promise;}
  if(!queued&&!inFlight&&committedValid&&progress>0&&progress===committedProgress)return Promise.resolve(result('APPLIED'));
  if(queued)queued.resolve(result('SUPERSEDED'));
  let resolve,reject;const promise=new Promise((done,fail)=>{resolve=done;reject=fail;});queued={progress,resolve,reject,promise,superseded:false};
  if(inFlight){inFlight.superseded=true;stopAnimation('SUPERSEDED');}
  schedule();return promise;
 }
 const onAbort=()=>{void dispose().catch(notifyError);};
 signal?.addEventListener('abort',onAbort,{once:true});
 async function dispose(){
  if(disposal)return disposal;
  disposed=true;epoch++;lifetime.abort();signal?.removeEventListener('abort',onAbort);stopAnimation('DISPOSED');
  if(queued){queued.resolve(result('DISPOSED'));queued=null;}
  disposal=(async()=>{
   const errors=[];try{await drainPromise;}catch(error){errors.push(error);}
   try{await preparing;}catch{/* Preparation owns partial-cache cleanup. */}
   try{await discardPrepared();}catch(error){errors.push(error);}
   try{await basis.dispose();}catch(error){errors.push(error);}
   if(errors.length)throw new AggregateError(errors,'Interactive explosion cleanup failed');
  })();
  return disposal;
 }
 return Object.freeze({
  request,getProgress:()=>currentProgress,getRenderModel:()=>cache?.view??model,getBaseModel:()=>basis.getBaseModel(),
  async getWorldOffsets(){live();offsets??=offsetsSnapshot(await waitFor(basis.getWorldOffsets()));live();return new Map(offsets);},
  isBusy:()=>busy||Boolean(queued)||configuring,
  cancelPending(){if(queued){queued.resolve(result('CANCELLED'));queued=null;if(inFlight)inFlight.superseded=false;}},
  async refresh(options){
   live();const value=cache??(preparing?await preparing:null);live();if(!value)return false;
   await waitFor(Promise.all(value.layers.map(row=>row.layer.refresh?.(options))));live();
   applyProgress(currentProgress);await paint();return true;
  },
  async setSemanticGroups(groups,{resetToZero=false}={}){
   live();if(configuring)throw new Error('Semantic explosion groups are changing');
   if(resetToZero&&(currentProgress!==0||busy||queued)){const applied=await request(0,{immediate:true});await drainPromise;if(applied.status!=='APPLIED')throw new Error('Semantic group change requires a completed zero target');}
   live();if(busy||queued||drainPromise||currentProgress!==0)throw new Error('Semantic group change requires idle at zero');
   configuring=true;
   try{
    const changed=await waitFor(basis.setSemanticGroups(groups,{resetToZero:true}));live();
    if(changed.status==='UNCHANGED')return changed;
    await discardPrepared();live();return{status:'UPDATED',progress:0};
   }finally{configuring=false;}
  },
  get stats(){return Object.freeze({mode:'LIVE_GPU',sourceCount:cache?.layers.length??0,preparationCount,frameCount,nativeEditRequests:0,lastReceipt});},
  dispose,
 });
}

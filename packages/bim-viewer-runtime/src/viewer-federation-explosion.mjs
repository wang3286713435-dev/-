import {createNativeExplosionController} from './viewer-native-explosion.mjs';

/** One aggregate busy/commit boundary around independent native SDK editors.
 * No transform, vertex array, source ID or raw mesh shader ID is rewritten.
 */
export function createFederatedExplosionController({fragments,model,getModel,camera,semanticGroups=new Map(),onBusy=()=>{},onRenderModel=()=>{},debounceMs=200}={}){
 const facade=model??getModel?.();
 if(!facade?.getMembers||!facade?.getMemberModel||!facade?.replaceRenderModel)throw new TypeError('Federated model is required');
 if(!Number.isFinite(debounceMs)||debounceMs<0||debounceMs>1000)throw new RangeError('Invalid explosion debounce');
 const referenceBounds=facade.allBounds,controllers=new Map();
 let disposed=false,busy=false,queued=null,inFlight=null,timer=null,drainPromise=null,committedProgress=0,committedValid=true;
 const splitGroups=groups=>{
  if(!(groups instanceof Map))throw new TypeError('Semantic groups must be a stable-id Map');
  const split=new Map(facade.getMembers().map(member=>[member.key,new Map()])),used=new Set(),snapshot=new Map();
  for(const [key,ids]of groups){
   if(typeof key!=='string'||!key.trim()||key.length>4096||/[\u0000-\u001f\u007f]/.test(key)||!Array.isArray(ids)||!ids.length)throw new TypeError('Invalid semantic component group');
   let owner;const raw=[];
   for(const id of ids){if(used.has(id))throw new Error('Overlapping semantic geometry identity');used.add(id);const identity=facade.resolveId(id);if(owner!==undefined&&owner!==identity.modelKey)throw new Error('A semantic component cannot span source models');owner=identity.modelKey;raw.push(identity.sourceLocalId);}
   split.get(owner).set(key,raw);snapshot.set(key,Object.freeze([...ids].sort((a,b)=>a-b)));
  }return {split,snapshot};
 };
 let normalized=splitGroups(semanticGroups);
 for(const member of facade.getMembers()){
  const source=facade.getMemberSource(member.key),base=facade.getMemberModel(member.key,{base:true});
  controllers.set(member.key,createNativeExplosionController({fragments,getModel:()=>base,sourceBytes:source.sourceBytes,modelId:base.modelId,camera,
   referenceBounds,semanticGroups:normalized.split.get(member.key),debounceMs:0,
   onRenderModel:async(next,info)=>{await facade.replaceRenderModel(member.key,next,info.baseModel);},
  }));
 }
 const live=()=>{if(disposed)throw new Error('Federated explosion controller is disposed');};
 const apply=async progress=>{
  for(const controller of controllers.values()){
   if(disposed)return;
   const result=await controller.request(progress,{immediate:true});
   if(result.status!=='APPLIED')throw new Error('A source explosion did not commit');
  }
 };
 const schedule=immediate=>{
  if(disposed||busy||drainPromise)return;
  clearTimeout(timer);timer=null;
  if(immediate)start();else timer=setTimeout(start,debounceMs);
 };
 function start(){
  clearTimeout(timer);timer=null;if(disposed||busy||drainPromise||!queued)return;
  busy=true;
  drainPromise=(async()=>{
   try{
    await onBusy(true);
    while(queued&&!disposed){
     const task=queued;queued=null;inFlight=task;
     try{
      committedValid=false;
      await apply(task.progress);
      if(disposed||queued){task.resolve({status:disposed?'DISPOSED':'SUPERSEDED',progress:committedProgress});continue;}
      await onRenderModel(facade,{baseModel:facade.getBaseView(),progress:task.progress,reloaded:task.progress===0});
      committedProgress=task.progress;committedValid=true;task.resolve({status:'APPLIED',progress:committedProgress});
     }catch(error){
      if(disposed){task.resolve({status:'DISPOSED',progress:committedProgress});continue;}
      try{
       await apply(0);await onRenderModel(facade,{baseModel:facade.getBaseView(),progress:0,reloaded:true,recovery:true});committedProgress=0;committedValid=true;
      }catch(recoveryError){task.reject(new AggregateError([error,recoveryError],'Federated explosion update and source recovery failed'));continue;}
      task.reject(error);
     }finally{if(inFlight===task)inFlight=null;}
    }
   }catch(error){if(queued){queued.reject(error);queued=null;}}
   finally{
    busy=false;
    try{await onBusy(false);}finally{drainPromise=null;if(queued&&!disposed)schedule(true);}
   }
  })();
  // The current request reports edit errors; disposal also awaits this barrier.
  // Keep a rejected observer callback from becoming an unhandled background task.
  void drainPromise.catch(()=>{});
 }
 const request=(progress,{immediate=false}={})=>{
  if(disposed)return Promise.reject(new Error('Federated explosion controller is disposed'));
  if(!Number.isFinite(progress)||progress<0||progress>1)return Promise.reject(new RangeError('Explosion progress must be 0..1'));
  if(queued?.progress===progress){schedule(immediate);return queued.promise;}
  if(inFlight?.progress===progress){
   if(queued){queued.resolve({status:'SUPERSEDED',progress:committedProgress});queued=null;}
   return inFlight.promise;
  }
  if(!queued&&!inFlight&&committedValid&&progress>0&&progress===committedProgress)return Promise.resolve({status:'APPLIED',progress:committedProgress});
  if(queued)queued.resolve({status:'SUPERSEDED',progress:committedProgress});
  let resolve,reject;const promise=new Promise((done,fail)=>{resolve=done;reject=fail;});queued={progress,resolve,reject,promise};schedule(immediate);return promise;
 };
 return {
  request,
  async setSemanticGroups(groups,{resetToZero=false}={}){
   live();const next=splitGroups(groups),same=normalized.snapshot.size===next.snapshot.size&&[...normalized.snapshot].every(([key,ids])=>{const other=next.snapshot.get(key);return other?.length===ids.length&&ids.every((id,index)=>id===other[index]);});
   if(same)return {status:'UNCHANGED',progress:committedProgress};
   if(resetToZero&&(committedProgress!==0||busy||queued)){
    const result=await request(0,{immediate:true});await drainPromise;if(result.status!=='APPLIED')throw new Error('Semantic group change requires a completed zero target');
   }
   live();if(busy||queued||drainPromise||committedProgress!==0)throw new Error('Semantic group change requires idle at zero');
   for(const [key,controller]of controllers)await controller.setSemanticGroups(next.split.get(key),{resetToZero:true});
   normalized=next;return {status:'UPDATED',progress:0};
  },
  getBaseModel:()=>facade.getBaseView(),getRenderModel:()=>facade,getProgress:()=>committedProgress,
  async getWorldOffsets(){live();const result=new Map();for(const [key,controller]of controllers)for(const [id,offset]of await controller.getWorldOffsets())result.set(facade.toRuntimeId(key,id),offset);return result;},
  async getAnimationMembers(){
   live();const members=facade.getMembers(),result=[];
   for(const [key,controller]of controllers)result.push(Object.freeze({key,visible:members.find(member=>member.key===key).visible,baseModel:controller.getBaseModel(),renderModel:controller.getRenderModel(),worldOffsets:await controller.getWorldOffsets(),progress:controller.getProgress(),geometryUnit:facade.getMemberSource(key).geometryUnit}));
   return Object.freeze(result);
  },
  isBusy:()=>busy||Boolean(queued),
  cancelPending(){clearTimeout(timer);timer=null;if(queued){queued.resolve({status:'CANCELLED',progress:committedProgress});queued=null;}},
  async dispose(){
   if(disposed)return;disposed=true;clearTimeout(timer);timer=null;
   if(queued){queued.resolve({status:'DISPOSED',progress:committedProgress});queued=null;}
   const errors=[];try{await drainPromise;}catch(error){errors.push(error);}
   for(const [key,controller]of controllers){
    try{await controller.dispose();const base=controller.getBaseModel();await facade.replaceRenderModel(key,base,base);}catch(error){errors.push(error);}
   }
   if(errors.length)throw new AggregateError(errors,'Federated explosion cleanup failed');
  },
 };
}

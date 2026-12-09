const schedulesGlobalView=type=>{
 const hook=type?.prototype?.newUpdateEvent;
 if(typeof hook!=='function')return false;
 const source=Function.prototype.toString.call(hook);
 return /setTimeout/.test(source)&&/this\.settings\.maxUpdateRate/.test(source)&&/this\.update\(\)/.test(source);
};

/** Compatibility for the pinned 3.4.7 main SDK: a tile acknowledgement is local
 * mesh work, not a new camera/culling request. Never modify SDK files or worker
 * bytes. Preserve explicit public update()/forceUpdateFinish() for real changes.
 */
export function createViewerFragments(FragmentsModels,workerUrl,{
 requestFrame=callback=>typeof requestAnimationFrame==='function'?requestAnimationFrame(callback):setTimeout(callback,0),
 cancelFrame=id=>typeof cancelAnimationFrame==='function'?cancelAnimationFrame(id):clearTimeout(id),
 onLocalUpdate=()=>{},onError=error=>console.warn('Viewer tile drain unavailable',error),
 getGpuCacheBytesPerWorker=null,onGpuCacheBudget=()=>{},
}={}){
 const configure=instance=>{
  if(typeof getGpuCacheBytesPerWorker==='function'){
   const budget=createViewerGpuCacheBudget({models:instance.models.list,getBytesPerWorker:getGpuCacheBytesPerWorker,maxWorkers:2,onChange:onGpuCacheBudget});
   const dispose=instance.dispose;instance.viewerMemoryBudget=budget;
   instance.dispose=function(...args){budget.dispose();return Reflect.apply(dispose,this,args);};
  }
  return instance;
 };
 if(!schedulesGlobalView(FragmentsModels))return configure(new FragmentsModels(workerUrl,{maxWorkers:2}));
 const drains=new WeakMap();
 class ManagedFragments extends FragmentsModels{
  newUpdateEvent(){
   let frame=null,draining=false,dirty=false,disposed=false;
   const schedule=()=>{if(!disposed&&!draining&&frame===null)frame=requestFrame(flush);};
   const flush=()=>{
    frame=null;if(disposed)return;draining=true;let changed=dirty;dirty=false;
    try{
     if(this.models?.requests?.arePending)this.models.update();
     changed ||= dirty;dirty=false;
     if(changed)onLocalUpdate();
    }catch(error){onError(error);}
    finally{draining=false;if(!disposed&&this.models?.requests?.arePending)schedule();}
   };
   drains.set(this,()=>{disposed=true;dirty=false;if(frame!==null)cancelFrame(frame);frame=null;});
   return()=>{if(!disposed){dirty=true;schedule();}};
  }
  async dispose(){drains.get(this)?.();return super.dispose();}
 }
 const instance=configure(new ManagedFragments(workerUrl,{maxWorkers:2}));
 instance.viewerUpdatePolicy='LOCAL_TILE_DRAIN_V347';return instance;
}
import {createViewerGpuCacheBudget} from './viewer-gpu-cache-budget.mjs';


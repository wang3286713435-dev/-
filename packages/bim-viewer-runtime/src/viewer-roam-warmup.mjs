import {WebGLRenderTarget} from 'three';

/** Upload resident buffers and compile materials once, offscreen. No cloned
 * model geometry, SDK internals, persistent RAF loop or synchronous gl.finish.
 */
export function createViewerRoamWarmup({renderer,scene,requestRender=()=>{},timeoutMs=5000}={}) {
  if(!renderer?.render||!scene?.isScene||!Number.isFinite(timeoutMs)||timeoutMs<=0)throw new TypeError('Invalid roaming GPU preparation');
  let generation=0,disposed=false,submitted=0,completed=0;
  const jobs=new Set();
  function observeFence(gl,isCurrent=()=>true){
    if(gl.isContextLost?.()||typeof gl.fenceSync!=='function')return null;
    let sync;
    try{sync=gl.fenceSync(gl.SYNC_GPU_COMMANDS_COMPLETE,0);}catch{return null;}
    if(!sync)return null;
    let settleFence,settlePreparation;
    const completion=new Promise(resolve=>{settleFence=resolve;});
    const preparation=new Promise(resolve=>{settlePreparation=resolve;});
    const sequence=submitted,start=performance.now();
    const job={timer:null,completion,preparation,cancel:()=>settlePreparation(false),finish(success){
      if(!jobs.delete(job))return;
      if(job.timer!==null)clearTimeout(job.timer);
      try{gl.deleteSync(sync);}catch{success=false;}
      if(success)completed=Math.max(completed,sequence);
      settleFence(success);settlePreparation(success&&isCurrent());
    }};
    jobs.add(job);
    const poll=()=>{
      if(!isCurrent())job.cancel();
      if(disposed||gl.isContextLost?.()||performance.now()-start>=timeoutMs){job.finish(false);return;}
      let result;
      try{result=gl.clientWaitSync(sync,0,0);}catch{job.finish(false);return;}
      if(result===gl.ALREADY_SIGNALED||result===gl.CONDITION_SATISFIED){job.finish(true);return;}
      if(result===gl.WAIT_FAILED){job.finish(false);return;}
      job.timer=setTimeout(poll,16);
    };
    try{gl.flush();poll();}catch{job.finish(false);}
    return job;
  }
  function cancel(){
    generation++;
    const lost=disposed||renderer.getContext().isContextLost?.();
    // Stop logical preparation immediately. WebGL commands already queued
    // remain in flight until the device signals the fence or loses context.
    for(const job of jobs){if(lost)job.finish(false);else job.cancel();}
    if(lost)completed=submitted;
  }
  async function drain({includeSubmittedFrame=false}={}){
    if(includeSubmittedFrame)submitted++;
    while(!disposed){
      const gl=renderer.getContext();
      if(gl.isContextLost?.()){cancel();return false;}
      const pending=[...jobs];
      if(pending.length){
        const results=await Promise.all(pending.map(job=>job.completion));
        if(results.includes(false))return false;
      }else if(completed===submitted)return true;
      else{
        // A prior observation may have timed out. A new fence can still prove
        // completion on retry without drawing the scene a second time.
        const fence=observeFence(gl);
        if(!fence||!await fence.completion)return false;
      }
    }
    return false;
  }
  return Object.freeze({
    async prepare(camera,isCurrent=()=>true){
      const ticket=generation,current=()=>!disposed&&ticket===generation&&isCurrent();
      if(!current())return false;
      if(submitted!==completed&&(!await drain()||!current()))return false;
      // The native draw compiles only the programs it actually needs. Three's
      // whole-scene compileAsync poll cannot be cancelled after context loss
      // and can retain the scene indefinitely during a tool switch.
      const gl=renderer.getContext();
      if(gl.isContextLost?.())return false;
      const previous=renderer.getRenderTarget(),target=new WebGLRenderTarget(1,1,{depthBuffer:true,stencilBuffer:true});
      try{renderer.setRenderTarget(target);submitted++;renderer.render(scene,camera);}
      finally{renderer.setRenderTarget(previous);target.dispose();requestRender();}
      if(typeof gl.fenceSync!=='function')return current();
      return observeFence(gl,current)?.preparation??false;
    },cancel,drain,
    dispose(){if(disposed)return;disposed=true;cancel();},
  });
}

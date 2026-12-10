import {PerspectiveCamera,Vector3} from 'three';

/** This camera is never used for screen display or picking. Its cube projection is
 * a residency volume; its real position/FOV retain the SDK's perspective,
 * distance-based LOD. The actual render camera keeps ordinary frustum culling.
 */
class CoverageCamera extends PerspectiveCamera {
  updateProjectionMatrix(){
    const r=this.coverageRadius;
    if(!Number.isFinite(r)||r<=0){super.updateProjectionMatrix();return;}
    this.projectionMatrix.makeOrthographic(-r,r,r,-r,-r,r);
    this.projectionMatrixInverse.copy(this.projectionMatrix).invert();
  }
}

export function createViewerRoamStreaming({camera,getModels,getBounds,getMetersPerUnit,getLodFieldOfView=()=>camera.fov,refresh,prepare=async()=>true,cancelPrepare=()=>{},onChange=()=>{},restoreTimeoutMs=10000}={}) {
  if(!camera?.isPerspectiveCamera||![getModels,getBounds,getMetersPerUnit,refresh,onChange].every(f=>typeof f==='function'))throw new TypeError('Invalid roaming residency host');
  if(!Number.isFinite(restoreTimeoutMs)||restoreTimeoutMs<=0)throw new RangeError('Invalid roaming restoration timeout');
  const proxy=new CoverageCamera(),anchor=new Vector3(),requested=new Vector3(),bindings=new Map();
  const sourceWaiters=new Set();
  let active=false,disposed=false,epoch=0,pending=false,work=null,unit=1,viewport='',updates=0;
  let restoration=null,restoreError=null;
  let state=Object.freeze({active:false,status:'IDLE',viewUpdates:0,coverageRadiusMeters:0});
  const publish=(status,error)=>{state=Object.freeze({active,status,viewUpdates:updates,coverageRadiusMeters:active?proxy.coverageRadius*unit:0,
    coverageStrategy:'MODEL_BOUNDS_NATIVE_LOD',lodFieldOfView:active?proxy.fov:null,...(error?{error:String(error.message??error)}:{})});onChange(state);};
  const waitForSources=(models,isCurrent)=>new Promise((resolve,reject)=>{
    const start=performance.now();let quietSince=null;
    const waiter={timer:null,done:false,finish(value,error){if(this.done)return;this.done=true;if(this.timer!==null)clearTimeout(this.timer);sourceWaiters.delete(this);error?reject(error):resolve(value);}};
    sourceWaiters.add(waiter);
    const poll=()=>{
      if(!isCurrent()){waiter.finish(false);return;}
      const now=performance.now();
      if(now-start>30000){waiter.finish(false,new Error('Source models did not settle for roaming'));return;}
      // A manager-wide sequence fence may arrive from a fast source before a
      // different worker/source has finished. Use each public model's busy flag
      // as well, with a short quiet window for trailing native tile messages.
      if(models.every(model=>model.isBusy!==true)){quietSince??=now;if(now-quietSince>=100){waiter.finish(true);return;}}
      else quietSince=null;
      waiter.timer=setTimeout(poll,16);
    };poll();
  });
  function configure(){
    const bounds=getBounds();
    if(!bounds?.isBox3||bounds.isEmpty()||![...bounds.min.toArray(),...bounds.max.toArray(),...camera.position.toArray()].every(Number.isFinite))throw new Error('Invalid roaming coverage bounds');
    const lodFov=getLodFieldOfView();
    if(!Number.isFinite(lodFov)||lodFov<=0||lodFov>=170)throw new Error('Invalid roaming LOD field of view');
    anchor.copy(camera.position);requested.copy(anchor);proxy.position.copy(anchor);proxy.quaternion.identity();proxy.fov=Math.max(camera.fov,lodFov);proxy.aspect=camera.aspect;
    const fullRadius=Math.max(20/unit,...bounds.min.toArray().map((v,i)=>Math.abs(v-anchor.getComponent(i))),...bounds.max.toArray().map((v,i)=>Math.abs(v-anchor.getComponent(i))))+10/unit;
    // Residency must not become a hard viewing-distance cut. Keep the building
    // in the SDK's DEFAULT distance LOD, using a wider reference FOV to move
    // distant objects to simplified native wires. The display camera is intact.
    proxy.coverageRadius=fullRadius;
    proxy.updateProjectionMatrix();proxy.updateMatrixWorld(true);viewport=`${camera.aspect}/${camera.fov}`;
  }
  function queue(){
    if(work)return work;
    const task=Promise.resolve().then(async()=>{
      while(work===task&&active&&pending&&!disposed){
        const ticket=epoch;pending=false;
        try{
          configure();await refresh();
          if(!active||disposed||ticket!==epoch)continue;
          if(updates===0){
            if(!await waitForSources([...bindings.keys()],()=>active&&!disposed&&ticket===epoch))continue;
            const prepared=await prepare(proxy,()=>active&&!disposed&&ticket===epoch);
            if(!active||disposed||ticket!==epoch)continue;
            if(!prepared)throw new Error('Surround GPU preparation did not complete');
          }
          updates++;publish(pending?'UPDATING':'READY');
        }catch(error){if(active&&!disposed&&ticket===epoch){pending=false;publish('ERROR',error);}break;}
      }
    }).finally(()=>{
      if(work!==task)return;
      work=null;
      if(active&&pending&&!disposed)void queue();
    });
    work=task;
    return task;
  }
  function stop({refreshView=true}={}){
    if(refreshView&&restoration)return restoration.promise;
    if(!active&&!bindings.size&&!restoration&&!restoreError)return Promise.resolve(false);
    active=false;epoch++;pending=false;cancelPrepare();for(const waiter of [...sourceWaiters])waiter.finish(false);
    if(restoration){const previous=restoration;restoration=null;previous.cancel();}
    restoreError=null;
    const models=[...getModels()],live=new Set(models);
    let bindingError=null;
    for(const [model,previous]of bindings){
      try{
        if(live.has(model))model.useCamera(previous);
        bindings.delete(model);
      }catch(error){bindingError??=error;}
    }
    if(!refreshView||disposed){
      // Releasing the model or its graphics invalidates this queue. Its late
      // completion cannot clear or process work for a subsequent model.
      work=null;bindings.clear();publish('IDLE');return Promise.resolve(!bindingError);
    }
    if(bindingError){
      restoreError=new Error('无法恢复普通视图的相机，可稍后重试',{cause:bindingError});
      publish('RESTORE_FAILED',restoreError);
      return Promise.resolve(false);
    }

    const queuedWork=work;
    let cancel;
    const cancelled=new Promise(resolve=>{cancel=()=>resolve(false);});
    const operation={promise:null,cancel};
    restoration=operation;
    const current=()=>restoration===operation&&!disposed;
    let timer;
    const timeout=new Promise((_,reject)=>{
      timer=setTimeout(()=>reject(new Error('普通视图恢复超时，可稍后重试')),restoreTimeoutMs);
    });
    const restore=Promise.resolve().then(async()=>{
      await queuedWork;
      if(!current())return false;
      if(!models.length||await refresh()===false)throw new Error('普通视图刷新失败，可稍后重试');
      if(!current())return false;
      return waitForSources(models,current);
    });
    operation.promise=Promise.race([restore,cancelled,timeout]).then(ready=>{
      if(!ready||!current())return false;
      restoration=null;publish('IDLE');return true;
    }).catch(error=>{
      if(current()){
        restoreError=error;restoration=null;
        for(const waiter of [...sourceWaiters])waiter.finish(false);
        publish('RESTORE_FAILED',error);
      }
      return false;
    }).finally(()=>clearTimeout(timer));
    publish('EXITING');
    return operation.promise;
  }
  return Object.freeze({
    start(){
      if(disposed)throw new Error('Roaming residency is disposed');
      if(restoration||restoreError)throw new Error('请先等待普通视图恢复');
      if(active)return queue();
      unit=getMetersPerUnit();if(!Number.isFinite(unit)||unit<=0)throw new Error('Roaming residency needs a calibrated unit');
      const models=[...getModels()];if(!models.length||models.some(m=>typeof m.useCamera!=='function'))throw new Error('Roaming source cameras are unavailable');
      configure();
      try{for(const model of models){bindings.set(model,model.camera??camera);model.useCamera(proxy);}}
      catch(error){for(const [model,previous]of bindings)model.useCamera(previous);bindings.clear();throw error;}
      active=true;epoch++;updates=0;pending=true;publish('PREPARING');return queue();
    },
    sync(){
      if(!active||disposed)return false;
      if(camera.position.distanceTo(requested)*unit<2&&viewport===`${camera.aspect}/${camera.fov}`)return false;
      requested.copy(camera.position);pending=true;if(state.status!=='PREPARING')publish('UPDATING');void queue();return true;
    },
    stop,getState:()=>state,
    async settled(){
      while(restoration||work){
        if(restoration)await restoration.promise;
        else if(!restoreError)await work;
        else break;
      }
      if(restoreError)throw restoreError;
    },
    dispose(){if(disposed)return;void stop({refreshView:false});disposed=true;epoch++;pending=false;},
  });
}

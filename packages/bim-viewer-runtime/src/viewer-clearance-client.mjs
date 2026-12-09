import {takeViewerSurfaceForWorker} from './viewer-surface-geometry.mjs';
import {MOBILE_CLEARANCE_BUDGET} from './viewer-clearance-kernel.mjs';

const errorWithCode=(code,abort=false)=>Object.assign(new Error(code),{code,name:abort?'AbortError':'Error'});
const resultStatuses=new Set(['CLEAR','CONTACT','INTERSECTION','CONTAINMENT','UNRELIABLE','BUDGET_EXCEEDED','CANCELLED']);
const finitePoint=point=>Array.isArray(point)&&point.length===3&&point.every(Number.isFinite);
function validateResult(result){
  if(!resultStatuses.has(result?.status)||!result.diagnostics||typeof result.diagnostics!=='object')throw errorWithCode('INVALID_CLEARANCE_RESULT');
  const usable=['CLEAR','CONTACT','INTERSECTION'].includes(result.status);
  if(usable){
    if(!Number.isFinite(result.distanceWorld)||result.distanceWorld<0||!Array.isArray(result.points)||result.points.length!==2||!result.points.every(finitePoint)
      ||(result.status==='CLEAR'?result.distanceWorld<=0:result.distanceWorld!==0))throw errorWithCode('INVALID_CLEARANCE_RESULT');
  }else if(result.distanceWorld!==null)throw errorWithCode('INVALID_CLEARANCE_RESULT');
  return result;
}
function serializableBudget(budget={}){
  const output={};
  for(const key of Object.keys(MOBILE_CLEARANCE_BUDGET))if(budget[key]!==undefined){
    if(!Number.isFinite(budget[key])||budget[key]<=0)throw errorWithCode('INVALID_CLEARANCE_BUDGET');
    output[key]=budget[key];
  }
  if((output.maxMilliseconds??MOBILE_CLEARANCE_BUDGET.maxMilliseconds)>30_000)throw errorWithCode('INVALID_CLEARANCE_BUDGET');
  return output;
}

/** One disposable worker per job. The caller binds the input to its fixed geometry/placement/unit revision. */
export function createViewerClearanceClient({
  createWorker=()=>new Worker(new URL('./viewer-clearance-worker.mjs',import.meta.url),{type:'module'}),
  isCurrent=()=>true,
}={}){
  let active=null,disposed=false,sequence=0,completed=0,cancelled=0,workersCreated=0;
  const finish=(job,error,value)=>{
    if(active!==job)return;
    active=null;clearTimeout(job.timer);
    job.signal?.removeEventListener('abort',job.abort);
    job.worker?.removeEventListener('message',job.message);
    job.worker?.removeEventListener('error',job.error);
    job.worker?.removeEventListener('messageerror',job.error);
    job.worker?.terminate();
    if(error){if(error.name==='AbortError')cancelled++;job.reject(error);}else{completed++;job.resolve(value);}
  };
  const cancel=(reason='CANCELLED')=>{
    if(!active)return false;
    finish(active,errorWithCode(reason,true));return true;
  };
  const compute=({a,b,binding,signal,toleranceWorld,budget}={})=>{
    cancel('SUPERSEDED');
    return new Promise((resolve,reject)=>{
      if(disposed){reject(errorWithCode('CLEARANCE_CLIENT_DISPOSED'));return;}
      if(typeof binding!=='string'||!binding||!isCurrent(binding)){reject(errorWithCode('GEOMETRY_CHANGED'));return;}
      if(signal?.aborted){reject(errorWithCode('CANCELLED',true));return;}
      if(a===b){reject(errorWithCode('DISTINCT_COMPONENT_SURFACES_REQUIRED'));return;}
      let limits;
      try{limits=serializableBudget(budget);if(toleranceWorld!==undefined&&(!Number.isFinite(toleranceWorld)||toleranceWorld<=0))throw errorWithCode('INVALID_TOLERANCE');}
      catch(error){reject(error);return;}
      const job={id:++sequence,binding,signal,resolve,reject,worker:null,timer:null};active=job;
      job.abort=()=>finish(job,errorWithCode('CANCELLED',true));
      job.error=()=>finish(job,errorWithCode('CLEARANCE_WORKER_FAILED'));
      job.message=event=>{
        if(active!==job||event.data?.jobId!==job.id)return;
        try{
          if(!isCurrent(binding))throw errorWithCode('GEOMETRY_CHANGED');
          if(event.data.type==='ERROR')throw errorWithCode('CLEARANCE_WORKER_FAILED');
          if(event.data.type!=='RESULT')throw errorWithCode('INVALID_CLEARANCE_RESULT');
          finish(job,null,validateResult(event.data.result));
        }catch(error){finish(job,error);}
      };
      try{
        job.worker=createWorker();workersCreated++;
        job.worker.addEventListener('message',job.message);job.worker.addEventListener('error',job.error);job.worker.addEventListener('messageerror',job.error);
        signal?.addEventListener('abort',job.abort,{once:true});
        job.timer=setTimeout(()=>finish(job,errorWithCode('CLEARANCE_WORKER_TIMEOUT')),(limits.maxMilliseconds??MOBILE_CLEARANCE_BUDGET.maxMilliseconds)+3_000);
        const left=takeViewerSurfaceForWorker(a),right=takeViewerSurfaceForWorker(b);
        if(signal?.aborted||!isCurrent(binding))throw errorWithCode(signal?.aborted?'CANCELLED':'GEOMETRY_CHANGED',Boolean(signal?.aborted));
        job.worker.postMessage({type:'COMPUTE',jobId:job.id,a:left.payload,b:right.payload,toleranceWorld,budget:limits},[...left.transfer,...right.transfer]);
      }catch(error){finish(job,error);}
    });
  };
  return Object.freeze({compute,cancel,dispose(){cancel('DISPOSED');disposed=true;},getState(){return Object.freeze({status:disposed?'DISPOSED':active?'RUNNING':'IDLE',jobId:active?.id??null,completed,cancelled,workersCreated});}});
}

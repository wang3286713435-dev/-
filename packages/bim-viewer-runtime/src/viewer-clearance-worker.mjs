import {computeViewerClearance,MOBILE_CLEARANCE_BUDGET} from './viewer-clearance-kernel.mjs';

const fail=code=>{throw new Error(code);};
function validateSurface(surface){
  if(surface?.schemaVersion!=='viewer-surface-geometry/1'||surface.complete!==true||!(surface.trianglePositions instanceof Float64Array)
    ||!Number.isSafeInteger(surface.triangleCount)||surface.triangleCount<=0||surface.trianglePositions.length!==surface.triangleCount*9
    ||!Number.isSafeInteger(surface.partCount)||surface.partCount<=0||!Array.isArray(surface.partRanges)||surface.partRanges.length!==surface.partCount)fail('INCOMPLETE_SURFACE_METADATA');
  let next=0;const seen=new Set(),nextPartById=new Map();
  for(const part of surface.partRanges){
    if(!Number.isSafeInteger(part?.localId)||part.localId<=0||!Number.isSafeInteger(part.partIndex)||part.partIndex<0
      ||part.triangleStart!==next||!Number.isSafeInteger(part.triangleCount)||part.triangleCount<=0||seen.has(`${part.localId}:${part.partIndex}`)
      ||part.partIndex!==(nextPartById.get(part.localId)??0))fail('INCOMPLETE_SURFACE_METADATA');
    seen.add(`${part.localId}:${part.partIndex}`);nextPartById.set(part.localId,part.partIndex+1);next+=part.triangleCount;
  }
  if(next!==surface.triangleCount)fail('INCOMPLETE_SURFACE_METADATA');
}

/** Synchronous only inside a disposable dedicated Worker. Cancellation is performed by terminating it. */
export function handleViewerClearanceWorkerMessage(message){
  const jobId=message?.jobId;
  try{
    if(message?.type!=='COMPUTE'||!Number.isSafeInteger(jobId)||jobId<=0)fail('INVALID_CLEARANCE_JOB');
    validateSurface(message.a);validateSurface(message.b);
    const budget={};
    for(const key of Object.keys(MOBILE_CLEARANCE_BUDGET))if(message.budget?.[key]!==undefined)budget[key]=message.budget[key];
    return {type:'RESULT',jobId,result:computeViewerClearance({a:message.a,b:message.b,toleranceWorld:message.toleranceWorld,budget})};
  }catch(error){return {type:'ERROR',jobId,code:error?.message??'INVALID_CLEARANCE_JOB'};}
}

if(typeof WorkerGlobalScope!=='undefined'&&globalThis instanceof WorkerGlobalScope){
  globalThis.addEventListener('message',event=>globalThis.postMessage(handleViewerClearanceWorkerMessage(event.data)));
}

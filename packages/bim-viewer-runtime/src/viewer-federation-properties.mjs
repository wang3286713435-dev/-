import {isEmployeeSingleModelPropertiesDeadlineEnabled,readEmployeeSingleModelProperties,readInspectionArtifact} from './viewer-inspection-artifact.mjs';
import {readSampleComponentRecords} from './viewer-sample-properties.mjs';

const abortError=()=>new DOMException('构件属性读取已取消','AbortError');
const validText=value=>typeof value==='string'&&value.trim()&&value.length<=4096&&!/[\u0000-\u001f\u007f]/.test(value);

/** One retained source worker. Source fetches and selection requests have separate
 * lifetimes: cancelling a selection may retain its bounded standard index, while
 * a source/revision replacement or disposal always aborts and releases it. */
export function createFederatedPropertiesRouter({createClient,employeeFederatedPropertiesDeadline=false,isBoundEmployeeMember}={}) {
 if(typeof createClient!=='function')throw new TypeError('A properties client factory is required');
 let disposed=false,source=null,activeQuery=null,initializeGeneration=0,queryGeneration=0;
 const discard=context=>{
  if(!context||context.retired)return;
  context.retired=true;
  context.lifetime?.removeEventListener('abort',context.onLifetimeAbort);
  context.abort.abort();context.client?.dispose();context.client=null;
  if(source===context)source=null;
 };
 const cancel=()=>{
  const query=activeQuery;activeQuery=null;
  if(query)query.abort.abort();
 };
 const check=query=>{
  if(disposed||query.abort.signal.aborted||activeQuery!==query||source!==query.source||query.source.retired)throw abortError();
 };
 const fetchCurrent=async(context,path,options={})=>{
  const signal=options.signal?AbortSignal.any([context.abort.signal,options.signal]):context.abort.signal;
  if(context.retired||signal.aborted)throw abortError();
  const response=await context.fetchArtifact(path,{...options,signal});
  if(context.retired||signal.aborted){
   try{void Promise.resolve(response?.body?.cancel?.()).catch(()=>{});}catch{/* A closed body has no retained reader. */}
   throw abortError();
  }
  return response;
 };
 const standardIndex=context=>{
  if(context.loading)return context.loading;
  context.loading=(async()=>{
   try{
    const fetchArtifact=(path,options)=>fetchCurrent(context,path,options);
    const buffer=context.extendedDeadline
     ? await readEmployeeSingleModelProperties({enabled:true,request:context.request,fetchArtifact,signal:context.abort.signal})
     : await readInspectionArtifact({allowed:true,url:context.request.properties,
      expectedBytes:context.request.propertiesSizeBytes,fetchArtifact});
    if(disposed||context.retired||source!==context)throw abortError();
    const client=createClient();context.client=client;
    await client.initialize(buffer,{expectedBytes:buffer.byteLength,generation:++initializeGeneration});
    if(disposed||context.retired||source!==context)throw abortError();
    return client;
   }catch(error){discard(context);throw error;}
  })();
  // A cancelled selection may leave its source initialization running for reuse.
  // Its later error still has an observer even when no selection is awaiting it.
  context.loading.catch(()=>{});
  return context.loading;
 };
 const run=async query=>{
  const context=query.source,{request}=context;let client;
  if(request.localPreviewProperties){
   context.client?.dispose();context.client=null;
   const records=await readSampleComponentRecords(request,query.component,{fetchArtifact:(path,options)=>fetchCurrent(context,path,options),
    signal:AbortSignal.any([context.abort.signal,query.abort.signal])});
   check(query);client=createClient();context.client=client;query.client=client;
   try{await client.initialize(records.buffer,{expectedBytes:records.expectedBytes,generation:++initializeGeneration});}
   catch(error){if(context.client===client){client.dispose();context.client=null;}throw error;}
  }else client=await standardIndex(context);
  check(query);query.client=client;
  // The retained worker orders its own requests; host generation counters may restart.
  const response=await client.query(query.component.stableId,{localIds:query.component.localIds,generation:query.workerGeneration});
  check(query);if(response==null)throw abortError();
  return {detail:response.detail??null};
 };
 return Object.freeze({
  async query({member,component,generation,signal}={}){
   cancel();if(disposed||signal?.aborted)throw abortError();
   const request=member?.request;
   if(!validText(member?.key)||!request||typeof member.fetchArtifact!=='function'
    ||![request.projectId,request.modelId,request.revisionId].every(validText))throw new Error('属性来源缺少固定模型修订');
   const identity=JSON.stringify([member.key,request.projectId,request.modelId,request.revisionId,
    request.properties??null,request.propertiesSizeBytes??null,request.baseArtifactManifestSha256??null,Boolean(request.localPreviewProperties)]);
   if(source&&source.key!==identity)discard(source);
   if(!Array.isArray(request.allowedActions)||!request.allowedActions.includes('VIEW_COMPONENT_PROPERTIES')){discard(source);throw new Error('没有该专业模型的属性查看权限');}
   if(!validText(component?.stableId)||!Array.isArray(component.localIds)||!component.localIds.length||component.localIds.length>100000
    ||new Set(component.localIds).size!==component.localIds.length||component.localIds.some(id=>!Number.isSafeInteger(id)||id<=0)
    ||component.source?.modelKey||!Number.isSafeInteger(generation)||generation<=0)throw new Error('属性查询必须使用源构件身份和有效代次');
   if(!request.properties&&!request.localPreviewProperties)return {detail:null};
   // Only the selected leaf capability may reuse the fixed property reader, never the federation envelope.
   const extendedDeadline=employeeFederatedPropertiesDeadline===true&&!request.localPreviewProperties
    &&isEmployeeSingleModelPropertiesDeadlineEnabled(true,request)&&isBoundEmployeeMember?.(member)===true;
   if(source&&(source.extendedDeadline!==extendedDeadline||(extendedDeadline
    &&(source.request!==request||source.memberFetch!==member.fetchArtifact||source.lifetime!==signal))))discard(source);
   if(!source){
    const context={key:identity,request,memberFetch:member.fetchArtifact,fetchArtifact:member.fetchArtifact.bind(member),
     abort:new AbortController(),client:null,loading:null,retired:false,extendedDeadline};
    source=context;
    if(extendedDeadline&&signal){
     context.lifetime=signal;context.onLifetimeAbort=()=>discard(context);
     signal.addEventListener('abort',context.onLifetimeAbort,{once:true});
    }
   }
   const query={source,generation,workerGeneration:++queryGeneration,component:{stableId:component.stableId,localIds:[...component.localIds]},abort:new AbortController(),client:null};
   activeQuery=query;
   let rejectCancellation;
   const cancelled=new Promise((_resolve,reject)=>{rejectCancellation=reject;});
   const onCancel=()=>{query.client?.cancel();rejectCancellation(abortError());};
   const onCallerAbort=()=>query.abort.abort();
   query.abort.signal.addEventListener('abort',onCancel,{once:true});
   signal?.addEventListener('abort',onCallerAbort,{once:true});
   try{
    if(signal?.aborted)onCallerAbort();
    return await Promise.race([run(query),cancelled]);
   }catch(error){if(disposed||query.abort.signal.aborted||activeQuery!==query)throw abortError();throw error;}
   finally{
    query.abort.signal.removeEventListener('abort',onCancel);signal?.removeEventListener('abort',onCallerAbort);
    if(activeQuery===query)activeQuery=null;
   }
  },
  cancel,
  retireSource(){cancel();discard(source);},
  dispose(){if(disposed)return;disposed=true;cancel();discard(source);},
 });
}

import {readGeometryArtifact} from './viewer-download.mjs';
import {bindGeometryUnitToBytesAsync} from './viewer-geometry-units.mjs';
import {readInspectionArtifact} from './viewer-inspection-artifact.mjs';
import {createViewerTreeSourceLoader} from './viewer-tree-source-loader.mjs';
import {readSamplePropertySummary,applySampleSummary} from './viewer-sample-properties.mjs';
import {buildingFrameTranslation} from './viewer-building-frame.mjs';
import {applyMemberAlignmentToObject, createIdentityAlignmentTransform, normalizeAlignmentTransform} from './viewer-federation-alignment.mjs';
import {validateEngineeringClassificationEvidence} from './viewer-engineering-classification.mjs';
import {validateViewerIfcSystemMembership} from './viewer-ifc-system-membership.mjs';
import {describeViewerLoadError, fetchViewerArtifact, viewerLoadFailure} from './viewer-load-recovery.mjs';

const INITIAL_READ_TIMEOUT_MS=120_000;

/** Two queued preparations, one ordered SDK consumer. Settled bytes keep their
 * slot until consumed; early rejection is observed even while an older SDK job runs. */
export async function runOrderedFederationPipeline({members,prepare,load,signal,onLoaded=()=>{},onFailed=()=>{}}){
 if(!Array.isArray(members)||typeof prepare!=='function'||typeof load!=='function')throw new TypeError('Invalid federation pipeline');
 const controller=new AbortController(),taskSignal=signal?AbortSignal.any([signal,controller.signal]):controller.signal;
 const queue=new Map(),loaded=[];let cursor=0,rejectCancellation;
 const cancellation=new Promise((_,reject)=>{rejectCancellation=()=>reject(taskSignal.reason??new DOMException('专业加载已取消','AbortError'));});
 cancellation.catch(()=>{});
 taskSignal.addEventListener('abort',rejectCancellation,{once:true});
 const schedule=()=>{while(!taskSignal.aborted&&cursor<members.length&&queue.size<2){
  const index=cursor++;
  queue.set(index,Promise.resolve().then(()=>{taskSignal.throwIfAborted();return prepare(members[index],{signal:taskSignal});})
   .then(value=>({value}),error=>({error})));
 }};
 try{
  taskSignal.throwIfAborted();schedule();
  for(let index=0;index<members.length;index++){
   const outcome=await Promise.race([queue.get(index),cancellation]);taskSignal.throwIfAborted();
   queue.delete(index);schedule();
   try{
    if(Object.hasOwn(outcome,'error'))throw outcome.error;
    const value=await Promise.race([Promise.resolve().then(()=>load(members[index],outcome.value,{signal:taskSignal})),cancellation]);
    taskSignal.throwIfAborted();loaded.push(value);onLoaded(members[index],value);
   }catch(error){taskSignal.throwIfAborted();if(error?.name==='AbortError')throw error;onFailed(members[index],error);}
  }
  return loaded;
 }finally{
  taskSignal.removeEventListener('abort',rejectCancellation);controller.abort();queue.clear();
 }
}

const preparedSources=new WeakMap();
const loadedCoverage=new WeakMap();

/** Reuse the SDK's ordered IDs only for the first registration of this exact loaded member. */
export function takeLoadedFederationGeometryIds(member){
 const snapshot=loadedCoverage.get(member);
 if(!snapshot)return undefined;
 loadedCoverage.delete(member);
 if(snapshot.model===member.model&&snapshot.object===member.model.object&&snapshot.key===member.key
  &&snapshot.request===member.request&&snapshot.ids===member.geometryIds)return snapshot.ids;
 return undefined;
}
function validateMemberRead(member){
 const request=member.request;
 if(!Array.isArray(request?.allowedActions)||!request.allowedActions.includes('VIEW_MODEL'))
  throw viewerLoadFailure('VIEWER_PERMISSION_DENIED','该专业没有模型查看权限');
 if(!Number.isSafeInteger(request.fragmentSizeBytes)||request.fragmentSizeBytes<=0||request.fragmentSizeBytes>134217728)throw new Error('专业模型大小超过叠图读取范围');
 return request;
}

function classificationEvidence(request, componentIndex, geometryIds) {
 return {
  sourceSha256:request.snapshotChecksum,sourceSizeBytes:request.sourceSizeBytes,sourceIfcSchema:request.sourceIfcSchema,
  baseArtifactManifestSha256:request.baseArtifactManifestSha256,fragmentSha256:request.fragmentSha256,
  componentIndexSha256:request.componentIndexSha256,componentIndex,geometryIds,
 };
}

function withSystemMembership(value, expected, engineeringClassification) {
 try {
  const systemMembership=validateViewerIfcSystemMembership(value,expected);
  return Object.freeze({...engineeringClassification,systemMembership});
 } catch (error) {
  throw viewerLoadFailure('VIEWER_INVALID_DATA','系统数据与已加载模型不匹配',error);
 }
}

/** Refresh only the optional binding and membership. The SDK model remains owned by its existing federation. */
export async function retryFederationSystemMembership({member,signal}) {
 const engineeringClassification=member.engineeringClassification;
 try {
  signal?.throwIfAborted();
  const request=validateMemberRead(member);
  if (!request.allowedActions.includes('VIEW_COMPONENT_LIST'))
   throw viewerLoadFailure('VIEWER_PERMISSION_DENIED','该专业没有系统数据查看权限');
  if (member.systemMembershipError?.action!=='retry' || typeof member.retrySystemMembership!=='function')
   throw viewerLoadFailure('VIEWER_INVALID_DATA','没有可重试的系统数据');
  const membership=await member.retrySystemMembership(signal);
  signal?.throwIfAborted();
  return {
   engineeringClassification: membership
    ? withSystemMembership(membership,classificationEvidence(request,member.componentIndex,member.geometryIds),engineeringClassification)
    : engineeringClassification,
   systemMembershipError:null,
  };
 } catch(error) {
  signal?.throwIfAborted();
  if (error?.name==='AbortError') throw error;
  return {engineeringClassification,systemMembershipError:describeViewerLoadError(error,{scope:'system'})};
 }
}

/** Preparation is bounded and source-verified, but never enters the SDK. */
export async function prepareFederationMember({member,signal,onProgress=()=>{},onStage=()=>{},geometryCache=null}){
 const request=validateMemberRead(member),localAbort=new AbortController();
 signal=signal?AbortSignal.any([signal,localAbort.signal]):localAbort.signal;
 const fetchArtifact=(path,options={})=>fetchViewerArtifact((url,init)=>member.fetchArtifact(url,init),path,{
  ...options,signal:options.signal&&signal?AbortSignal.any([options.signal,signal]):options.signal??signal,
 });
 const loader=createViewerTreeSourceLoader({fetchArtifact,cache:geometryCache,timeoutMs:INITIAL_READ_TIMEOUT_MS});let retained=false;
 try{
  signal.throwIfAborted();onStage({phase:'preparing'});
  const listAllowed=request.allowedActions.includes('VIEW_COMPONENT_LIST');
  const [bytes,sources,metadataBytes,summary]=await Promise.all([
   readGeometryArtifact({fetchArtifact,path:request.fragment,expectedBytes:request.fragmentSizeBytes,
    expectedSha256:member.geometryUnit?.fragmentSha256??request.fragmentSha256,authorized:true,cache:geometryCache,signal,onProgress,onCached:()=>onStage({phase:'cache'})}),
   listAllowed?loader.load({...request,...(request.surface==='sample'?{expectedSha256s:{componentIndex:request.componentIndexSha256,relations:request.relationsSha256},expectedSizes:{componentIndex:request.componentIndexSizeBytes,relations:request.relationsSizeBytes}}:{})}):Promise.resolve({componentIndex:null,relations:null,errors:[]}),
   readInspectionArtifact({allowed:listAllowed||request.allowedActions.includes('VIEW_COMPONENT_PROPERTIES'),url:request.metadata,expectedBytes:request.metadataSizeBytes,maxBytes:2097152,fetchArtifact,timeoutMs:INITIAL_READ_TIMEOUT_MS}),
   listAllowed&&request.localPreviewProperties?readSamplePropertySummary(request,{fetchArtifact,signal,timeoutMs:INITIAL_READ_TIMEOUT_MS,cache:geometryCache}):Promise.resolve(null),
  ]);
  signal.throwIfAborted();onStage({phase:'validating'});
  if(!sources||sources.errors.length){
   const errors=Object.freeze([...(sources?.errors??['TREE_SOURCE_UNAVAILABLE'])]);
   throw Object.assign(new Error(`专业构件目录校验失败：${errors.join('、')}`),{code:'FEDERATION_TREE_READ_FAILED',treeSourceErrors:errors});
  }
  const binding=await bindGeometryUnitToBytesAsync(member.geometryUnit,bytes);
  signal.throwIfAborted();
  if(member.geometryUnit&&binding.status!=='BOUND')throw new Error('专业几何单位与实际产物不一致');
  const tree=summary?applySampleSummary(sources,summary):sources;
  const prepared=Object.freeze({sourceBytes:bytes,unitBinding:binding,componentIndex:tree.componentIndex,relations:tree.relations,
   metadata:metadataBytes?JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(metadataBytes)):null});
  preparedSources.set(prepared,{member,request});retained=true;onStage({phase:'prepared'});return prepared;
 }finally{
  if(!retained)localAbort.abort();loader.dispose();
 }
}

/** SDK consumption stays ordered; a failed/aborted member cannot retain a model. */
export async function loadFederationMember({member,fragments,camera,signal,modelId,onProgress=()=>{},onStage=()=>{},prepared,geometryCache=null}){
 const request=validateMemberRead(member),localAbort=new AbortController();
 signal=signal?AbortSignal.any([signal,localAbort.signal]):localAbort.signal;
 let rawModel,retained=false;
 const cancel=()=>{try{void Promise.resolve(fragments.abort?.(modelId)).catch(()=>{});}catch{/* Manager may already be disposed. */}};
 signal.addEventListener('abort',cancel,{once:true});
 try{
  signal.throwIfAborted();
  const data=prepared??await prepareFederationMember({member,signal,onProgress,onStage,geometryCache});
  const owner=preparedSources.get(data);
  if(owner?.member!==member||owner.request!==request)throw new Error('专业预取数据与当前来源不一致');
  const bytes=data.sourceBytes;signal.throwIfAborted();onStage({phase:'parsing'});
  rawModel=await fragments.load(bytes.slice(0),{modelId,camera});signal?.throwIfAborted();
  if(member.sourceFrame!==undefined){
   if(request.surface!=='sample'||data.unitBinding?.unit?.metersPerUnit!==1)throw new Error('建筑参考系恢复需要已绑定的米制样例来源');
   const offset=buildingFrameTranslation(member.sourceFrame,{sourceSha256:request.snapshotChecksum,fragmentSha256:request.fragmentSha256});
   rawModel.object.position.x+=offset[0];rawModel.object.position.y+=offset[1];rawModel.object.position.z+=offset[2];
  }
  const basePlacement=Object.freeze({
   position:Object.freeze(rawModel.object.position.toArray()),
   quaternion:Object.freeze(rawModel.object.quaternion?.toArray?.()??[0,0,0,1]),
  });
  let appliedTransform=null;
  if(member.alignmentTransform&&typeof member.alignmentTransform==='object'){
   appliedTransform=normalizeAlignmentTransform(member.alignmentTransform,member.alignmentMode??'MANUAL');
   applyMemberAlignmentToObject(rawModel.object,basePlacement,appliedTransform);
  }
  rawModel.object.updateWorldMatrix(true,false);
  const [ids,coordinates,matrix]=await Promise.all([rawModel.getItemsIdsWithGeometry(),rawModel.getCoordinates(),rawModel.getCoordinationMatrix()]);
  signal?.throwIfAborted();
  const geometryIds=Array.isArray(ids)?Object.freeze([...ids]):ids;
  let engineeringClassification,systemMembershipError=member.systemMembershipError;
  if(request.surface==='sample'&&request.allowedActions.includes('VIEW_COMPONENT_LIST')&&request.sampleSidecars){
   const expected=classificationEvidence(request,data.componentIndex,geometryIds);
   if(request.sampleSidecars.classification){
    try {engineeringClassification=validateEngineeringClassificationEvidence(request.sampleSidecars.classification,expected);}
    catch { /* Optional classification errors leave ordinary browsing available. */ }
   }
   if(request.sampleSidecars.systemMembership){
    try { engineeringClassification=withSystemMembership(request.sampleSidecars.systemMembership,expected,engineeringClassification); }
    catch (error) { systemMembershipError=describeViewerLoadError(error,{scope:'system'}); }
   }
  }
  const result={...member,...data,model:rawModel,geometryIds,engineeringClassification,
   basePlacement,
   alignmentTransform:appliedTransform??createIdentityAlignmentTransform(member.alignmentMode??'AUTO_SHARED_COORDS'),
   ...(systemMembershipError?{systemMembershipError}:{}),
   coordinates:[...coordinates],coordinationMatrix:[...matrix.elements],placement:rawModel.object.position.toArray()};
  if(Array.isArray(geometryIds))loadedCoverage.set(result,{model:rawModel,object:rawModel.object,key:member.key,request:result.request,ids:geometryIds});
  retained=true;return result;
 }finally{
  if(!retained)localAbort.abort();
  signal.removeEventListener('abort',cancel);
  if(!retained&&fragments.models?.list?.has(modelId))await fragments.disposeModel(modelId).catch(()=>{});
 }
}

/** Automatic SDK coordination restores translations only. When allowManualAlignmentFallback
 * is enabled (platform overlays), incompatible rotations or large offsets degrade safely to
 * NEEDS_MANUAL_ALIGNMENT so users can still inspect and align models in the studio. */
export function validateFederationCoordinates({members,baseCoordinates,allowManualAlignmentFallback=false}){
 const position=value=>{
  const values=Array.isArray(value)?value:ArrayBuffer.isView(value)?Array.from(value):null;
  if(!values||![3,9].includes(values.length)||!values.every(Number.isFinite))return null;
  if(values.length===9){const x=values.slice(3,6),y=values.slice(6,9),cross=[x[1]*y[2]-x[2]*y[1],x[2]*y[0]-x[0]*y[2],x[0]*y[1]-x[1]*y[0]];
   if(Math.hypot(...cross)<=1e-12)return null;}
  return values.slice(0,3);
 };
 const basePosition=position(baseCoordinates);
 if(!Array.isArray(members)||!members.length||!basePosition)throw new Error('叠图参考坐标无效');
 const hasPlatformAlignment=allowManualAlignmentFallback||members.some(m=>typeof m.alignmentMode==='string');
 const first=members[0].coordinationMatrix,linear=[0,1,2,4,5,6,8,9,10];
 let anyNeedsManual=false,anyManual=false;
 const memberStates=[];
 for(const member of members){
  const m=member.coordinationMatrix,c=position(member.coordinates),p=member.placement;
  const declaredMode=member.alignmentMode;
  if(declaredMode==='NEEDS_MANUAL_ALIGNMENT')anyNeedsManual=true;
  if(declaredMode==='MANUAL_ALIGNED')anyManual=true;
  const rotationOk=Array.isArray(m)&&m.length===16&&m.every(Number.isFinite)&&Math.abs(m[15]-1)<=1e-10
   &&![3,7,11].some(i=>Math.abs(m[i])>1e-10)&&!linear.some(i=>Math.abs(m[i]-first[i])>1e-10)
   &&Array.isArray(c)&&c.length===3&&c.every(Number.isFinite)&&Array.isArray(p)&&p.length===3&&p.every(Number.isFinite);
  if(!rotationOk){
   if(!hasPlatformAlignment)throw new Error('专业坐标旋转不一致，需要核对共享坐标后再叠合');
   if(declaredMode!=='MANUAL_ALIGNED')anyNeedsManual=true;
  }else if(!hasPlatformAlignment){
   for(let axis=0;axis<3;axis++){
    const extra=buildingFrameTranslation(member.sourceFrame),expected=basePosition[axis]-c[axis]+extra[axis],tol=Number.EPSILON*256*Math.max(1,Math.abs(expected),Math.abs(basePosition[axis]),Math.abs(c[axis]));
    if(Math.abs(p[axis]-expected)>tol)throw new Error('专业共享坐标恢复不一致，已停止叠合');
   }
  }
  memberStates.push(Object.freeze({
   key:member.key,
   alignmentMode:declaredMode??(rotationOk?'AUTO_SHARED_COORDS':'NEEDS_MANUAL_ALIGNMENT'),
   alignmentTransform:member.alignmentTransform??createIdentityAlignmentTransform(),
   coordinates:Object.freeze([...member.coordinates]),
   placement:Object.freeze([...member.placement]),
   coordinationMatrix:Object.freeze([...member.coordinationMatrix]),
   buildingFrameTranslation:Object.freeze(buildingFrameTranslation(member.sourceFrame)),
  }));
 }
 const bound=members.every(m=>m.unitBinding?.status==='BOUND'),factors=new Set(members.filter(m=>m.unitBinding?.unit).map(m=>m.unitBinding.unit.metersPerUnit));
 if(factors.size>1&&!hasPlatformAlignment)throw new Error('专业最终几何单位不同，需要转换坐标后再叠合');
 const status=anyNeedsManual?'NEEDS_MANUAL_ALIGNMENT':anyManual?'MANUAL_ALIGNED':bound?'COORDINATED':'SOURCE_COORDINATES_UNCALIBRATED';
 return Object.freeze({status,baseCoordinates:Object.freeze(basePosition),baseCoordinateRecord:Object.freeze(Array.from(baseCoordinates)),
  members:Object.freeze(memberStates)});
}

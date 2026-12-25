import {sha256Hex} from './viewer-sha256.mjs';
import {readSampleRequest, sampleArtifactPath, sampleShardPath} from './viewer-sample-source.mjs';
import {bindGeometryUnit} from './viewer-geometry-units.mjs';
import {validateBuildingFrameSet} from './viewer-building-frame.mjs';
import {withViewerReadDeadline} from './viewer-read-deadline.mjs';
import {describeViewerLoadError, fetchViewerArtifact, viewerHttpReadFailure, viewerLoadFailure} from './viewer-load-recovery.mjs';

const digest=value=>typeof value==='string'&&/^[a-f0-9]{64}$/.test(value);
const text=(value,max)=>typeof value==='string'&&value.trim()&&value.length<=max&&!/[\u0000-\u001f\u007f]/.test(value);
const fail=message=>{throw viewerLoadFailure('VIEWER_INVALID_DATA',message);};
const CATALOG_READ_TIMEOUT_MS=30_000;
const MANIFEST_READ_TIMEOUT_MS=120_000;
const SYSTEM_OVERLAY_PATH = '/assets/federation-system-membership-overlay.json';
const SYSTEM_MEMBERSHIP_PATH = '/assets/ifc-system-membership.json';
const SYSTEM_OVERLAY_MAX_BYTES = 16_384;
const SYSTEM_MEMBERSHIP_MAX_BYTES = 2_097_152;
const OPTIONAL_READ_TIMEOUT_MS = 10_000;

async function boundedJson(response,signal,maxBytes=1_048_576){
 if(!response.ok){
  void response.body?.cancel().catch(()=>{});
  throw viewerHttpReadFailure(response.status);
 }
 if(!response.body?.getReader)fail('叠图清单读取失败');
 const reader=response.body.getReader(),chunks=[];let length=0;
 const cancel=()=>{void reader.cancel().catch(()=>{});};signal?.addEventListener('abort',cancel,{once:true});
 try{while(true){signal?.throwIfAborted();const {value,done}=await reader.read();if(done)break;length+=value.byteLength;if(length>maxBytes)fail('叠图清单超过读取上限');chunks.push(value);}signal?.throwIfAborted();}
 catch(error){cancel();throw error;}finally{signal?.removeEventListener('abort',cancel);reader.releaseLock();}
 const bytes=new Uint8Array(length);let offset=0;for(const chunk of chunks){bytes.set(chunk,offset);offset+=chunk.byteLength;}
 let value;
 try { value=JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(bytes)); }
 catch { fail('叠图数据格式无效'); }
 const checksum=await sha256Hex(bytes);
 signal?.throwIfAborted();
 return {value,checksum,byteLength:length};
}

async function readOptionalJson(fetchImpl, path, signal, maxBytes) {
  return withViewerReadDeadline(async readSignal => {
    const response = await fetchViewerArtifact(fetchImpl, path, {
      credentials: 'omit', cache: 'no-store', redirect: 'error', signal: readSignal,
    });
    if (response.redirected || response.status === 404) {
      void response.body?.cancel().catch(() => {});
      if (response.redirected) fail('不接受系统数据重定向');
      return null;
    }
    return boundedJson(response, readSignal, maxBytes);
  }, { signal, timeoutMs: OPTIONAL_READ_TIMEOUT_MS,
    timeoutError: viewerLoadFailure('VIEWER_SYSTEM_READ_TIMEOUT', '系统数据读取超时') });
}

function hasExactKeys(value, keys) {
  return value && typeof value === 'object' && !Array.isArray(value)
    && Object.keys(value).length === keys.length && keys.every(key => Object.hasOwn(value, key));
}

async function readSystemOverlay(fetchImpl, signal, baseChecksum, sourceKeys) {
  const response = await readOptionalJson(fetchImpl, SYSTEM_OVERLAY_PATH, signal, SYSTEM_OVERLAY_MAX_BYTES);
  if (!response) return null;
  const overlay = response.value;
  if (!hasExactKeys(overlay, ['schemaVersion', 'baseCatalogSha256', 'members'])
    || overlay.schemaVersion !== 'bim-viewer-ifc-system-overlay/1' || overlay.baseCatalogSha256 !== baseChecksum
    || !Array.isArray(overlay.members) || overlay.members.length > sourceKeys.size) fail('系统清单与叠图版本不匹配');
  const bindings = new Map();
  for (const member of overlay.members) {
    if (!hasExactKeys(member, ['key', 'sourceSha256', 'manifestSha256', 'componentIndexSha256', 'systemMembership'])
      || !sourceKeys.has(member.key) || bindings.has(member.key) || !digest(member.sourceSha256)
      || !digest(member.manifestSha256) || !digest(member.componentIndexSha256)) fail('系统清单包含无效专业绑定');
    const descriptor = member.systemMembership;
    if (!hasExactKeys(descriptor, ['path', 'sizeBytes', 'checksum']) || descriptor.path !== SYSTEM_MEMBERSHIP_PATH
      || !Number.isSafeInteger(descriptor.sizeBytes) || descriptor.sizeBytes <= 0
      || descriptor.sizeBytes > SYSTEM_MEMBERSHIP_MAX_BYTES || !digest(descriptor.checksum)) fail('系统文件描述无效');
    bindings.set(member.key, member);
  }
  return bindings;
}

async function readSystemMembership(fetchImpl, member, descriptor, signal) {
  if (descriptor?.path !== SYSTEM_MEMBERSHIP_PATH || !digest(descriptor.checksum)
    || !Number.isSafeInteger(descriptor.sizeBytes) || descriptor.sizeBytes <= 0
    || descriptor.sizeBytes > SYSTEM_MEMBERSHIP_MAX_BYTES) fail('系统文件描述无效');
  const response = await readOptionalJson(fetchImpl, member.resourcePrefix + SYSTEM_MEMBERSHIP_PATH, signal, descriptor.sizeBytes);
  if (!response) return null;
  if (response.byteLength !== descriptor.sizeBytes || response.checksum !== descriptor.checksum) fail('系统文件与产物摘要不一致');
  if (!response.value || typeof response.value !== 'object' || Array.isArray(response.value)) fail('系统文件格式无效');
  return response.value;
}

function readCatalog(fetchImpl, signal) {
  return withViewerReadDeadline(async catalogSignal => {
    const response = await fetchViewerArtifact(fetchImpl, '/assets/federation.json', {
      credentials:'omit', cache:'no-store', signal:catalogSignal,
    });
    return boundedJson(response, catalogSignal);
  }, {signal, timeoutMs:CATALOG_READ_TIMEOUT_MS,
    timeoutError:viewerLoadFailure('FEDERATION_CATALOG_TIMEOUT', '叠图清单读取超时，请检查网络后重试')});
}

/** Explicit sample entry only. Every child keeps the same bounded single-model
 * manifest validation and its own fixed resource prefix. No session is granted. */
export async function readSampleFederation(fetchImpl=fetch,signal,{getAllowedActions,enableSystemMembershipOverlay=false,artifactCache=null}={}){
 const {value:catalog,checksum}=await readCatalog(fetchImpl,signal);
 signal?.throwIfAborted();
 if(catalog?.schemaVersion!=='bim-viewer-federation-preview/1'||catalog.publicationState!=='LOCAL_PREVIEW_ONLY'
  ||!text(catalog.coordinateSystemKey,256)||!Array.isArray(catalog.members)||catalog.members.length<2||catalog.members.length>12)fail('叠图清单格式或数量无效');
 const keys=new Set(),prefixes=new Set(),snapshots=new Set();
 for(const item of catalog.members){
  if(!item||!/^[-_A-Za-z0-9]{1,64}$/.test(item.key??'')||keys.has(item.key)||!text(item.name,128)
    ||!text(item.fileName,256)||!text(item.discipline,64)||item.resourcePrefix!==`/models/${item.key}`
    ||prefixes.has(item.resourcePrefix)||!digest(item.sourceSha256)||!digest(item.manifestSha256)||snapshots.has(item.sourceSha256)
    ||bindGeometryUnit(item.geometryUnit).status!=='UNVERIFIED')fail('叠图成员身份、坐标单位或资源路径无效');
  keys.add(item.key);prefixes.add(item.resourcePrefix);snapshots.add(item.sourceSha256);
 }
 // The SDK restores its per-source origin in one common numerical frame.
 // Differing SOURCE IFC units are supported after converter normalization;
 // differing final geometry units require a separately evidenced transform.
 if(new Set(catalog.members.map(item=>item.geometryUnit.metersPerUnit)).size!==1)fail('叠图几何坐标单位不一致，需要先核对转换坐标');
 const frames=validateBuildingFrameSet(catalog.members);
 const members=new Array(catalog.members.length),batchAbort=new AbortController();
 const batchSignal=signal?AbortSignal.any([signal,batchAbort.signal]):batchAbort.signal;
 let nextMember=0,systemOverlay;
 const readMember=async item=>{
  batchSignal.throwIfAborted();let request;
  const fetchArtifact=(path,options={})=>{
   const fixed=['manifest.json','model.frag','component-index.json','relations.json','properties.json','model-metadata.json'].map(sampleArtifactPath).includes(path);
   const sidecar=Object.values(item.sidecars??{}).some(value=>value?.path===path);
   const shard=request?.localPreviewProperties?.shards.some(value=>sampleShardPath(value.localId)===path);
   if(typeof path!=='string'||(!fixed&&!sidecar&&!shard))fail('叠图成员产物路径不受支持');
   if(request){
    const granted=action=>request.allowedActions.includes(action);
    if(!granted('VIEW_MODEL'))fail('该专业没有模型查看权限');
    if((sidecar||[sampleArtifactPath('component-index.json'),sampleArtifactPath('relations.json')].includes(path))&&!granted('VIEW_COMPONENT_LIST'))fail('该专业没有构件目录或分类颜色查看权限');
    if((shard||path===sampleArtifactPath('properties.json'))&&!granted('VIEW_COMPONENT_PROPERTIES'))fail('该专业没有构件属性查看权限');
    if(path===sampleArtifactPath('model-metadata.json')&&!granted('VIEW_COMPONENT_LIST')&&!granted('VIEW_COMPONENT_PROPERTIES'))fail('该专业没有构件元数据查看权限');
   }
   const combined=options.signal&&signal?AbortSignal.any([options.signal,signal]):options.signal??signal;
   combined?.throwIfAborted();
   // Authorize and bind current manifests afresh. Payloads may reuse the HTTP
   // cache behind the authorized redirect; size/hash checks still run on bytes.
   return fetchViewerArtifact(fetchImpl,item.resourcePrefix+path,{...options,credentials:'omit',
    cache:path===sampleArtifactPath('manifest.json')?'no-store':options.cache??'default',signal:combined});
  };
  const readManifest = (readSignal, baseSidecars, {useCache=true}={}) => withViewerReadDeadline(async taskSignal => {
    const boundFetch = async (path, options) => {
      const response = await fetchArtifact(path, options);
      if (path === sampleArtifactPath('manifest.json') && !response.ok) {
        void response.body?.cancel().catch(() => {});
        throw viewerHttpReadFailure(response.status);
      }
      return response;
    };
    const fresh = await readSampleRequest(boundFetch, taskSignal, baseSidecars, {
      getAllowedActions,
      cache: useCache ? artifactCache : null,
      expectedManifestSha256: item.manifestSha256,
    });
    taskSignal.throwIfAborted();
    if (fresh.baseArtifactManifestSha256 !== item.manifestSha256 || fresh.snapshotChecksum !== item.sourceSha256
      || fresh.fragmentSha256 !== item.geometryUnit.fragmentSha256 || !digest(fresh.componentIndexSha256)
      || !digest(fresh.relationsSha256)) fail('叠图成员来源或产物校验不一致');
    return fresh;
  }, {signal:readSignal, timeoutMs:MANIFEST_READ_TIMEOUT_MS,
    timeoutError:viewerLoadFailure('FEDERATION_MANIFEST_TIMEOUT', `专业 ${item.key} 模型清单读取超时`)});
  const configured = item.sidecars && typeof item.sidecars === 'object' && !Array.isArray(item.sidecars)
    && Object.hasOwn(item.sidecars, 'systemMembership');
  const baseSidecars = configured ? Object.fromEntries(Object.entries(item.sidecars).filter(([key]) => key !== 'systemMembership')) : item.sidecars;
  try { request = await readManifest(batchSignal, baseSidecars); }
  catch (error) { batchAbort.abort(error); throw error; }

  // Optional membership starts only after this source's manifest and grant are bound.
  let systemMembershipError,retrySystemMembership;
  if ((configured || enableSystemMembershipOverlay === true) && request.sourceIfcSchema === 'IFC4'
    && request.allowedActions.includes('VIEW_COMPONENT_LIST')) {
    const readMemberSystem = async (boundRequest, readSignal, initial = false) => {
      readSignal?.throwIfAborted();
      if (configured) return readSystemMembership(fetchImpl, item, item.sidecars.systemMembership, readSignal);
      const readOverlay = () => readSystemOverlay(fetchImpl, readSignal, checksum, keys);
      if (initial) systemOverlay ??= readOverlay();
      const binding = (await (initial ? systemOverlay : readOverlay()))?.get(item.key);
      if (!binding) return null;
      if (binding.sourceSha256 !== boundRequest.snapshotChecksum || binding.manifestSha256 !== boundRequest.baseArtifactManifestSha256
        || binding.componentIndexSha256 !== boundRequest.componentIndexSha256) fail('系统数据与专业模型版本不匹配');
      return readSystemMembership(fetchImpl, item, binding.systemMembership, readSignal);
    };
    try {
      const membership = await readMemberSystem(request, batchSignal, true);
      if (membership) request = Object.freeze({...request, sampleSidecars:Object.freeze({...request.sampleSidecars, systemMembership:membership})});
    } catch (error) {
      batchSignal.throwIfAborted();
      systemMembershipError = describeViewerLoadError(error, {scope:'system'});
      if (systemMembershipError.action === 'retry') {
        retrySystemMembership = async retrySignal => {
          const currentSignal = retrySignal && signal ? AbortSignal.any([retrySignal, signal]) : retrySignal ?? signal;
          const latest = await readCatalog(fetchImpl, currentSignal);
          if (latest.checksum !== checksum) fail('叠图版本已变化，需要重新打开');
          const fresh = await readManifest(currentSignal, undefined, {useCache:false});
          if (!fresh.allowedActions.includes('VIEW_COMPONENT_LIST'))
            throw viewerLoadFailure('VIEWER_PERMISSION_DENIED', '该专业没有系统数据查看权限');
          return readMemberSystem(fresh, currentSignal);
        };
      }
    }
  }
  batchSignal.throwIfAborted();
  return Object.freeze({key:item.key,name:item.name,discipline:item.discipline,fileName:item.fileName,
   ...(item.isReference===true?{isReference:true}:{}),
   ...(typeof item.alignmentMode==='string'?{alignmentMode:item.alignmentMode}:{}),
   ...(item.alignmentTransform&&typeof item.alignmentTransform==='object'?{alignmentTransform:Object.freeze({...item.alignmentTransform})}:{}),
   ...(item.autoTransform&&typeof item.autoTransform==='object'?{autoTransform:Object.freeze({...item.autoTransform})}:{}),
   ...(item.diagnostic&&typeof item.diagnostic==='object'?{diagnostic:Object.freeze({...item.diagnostic})}:{}),
   ...(frames?{sourceFrame:frames[catalog.members.indexOf(item)]}:{}),
   ...(systemMembershipError?{systemMembershipError}:{}),...(retrySystemMembership?{retrySystemMembership}:{}),
   geometryUnit:Object.freeze({...item.geometryUnit}),request,fetchArtifact,resourcePrefix:item.resourcePrefix});
 };
 const worker=async()=>{while(true){batchSignal.throwIfAborted();const index=nextMember++;if(index>=catalog.members.length)return;
  members[index]=await readMember(catalog.members[index]);}};
 await Promise.all(Array.from({length:Math.min(2,catalog.members.length)},worker));
 return Object.freeze({key:`federation-${checksum}`,coordinateSystemKey:catalog.coordinateSystemKey,checksum,members:Object.freeze(members)});
}

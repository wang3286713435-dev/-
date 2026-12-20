import { sha256Hex } from './viewer-sha256.mjs';
import { readInspectionArtifact } from './viewer-inspection-artifact.mjs';

const digest = (bytes) => sha256Hex(bytes);
const SIDECAR_PATHS = Object.freeze({ classification: Object.freeze(['/assets/engineering-classification.json', '/assets/engineering-classification-v2.json']),
  material: Object.freeze(['/assets/model-appearance.json']), systemMembership: Object.freeze(['/assets/ifc-system-membership.json']) });
const SAMPLE_ACTIONS=Object.freeze(['VIEW_MODEL','VIEW_COMPONENT_LIST','VIEW_COMPONENT_PROPERTIES']);
async function resolveAllowedActions(identity,getAllowedActions,signal){
 if(getAllowedActions===undefined)return SAMPLE_ACTIONS;
 if(typeof getAllowedActions!=='function')throw new TypeError('样例权限解析接口无效');
 signal?.throwIfAborted();let onAbort,values;
 const resolved=Promise.resolve().then(()=>getAllowedActions(Object.freeze(identity)));
 const cancelled=signal?new Promise((_,reject)=>{onAbort=()=>reject(signal.reason??new DOMException('样例权限读取已取消','AbortError'));signal.addEventListener('abort',onAbort,{once:true});}):null;
 try{values=await(cancelled?Promise.race([resolved,cancelled]):resolved);signal?.throwIfAborted();}
 finally{if(onAbort)signal.removeEventListener('abort',onAbort);}
 if(!Array.isArray(values)||values.length>3||Reflect.ownKeys(values).length!==values.length+1)throw new TypeError('样例权限必须是受支持操作的子集');
 const found=new Set();for(let i=0;i<values.length;i++){
  const descriptor=Object.getOwnPropertyDescriptor(values,String(i));
  if(!descriptor||!('value'in descriptor)||!SAMPLE_ACTIONS.includes(descriptor.value)||found.has(descriptor.value))throw new TypeError('样例权限包含未知或重复操作');found.add(descriptor.value);
 }
 if(!found.has('VIEW_MODEL'))throw Object.assign(new Error('该来源未获模型查看权限'),{code:'SAMPLE_MODEL_PERMISSION_DENIED'});
 return Object.freeze(SAMPLE_ACTIONS.filter(action=>found.has(action)));
}

async function readManifestBytes(response, signal) {
  const reader = response.body?.getReader();
  if (!reader) throw new Error('样例清单读取失败');
  const chunks = [];
  let length = 0;
  const cancel = () => { void reader.cancel().catch(() => {}); };
  signal?.addEventListener('abort', cancel, { once: true });
  try {
    while (true) {
      signal?.throwIfAborted();
      const { value, done } = await reader.read();
      if (done) break;
      length += value.byteLength;
      if (length > 16_777_216) throw new Error('样例清单超过读取上限');
      chunks.push(value);
    }
    signal?.throwIfAborted();
  } catch (error) { cancel(); throw error; }
  finally { signal?.removeEventListener('abort', cancel); reader.releaseLock(); }
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  return bytes;
}

async function readConfiguredSidecars(config, fetchImpl, signal) {
  if (config === undefined) return undefined;
  if (!config || typeof config !== 'object' || Array.isArray(config)
    || Object.keys(config).some(key => !Object.hasOwn(SIDECAR_PATHS, key))) throw new Error('样例侧车配置无效');
  const result = {};
  for (const [kind, descriptor] of Object.entries(config)) {
    const optionalSystemMembership = kind === 'systemMembership';
    const maxBytes = optionalSystemMembership ? 2_097_152 : 16_777_216;
    try {
      if (!descriptor || !SIDECAR_PATHS[kind].includes(descriptor.path)
        || !Number.isSafeInteger(descriptor.sizeBytes) || descriptor.sizeBytes <= 0 || descriptor.sizeBytes > maxBytes
        || !/^[a-f0-9]{64}$/.test(descriptor.checksum ?? '')) throw new Error('样例侧车配置无效');
      const bytes = await readInspectionArtifact({ allowed: true, url: descriptor.path, expectedBytes: descriptor.sizeBytes,
        maxBytes, ...(optionalSystemMembership ? {timeoutMs: 3000} : {}), fetchArtifact: (url, options) => fetchImpl(url, { ...options, credentials: 'omit', cache: 'no-store',
          signal: signal ? AbortSignal.any([signal, options.signal]) : options.signal }) });
      signal?.throwIfAborted();
      const sha = await digest(bytes);
      signal?.throwIfAborted();
      if (sha !== descriptor.checksum) throw new Error('checksum mismatch');
      result[kind] = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes));
    } catch (error) {
      if (optionalSystemMembership && !signal?.aborted) continue;
      if (signal?.aborted || error?.name === 'AbortError') throw new DOMException('样例侧车读取已取消', 'AbortError');
      throw new Error('样例侧车读取或完整性校验失败，请重试');
    }
  }
  return Object.freeze(result);
}

const SAMPLE_FILES = new Set(['manifest.json', 'model.frag', 'component-index.json', 'relations.json', 'model-metadata.json', 'properties.json']);

/** No URL, query parameter, session endpoint, or arbitrary path is accepted. */
export function sampleArtifactPath(name) {
  if (!SAMPLE_FILES.has(name)) throw new Error('样例产物路径不受支持');
  return `/assets/${name}`;
}

export function sampleShardPath(localId) {
  if (!Number.isSafeInteger(localId) || localId <= 0) throw new Error('样例构件分片标识无效');
  return `/assets/properties/component-${localId}.json`;
}

function validateShardedProperties(manifest, properties) {
  const layout = manifest.localPreview?.properties;
  const nativePreview=manifest.profile==='MAC_NATIVE_PREVIEW';
  if(nativePreview&&(manifest.localPreview?.independentGeometryValidation!=='NOT_COMPLETED'
    ||manifest.localPreview?.validationProfile!=='SEMANTIC_REPRESENTATION_COVERAGE'))throw new Error('原生功能预览独立几何验证状态缺失');
  const validDigest = (value) => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value);
  const positive = (value) => Number.isSafeInteger(value) && value > 0;
  if (manifest.manifestSchemaVersion !== 'bim-lw-local-preview-artifact-set/1'
    || manifest.publicationState !== 'LOCAL_PREVIEW_ONLY' || manifest.readyForBimView !== false
    || manifest.standardCandidateCompliant !== false || layout?.layout !== 'PER_COMPONENT'
    || layout.shardSchemaVersion !== 'bim-lw-local-component-properties/1'
    || layout.standardPropertiesBudgetBytes !== 134217728
    || !positive(layout.originalPropertiesJsonBytes) || (!nativePreview && layout.originalPropertiesJsonBytes <= layout.standardPropertiesBudgetBytes)
    || !Array.isArray(layout.shards) || layout.shards.length < 1 || layout.shards.length > 500_000
    || layout.recordCount !== layout.shards.length || !positive(layout.totalShardBytes)
    || !positive(layout.maxShardSizeBytes) || layout.maxShardSizeBytes > 268_435_456
    || layout.summary?.path !== 'properties.json' || layout.summary.sizeBytes !== properties.sizeBytes
    || !validDigest(layout.summary.checksum) || layout.summary.checksum !== properties.checksum
    || properties.sizeBytes > 134217728) throw new Error('本地分片预览清单不完整或状态无效');
  const ids = new Set();
  let total = 0, maximum = 0;
  const shards = layout.shards.map((item) => {
    if (!positive(item.localId) || ids.has(item.localId)
      || typeof item.sourceStableId !== 'string' || !item.sourceStableId.trim() || item.sourceStableId.length > 4096
      || /[\u0000-\u001f\u007f]/.test(item.sourceStableId)
      || item.path !== `properties/component-${item.localId}.json`
      || !validDigest(item.checksum) || !positive(item.sizeBytes) || item.sizeBytes > 268_435_456) {
      throw new Error('本地构件分片描述无效');
    }
    ids.add(item.localId); total += item.sizeBytes; maximum = Math.max(maximum, item.sizeBytes);
    return Object.freeze({ localId: item.localId, sourceStableId: item.sourceStableId, path: item.path, checksum: item.checksum, sizeBytes: item.sizeBytes });
  });
  if (!Number.isSafeInteger(total) || total !== layout.totalShardBytes || maximum !== layout.maxShardSizeBytes) {
    throw new Error('本地构件分片大小统计不一致');
  }
  return Object.freeze({ ...layout, summary: Object.freeze({ ...layout.summary }), shards: Object.freeze(shards) });
}

export async function readSampleRequest(fetchImpl = fetch, signal, sampleSidecars, {getAllowedActions, cache = null, expectedManifestSha256}={}) {
  const shaBound = cache && typeof expectedManifestSha256 === 'string' && /^[a-f0-9]{64}$/.test(expectedManifestSha256);
  const cacheDescriptor = shaBound ? { sha256: expectedManifestSha256, authorized: true } : null;
  const cachedManifest = cacheDescriptor ? await cache.get(cacheDescriptor, { signal }) : null;
  signal?.throwIfAborted();
  let manifestBytes;
  if (cachedManifest) {
    manifestBytes = new Uint8Array(cachedManifest);
  } else {
    const response = await fetchImpl(sampleArtifactPath('manifest.json'), { credentials: 'omit', cache: 'no-store', signal });
    if (!response.ok) throw new Error('样例轻量化产物尚未准备好，请稍后重试');
    manifestBytes = await readManifestBytes(response, signal);
  }
  const manifest = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(manifestBytes));
  const sharded = manifest.profile === 'MAC_PREVIEW_SHARDED' || manifest.profile === 'MAC_NATIVE_PREVIEW';
  if ((!sharded && (manifest.profile !== 'BIM_VIEW' || manifest.publicationState !== 'CANDIDATE_UNBOUND')) || !Array.isArray(manifest.artifacts)) {
    throw new Error('样例产物清单不符合独立预览约定');
  }
  for (const [slot, path] of [['FRAGMENTS_MODEL', 'model.frag'], ['COMPONENT_INDEX', 'component-index.json'], ['RELATIONS', 'relations.json']]) {
    const entries = manifest.artifacts.filter((item) => item.slot === slot);
    if (entries.length !== 1 || entries[0].path !== path || !Number.isSafeInteger(entries[0].sizeBytes) || entries[0].sizeBytes <= 0) {
      throw new Error('样例轻量化产物不完整，请重新生成');
    }
  }
  const checksum = manifest.source?.checksum;
  const sizeBytes = manifest.source?.sizeBytes;
  if (!/^[a-f0-9]{64}$/.test(checksum ?? '') || !Number.isSafeInteger(sizeBytes) || sizeBytes <= 0) throw new Error('样例来源快照标识无效');
  const artifact = (slot, path) => {
    const values = manifest.artifacts.filter((item) => item.slot === slot);
    if (values.length !== 1 || values[0].path !== path || !Number.isSafeInteger(values[0].sizeBytes) || values[0].sizeBytes <= 0) throw new Error('样例构件产物不完整');
    return values[0];
  };
  const properties = artifact(sharded ? 'LOCAL_PROPERTIES_SUMMARY' : 'PROPERTIES', 'properties.json');
  const metadata = artifact('MODEL_METADATA', 'model-metadata.json');
  const localPreviewProperties = sharded ? validateShardedProperties(manifest, properties) : undefined;
  const fragmentEntry = manifest.artifacts.find(entry => entry.slot === 'FRAGMENTS_MODEL');
  const componentIndexEntry = manifest.artifacts.find(entry => entry.slot === 'COMPONENT_INDEX');
  const relationsEntry = manifest.artifacts.find(entry => entry.slot === 'RELATIONS');
  const fragmentSha256 = fragmentEntry.checksum;
  const componentIndexSha256 = componentIndexEntry.checksum;
  const relationsSha256 = relationsEntry.checksum;
  const baseArtifactManifestSha256 = await digest(manifestBytes);
  signal?.throwIfAborted();
  if (!cachedManifest && cacheDescriptor && baseArtifactManifestSha256 === expectedManifestSha256) {
    await cache.put(cacheDescriptor, manifestBytes.buffer.slice(manifestBytes.byteOffset, manifestBytes.byteOffset + manifestBytes.byteLength), { signal });
    signal?.throwIfAborted();
  }
  const modelId=`sample-${checksum}`,revisionId=`snapshot-${checksum}-${sizeBytes}`;
  const allowedActions=await resolveAllowedActions({modelId,revisionId,...(/^[a-f0-9]{64}$/.test(fragmentSha256??'')?{fragmentSha256}:{})},getAllowedActions,signal);
  const permittedSidecars=allowedActions.includes('VIEW_COMPONENT_LIST')?sampleSidecars:undefined;
  if (permittedSidecars !== undefined && (!/^[a-f0-9]{64}$/.test(fragmentSha256 ?? '')
    || !/^[a-f0-9]{64}$/.test(componentIndexSha256 ?? '') || !/^IFC[0-9A-Z]+$/.test(manifest.source.ifcSchema ?? ''))) {
    throw new Error('样例侧车来源绑定不完整');
  }
  const verifiedSidecars = await readConfiguredSidecars(permittedSidecars, fetchImpl, signal);
  return Object.freeze({
    surface: 'sample', projectId: 'sample', modelId, revisionId, snapshotChecksum: checksum,
    sourceSizeBytes: sizeBytes, sourceIfcSchema: manifest.source.ifcSchema, baseArtifactManifestSha256,
    fragmentSha256, componentIndexSha256, relationsSha256, ...(verifiedSidecars ? { sampleSidecars: verifiedSidecars } : {}),
    fragment: sampleArtifactPath('model.frag'), componentIndex: sampleArtifactPath('component-index.json'),
    relations: sampleArtifactPath('relations.json'),
    fragmentSizeBytes: fragmentEntry.sizeBytes,
    componentIndexSizeBytes: componentIndexEntry.sizeBytes,
    relationsSizeBytes: relationsEntry.sizeBytes,
    allowedActions,
    properties: sampleArtifactPath('properties.json'), propertiesSizeBytes: properties.sizeBytes,
    metadata: sampleArtifactPath('model-metadata.json'), metadataSizeBytes: metadata.sizeBytes,
    ...(sharded ? { profile:manifest.profile, standardCandidateCompliant:false,
      ...(allowedActions.includes('VIEW_COMPONENT_PROPERTIES')?{localPreviewProperties}:{}),
      ...(manifest.profile==='MAC_NATIVE_PREVIEW'?{independentGeometryValidation:'NOT_COMPLETED'}:{}) } : {}),
  });
}

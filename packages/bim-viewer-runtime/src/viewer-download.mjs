import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import { viewerHttpReadFailure } from './viewer-load-recovery.mjs';

const failure = (code, message) => Object.assign(new Error(message), { code });
const stalled = (reasonCode, message) => Object.assign(failure('GEOMETRY_DOWNLOAD_STALLED', message), { reasonCode });
const cancelReader = (reader) => { try { Promise.resolve(reader?.cancel?.()).catch(() => {}); } catch { /* Already closed. */ } };

/** The host validates its current permission/manifest before calling this.
 * Persistent cache readers must independently validate hash and exact length. */
export async function readGeometryArtifact({fetchArtifact,path,expectedBytes,expectedSha256,authorized=false,cache=null,signal,onProgress=()=>{},onCached=()=>{},headerTimeoutMs=30000,allowRangeResume=false,onResume=()=>{}}){
  if(!Number.isFinite(headerTimeoutMs)||headerTimeoutMs<=0||headerTimeoutMs>600000)throw new TypeError('Invalid geometry response timeout');
  const descriptor={sha256:expectedSha256,sizeBytes:expectedBytes,authorized};
  const cached=cache?await cache.get(descriptor,{signal}):null;signal?.throwIfAborted();
  if(cached){onCached();onProgress({loaded:cached.byteLength,total:expectedBytes,cached:true});return cached;}
  async function open(rangeStart) {
    const controller=new AbortController(),requestSignal=signal?AbortSignal.any([signal,controller.signal]):controller.signal;
    let timer,onAbort;
    const deadline=new Promise((_,reject)=>{
      timer=setTimeout(()=>{const error=stalled('GEOMETRY_RESPONSE_TIMEOUT','等待模型下载响应超时，请重试该专业');controller.abort(error);reject(error);},headerTimeoutMs);
      onAbort=()=>reject(signal.reason??new DOMException('模型下载已取消','AbortError'));
      signal?.addEventListener('abort',onAbort,{once:true});
    });
    try{return await Promise.race([Promise.resolve().then(async()=>{
      requestSignal.throwIfAborted();
      const response=await fetchArtifact(path,{signal:requestSignal,...(rangeStart===undefined?{}:{rangeStart})});
      if(requestSignal.aborted){cancelReader(response.body);requestSignal.throwIfAborted();}
      return response;
    }),deadline]);}
    finally{clearTimeout(timer);signal?.removeEventListener('abort',onAbort);}
  }
  const response=await open();
  if(signal?.aborted){cancelReader(response.body);signal.throwIfAborted();}
  if(!response.ok)throw new Error(`几何包读取失败（HTTP ${response.status}），请重试该专业`);
  if(typeof response.body?.getReader!=='function'){cancelReader(response.body);throw failure('GEOMETRY_STREAM_UNAVAILABLE','几何包无法安全读取，请重试');}
  const resume=allowRangeResume===true && authorized===true && response.status===200 && !response.redirected &&
    ['identity',null].includes(response.headers.get('content-encoding')) && Number.isSafeInteger(expectedBytes) && expectedBytes>0 && expectedSha256!==undefined
    ? (start)=>{onResume({loaded:start,total:expectedBytes});return open(start);} : null;
  const bytes=await readGeometryStream(response,{expectedBytes,expectedSha256,signal,onProgress},resume);
  if(cache)await cache.put(descriptor,bytes,{signal});signal?.throwIfAborted();return bytes;
}

export function readGeometryResponse(response, options = {}) {
  return readGeometryStream(response, options, null);
}

async function readGeometryStream(response, { expectedBytes, expectedSha256, signal, onProgress = () => {}, idleTimeoutMs=30000 }, resume) {
  if(!Number.isFinite(idleTimeoutMs)||idleTimeoutMs<=0||idleTimeoutMs>600000)throw new TypeError('Invalid geometry download idle timeout');
  if (!response.ok) throw new Error(`几何包读取失败（HTTP ${response.status}），请重新打开或重试`);
  if (expectedSha256 !== undefined && (typeof expectedSha256 !== 'string' || !/^[a-f0-9]{64}$/.test(expectedSha256))) {
    cancelReader(response.body);
    throw failure('GEOMETRY_CHECKSUM_INVALID', '几何包摘要绑定无效，请重新打开');
  }
  if (signal?.aborted) { cancelReader(response.body); signal.throwIfAborted(); }
  const encoding = response.headers.get('content-encoding');
  const declared = !encoding || encoding === 'identity' ? Number(response.headers.get('content-length')) : undefined;
  const total = Number.isSafeInteger(expectedBytes) && expectedBytes > 0 ? expectedBytes : declared > 0 ? declared : undefined;
  if (total > 768 * 1024 * 1024) throw new Error('几何包超过当前预览支持的大小');
  if (typeof response.body?.getReader !== 'function') {
    if (expectedSha256 !== undefined) throw failure('GEOMETRY_STREAM_UNAVAILABLE', '几何包无法安全读取，请重试');
    return response.arrayBuffer();
  }
  const hasher = expectedSha256 === undefined ? null : sha256.create();
  let reader=response.body.getReader(), rejectRead=null, idleError;
  const onAbort = () => {cancelReader(reader);rejectRead?.(signal.reason??new DOMException('模型下载已取消','AbortError'));};
  signal?.addEventListener('abort', onAbort, { once: true });
  const chunks = [], target=total?new Uint8Array(total):null;
  let loaded = 0;
  try {
    while (true) {
      signal?.throwIfAborted();
      let timer,result;
      try{
        const idle=new Promise((_,reject)=>{rejectRead=reject;timer=setTimeout(()=>{
          idleError=stalled('GEOMETRY_BODY_IDLE_TIMEOUT','模型下载已停滞，请重试该专业');
          reject(idleError);
        },idleTimeoutMs);});
        result=await Promise.race([Promise.resolve().then(()=>reader.read()),idle]);
      }catch(error){
        if (!resume || !idleError || error!==idleError || loaded===0 || loaded>=total || signal?.aborted) throw error;
        cancelReader(reader);
        reader.releaseLock();
        reader=null;
        const next=await resume(loaded);
        resume=null;
        if(signal?.aborted){cancelReader(next.body);signal.throwIfAborted();}
        if(!next.ok){cancelReader(next.body);throw viewerHttpReadFailure(next.status);}
        const length=next.headers.get('content-length'),encoding=next.headers.get('content-encoding');
        if(next.status!==206 || next.redirected || next.headers.get('content-range')!==`bytes ${loaded}-${total-1}/${total}` ||
           (length!==null && length!==String(total-loaded)) || (encoding && encoding!=='identity') ||
           typeof next.body?.getReader!=='function'){
          cancelReader(next.body);
          throw failure('VIEWER_INVALID_DATA','几何续传响应与固定产物不匹配，请重新打开');
        }
        reader=next.body.getReader();
        continue;
      }finally{clearTimeout(timer);rejectRead=null;}
      const { done, value } = result;
      signal?.throwIfAborted();
      if (done) break;
      if (!(value instanceof Uint8Array)) throw failure('GEOMETRY_STREAM_INVALID', '几何包数据无效，请重试');
      loaded += value.byteLength;
      if (loaded > 768 * 1024 * 1024 || (total && loaded > total)) throw new Error('几何包大小与产物清单不一致');
      hasher?.update(value);
      if(target)target.set(value,loaded-value.byteLength);else chunks.push(value.slice());
      onProgress({ loaded, total });
    }
  } catch (error) {
    cancelReader(reader);
    throw error;
  } finally {
    signal?.removeEventListener('abort', onAbort);
    reader?.releaseLock();
  }
  if (total && loaded !== total) throw new Error('几何包下载不完整，请重试');
  signal?.throwIfAborted();
  if (hasher && bytesToHex(hasher.digest()) !== expectedSha256) {
    throw failure('GEOMETRY_CHECKSUM_MISMATCH', '几何包摘要与产物清单不一致，请重新打开');
  }
  if(target)return target.buffer;
  const bytes = new Uint8Array(loaded);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  return bytes.buffer;
}

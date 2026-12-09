import { readInspectionArtifact } from './viewer-inspection-artifact.mjs';

// This producer derives PROPERTIES from the same serialized FRAG. A format name
// alone is insufficient: other producers may enrich the independent sidecar.
const image = 'sha256:57f1e1865ffbe1d1a47a864cdf212c04c8dce29443175547a8dcd1f02299893c';
const config = 'a5865e5bd100d1a13196f94bf06789d9ffeee88a5cf8c0aeada3cce954237b7a';
const checked = new WeakMap();
const hash = async bytes => Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), n => n.toString(16).padStart(2, '0')).join('');
const mismatch = () => new Error('INSPECTION_BINDING_MISMATCH');

export async function canReadSelectedPropertyRecords({ request, geometry, fetchArtifact, signal }) {
  const proof = request?.propertyRecordProof;
  if (!proof || request.surface !== 'collaboration' || !request.properties || !request.allowedActions.includes('VIEW_COMPONENT_PROPERTIES')) return false;
  signal.throwIfAborted();
  if (!geometry || geometry.byteLength!==request.fragmentSizeBytes) throw mismatch();
  if (checked.get(request)?.geometry !== geometry) {
    const raw = await readInspectionArtifact({allowed:true, url:proof.manifest, expectedBytes:proof.manifestSizeBytes,
      maxBytes:262144, diagnoseBodyStream:true, fetchArtifact:(url, options) =>
        fetchArtifact(url,{...options, signal:AbortSignal.any([signal,options.signal])})});
    if (await hash(raw) !== proof.manifestSha256) throw mismatch();
    const m = JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(raw));
    if (!['bim-lw-artifact-set/2','bim-lw-artifact-set/3'].includes(m?.manifestSchemaVersion)) return false;
    if (m.artifactSetDigest !== proof.artifactSetDigest) throw mismatch();
    const compatible = m.converter?.workerBuildId === image && m.converter.name === 'THAT_OPEN_FRAGMENTS' &&
      m.converter.version === '3.4.7' && m.configHash === config;
    if (compatible) {
      for (const [slot,bytes,checksum] of [['FRAGMENTS_MODEL',request.fragmentSizeBytes,proof.fragmentSha256],
                                           ['PROPERTIES',request.propertiesSizeBytes,proof.propertiesSha256]]) {
        const matches=m.payloads?.filter(p=>p.slot===slot);
        if (matches?.length!==1 || matches[0].sizeBytes!==bytes || matches[0].checksum!==checksum) throw mismatch();
      }
      if (await hash(geometry)!==proof.fragmentSha256) throw mismatch();
    }
    signal.throwIfAborted();
    checked.set(request,{geometry,compatible});
  }
  if (!checked.get(request).compatible) return false;
  // Cache immutable provenance, NOT the right to display another component.
  const probeSignal=AbortSignal.any([signal,AbortSignal.timeout(15_000)]);
  let response, reader;
  const cancel=()=>{ void (reader??response?.body)?.cancel().catch(()=>{}); };
  try {
    response=await fetchArtifact(request.properties,{propertyWitness:true,signal:probeSignal});
    probeSignal.throwIfAborted();
    if (response.status!==206 || response.redirected || response.headers.get('Content-Type')?.split(';')[0].trim().toLowerCase()!=='application/json') {
      throw Object.assign(new Error('INSPECTION_FETCH_FAILED'),{status:response.status});
    }
    if (response.headers.get('Content-Range')!==`bytes 0-0/${request.propertiesSizeBytes}`) throw new Error('INSPECTION_SIZE_MISMATCH');
    if (!response.body) throw new Error('INSPECTION_STREAM_UNAVAILABLE');
    reader=response.body.getReader();
    probeSignal.addEventListener('abort',cancel,{once:true});
    let bytes=0;
    for (;;) {
      const {done,value}=await reader.read();
      probeSignal.throwIfAborted();
      if (done) break;
      bytes+=value.byteLength;
      if (bytes>1) throw new Error('INSPECTION_SIZE_MISMATCH');
    }
    if (bytes!==1) throw new Error('INSPECTION_SIZE_MISMATCH');
    return true;
  } catch (error) {
    if (!reader || !probeSignal.aborted) cancel();
    if (probeSignal.aborted && !signal.aborted) throw new Error('INSPECTION_READ_TIMEOUT');
    signal.throwIfAborted();
    throw error;
  } finally {
    probeSignal.removeEventListener('abort',cancel);
    reader?.releaseLock();
  }
}

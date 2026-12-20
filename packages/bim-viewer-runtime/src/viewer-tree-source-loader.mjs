import { sha256Hex } from './viewer-sha256.mjs';

const failure = (code) => Object.assign(new Error(code), { treeSourceCode: code });
const bodyStreamInterrupted = failure('BODY_STREAM_INTERRUPTED');
const cancelStream = (stream) => { try { Promise.resolve(stream?.cancel?.()).catch(() => {}); } catch { /* Already closed. */ } };
const employeeRelationsMaxTimeoutMs = 45_000;

async function readJson(fetchArtifact, url, signal, maxBytes, expectedSha256, diagnoseBodyStream, cache, expectedBytes) {
  if (typeof url !== 'string' || !url.trim()) throw failure('UNAVAILABLE');
  if (expectedSha256 !== undefined && (typeof expectedSha256 !== 'string'
    || !/^[a-f0-9]{64}$/.test(expectedSha256))) throw failure('CHECKSUM_INVALID');
  const cacheable = Boolean(cache && !diagnoseBodyStream && typeof expectedSha256 === 'string');
  const cacheDescriptor = cacheable ? {
    sha256: expectedSha256,
    ...(Number.isSafeInteger(expectedBytes) && expectedBytes > 0 && expectedBytes <= maxBytes ? { sizeBytes: expectedBytes } : {}),
    authorized: true,
  } : null;
  if (cacheDescriptor) {
    const cached = await cache.get(cacheDescriptor, { signal });
    if (signal.aborted) throw failure('ABORTED');
    if (cached) {
      if (cached.byteLength > maxBytes) throw failure('BUDGET_EXCEEDED');
      try { return JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(cached)); }
      catch { /* Fall through to network if cached JSON is invalid. */ }
    }
  }
  const response = await fetchArtifact(url, { signal });
  if (signal.aborted) { cancelStream(response.body); throw failure('ABORTED'); }
  if (!response.ok) {
    cancelStream(response.body);
    throw failure(Number.isInteger(response.status) ? `HTTP_${response.status}` : 'HTTP_FAILED');
  }
  const declared = response.headers?.get?.('content-length');
  if (declared && (!/^\d+$/.test(declared) || !Number.isSafeInteger(Number(declared)))) {
    cancelStream(response.body);
    throw failure('SIZE_INVALID');
  }
  if (declared && Number(declared) > maxBytes) {
    cancelStream(response.body);
    throw failure('BUDGET_EXCEEDED');
  }
  if (!response.body?.getReader) throw failure('STREAM_UNAVAILABLE');
  const reader = response.body.getReader();
  const onAbort = () => cancelStream(reader);
  signal.addEventListener('abort', onAbort, { once: true });
  const chunks = [];
  let length = 0;
  try {
    while (true) {
      let chunk;
      try {
        chunk = await reader.read();
      } catch (error) {
        if (diagnoseBodyStream && !signal.aborted) throw bodyStreamInterrupted;
        throw error;
      }
      if (signal.aborted) throw failure('ABORTED');
      const { done, value } = chunk;
      if (done) break;
      if (!(value instanceof Uint8Array)) throw failure('STREAM_INVALID');
      if (length + value.byteLength > maxBytes) throw failure('BUDGET_EXCEEDED');
      chunks.push(value); length += value.byteLength;
    }
  } catch (error) {
    cancelStream(reader);
    throw error;
  } finally {
    signal.removeEventListener('abort', onAbort);
    try { reader.releaseLock?.(); } catch { /* Pending aborted read owns its lock. */ }
  }
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  if (expectedSha256 !== undefined) {
    const actualSha = await sha256Hex(bytes);
    if (signal.aborted) throw failure('ABORTED');
    if (actualSha !== expectedSha256) throw failure('CHECKSUM_MISMATCH');
  }
  let parsed;
  try { parsed = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes)); }
  catch { throw failure('PARSE_FAILED'); }
  if (cacheDescriptor && !signal.aborted) {
    await cache.put(cacheDescriptor, bytes.buffer, { signal });
    if (signal.aborted) throw failure('ABORTED');
  }
  return parsed;
}

/** Only reads existing controlled artifact URLs; does not authorize a session. */
export function createViewerTreeSourceLoader({ fetchArtifact, cache = null,
  timeoutMs = 15_000, maxComponentIndexBytes = 16 * 1024 * 1024, maxRelationsBytes = 32 * 1024 * 1024 }) {
  if (typeof fetchArtifact !== 'function' || !Number.isFinite(timeoutMs) || timeoutMs <= 0
    || ![maxComponentIndexBytes, maxRelationsBytes].every((value) => Number.isSafeInteger(value) && value > 0)) {
    throw new TypeError('Tree loader requires a fetch callback, finite deadline and positive byte limits');
  }
  let active = null;
  let disposed = false;
  // At most one fully decoded slot, for a manual retry within this mount only.
  let partial = null, ownerSignal = null;
  const detach = () => { ownerSignal?.removeEventListener('abort', cancel); ownerSignal = null; };
  const cancel = () => {
    detach(); partial = null;
    const context = active;
    active = null;
    if (!context) return;
    context.cancelled = true;
    for (const controller of context.controllers) controller.abort();
    for (const timer of context.timers) clearTimeout(timer);
    context.resolveCancellation(null);
  };
  return {
    async load({ componentIndex, relations, expectedSha256s, expectedSizes, diagnoseBodyStream = false }, employee) {
      const request = employee?.request, signal = employee?.signal;
      const binding = () => request && signal && !signal.aborted && diagnoseBodyStream
        && request.surface === 'collaboration' && !request.federation && !request.modelSources
        && request.allowedActions.includes('VIEW_MODEL') && request.allowedActions.includes('VIEW_COMPONENT_LIST')
        && request.session && request.projectId && request.modelId && request.revisionId
        && componentIndex && componentIndex === request.componentIndex && relations && relations === request.relations
        ? JSON.stringify([request.session, request.projectId, request.modelId, request.revisionId,
          componentIndex, relations, request.allowedActions]) : null;
      const key = binding();
      const retained = key && employee.retry && partial?.request === request
        && ownerSignal === signal && partial.key === key ? partial : null;
      cancel();
      if (disposed || signal?.aborted) return null;
      if (employee && !key) return { componentIndex: null, relations: null, errors: ['COMPONENT_INDEX_UNAVAILABLE', 'RELATIONS_UNAVAILABLE'] };
      if (key) { ownerSignal = signal; signal.addEventListener('abort', cancel, { once: true }); }
      const context = { controllers: new Set(), timers: new Set(), cancelled: false, resolveCancellation: null };
      const cancellation = new Promise((resolve) => { context.resolveCancellation = resolve; });
      active = context;
      const errors = [];
      const employeeRead = diagnoseBodyStream === true;
      const relationsTimeoutMs = employeeRead ? Math.min(timeoutMs * 3, employeeRelationsMaxTimeoutMs) : timeoutMs;
      const read = async (url, label, maxBytes, expectedSha256, readTimeoutMs = timeoutMs, expectedBytes) => {
        const controller = new AbortController();
        context.controllers.add(controller);
        let timer, timedOut = false;
        try {
          return await Promise.race([
            readJson(fetchArtifact, url, controller.signal, maxBytes, expectedSha256, employeeRead, cache, expectedBytes),
            new Promise((_, reject) => {
              timer = setTimeout(() => { timedOut = true; controller.abort(); reject(failure('TIMEOUT')); }, readTimeoutMs);
              context.timers.add(timer);
            }),
          ]);
        } catch (error) {
          const proposed = error?.treeSourceCode;
          const knownFailure = error === bodyStreamInterrupted
            || /^(HTTP_[1-5]\d{2}|HTTP_FAILED|PARSE_FAILED|SIZE_INVALID|BUDGET_EXCEEDED|STREAM_UNAVAILABLE|STREAM_INVALID|UNAVAILABLE|CHECKSUM_INVALID|CHECKSUM_MISMATCH)$/.test(proposed);
          const code = timedOut ? 'TIMEOUT' : knownFailure ? proposed : 'FETCH_FAILED';
          errors.push(`${label}_${code}`); return null;
        } finally { clearTimeout(timer); context.timers.delete(timer); context.controllers.delete(controller); }
      };
      const result = Promise.all([
        retained?.index ?? read(componentIndex, 'COMPONENT_INDEX', maxComponentIndexBytes,
          expectedSha256s === undefined ? undefined : expectedSha256s?.componentIndex ?? null, timeoutMs, expectedSizes?.componentIndex),
        retained?.relation ?? read(relations, 'RELATIONS', maxRelationsBytes,
          expectedSha256s === undefined ? undefined : expectedSha256s?.relations ?? null, relationsTimeoutMs, expectedSizes?.relations),
      ]).then(([index, relation]) => {
        if (context.cancelled || disposed || active !== context || (key && key !== binding())) return null;
        // A failed authorization/version check on either slot invalidates this pair.
        if (key && errors.some(error => /_HTTP_(401|403|404|409|410)$/.test(error))) {
          return { componentIndex: null, relations: null, errors };
        }
        if (key && errors.length === 1 && /_(TIMEOUT|BODY_STREAM_INTERRUPTED|FETCH_FAILED)$/.test(errors[0])) {
          if (index?.schemaVersion === 'bim-lw-component-index/1' && index.sourceSystem === 'IFC_GLOBAL_ID'
            && Array.isArray(index.components) && !relation) partial = { request, key, index };
          if (relation?.schemaVersion === 'bim-lw-relations/1' && Array.isArray(relation.relations)
            && Array.isArray(relation.spatialTree) && !index) partial = { request, key, relation };
        }
        return { componentIndex: index, relations: relation, errors };
      });
      try { return await Promise.race([result, cancellation]); }
      finally { if (active === context) { active = null; if (!partial) detach(); } }
    },
    cancel,
    dispose() { disposed = true; cancel(); },
  };
}

const EMPLOYEE_SINGLE_MODEL_PROPERTIES_DEADLINE_MS = 180_000;

/** Bounded inspection-only fetch; geometry readiness never grants inspection permission. */
export async function readInspectionArtifact({ timeoutMs = 30_000, ...options }) {
  return readBoundedInspectionArtifact(options, timeoutMs, 120_000);
}

export function isEmployeeSingleModelPropertiesDeadlineEnabled(enabled, request) {
  return enabled === true && request?.surface === 'collaboration' && !request.federation && !request.modelSources
    && Array.isArray(request.allowedActions) && request.allowedActions.includes('VIEW_COMPONENT_PROPERTIES');
}

/** A fixed budget for the explicitly enabled employee properties path, not a general timeout option. */
export async function readEmployeeSingleModelProperties({ enabled, request, fetchArtifact, signal, diagnoseBodyStream }) {
  if (!isEmployeeSingleModelPropertiesDeadlineEnabled(enabled, request)) return null;
  return readBoundedInspectionArtifact({ allowed: true, url: request.properties, expectedBytes: request.propertiesSizeBytes,
    fetchArtifact, diagnoseBodyStream }, EMPLOYEE_SINGLE_MODEL_PROPERTIES_DEADLINE_MS,
  EMPLOYEE_SINGLE_MODEL_PROPERTIES_DEADLINE_MS, signal);
}

async function readBoundedInspectionArtifact({ allowed, url, expectedBytes, fetchArtifact,
  maxBytes = 268_435_456, diagnoseBodyStream = false }, timeoutMs, maxTimeoutMs, signal) {
  if (!allowed || !url) return null;
  if (!Number.isSafeInteger(expectedBytes) || expectedBytes < 1 || expectedBytes > maxBytes) {
    throw new Error('INSPECTION_SIZE_INVALID');
  }
  if (!Number.isFinite(timeoutMs) || timeoutMs <= 0 || timeoutMs > maxTimeoutMs) {
    throw new Error('INSPECTION_DEADLINE_INVALID');
  }
  if (signal?.aborted) throw new DOMException('Inspection request aborted', 'AbortError');
  const controller = new AbortController();
  let reader;
  let response;
  const cancel = () => {
    try { Promise.resolve(reader ? reader.cancel() : response?.body?.cancel?.()).catch(() => {}); }
    catch { /* A closed or locked stream cannot retain this request's lifetime. */ }
  };
  let timer;
  let onAbort;
  const deadline = new Promise((_resolve, reject) => {
    const stop = (error) => {
      reject(error);
      controller.abort();
      cancel();
    };
    timer = setTimeout(() => stop(new Error('INSPECTION_READ_TIMEOUT')), timeoutMs);
    if (signal) {
      onAbort = () => stop(new DOMException('Inspection request aborted', 'AbortError'));
      signal.addEventListener('abort', onAbort, { once: true });
    }
  });
  const bounded = (operation) => Promise.race([operation, deadline]);
  try {
    response = await bounded(fetchArtifact(url, { signal: controller.signal }));
    if (!response.ok) throw Object.assign(new Error('INSPECTION_FETCH_FAILED'),{status:response.status});
    const declared = response.headers?.get?.('content-length');
    const encoding = response.headers?.get?.('content-encoding');
    // Fetch streams decoded bytes; an encoded HTTP length is a wire-size hint.
    // The trusted catalog still bounds allocation and the final decoded count.
    if (declared && (!/^\d+$/.test(declared) || !Number.isSafeInteger(Number(declared))
      || ((!encoding || encoding.toLowerCase() === 'identity') && Number(declared) !== expectedBytes))) {
      throw new Error('INSPECTION_SIZE_MISMATCH');
    }
    if (!response.body?.getReader) throw new Error('INSPECTION_STREAM_UNAVAILABLE');
    reader = response.body.getReader();
    const bytes = new Uint8Array(expectedBytes);
    let offset = 0;
    while (true) {
      let chunk;
      try {
        chunk = await bounded(reader.read());
      } catch (error) {
        if (diagnoseBodyStream === true && !controller.signal.aborted && error?.name !== 'AbortError') {
          throw new Error('INSPECTION_BODY_STREAM_INTERRUPTED');
        }
        throw error;
      }
      const { done, value } = chunk;
      if (done) break;
      if (!(value instanceof Uint8Array) || offset + value.byteLength > expectedBytes) {
        throw new Error('INSPECTION_SIZE_MISMATCH');
      }
      bytes.set(value, offset);
      offset += value.byteLength;
    }
    if (offset !== expectedBytes) throw new Error('INSPECTION_SIZE_MISMATCH');
    return bytes.buffer;
  } catch (error) {
    cancel();
    throw error;
  } finally {
    clearTimeout(timer);
    if (onAbort) signal.removeEventListener('abort', onAbort);
    try { reader?.releaseLock?.(); } catch { /* Pending reads are already cancelled. */ }
  }
}

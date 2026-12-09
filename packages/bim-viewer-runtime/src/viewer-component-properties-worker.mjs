const text = (value) => typeof value === 'string' && value.trim() ? value.trim() : null;
const display = (value) => value === null || value === undefined ? null
  : typeof value === 'object' ? JSON.stringify(value) : String(value);
const encoder = new TextEncoder();

export function detailFor(stableId, records) {
  if (records.length > 5000) fail('PROPERTIES_DETAIL_BUDGET_EXCEEDED');
  const localIds = [...new Set(records.map((record) => record.localId))].sort((a, b) => a - b);
  const names = [...new Set(records.map((record) => text(record.attributes?.Name)).filter(Boolean))];
  const codes = [...new Set(records.map((record) => text(record.attributes?.Tag)).filter(Boolean))];
  const name = names.length === 1 ? names[0] : null;
  const sourceCode = codes.length === 1 ? codes[0] : null;
  const dimensions = [];
  let itemCount = 0;
  let groupCount = 0;
  let textBytes = 0;
  const accountText = (...fields) => {
    for (const field of fields) {
      if (field !== null && field !== undefined) {
        if (field.length > 16_384) fail('PROPERTIES_DETAIL_BUDGET_EXCEEDED');
        textBytes += encoder.encode(field).byteLength;
      }
    }
    if (textBytes > 262_144) fail('PROPERTIES_DETAIL_BUDGET_EXCEEDED');
  };
  const group = (name, localId, items) => {
    if (++groupCount > 5000) fail('PROPERTIES_DETAIL_BUDGET_EXCEEDED');
    accountText(name);
    return { name, localId, items };
  };
  const item = (name, value, unit, localId, source) => {
    if (++itemCount > 5000) fail('PROPERTIES_DETAIL_BUDGET_EXCEEDED');
    const result = { name, value: display(value), unit: text(unit), unitSource: text(unit) ? source : null };
    accountText(result.name, result.value, result.unit);
    if (/(length|width|height|diameter|radius|thickness|depth|长度|宽度|高度|直径|半径|厚度|深度)$/i.test(name ?? '')) {
      dimensions.push({ ...result, localId, source });
    }
    return result;
  };
  const result = {
    stableId, localIds, name, names,
    diagnostics: names.length > 1 ? ['COMPONENT_NAME_CONFLICT'] : [],
    identifiers: { sourceStableId: stableId, geometryLocalIds: localIds,
      sourceCode, sourceCodeSource: sourceCode ? 'IFC_ATTRIBUTE:Tag' : null,
      workerComponentCode: null, filePlatformCode: null },
    groups: records.flatMap((record) => {
      const groups = [];
      const attributes = Object.entries(record.attributes ?? {})
        .map(([name, value]) => item(name, value, null, record.localId, 'IFC_ATTRIBUTE'));
      if (attributes.length) groups.push(group('属性', record.localId, attributes));
      for (const set of record.propertySets ?? []) {
        if (!set || !Array.isArray(set.properties)) fail('PROPERTIES_RECORD_INVALID');
        if (set.properties.length + itemCount > 5000) fail('PROPERTIES_DETAIL_BUDGET_EXCEEDED');
        groups.push(group(text(set.name), record.localId,
          set.properties.map((property) => item(text(property?.name), property?.value,
            property?.unit ?? property?.attributes?.Unit, record.localId, 'IFC_PROPERTY_SET'))));
      }
      return groups;
    }),
  };
  result.dimensions = dimensions;
  return result;
}

const validGeneration = (value) => Number.isSafeInteger(value) && value > 0;
const validStableId = (value) => typeof value === 'string' && value.trim().length > 0
  && value.length <= 4096 && !/[\u0000-\u001f\u007f]/.test(value);
const fail = (code) => { throw Object.assign(new Error(code), { code }); };

export function createComponentPropertiesProtocol({ postMessage, maxBytes = 268_435_456 } = {}) {
  if (typeof postMessage !== 'function') throw new TypeError('postMessage is required');
  let modelGeneration = null;
  let byStableId = null;
  let latestQuery = 0;
  return Object.freeze({
    handleMessage(message) {
      try {
        if (!message || typeof message !== 'object') fail('PROPERTIES_MESSAGE_INVALID');
        if (message.type === 'INITIALIZE') {
          if (!validGeneration(message.generation)) fail('PROPERTIES_MESSAGE_INVALID');
          if (modelGeneration !== null && message.generation < modelGeneration) fail('PROPERTIES_MODEL_STALE');
          byStableId = null;
          modelGeneration = message.generation;
          latestQuery = 0;
          if (!(message.buffer instanceof ArrayBuffer)
            || !Number.isSafeInteger(message.expectedBytes)
            || message.expectedBytes !== message.buffer.byteLength) fail('PROPERTIES_SIZE_MISMATCH');
          if (message.expectedBytes < 1 || message.expectedBytes > maxBytes) fail('PROPERTIES_BUDGET_EXCEEDED');
          let payload;
          try { payload = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(message.buffer)); }
          catch { fail('PROPERTIES_PARSE_FAILED'); }
          if (payload?.schemaVersion !== 'bim-lw-properties/1' || !Array.isArray(payload.records)) {
            fail('PROPERTIES_SCHEMA_INVALID');
          }
          if (payload.records.length > 500_000) fail('PROPERTIES_BUDGET_EXCEEDED');
          const nextIndex = new Map();
          const localIds = new Set();
          for (const record of payload.records) {
            if (!record || !Number.isSafeInteger(record.localId) || record.localId <= 0
              || !validStableId(record.sourceStableId) || localIds.has(record.localId)
              || !record.attributes || typeof record.attributes !== 'object' || Array.isArray(record.attributes)
              || !Array.isArray(record.propertySets)) fail('PROPERTIES_RECORD_INVALID');
            localIds.add(record.localId);
            const stableId = record.sourceStableId.trim();
            if (!nextIndex.has(stableId)) nextIndex.set(stableId, []);
            nextIndex.get(stableId).push(record);
          }
          byStableId = nextIndex;
          postMessage({ type: 'READY', generation: modelGeneration, recordCount: payload.records.length });
        } else if (message.type === 'QUERY') {
          if (message.modelGeneration !== modelGeneration) fail('PROPERTIES_MODEL_STALE');
          if (!byStableId) fail('PROPERTIES_NOT_READY');
          if (!validGeneration(message.generation) || !validGeneration(message.requestId)
            || !validStableId(message.stableId)) fail('PROPERTIES_MESSAGE_INVALID');
          if (message.generation < latestQuery) return;
          if (message.localIds !== undefined && (!Array.isArray(message.localIds)
            || message.localIds.length > 100_000
            || message.localIds.some((id) => !Number.isSafeInteger(id) || id <= 0))) fail('PROPERTIES_MESSAGE_INVALID');
          const requestedIds = message.localIds ? new Set(message.localIds) : null;
          const records = (byStableId.get(message.stableId.trim()) ?? [])
            .filter((record) => !requestedIds || requestedIds.has(record.localId));
          if (requestedIds && requestedIds.size !== records.length) fail('PROPERTIES_COMPONENT_MISMATCH');
          latestQuery = message.generation;
          postMessage({ type: 'DETAIL', generation: message.generation, modelGeneration,
            requestId: message.requestId, detail: records.length ? detailFor(message.stableId.trim(), records) : null });
        } else if (message.type === 'RELEASE') {
          if (message.generation !== modelGeneration) fail('PROPERTIES_MODEL_STALE');
          byStableId?.clear();
          byStableId = null;
          postMessage({ type: 'RELEASED', generation: modelGeneration });
        } else fail('PROPERTIES_MESSAGE_INVALID');
      } catch (error) {
        postMessage({ type: 'ERROR', generation: validGeneration(message?.generation) ? message.generation : null,
          modelGeneration: validGeneration(message?.modelGeneration) ? message.modelGeneration : modelGeneration,
          requestId: validGeneration(message?.requestId) ? message.requestId : null,
          code: error.code ?? 'PROPERTIES_PROCESSING_FAILED' });
      }
    },
  });
}

export function createComponentPropertiesClient({ worker, timeoutMs = 30_000 }) {
  let modelGeneration = null;
  let ready = false;
  let initializeRequest = null;
  let queryRequest = null;
  let requestId = 0;
  let disposed = false;
  const errorFor = (code) => Object.assign(new Error(code), { code });
  const settle = (request, method, value) => {
    if (!request) return;
    clearTimeout(request.timer);
    request[method](value);
  };
  const createPending = (resolve, reject, kind, extra = {}) => {
    const request = { resolve, reject, ...extra };
    request.timer = setTimeout(() => {
      if (kind === 'initialize' && initializeRequest === request) {
        initializeRequest = null;
        ready = false;
      } else if (kind === 'query' && queryRequest === request) queryRequest = null;
      else return;
      reject(errorFor('PROPERTIES_TIMEOUT'));
    }, Math.max(1, Number.isFinite(timeoutMs) ? timeoutMs : 30_000));
    return request;
  };
  const cancel = () => {
    settle(queryRequest, 'resolve', null);
    queryRequest = null;
  };
  const onMessage = ({ data }) => {
    if (disposed || !data || typeof data !== 'object') return;
    if (data.type === 'READY' && data.generation === modelGeneration && initializeRequest) {
      ready = true;
      settle(initializeRequest, 'resolve', data);
      initializeRequest = null;
    } else if (data.type === 'DETAIL' && queryRequest && data.modelGeneration === modelGeneration
      && data.requestId === queryRequest.requestId && data.generation === queryRequest.generation) {
      settle(queryRequest, 'resolve', data);
      queryRequest = null;
    } else if (data.type === 'ERROR') {
      const code = /^PROPERTIES_[A-Z_]+$/.test(data.code ?? '') ? data.code : 'PROPERTIES_PROCESSING_FAILED';
      const error = errorFor(code);
      if (initializeRequest && data.generation === modelGeneration && data.requestId == null) {
        ready = false;
        settle(initializeRequest, 'reject', error);
        initializeRequest = null;
      } else if (queryRequest && data.modelGeneration === modelGeneration
        && data.requestId === queryRequest.requestId && data.generation === queryRequest.generation) {
        settle(queryRequest, 'reject', error);
        queryRequest = null;
      }
    }
  };
  const onWorkerError = () => {
    ready = false;
    const error = errorFor('PROPERTIES_WORKER_FAILED');
    settle(initializeRequest, 'reject', error);
    initializeRequest = null;
    settle(queryRequest, 'reject', error);
    queryRequest = null;
  };
  worker.addEventListener('message', onMessage);
  worker.addEventListener('error', onWorkerError);
  worker.addEventListener('messageerror', onWorkerError);
  return Object.freeze({
    initialize(buffer, { expectedBytes, generation }) {
      cancel();
      settle(initializeRequest, 'resolve', null);
      if (disposed) return Promise.resolve(null);
      modelGeneration = generation;
      ready = false;
      return new Promise((resolve, reject) => {
        initializeRequest = createPending(resolve, reject, 'initialize');
        try { worker.postMessage({ type: 'INITIALIZE', generation, buffer, expectedBytes }, [buffer]); }
        catch {
          settle(initializeRequest, 'reject', errorFor('PROPERTIES_TRANSPORT_FAILED'));
          initializeRequest = null;
        }
      });
    },
    query(stableId, { generation, localIds } = {}) {
      cancel();
      if (disposed) return Promise.resolve(null);
      if (!ready) return Promise.reject(errorFor('PROPERTIES_NOT_READY'));
      return new Promise((resolve, reject) => {
        queryRequest = createPending(resolve, reject, 'query', { requestId: ++requestId, generation });
        try { worker.postMessage({ type: 'QUERY', modelGeneration, generation, requestId,
          stableId, ...(localIds ? { localIds } : {}) }); }
        catch {
          settle(queryRequest, 'reject', errorFor('PROPERTIES_TRANSPORT_FAILED'));
          queryRequest = null;
        }
      });
    },
    cancel,
    release() {
      cancel();
      settle(initializeRequest, 'resolve', null);
      initializeRequest = null;
      ready = false;
      if (!disposed && modelGeneration !== null) worker.postMessage({ type: 'RELEASE', generation: modelGeneration });
    },
    dispose() {
      if (disposed) return;
      disposed = true;
      cancel();
      settle(initializeRequest, 'resolve', null);
      initializeRequest = null;
      worker.removeEventListener('message', onMessage);
      worker.removeEventListener('error', onWorkerError);
      worker.removeEventListener('messageerror', onWorkerError);
      worker.terminate();
    },
  });
}

if (typeof WorkerGlobalScope !== 'undefined' && globalThis instanceof WorkerGlobalScope) {
  const protocol = createComponentPropertiesProtocol({ postMessage: (reply) => globalThis.postMessage(reply) });
  globalThis.addEventListener('message', (event) => protocol.handleMessage(event.data));
}

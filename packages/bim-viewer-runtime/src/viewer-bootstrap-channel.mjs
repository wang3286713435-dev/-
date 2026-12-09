const CONNECT = 'zhuoyu:bim-viewer:connect';
const READY = 'zhuoyu:bim-viewer:ready';
const BOOTSTRAP = 'zhuoyu:bim-viewer:bootstrap';
const ACCEPTED = 'zhuoyu:bim-viewer:accepted';
const PROGRESS = 'zhuoyu:bim-viewer:progress';

export function connectViewerFrame({
  targetWindow,
  targetOrigin,
  payload,
  createChannel = () => new MessageChannel(),
  timeoutMs = 5_000,
  onProgress,
  signal,
}) {
  if (signal?.aborted) return Promise.reject(frameAbortError());
  requireOrigin(targetOrigin);
  let pendingPayload = requireBootstrap(payload);
  if (!targetWindow || typeof targetWindow.postMessage !== 'function') {
    throw new Error('Viewer 窗口尚未就绪');
  }
  const channel = createChannel();
  return new Promise((resolve, reject) => {
    let closed = false;
    let transferred = false;
    let accepted = false;
    const timer = setTimeout(() => {
      close();
      reject(new Error('Viewer 会话交接超时'));
    }, timeoutMs);
    const close = () => {
      if (closed) return;
      closed = true;
      pendingPayload = null;
      clearTimeout(timer);
      signal?.removeEventListener('abort', onAbort);
      closePort(channel.port1);
      if (!transferred) closePort(channel.port2);
    };
    const onAbort = () => {
      close();
      reject(frameAbortError());
    };
    signal?.addEventListener('abort', onAbort, { once: true });
    if (signal?.aborted) { onAbort(); return; }
    channel.port1.onmessage = (event) => {
      if (closed) return;
      if (event.data?.type === READY) {
        if (pendingPayload === null) return;
        const capability = pendingPayload;
        pendingPayload = null;
        try {
          channel.port1.postMessage({ type: BOOTSTRAP, payload: capability });
        } catch {
          close();
          reject(frameConnectionError());
        }
        return;
      }
      if (event.data?.type === ACCEPTED) {
        if (accepted || pendingPayload !== null) return;
        accepted = true;
        clearTimeout(timer);
        if (typeof onProgress !== 'function') {
          close();
          resolve();
          return;
        }
        resolve(Object.freeze({ close }));
        return;
      }
      if (event.data?.type === PROGRESS && accepted && typeof onProgress === 'function') {
        try {
          const progress = requireProgress(event.data.progress);
          try {
            onProgress(progress);
          } finally {
            if (progress.phase === 'READY' || progress.phase === 'FAILED') close();
          }
        } catch {
          // Invalid progress and consumer errors do not extend the accepted capability.
        }
      }
    };
    channel.port1.start?.();
    // The Viewer runs on a dedicated cross-origin host. The public message
    // contains no capability; the exact parent origin is verified inside the
    // frame before the sensitive payload crosses the transferred one-time port.
    try {
      targetWindow.postMessage(
        { type: CONNECT, protocolVersion: 1 },
        targetOrigin,
        [channel.port2],
      );
      transferred = true;
    } catch {
      close();
      reject(frameConnectionError());
    }
  });
}

function frameAbortError() {
  return Object.assign(new Error('Viewer 会话交接已取消'), {
    name: 'AbortError',
    code: 'VIEWER_FRAME_ABORTED',
  });
}

function frameConnectionError() {
  return Object.assign(new Error('Viewer 会话交接失败'), {
    code: 'VIEWER_FRAME_CONNECTION_FAILED',
  });
}

export function receiveViewerBootstrap({
  windowObject,
  allowedParentOrigins,
  timeoutMs = 10_000,
  signal,
}) {
  return receiveViewerConnection({
    windowObject,
    allowedParentOrigins,
    timeoutMs,
    signal,
  }).then((connection) => {
    connection.close();
    return connection.payload;
  });
}

export function receiveViewerConnection({
  windowObject,
  allowedParentOrigins,
  timeoutMs = 10_000,
  signal,
}) {
  const origins = new Set(allowedParentOrigins.map(requireOrigin));
  if (origins.size === 0) throw new Error('Viewer 父页面来源未配置');
  if (signal?.aborted) return Promise.reject(frameAbortError());
  return new Promise((resolve, reject) => {
    let settled = false;
    let ownedPort = null;
    const close = () => {
      signal?.removeEventListener('abort', onAbort);
      if (ownedPort) closePort(ownedPort);
      ownedPort = null;
    };
    const onAbort = () => {
      if (settled) close();
      else finish(frameAbortError());
    };
    const timer = setTimeout(() => finish(new Error('Viewer 会话信息接收超时')), timeoutMs);
    const finish = (error, payload) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      windowObject.removeEventListener('message', onConnect);
      if (error) { close(); reject(error); }
      else resolve(payload);
    };
    const onConnect = (event) => {
      if (settled) return;
      if (event.data?.type !== CONNECT || event.data?.protocolVersion !== 1) return;
      if (!origins.has(event.origin) || event.ports?.length !== 1) return;
      const parentWindow = windowObject.parent;
      if (!parentWindow || parentWindow === windowObject || event.source !== parentWindow) return;
      const port = event.ports[0];
      ownedPort = port;
      windowObject.removeEventListener('message', onConnect);
      port.postMessage({ type: READY });
      port.onmessage = (message) => {
        if (settled) return;
        if (message.data?.type !== BOOTSTRAP) return;
        try {
          const payload = requireBootstrap(message.data.payload);
          port.postMessage({ type: ACCEPTED });
          finish(null, Object.freeze({
            payload,
            reportProgress(progress) {
              if (ownedPort === port) port.postMessage({ type: PROGRESS, progress: requireProgress(progress) });
            },
            close,
          }));
        } catch (error) {
          finish(error);
        }
      };
      port.start?.();
    };
    windowObject.addEventListener('message', onConnect);
    signal?.addEventListener('abort', onAbort, { once: true });
    if (signal?.aborted) onAbort();
  });
}

function requireProgress(value) {
  if (!value || typeof value !== 'object') throw new Error('Viewer 加载进度无效');
  const phase = requireMatch(
    value.phase,
    /^(CREATING_SESSION|DOWNLOADING_GEOMETRY|PARSING_COMPONENTS|BUILDING_INDEXES|RENDERING|READY|FAILED)$/,
  );
  return Object.freeze({
    phase,
    progressBasisPoints: optionalInteger(value.progressBasisPoints, 0, 10_000),
    loadedBytes: optionalInteger(value.loadedBytes, 0),
    totalBytes: optionalInteger(value.totalBytes, 1),
    completedUnits: optionalInteger(value.completedUnits, 0),
    totalUnits: optionalInteger(value.totalUnits, 1),
    progressUpdatedAt: requireMatch(
      value.progressUpdatedAt,
      /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{3})?Z$/,
    ),
  });
}

function requireBootstrap(value) {
  const primary = requireBootstrapBase(value);
  if (value.modelSources === undefined) return primary;
  return Object.freeze({ ...primary, modelSources: requireModelSources(value.modelSources, primary) });
}

function requireBootstrapBase(value) {
  if (!value || typeof value !== 'object') throw new Error('Viewer 会话信息无效');
  if (value.fragmentSizeBytes !== undefined
    && (!Number.isSafeInteger(value.fragmentSizeBytes) || value.fragmentSizeBytes <= 0)) {
    throw new Error('Viewer 产物长度无效');
  }
  const surface = requireMatch(value.surface, /^(datahub|collaboration|mobile)$/);
  const inspection = optionalInspection(value);
  const canOmitDirectory = inspection.allowedActions?.includes('VIEW_MODEL')
    && !inspection.allowedActions.includes('VIEW_COMPONENT_LIST');
  // Older senders may include both handles without a list grant. Keep the pair
  // for reference matching; the runtime still gates directory reads by grant.
  const directory = !canOmitDirectory || value.componentIndex !== undefined || value.relations !== undefined
    ? {
        componentIndex: requireMatch(value.componentIndex, /^bimart_[a-f0-9]{64}$/),
        relations: requireMatch(value.relations, /^bimart_[a-f0-9]{64}$/),
      }
    : {};
  return Object.freeze({
    surface,
    projectId: requireMatch(value.projectId, /^\d+$/),
    modelId: requireIdentity(value.modelId, 'bmm_'),
    revisionId: requireIdentity(value.revisionId, 'bmr_'),
    session: requireMatch(value.session, /^bimsession_[A-Za-z0-9_-]+$/),
    fragment: requireMatch(value.fragment, /^bimart_[a-f0-9]{64}$/),
    ...(value.fragmentSizeBytes === undefined ? {} : { fragmentSizeBytes: value.fragmentSizeBytes }),
    ...(value.fragmentSha256 === undefined ? {} : { fragmentSha256: requireMatch(value.fragmentSha256, /^[a-f0-9]{64}$/) }),
    ...directory,
    ...inspection,
    ...(value.propertyRecordProof === undefined ? {} : {
      propertyRecordProof: requirePropertyRecordProof(value, surface, inspection),
    }),
  });
}

const recordProofFields = ['manifest', 'manifestSizeBytes', 'manifestSha256', 'fragmentSha256', 'propertiesSha256', 'artifactSetDigest'];

function requirePropertyRecordProof(source, surface, inspection) {
  const proof = source.propertyRecordProof;
  if (surface !== 'collaboration' || !inspection.allowedActions?.includes('VIEW_COMPONENT_PROPERTIES')
    || !inspection.properties || !inspection.propertiesSizeBytes || !source.fragmentSizeBytes
    || !proof || typeof proof !== 'object' || Array.isArray(proof)
    || Object.keys(proof).length !== recordProofFields.length || !recordProofFields.every(key => Object.hasOwn(proof, key))
    || (source.fragmentSha256 !== undefined && source.fragmentSha256 !== proof.fragmentSha256)
    || !Number.isSafeInteger(proof.manifestSizeBytes) || proof.manifestSizeBytes <= 0
    || [source.fragment, source.componentIndex, source.relations, inspection.properties, inspection.metadata].includes(proof.manifest)) {
    throw new Error('Viewer 属性记录证明无效');
  }
  return Object.freeze({
    manifest: requireMatch(proof.manifest, /^bimart_[a-f0-9]{64}$/),
    manifestSizeBytes: proof.manifestSizeBytes,
    manifestSha256: requireMatch(proof.manifestSha256, /^[a-f0-9]{64}$/),
    fragmentSha256: requireMatch(proof.fragmentSha256, /^[a-f0-9]{64}$/),
    propertiesSha256: requireMatch(proof.propertiesSha256, /^[a-f0-9]{64}$/),
    artifactSetDigest: requireMatch(proof.artifactSetDigest, /^[a-f0-9]{64}$/),
  });
}

/** Each source remains a separate fixed-revision capability. This is a bounded
 * private-channel envelope, never a union of member inspection permissions. */
function requireModelSources(value, primary) {
  if (!Array.isArray(value) || value.length < 2 || value.length > 12) {
    throw new Error('Viewer 叠图成员数量无效');
  }
  const keys = new Set(), identities = new Set(), sessions = new Set();
  let referenceFound = false, geometryBytes = 0;
  const sources = value.map(member => {
    if (!member || typeof member !== 'object' || Array.isArray(member)
      || !member.bootstrap || typeof member.bootstrap !== 'object'
      || 'modelSources' in member.bootstrap) throw new Error('Viewer 叠图成员信息无效');
    const key = requireMatch(member.key, /^[-_A-Za-z0-9]{1,64}$/);
    const bootstrap = requireBootstrapBase(member.bootstrap);
    const identity = JSON.stringify([bootstrap.modelId, bootstrap.revisionId]);
    if (!Number.isSafeInteger(bootstrap.fragmentSizeBytes) || bootstrap.fragmentSizeBytes <= 0 || bootstrap.fragmentSizeBytes > 134217728) {
      throw new Error('Viewer 叠图几何长度无效');
    }
    geometryBytes += bootstrap.fragmentSizeBytes;
    if (geometryBytes > 268435456) throw new Error('Viewer 叠图几何总量超过读取上限');
    if (bootstrap.projectId !== primary.projectId || bootstrap.surface !== primary.surface) {
      throw new Error('Viewer 叠图成员必须属于同一项目和访问端');
    }
    if (!bootstrap.allowedActions?.includes('VIEW_MODEL')) throw new Error('Viewer 叠图模型查看未授权');
    if (keys.has(key) || identities.has(identity) || sessions.has(bootstrap.session)) {
      throw new Error('Viewer 叠图成员身份或会话重复');
    }
    keys.add(key); identities.add(identity); sessions.add(bootstrap.session);
    if (bootstrap.modelId === primary.modelId && bootstrap.revisionId === primary.revisionId) {
      if (!sameBootstrap(bootstrap, primary)) throw new Error('Viewer 叠图参考成员与主会话不一致');
      referenceFound = true;
    }
    return Object.freeze({ key, name: requireDisplayText(member.name, 128),
      discipline: requireDisplayText(member.discipline, 64), fileName: requireDisplayText(member.fileName, 256),
      ...(member.geometryUnit === undefined ? {} : { geometryUnit: requireGeometryUnit(member.geometryUnit) }), bootstrap });
  });
  if (!referenceFound) throw new Error('Viewer 叠图缺少主会话参考成员');
  for (const { bootstrap } of sources) {
    const manifest = bootstrap.propertyRecordProof?.manifest;
    if (manifest && sources.some(({ bootstrap: other }) => other !== bootstrap && [
      other.fragment, other.componentIndex, other.relations, other.metadata, other.properties,
      other.propertyRecordProof?.manifest,
    ].includes(manifest))) throw new Error('Viewer 叠图属性记录证明不能跨成员使用');
  }
  return Object.freeze(sources);
}

function sameBootstrap(left, right) {
  if (Object.keys(left).length !== Object.keys(right).length) return false;
  return Object.keys(right).every(key => {
    if (key === 'allowedActions') return left[key]?.length === right[key].length
      && right[key].every(action => left[key].includes(action));
    if (key === 'propertyRecordProof') return left[key] !== undefined
      && recordProofFields.every(field => left[key][field] === right[key][field]);
    return left[key] === right[key];
  });
}

function requireDisplayText(value, maximum) {
  if (typeof value !== 'string' || !value.trim() || value.length > maximum
    || /[\u0000-\u001f\u007f-\u009f]/.test(value)) throw new Error('Viewer 叠图成员名称无效');
  return value;
}

function requireGeometryUnit(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)
    || value.evidence !== 'CONVERTER_GEOMETRY_FRAME'
    || !Number.isFinite(value.metersPerUnit) || value.metersPerUnit <= 0) throw new Error('Viewer 叠图几何单位无效');
  return Object.freeze({ evidence: 'CONVERTER_GEOMETRY_FRAME',
    fragmentSha256: requireMatch(value.fragmentSha256, /^[a-f0-9]{64}$/),
    symbol: requireDisplayText(value.symbol, 24), metersPerUnit: value.metersPerUnit });
}

function optionalInspection(value) {
  const result = {};
  if (value.allowedActions !== undefined) {
    const known = new Set(['VIEW_MODEL', 'VIEW_COMPONENT_LIST', 'VIEW_COMPONENT_PROPERTIES', 'VIEW_MODEL_DRAWINGS']);
    if (!Array.isArray(value.allowedActions)
      || value.allowedActions.length > known.size
      || value.allowedActions.some((action) => !known.has(action))
      || new Set(value.allowedActions).size !== value.allowedActions.length) {
      throw new Error('Viewer 允许动作无效');
    }
    result.allowedActions = Object.freeze([...value.allowedActions]);
  }
  if (value.properties !== undefined
    && !result.allowedActions?.includes('VIEW_COMPONENT_PROPERTIES')) {
    throw new Error('Viewer 属性查看未授权');
  }
  for (const field of ['properties', 'metadata']) {
    if (value[field] !== undefined) {
      result[field] = requireMatch(value[field], /^bimart_[a-f0-9]{64}$/);
    }
    const sizeField = `${field}SizeBytes`;
    if (value[sizeField] !== undefined) {
      if (!result[field] || !Number.isSafeInteger(value[sizeField]) || value[sizeField] <= 0) {
        throw new Error('Viewer 产物长度无效');
      }
      result[sizeField] = value[sizeField];
    }
  }
  return result;
}

function requireIdentity(value, opaquePrefix) {
  return requireMatch(
    value,
    new RegExp(`^(?:\\d+|${opaquePrefix}[a-f0-9]{64})$`),
  );
}

function requireOrigin(value) {
  const parsed = new URL(value);
  const loopback = parsed.protocol === 'http:'
    && (parsed.hostname === '127.0.0.1' || parsed.hostname === 'localhost');
  if (parsed.origin !== value || (parsed.protocol !== 'https:' && !loopback)) {
    throw new Error('Viewer 来源必须是精确 HTTPS origin');
  }
  return parsed.origin;
}

function requireMatch(value, pattern) {
  if (typeof value !== 'string' || !pattern.test(value)) {
    throw new Error('Viewer 会话信息无效');
  }
  return value;
}

function optionalInteger(value, minimum, maximum = Number.MAX_SAFE_INTEGER) {
  if (value === undefined || value === null) return null;
  if (!Number.isSafeInteger(value) || value < minimum || value > maximum) {
    throw new Error('Viewer 加载进度无效');
  }
  return value;
}

function closePort(port) {
  port.onmessage = null;
  port.close?.();
}

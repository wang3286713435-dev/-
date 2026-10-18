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
}) {
  requireOrigin(targetOrigin);
  const safePayload = requireBootstrap(payload);
  const channel = createChannel();
  if (!targetWindow || typeof targetWindow.postMessage !== 'function') {
    throw new Error('Viewer 窗口尚未就绪');
  }
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      closePort(channel.port1);
      reject(new Error('Viewer 会话交接超时'));
    }, timeoutMs);
    channel.port1.onmessage = (event) => {
      if (event.data?.type === READY) {
        channel.port1.postMessage({ type: BOOTSTRAP, payload: safePayload });
        return;
      }
      if (event.data?.type === ACCEPTED) {
        clearTimeout(timer);
        if (typeof onProgress !== 'function') {
          closePort(channel.port1);
          resolve();
          return;
        }
        resolve(Object.freeze({ close: () => closePort(channel.port1) }));
        return;
      }
      if (event.data?.type === PROGRESS && typeof onProgress === 'function') {
        try {
          const progress = requireProgress(event.data.progress);
          onProgress(progress);
          if (progress.phase === 'READY' || progress.phase === 'FAILED') {
            closePort(channel.port1);
          }
        } catch {
          // Invalid progress is ignored without affecting the accepted capability.
        }
      }
    };
    channel.port1.start?.();
    // The Viewer runs on a dedicated cross-origin host. The public message
    // contains no capability; the exact parent origin is verified inside the
    // frame before the sensitive payload crosses the transferred one-time port.
    targetWindow.postMessage(
      { type: CONNECT, protocolVersion: 1 },
      targetOrigin,
      [channel.port2],
    );
  });
}

export function receiveViewerBootstrap({
  windowObject,
  allowedParentOrigins,
  timeoutMs = 10_000,
}) {
  return receiveViewerConnection({
    windowObject,
    allowedParentOrigins,
    timeoutMs,
  }).then((connection) => {
    connection.close();
    return connection.payload;
  });
}

export function receiveViewerConnection({
  windowObject,
  allowedParentOrigins,
  timeoutMs = 10_000,
}) {
  const origins = new Set(allowedParentOrigins.map(requireOrigin));
  if (origins.size === 0) throw new Error('Viewer 父页面来源未配置');
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => finish(new Error('Viewer 会话信息接收超时')), timeoutMs);
    const finish = (error, payload) => {
      clearTimeout(timer);
      windowObject.removeEventListener('message', onConnect);
      if (error) reject(error);
      else resolve(payload);
    };
    const onConnect = (event) => {
      if (event.data?.type !== CONNECT || event.data?.protocolVersion !== 1) return;
      if (!origins.has(event.origin) || event.ports?.length !== 1) return;
      const port = event.ports[0];
      windowObject.removeEventListener('message', onConnect);
      port.postMessage({ type: READY });
      port.onmessage = (message) => {
        if (message.data?.type !== BOOTSTRAP) return;
        try {
          const payload = requireBootstrap(message.data.payload);
          port.postMessage({ type: ACCEPTED });
          finish(null, Object.freeze({
            payload,
            reportProgress(progress) {
              port.postMessage({ type: PROGRESS, progress: requireProgress(progress) });
            },
            close() {
              closePort(port);
            },
          }));
        } catch (error) {
          closePort(port);
          finish(error);
        }
      };
      port.start?.();
    };
    windowObject.addEventListener('message', onConnect);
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
  if (!value || typeof value !== 'object') throw new Error('Viewer 会话信息无效');
  const surface = requireMatch(value.surface, /^(datahub|collaboration|mobile)$/);
  return Object.freeze({
    surface,
    projectId: requireMatch(value.projectId, /^\d+$/),
    modelId: requireIdentity(value.modelId, 'bmm_'),
    revisionId: requireIdentity(value.revisionId, 'bmr_'),
    session: requireMatch(value.session, /^bimsession_[A-Za-z0-9_-]+$/),
    fragment: requireMatch(value.fragment, /^bimart_[a-f0-9]{64}$/),
    componentIndex: requireMatch(value.componentIndex, /^bimart_[a-f0-9]{64}$/),
    relations: requireMatch(value.relations, /^bimart_[a-f0-9]{64}$/),
  });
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

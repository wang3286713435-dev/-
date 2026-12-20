import {prepareViewerWorkerBlob} from './viewer-sdk-worker-compat.mjs';
import {withViewerReadDeadline} from './viewer-read-deadline.mjs';

const WORKER_READ_TIMEOUT_MS = 30_000;
const IMMUTABLE_CODE_PATH = /\/_code\/[a-f0-9]{64}\//;

export async function createViewerWorkerUrl({
  workerPath,
  signal,
  fetchImpl = globalThis.fetch,
  createObjectUrl = globalThis.URL?.createObjectURL?.bind(globalThis.URL),
  onCompatibility = () => {},
} = {}) {
  if (!workerPath || typeof workerPath !== 'string') {
    throw new Error('Viewer worker path is required');
  }
  if (typeof fetchImpl !== 'function' || typeof createObjectUrl !== 'function') {
    throw new Error('Viewer worker bootstrap is unavailable');
  }

  const prepared = await withViewerReadDeadline(async (workerSignal) => {
    const response = await fetchImpl(workerPath, {
      cache: IMMUTABLE_CODE_PATH.test(workerPath) ? 'default' : 'no-store',
      credentials: 'omit',
      signal: workerSignal,
    });
    if (workerSignal.aborted) {
      void response.body?.cancel().catch(() => {});
      workerSignal.throwIfAborted();
    }
    if (!response.ok) {
      throw new Error(`Viewer worker read failed (HTTP ${response.status})`);
    }

    const workerBlob = await response.blob();
    workerSignal.throwIfAborted();
    if (workerBlob.size === 0) {
      throw new Error('Viewer worker is empty');
    }
    return prepareViewerWorkerBlob(workerBlob);
  }, {
    signal,
    timeoutMs: WORKER_READ_TIMEOUT_MS,
    timeoutError: Object.assign(new Error('渲染组件读取超时，请检查网络后重试'), { code: 'VIEWER_WORKER_TIMEOUT' }),
  });
  signal?.throwIfAborted();
  onCompatibility(Object.freeze({status:prepared.status,sourceSha256:prepared.sourceSha256}));
  return createObjectUrl(prepared.blob);
}

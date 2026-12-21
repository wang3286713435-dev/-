// Small parts use the browser's native digest. Larger blobs reuse a pooled Web Worker
// so 32 MiB LAN chunks do not pay repeated Worker startup/teardown overhead.
type PendingJob = {
  blob: Blob;
  resolve: (digest: string | undefined) => void;
  reject: (error: Error) => void;
};

const MAX_WORKERS = 2;
const IDLE_TIMEOUT_MS = 15_000;

let workersFailed = false;
let idleTimer: ReturnType<typeof setTimeout> | null = null;
const idleWorkers: Worker[] = [];
const activeWorkers = new Set<Worker>();
const queue: PendingJob[] = [];

function scheduleIdleCleanup(): void {
  if (idleTimer !== null) clearTimeout(idleTimer);
  if (activeWorkers.size > 0 || queue.length > 0 || idleWorkers.length === 0) return;
  idleTimer = setTimeout(() => {
    idleTimer = null;
    if (activeWorkers.size > 0 || queue.length > 0) return;
    while (idleWorkers.length > 0) {
      idleWorkers.pop()?.terminate();
    }
  }, IDLE_TIMEOUT_MS);
}

function createChecksumWorker(): Worker | undefined {
  if (workersFailed || typeof Worker === 'undefined') return undefined;
  try {
    return new Worker(new URL('./upload-checksum.worker.ts', import.meta.url), { type: 'module' });
  } catch {
    workersFailed = true;
    return undefined;
  }
}

function dispatchNext(): void {
  if (queue.length === 0) {
    scheduleIdleCleanup();
    return;
  }
  if (idleTimer !== null) {
    clearTimeout(idleTimer);
    idleTimer = null;
  }
  let worker = idleWorkers.pop();
  if (!worker && activeWorkers.size < MAX_WORKERS) {
    worker = createChecksumWorker();
  }
  if (!worker) return;
  const job = queue.shift();
  if (!job) {
    idleWorkers.push(worker);
    return;
  }
  activeWorkers.add(worker);
  const current = worker;
  let settled = false;
  const finish = (outcome: { ok: true; value: string | undefined } | { ok: false; error: Error }, retire = false) => {
    if (settled) return;
    settled = true;
    current.onmessage = null;
    current.onerror = null;
    activeWorkers.delete(current);
    if (retire) {
      current.terminate();
    } else {
      idleWorkers.push(current);
    }
    if (outcome.ok) job.resolve(outcome.value);
    else job.reject(outcome.error);
    dispatchNext();
  };
  current.onmessage = ({ data }: MessageEvent<string | null>) => {
    if (typeof data === 'string' && /^[a-f0-9]{64}$/.test(data)) {
      finish({ ok: true, value: data });
    } else {
      finish({ ok: false, error: new Error('读取文件失败，请重新选择文件后重试') });
    }
  };
  current.onerror = (event) => {
    event.preventDefault();
    workersFailed = true;
    finish({ ok: true, value: undefined }, true);
  };
  try {
    current.postMessage(job.blob);
  } catch {
    workersFailed = true;
    finish({ ok: true, value: undefined }, true);
  }
}

function hashWithWorkerPool(blob: Blob): Promise<string | undefined> {
  if (workersFailed || typeof Worker === 'undefined') {
    return Promise.resolve(undefined);
  }
  return new Promise<string | undefined>((resolve, reject) => {
    queue.push({ blob, resolve, reject });
    dispatchNext();
  });
}

export async function uploadChecksum(blob: Blob): Promise<string> {
  if (blob.size <= 32 * 1024 * 1024 && globalThis.crypto?.subtle) {
    const digest = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer());
    return Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('');
  }
  const pooled = await hashWithWorkerPool(blob);
  if (pooled) return pooled;
  const { hashUploadSlices } = await import('./upload-checksum-stream');
  return hashUploadSlices(blob);
}

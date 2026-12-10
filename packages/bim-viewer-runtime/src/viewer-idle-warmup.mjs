function afterQuietFrame(callback) {
  let idle = null;
  const timer = setTimeout(() => {
    if (typeof globalThis.requestIdleCallback !== 'function') {
      callback();
      return;
    }
    const wait = deadline => {
      idle = null;
      if (deadline.timeRemaining() < 4) {
        idle = globalThis.requestIdleCallback(wait);
        return;
      }
      callback();
    };
    idle = globalThis.requestIdleCallback(wait);
  }, 900);
  return () => {
    clearTimeout(timer);
    if (idle !== null) globalThis.cancelIdleCallback?.(idle);
  };
}

/** Schedules the existing fence-backed GPU preparation after first paint. */
export function createViewerIdleWarmup({
  prepare, canRun = () => true, cancelPrepare = () => {}, schedule = afterQuietFrame,
} = {}) {
  let hasFrame = false;
  let attempted = false;
  let disposed = false;
  let cancelPending = null;
  let job = null;
  let status = 'waiting-first-frame';

  function cancel() {
    if (cancelPending) {
      cancelPending();
      cancelPending = null;
      status = 'deferred';
    }
    if (job) {
      const started = job.started;
      job = null;
      status = started ? 'skipped' : 'deferred';
      if (started) cancelPrepare();
    }
  }

  function request() {
    if (!hasFrame || disposed || attempted || cancelPending || job || !canRun()) return false;
    status = 'scheduled';
    cancelPending = schedule(() => {
      cancelPending = null;
      if (disposed || attempted || !canRun()) {
        if (!disposed) status = 'deferred';
        return;
      }
      const task = { started: false };
      job = task;
      const isCurrent = () => !disposed && job === task && canRun();
      const finish = success => {
        if (job !== task) return;
        const current = isCurrent();
        job = null;
        status = task.started ? (success && current ? 'ready' : 'skipped') : 'deferred';
      };
      Promise.resolve().then(() => {
        if (!isCurrent()) return false;
        task.started = true;
        attempted = true;
        status = 'running';
        return prepare(isCurrent);
      }).then(finish, () => finish(false));
    });
    return true;
  }

  return Object.freeze({
    firstFrame() { hasFrame = true; request(); },
    request, cancel, getStatus: () => status,
    dispose() {
      if (disposed) return;
      disposed = true;
      cancel();
      status = 'disposed';
    },
  });
}

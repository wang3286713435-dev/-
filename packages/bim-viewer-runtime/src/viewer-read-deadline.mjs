/** A startup fetch can leave the caller promptly even if an injected transport ignores abort. */
export async function withViewerReadDeadline(read, { signal, timeoutMs, timeoutError }) {
  signal?.throwIfAborted();
  const controller = new AbortController();
  const readSignal = signal ? AbortSignal.any([signal, controller.signal]) : controller.signal;
  let onAbort;
  const cancellation = new Promise((_, reject) => {
    onAbort = () => reject(readSignal.reason);
    readSignal.addEventListener('abort', onAbort, { once: true });
  });
  const timer = setTimeout(() => controller.abort(timeoutError), timeoutMs);
  try {
    const operation = Promise.resolve().then(() => {
      readSignal.throwIfAborted();
      return read(readSignal);
    });
    return await Promise.race([operation, cancellation]);
  } finally {
    clearTimeout(timer);
    readSignal.removeEventListener('abort', onAbort);
  }
}

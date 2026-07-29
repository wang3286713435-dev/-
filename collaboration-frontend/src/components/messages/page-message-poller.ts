export type PageMessagePollerOptions = {
  poll: (signal: AbortSignal) => Promise<void>;
  intervalMs?: number;
  setTimeoutFn?: (callback: () => void, delay: number) => number;
  clearTimeoutFn?: (timerId: number) => void;
};

export function createPageMessagePoller(options: PageMessagePollerOptions) {
  const intervalMs = options.intervalMs ?? 3_000;
  const setTimeoutFn = options.setTimeoutFn
    ?? ((callback, delay) => window.setTimeout(callback, delay));
  const clearTimeoutFn = options.clearTimeoutFn
    ?? ((timerId) => window.clearTimeout(timerId));
  let running = false;
  let visible = true;
  let inFlight = false;
  let immediateAfterFlight = false;
  let timerId: number | null = null;
  let consecutiveFailures = 0;
  let activeAbortController: AbortController | null = null;
  let runVersion = 0;

  function start(): void {
    if (running) return;
    running = true;
    if (visible) void run();
  }

  function stop(): void {
    running = false;
    immediateAfterFlight = false;
    clearTimer();
    abortCurrent();
  }

  function setVisible(nextVisible: boolean): void {
    if (visible === nextVisible) return;
    visible = nextVisible;
    clearTimer();
    if (!visible) {
      abortCurrent();
      return;
    }
    if (!running) return;
    if (inFlight) {
      immediateAfterFlight = true;
      return;
    }
    void run();
  }

  async function run(): Promise<void> {
    if (!running || !visible || inFlight) return;
    clearTimer();
    inFlight = true;
    const version = ++runVersion;
    const abortController = new AbortController();
    activeAbortController = abortController;
    try {
      await options.poll(abortController.signal);
      consecutiveFailures = 0;
    } catch {
      if (abortController.signal.aborted) return;
      // The page owns user-facing errors. Polling remains recoverable.
      consecutiveFailures += 1;
    } finally {
      if (version !== runVersion) return;
      activeAbortController = null;
      inFlight = false;
      if (!running || !visible) return;
      if (immediateAfterFlight) {
        immediateAfterFlight = false;
        void run();
        return;
      }
      const delay = consecutiveFailures === 0
        ? intervalMs
        : Math.min(intervalMs * (2 ** (consecutiveFailures - 1)), 15_000);
      timerId = setTimeoutFn(() => {
        timerId = null;
        void run();
      }, delay);
    }
  }

  function clearTimer(): void {
    if (timerId === null) return;
    clearTimeoutFn(timerId);
    timerId = null;
  }

  function abortCurrent(): void {
    runVersion += 1;
    activeAbortController?.abort();
    activeAbortController = null;
    inFlight = false;
  }

  return { start, stop, setVisible };
}

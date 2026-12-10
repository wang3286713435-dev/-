const MOTION_RATIO = .8;
const MOTION_FLOOR = .6;
const IDLE_DELAY_MS = 180;

/** Reduce drawing pixels while the camera moves. CSS sizes and SDK LOD stay fixed. */
export function createViewerInteractiveDpr({
  setRatio, onMotionChange = () => {}, now = () => performance.now(),
  schedule = (callback, delay) => setTimeout(callback, delay), cancel = handle => clearTimeout(handle),
}) {
  let base = null;
  let applied = null;
  let lastMotion = -Infinity;
  let timer = null;
  let moving = false;
  let suspended = false;
  let disposed = false;

  function apply() {
    if (suspended || base === null) return;
    const interactive = Math.min(base, Math.max(MOTION_FLOOR, base * MOTION_RATIO));
    const next = moving && interactive <= base * .92 ? interactive : base;
    if (applied === next) return;
    setRatio(next);
    applied = next;
  }

  function stopTimer() {
    if (timer !== null) cancel(timer);
    timer = null;
  }

  function settle() {
    timer = null;
    if (suspended || disposed) return;
    const remaining = IDLE_DELAY_MS - (now() - lastMotion);
    if (remaining > 0) {
      timer = schedule(settle, remaining);
      return;
    }
    moving = false;
    apply();
    onMotionChange(false);
  }

  return {
    setBaseRatio(value) {
      if (disposed || !Number.isFinite(value) || value <= 0) return;
      base = value;
      apply();
    },
    markMotion() {
      if (suspended || disposed) return;
      lastMotion = now();
      if (moving) return;
      moving = true;
      apply();
      timer = schedule(settle, IDLE_DELAY_MS);
      onMotionChange(true);
    },
    isMoving: () => moving,
    suspend() {
      suspended = true;
      moving = false;
      stopTimer();
    },
    resume() {
      if (disposed) return;
      suspended = false;
      apply();
    },
    dispose() {
      disposed = true;
      stopTimer();
    },
  };
}

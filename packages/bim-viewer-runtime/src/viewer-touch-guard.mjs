/** Filters clicks synthesized after an orbit, pinch, cancellation, or long press. */
export function createPointerTapGuard({ threshold = 8, maxTapMs = 500, now = () => performance.now() } = {}) {
  const active = new Map();
  let blocked = false;
  let pendingTap = false;
  return {
    down(event) {
      if (active.size === 0) { blocked = false; pendingTap = false; }
      if (active.size > 0 || (event.button != null && event.button !== 0)) blocked = true;
      active.set(event.pointerId, { x: event.clientX, y: event.clientY, time: now() });
    },
    move(event) {
      const start = active.get(event.pointerId);
      if (start && Math.hypot(event.clientX - start.x, event.clientY - start.y) > threshold) blocked = true;
    },
    up(event) {
      const start = active.get(event.pointerId);
      this.move(event);
      if (start && now() - start.time > maxTapMs) blocked = true;
      active.delete(event.pointerId);
      pendingTap = Boolean(start) && !blocked && active.size === 0;
      return pendingTap;
    },
    cancel(event) { active.delete(event.pointerId); blocked = true; pendingTap = false; },
    cancelAll() { active.clear(); blocked = true; pendingTap = false; },
    hasPointer(id) { return active.has(id); },
    consumeTap() { const accepted = pendingTap && !blocked; pendingTap = false; return accepted; },
  };
}

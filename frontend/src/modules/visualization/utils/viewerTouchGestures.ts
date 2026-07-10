export type TouchPoint = {
  x: number;
  y: number;
};

export type TouchPairMetrics = {
  centerX: number;
  centerY: number;
  distance: number;
};

export type TouchGestureDelta = {
  dolly: number;
  truckX: number;
  truckY: number;
};

export type TouchTapIntent = {
  startedAt: number;
  endedAt: number;
  startX: number;
  startY: number;
  endX: number;
  endY: number;
  moved: boolean;
  wasMultiTouch: boolean;
  cancelled: boolean;
};

export function touchPairMetrics(points: ReadonlyMap<number, TouchPoint>): TouchPairMetrics | null {
  const [first, second] = Array.from(points.values());
  if (!first || !second) return null;
  return {
    centerX: (first.x + second.x) / 2,
    centerY: (first.y + second.y) / 2,
    distance: Math.hypot(second.x - first.x, second.y - first.y)
  };
}

export function touchGestureDelta(
  previous: TouchPairMetrics,
  current: TouchPairMetrics,
  viewport: { cameraDistance: number; viewportWidth: number; viewportHeight: number }
): TouchGestureDelta {
  const scale = Math.max(viewport.cameraDistance, 1)
    / Math.max(viewport.viewportWidth, viewport.viewportHeight, 1)
    * 1.6;
  return {
    dolly: (current.distance - previous.distance) * scale,
    truckX: -(current.centerX - previous.centerX) * scale,
    truckY: -(current.centerY - previous.centerY) * scale
  };
}

export function touchTapIntent(intent: TouchTapIntent): boolean {
  if (intent.moved || intent.wasMultiTouch || intent.cancelled) return false;
  const duration = intent.endedAt - intent.startedAt;
  const distance = Math.hypot(intent.endX - intent.startX, intent.endY - intent.startY);
  return duration >= 0 && duration <= 650 && distance <= 10;
}

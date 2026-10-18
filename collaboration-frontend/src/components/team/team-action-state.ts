export interface ActionTarget<T> {
  readonly id: number;
  readonly snapshot: T;
}

export function captureActionTarget<T>(id: number, value: T): ActionTarget<T> {
  const snapshot = deepFreeze(clonePlain(value));
  return Object.freeze({ id, snapshot });
}

export function isActionLocked(state: 'idle' | 'submitting'): boolean {
  return state === 'submitting';
}

export interface FocusTarget {
  readonly isConnected: boolean;
  focus(): void;
}

export function selectFocusTarget<T extends FocusTarget>(
  trigger: T | null | undefined,
  fallback: T | null | undefined
): T | null {
  return trigger?.isConnected ? trigger : fallback ?? null;
}

function clonePlain<T>(value: T, seen = new WeakMap<object, unknown>()): T {
  if (value === null || typeof value !== 'object') {
    return value;
  }

  const existingClone = seen.get(value);
  if (existingClone !== undefined) {
    return existingClone as T;
  }

  const clone: unknown[] | Record<string, unknown> = Array.isArray(value) ? [] : {};
  seen.set(value, clone);
  for (const key of Object.keys(value)) {
    Reflect.set(clone, key, clonePlain(Reflect.get(value, key), seen));
  }
  return clone as T;
}

function deepFreeze<T>(value: T, seen = new WeakSet<object>()): T {
  if (value === null || typeof value !== 'object' || seen.has(value)) {
    return value;
  }

  seen.add(value);
  for (const nestedValue of Object.values(value)) {
    deepFreeze(nestedValue, seen);
  }
  return Object.freeze(value);
}

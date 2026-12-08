import { computed, readonly, ref } from 'vue';

import { getUnreadSummary } from '@/api/messages';
import { ApiError } from '@/lib/api';
import { isWorkspaceSessionInvalid } from '@/lib/session';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { CollaborationUnreadSummary } from '@/types/messages';

type StartUnreadOptions = {
  projectId: number;
  sessionKey: string;
  canViewChat: boolean;
  workspace: ActiveCollaborationWorkspace;
};

type VisibilityPort = {
  isHidden(): boolean;
  subscribe(listener: () => void): () => void;
};

type UnreadDependencies = {
  fetchSummary: (
    workspace: ActiveCollaborationWorkspace,
    signal: AbortSignal
  ) => Promise<CollaborationUnreadSummary>;
  visibility: VisibilityPort;
  schedule(callback: () => void, delay: number): unknown;
  cancelSchedule(handle: unknown): void;
  intervalMs: number;
};

function browserVisibility(): VisibilityPort {
  return {
    isHidden: () => typeof document !== 'undefined' && document.hidden,
    subscribe(listener) {
      if (typeof document === 'undefined') return () => undefined;
      document.addEventListener('visibilitychange', listener);
      return () => document.removeEventListener('visibilitychange', listener);
    }
  };
}

export function createProjectUnreadStore(
  overrides: Partial<UnreadDependencies> = {}
) {
  const deps: UnreadDependencies = {
    fetchSummary: (workspace, signal) => getUnreadSummary(workspace, { signal }),
    visibility: browserVisibility(),
    schedule: (callback, delay) => globalThis.setTimeout(callback, delay),
    cancelSchedule: (handle) => globalThis.clearTimeout(handle as ReturnType<typeof setTimeout>),
    intervalMs: 3_000,
    ...overrides
  };
  const unreadCount = ref(0);
  const mentionCount = ref(0);
  const reliable = ref(false);
  const polling = ref(false);
  const badge = computed(() => formatUnreadBadge(unreadCount.value));
  let generation = 0;
  let active: StartUnreadOptions | null = null;
  let activeGrantExpiry: string | null = null;
  let timer: unknown = null;
  let request: AbortController | null = null;
  let unsubscribeVisibility: (() => void) | null = null;

  function start(options: StartUnreadOptions): void {
    if (
      active?.canViewChat
      && options.canViewChat
      && active.projectId === options.projectId
      && active.sessionKey === options.sessionKey
    ) {
      const grantChanged = activeGrantExpiry !== options.workspace.expiresAt;
      active = { ...options };
      activeGrantExpiry = options.workspace.expiresAt;
      if (grantChanged) {
        // Capture expiry independently: the shared workspace may already have
        // been mutated in place. Renew only this read owner, not File identity.
        cancelWork();
        if (!deps.visibility.isHidden()) void refresh(generation);
      }
      return;
    }
    generation += 1;
    cancelWork();
    unsubscribeVisibility?.();
    unsubscribeVisibility = null;
    active = null;
    activeGrantExpiry = null;
    clearCounts();
    if (!options.canViewChat) return;
    active = { ...options };
    activeGrantExpiry = options.workspace.expiresAt;
    const owner = generation;
    unsubscribeVisibility = deps.visibility.subscribe(() => visibilityChanged(owner));
    if (!deps.visibility.isHidden()) void refresh(owner);
  }

  function stop(): void {
    generation += 1;
    cancelWork();
    unsubscribeVisibility?.();
    unsubscribeVisibility = null;
    active = null;
    activeGrantExpiry = null;
    clearCounts();
  }

  async function refresh(owner = generation): Promise<void> {
    if (
      owner !== generation
      || !active?.canViewChat
      || deps.visibility.isHidden()
      || request
    ) return;
    const identity = active;
    const controller = new AbortController();
    request = controller;
    polling.value = true;
    try {
      const summary = await deps.fetchSummary(identity.workspace, controller.signal);
      if (
        owner !== generation
        || controller.signal.aborted
        || active?.projectId !== identity.projectId
        || active?.sessionKey !== identity.sessionKey
        || summary.projectId !== identity.projectId
      ) return;
      unreadCount.value = normalizeCount(summary.unreadCount);
      mentionCount.value = normalizeCount(summary.mentionCount);
      reliable.value = true;
    } catch (error) {
      if (!controller.signal.aborted && owner === generation) {
        if (isUnreadAccessFailure(error)) {
          stop();
          return;
        }
        // Keep the last reliable badge on transient network/server errors.
      }
    } finally {
      if (request !== controller) return;
      request = null;
      polling.value = false;
      if (owner === generation && active && !deps.visibility.isHidden()) {
        timer = deps.schedule(() => {
          timer = null;
          void refresh(owner);
        }, deps.intervalMs);
      }
    }
  }

  function visibilityChanged(owner: number): void {
    if (owner !== generation || !active) return;
    if (deps.visibility.isHidden()) {
      cancelTimer();
      request?.abort();
      request = null;
      polling.value = false;
      return;
    }
    void refresh(owner);
  }

  function cancelTimer(): void {
    if (timer !== null) deps.cancelSchedule(timer);
    timer = null;
  }

  function cancelWork(): void {
    cancelTimer();
    request?.abort();
    request = null;
    polling.value = false;
  }

  function clearCounts(): void {
    unreadCount.value = 0;
    mentionCount.value = 0;
    reliable.value = false;
  }

  return {
    unreadCount: readonly(unreadCount),
    mentionCount: readonly(mentionCount),
    reliable: readonly(reliable),
    polling: readonly(polling),
    badge,
    start,
    stop,
    refresh
  };
}

export function isUnreadAccessFailure(error: unknown): boolean {
  return isWorkspaceSessionInvalid(error)
    || (
      error instanceof ApiError
      && (
        error.status === 401
        || error.status === 403
        || error.code === 'HTTP_401'
        || error.code === 'HTTP_403'
        || error.code === 'COLLAB_ACTION_FORBIDDEN'
      )
    );
}

export function formatUnreadBadge(count: number): string | null {
  const normalized = normalizeCount(count);
  if (normalized === 0) return null;
  return normalized > 99 ? '99+' : String(normalized);
}

function normalizeCount(value: number): number {
  return Number.isFinite(value) && value > 0 ? Math.floor(value) : 0;
}

export const projectUnreadStore = createProjectUnreadStore();

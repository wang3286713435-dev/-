import {
  computed,
  onScopeDispose,
  ref,
  toValue,
  watch,
  type MaybeRefOrGetter
} from 'vue';
import { useRoute } from 'vue-router';

import { friendlyCollaborationError } from '@/api/collaboration';
import { enterCollaborationProject, fetchCollaborationProjectContext } from '@/api/projects';
import {
  clearActiveProjectSession,
  isWorkspaceSessionInvalid,
  readProjectSession,
  saveProjectSession
} from '@/lib/session';
import { ProjectWorkspaceRenewalCoordinator } from '@/lib/project-workspace-renewal';
import type { WorkspaceRenewalResult } from '@/lib/project-workspace-renewal.spec';
import { ApiError } from '@/lib/api';
import {
  getCollaborationAuthEpoch,
  subscribeCollaborationAuthEpoch
} from '@/lib/collaboration-auth-epoch';
import {
  buildCollaborationLoginLocation,
  isRecoverableWorkspaceExpiry,
  requiresCollaborationLogin
} from '@/lib/collaboration-login-recovery';
import {
  projectWorkspaceLifecycleStore,
  type createProjectWorkspaceLifecycleStore
} from '@/stores/useProjectWorkspaceLifecycleStore';
import type {
  CollaborationProjectContext,
  CollaborationProjectSession
} from '@/types/collaboration';

type ProjectIdSource = string | string[] | number | null | undefined;
type WorkspaceStorage = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;
type WorkspaceRequest = { signal?: AbortSignal };
export type WorkspaceRenewalScheduler = {
  schedule(callback: () => void, delay: number): unknown;
  cancel(handle: unknown): void;
};
type WorkspaceResumeEvents = {
  page: Pick<EventTarget, 'addEventListener' | 'removeEventListener'>;
  document: Pick<EventTarget, 'addEventListener' | 'removeEventListener'> & {
    readonly visibilityState: string;
  };
};

export type ProjectWorkspacePageState =
  | 'invalid'
  | 'loading'
  | 'ready'
  | 'expired'
  | 'error';

export type UseProjectWorkspaceOptions = {
  projectId?: MaybeRefOrGetter<ProjectIdSource>;
  storage?: WorkspaceStorage;
  fetchContext?: (
    projectId: number,
    request?: WorkspaceRequest
  ) => Promise<CollaborationProjectContext>;
  enterProject?: (
    projectId: number,
    request?: WorkspaceRequest
  ) => Promise<CollaborationProjectSession>;
  now?: () => number;
  renewalScheduler?: WorkspaceRenewalScheduler;
  resumeEvents?: WorkspaceResumeEvents;
  lifecycleStore?: ReturnType<typeof createProjectWorkspaceLifecycleStore>;
};

export function useProjectWorkspace(options: UseProjectWorkspaceOptions = {}) {
  const route = options.projectId === undefined ? useRoute() : null;
  const projectSource = options.projectId
    ?? computed(() => route?.params.projectId as ProjectIdSource);
  const storage = options.storage ?? window.sessionStorage;
  const fetchContext = options.fetchContext ?? fetchCollaborationProjectContext;
  const enterProject = options.enterProject ?? enterCollaborationProject;
  const now = options.now ?? Date.now;
  const scheduler = options.renewalScheduler ?? defaultRenewalScheduler;
  const resumeEvents = options.resumeEvents ?? browserResumeEvents();
  const lifecycleStore = options.lifecycleStore ?? projectWorkspaceLifecycleStore;

  const projectId = computed(() => parseProjectId(toValue(projectSource)));
  const validProjectId = computed(
    () => Number.isSafeInteger(projectId.value) && projectId.value > 0
  );
  const pageState = ref<ProjectWorkspacePageState>('loading');
  const workspaceSession = ref<CollaborationProjectSession | null>(null);
  const context = ref<CollaborationProjectContext | null>(null);
  const errorMessage = ref('');
  const requiresLogin = ref(false);
  const renewing = ref(false);
  const renewalError = ref<string | null>(null);
  const loginLocation = computed(() => buildCollaborationLoginLocation(route?.path));
  let loadRequestId = 0;
  let lifecycleGeneration = 0;
  let disposed = false;
  let renewalTimer: unknown;
  let transientRetryAttempts = 0;
  let boundAuthEpoch = getCollaborationAuthEpoch();
  let operationCoordinator = createOperationCoordinator();
  const requests = new Set<AbortController>();
  const stopAuthEpoch = subscribeCollaborationAuthEpoch(() => {
    loadRequestId += 1;
    clearAndExpireWorkspace('登录状态已变化，已停止原操作，请重新进入项目。', true);
  });
  function isRenewalDue(): boolean {
    return Date.parse(workspaceSession.value?.expiresAt ?? '') <= now() + 120_000;
  }
  const resume = () => {
    if (resumeEvents?.document.visibilityState !== 'visible') return;
    if (pageState.value !== 'ready') return;
    if (isRenewalDue() || renewalError.value !== null) {
      transientRetryAttempts = 0;
      void renewWorkspace();
    }
  };
  const handleOnline = () => {
    if (pageState.value !== 'ready') return;
    if (isRenewalDue() || renewalError.value !== null) {
      transientRetryAttempts = 0;
      void renewWorkspace();
    }
  };
  resumeEvents?.document.addEventListener('visibilitychange', resume);
  resumeEvents?.page.addEventListener('pageshow', resume);
  resumeEvents?.page.addEventListener('online', handleOnline);

  watch(projectId, () => {
    void loadWorkspace();
  }, { immediate: true });
  onScopeDispose(() => {
    disposed = true;
    cancelRenewalTimer();
    resumeEvents?.document.removeEventListener('visibilitychange', resume);
    resumeEvents?.page.removeEventListener('pageshow', resume);
    resumeEvents?.page.removeEventListener('online', handleOnline);
    abortRequests();
    stopAuthEpoch();
    operationCoordinator.invalidate();
    loadRequestId += 1;
    lifecycleStore.release(lifecycleGeneration);
  });

  async function loadWorkspace(): Promise<void> {
    cancelRenewalTimer();
    abortRequests();
    operationCoordinator.invalidate();
    operationCoordinator = createOperationCoordinator();
    renewing.value = false;
    renewalError.value = null;
    requiresLogin.value = false;
    transientRetryAttempts = 0;
    boundAuthEpoch = getCollaborationAuthEpoch();
    const requestedProjectId = projectId.value;
    const requestId = ++loadRequestId;
    lifecycleGeneration = lifecycleStore.begin();
    workspaceSession.value = null;
    context.value = null;
    errorMessage.value = '';
    if (!Number.isSafeInteger(requestedProjectId) || requestedProjectId <= 0) {
      pageState.value = 'invalid';
      return;
    }

    pageState.value = 'loading';
    const cachedSession = readProjectSession(storage, requestedProjectId, now());
    workspaceSession.value = cachedSession;
    try {
      let nextContext: CollaborationProjectContext;
      let entered: CollaborationProjectSession | null = null;
      try {
        nextContext = await boundedRequest((signal) => fetchContext(requestedProjectId, { signal }));
      } catch (error) {
        if (!isRecoverableWorkspaceExpiry(error)) throw error;
        if (!isCurrentRequest(requestId, requestedProjectId)) return;
        // The workspace can expire while the independent root/lobby session is
        // still valid. Only :enter decides whether this route may be restored.
        entered = await boundedRequest((signal) => enterProject(requestedProjectId, { signal }));
        if (!isCurrentRequest(requestId, requestedProjectId)) return;
        if (entered.projectId !== requestedProjectId || !Number.isFinite(Date.parse(entered.expiresAt))
          || Date.parse(entered.expiresAt) <= now()) {
          throw new ApiError('COLLAB_SESSION_STALE', '服务返回的项目授权不匹配，请重新进入项目。');
        }
        nextContext = await boundedRequest((signal) => fetchContext(requestedProjectId, { signal }));
      }
      if (!isCurrentRequest(requestId, requestedProjectId)) return;
      if (nextContext.projectId !== requestedProjectId) {
        clearAndExpireWorkspace(
          '服务返回的项目与当前工作区不一致，请从项目大厅重新进入。'
        );
        return;
      }
      const publicSession = publicSessionFromContext(nextContext, cachedSession, now());
      if (!publicSession) {
        clearAndExpireWorkspace('服务返回的项目会话信息不完整，请重新进入项目。');
        return;
      }
      saveProjectSession(storage, publicSession);
      workspaceSession.value = publicSession;
      context.value = nextContext;
      lifecycleStore.publish(lifecycleGeneration, publicSession, nextContext);
      pageState.value = 'ready';
      scheduleRenewal();
    } catch (error) {
      if (!isCurrentRequest(requestId, requestedProjectId)) return;
      errorMessage.value = friendlyCollaborationError(error);
      if (isWorkspaceSessionInvalid(error)) {
        clearAndExpireWorkspace(errorMessage.value, requiresCollaborationLogin(error));
        return;
      }
      pageState.value = 'error';
    }
  }

  function isCurrentRequest(requestId: number, requestedProjectId: number): boolean {
    return !disposed && boundAuthEpoch === getCollaborationAuthEpoch()
      && requestId === loadRequestId && projectId.value === requestedProjectId;
  }

  async function revalidateWorkspace(): Promise<WorkspaceRenewalResult> {
    const current = workspaceSession.value;
    const previousContext = context.value;
    const requestId = loadRequestId;
    if (!current || !previousContext || pageState.value !== 'ready') {
      return { ok: false, code: 'SCOPE_CHANGED' };
    }
    renewalError.value = null;
    try {
      const entered = await boundedRequest((signal) => enterProject(current.projectId, { signal }));
      if (!isCurrentRequest(requestId, current.projectId)) return { ok: false, code: 'SCOPE_CHANGED' };
      const nextContext = await boundedRequest((signal) => fetchContext(current.projectId, { signal }));
      if (!isCurrentRequest(requestId, current.projectId)) return { ok: false, code: 'SCOPE_CHANGED' };
      // :enter projects membership roles; compare authorization only between
      // authoritative contexts, which can expose an effective platform role.
      if (entered.projectId !== current.projectId
        || nextContext.projectId !== current.projectId
        || !sameAuthorizationScope(previousContext, nextContext)) {
        throw new ApiError('COLLAB_SESSION_STALE', '项目角色或权限已变化，已停止原上传，请重新进入项目。');
      }
      const nextSession = publicSessionFromContext(nextContext, entered, now());
      if (!nextSession || !Number.isFinite(Date.parse(entered.expiresAt))
        || Date.parse(entered.expiresAt) <= now()
        || Date.parse(nextSession.expiresAt) <= Date.parse(current.expiresAt)) {
        throw new ApiError('COLLAB_WORKSPACE_RENEWAL_INVALID',
          '项目访问凭据未获得新的有效期，请重新检查或登录后继续。');
      }
      Object.assign(current, nextSession);
      context.value = nextContext;
      saveProjectSession(storage, current);
      lifecycleStore.publish(lifecycleGeneration, current, nextContext);
      transientRetryAttempts = 0;
      renewalError.value = null;
      scheduleRenewal();
      return { ok: true };
    } catch (cause) {
      if (!isCurrentRequest(requestId, current.projectId)) return { ok: false, code: 'SCOPE_CHANGED' };
      renewalError.value = friendlyCollaborationError(cause);
      if (isWorkspaceSessionInvalid(cause)
        || (cause instanceof ApiError && (cause.status === 401 || cause.status === 403))) {
        clearAndExpireWorkspace(renewalError.value, requiresCollaborationLogin(cause));
        return { ok: false, code: 'AUTHORIZATION_INVALID', cause };
      }
      const code = cause instanceof ApiError && cause.code === 'COLLAB_WORKSPACE_RENEWAL_INVALID'
        ? 'RENEWAL_INVALID'
        : cause instanceof ApiError && cause.code === 'COLLAB_WORKSPACE_RENEWAL_TIMEOUT'
          ? 'TIMEOUT' : 'REQUEST_FAILED';
      if (code === 'REQUEST_FAILED' || code === 'TIMEOUT') {
        scheduleTransientRetry(current);
      }
      return { ok: false, code, cause };
    }
  }

  function createOperationCoordinator(): ProjectWorkspaceRenewalCoordinator {
    const coordinator = new ProjectWorkspaceRenewalCoordinator({
      isCurrent: () => !disposed && boundAuthEpoch === getCollaborationAuthEpoch()
        && pageState.value === 'ready' && !!workspaceSession.value
        && workspaceSession.value.projectId === projectId.value,
      isRenewalDue,
      renew: revalidateWorkspace,
      onPending: (pending) => {
        if (operationCoordinator === coordinator) {
          renewing.value = pending;
          if (pending) cancelRenewalTimer();
        }
      },
      drainTimeoutMs: 15_000,
      schedule: scheduler.schedule,
      cancel: scheduler.cancel
    });
    return coordinator;
  }

  async function renewWorkspace(): Promise<boolean> {
    return (await operationCoordinator.renew()).ok;
  }

  async function recoverWorkspaceSession(
    error: unknown,
    fallbackMessage?: string
  ): Promise<boolean> {
    if (!isWorkspaceSessionInvalid(error)) return false;
    if (requiresCollaborationLogin(error)) {
      clearAndExpireWorkspace(friendlyCollaborationError(error), true);
      return false;
    }
    if (isRecoverableWorkspaceExpiry(error)) {
      if (pageState.value === 'ready' && workspaceSession.value) {
        return renewWorkspace();
      }
      await loadWorkspace();
      return pageState.value === 'ready';
    }
    clearAndExpireWorkspace(
      fallbackMessage || friendlyCollaborationError(error),
      false
    );
    return false;
  }

  function withWorkspaceOperation<T>(operation: () => Promise<T>): Promise<T> {
    return operationCoordinator.run(operation);
  }

  function clearAndExpireWorkspace(
    message: string,
    needsLogin = false
  ): void {
    cancelRenewalTimer();
    abortRequests();
    operationCoordinator.invalidate();
    lifecycleStore.release(lifecycleGeneration);
    clearActiveProjectSession(storage);
    workspaceSession.value = null;
    context.value = null;
    requiresLogin.value = needsLogin;
    errorMessage.value = message;
    pageState.value = 'expired';
  }

  function abortRequests(): void {
    for (const request of requests) request.abort();
    requests.clear();
  }

  function cancelRenewalTimer(): void {
    if (renewalTimer !== undefined) scheduler.cancel(renewalTimer);
    renewalTimer = undefined;
  }

  function scheduleRenewal(): void {
    cancelRenewalTimer();
    if (disposed || pageState.value !== 'ready' || !workspaceSession.value) return;
    const delay = Date.parse(workspaceSession.value.expiresAt) - now() - 120_000;
    // A short/non-advancing grant must not create a zero-delay renewal loop.
    // Foreground checks and operation boundaries still request one safe renewal.
    if (!Number.isFinite(delay) || delay <= 0) return;
    renewalTimer = scheduler.schedule(() => {
      renewalTimer = undefined;
      if (delay > 2_147_483_647) scheduleRenewal();
      else void renewWorkspace();
    }, Math.min(delay, 2_147_483_647));
  }

  function scheduleTransientRetry(current: CollaborationProjectSession): void {
    cancelRenewalTimer();
    if (disposed || pageState.value !== 'ready') return;
    const normalDelay = Date.parse(current.expiresAt) - now() - 120_000;
    if (Number.isFinite(normalDelay) && normalDelay > 0) {
      scheduleRenewal();
      return;
    }
    if (transientRetryAttempts >= TRANSIENT_RETRY_DELAYS_MS.length) return;
    const retryDelay = TRANSIENT_RETRY_DELAYS_MS[transientRetryAttempts]!;
    transientRetryAttempts += 1;
    renewalTimer = scheduler.schedule(() => {
      renewalTimer = undefined;
      void renewWorkspace();
    }, retryDelay);
  }

  function boundedRequest<T>(operation: (signal: AbortSignal) => Promise<T>): Promise<T> {
    return new Promise<T>((resolve, reject) => {
      const request = new AbortController();
      requests.add(request);
      let settled = false;
      let deadline: unknown;
      const finish = (callback: () => void) => {
        if (settled) return;
        settled = true;
        if (deadline !== undefined) scheduler.cancel(deadline);
        requests.delete(request);
        request.signal.removeEventListener('abort', abort);
        callback();
      };
      const abort = () => finish(() => reject(request.signal.reason
        ?? new DOMException('Project request aborted', 'AbortError')));
      request.signal.addEventListener('abort', abort, { once: true });
      deadline = scheduler.schedule(() => {
        request.abort(new ApiError('COLLAB_WORKSPACE_RENEWAL_TIMEOUT',
          '项目访问凭据更新超时，已保留当前文件，请重新检查后继续。'));
      }, 20_000);
      try {
        Promise.resolve(operation(request.signal)).then(
          (value) => finish(() => resolve(value)),
          (error) => finish(() => reject(error))
        );
      } catch (error) {
        finish(() => reject(error));
      }
    });
  }

  return {
    projectId,
    validProjectId,
    pageState,
    workspaceSession,
    context,
    errorMessage,
    requiresLogin,
    loginLocation,
    loadWorkspace,
    renewWorkspace,
    recoverWorkspaceSession,
    renewing,
    renewalError,
    withWorkspaceOperation
  };
}

const TRANSIENT_RETRY_DELAYS_MS = [5_000, 15_000, 30_000];

const defaultRenewalScheduler: WorkspaceRenewalScheduler = {
  schedule(callback, delay) {
    const handle = globalThis.setTimeout(callback, delay);
    if (typeof window === 'undefined') (handle as unknown as { unref?: () => void }).unref?.();
    return handle;
  },
  cancel(handle) { globalThis.clearTimeout(handle as ReturnType<typeof setTimeout>); }
};

function browserResumeEvents(): WorkspaceResumeEvents | null {
  return typeof window === 'undefined' || typeof document === 'undefined'
    ? null : { page: window, document };
}

function publicSessionFromContext(
  context: CollaborationProjectContext,
  cached: CollaborationProjectSession | null,
  now = Date.now()
): CollaborationProjectSession | null {
  if (
    !Number.isSafeInteger(context.projectId)
    || context.projectId <= 0
    || typeof context.projectName !== 'string'
    || context.projectName.trim() === ''
    || typeof context.roleCode !== 'string'
    || context.roleCode.trim() === ''
    || typeof context.roleName !== 'string'
    || context.roleName.trim() === ''
    || typeof context.expiresAt !== 'string'
    || !Number.isFinite(Date.parse(context.expiresAt))
    || Date.parse(context.expiresAt) <= now
  ) {
    return null;
  }
  return {
    projectId: context.projectId,
    projectName: context.projectName,
    roleCode: context.roleCode,
    roleName: context.roleName,
    targetPath: cached?.targetPath ?? `/p/${context.projectId}/overview`,
    expiresAt: context.expiresAt
  };
}

function parseProjectId(source: ProjectIdSource): number {
  const value = Array.isArray(source) ? source[0] : source;
  return Number(value);
}

function sameAuthorizationScope(
  previous: CollaborationProjectContext,
  next: CollaborationProjectContext
): boolean {
  const permissions = (value: CollaborationProjectContext): string | null => {
    if (!Array.isArray(value.permissions)
      || value.permissions.some((permission) => typeof permission !== 'string' || !permission)) return null;
    return JSON.stringify([...new Set(value.permissions)].sort());
  };
  const previousPermissions = permissions(previous);
  return previous.projectId === next.projectId
    && previous.roleCode === next.roleCode
    && previousPermissions !== null
    && previousPermissions === permissions(next)
    && (previous.archived ?? false) === (next.archived ?? false)
    && (previous.readOnly ?? false) === (next.readOnly ?? false);
}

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
  const renewing = ref(false);
  const renewalError = ref<string | null>(null);
  let loadRequestId = 0;
  let lifecycleGeneration = 0;
  let disposed = false;
  let renewalTimer: unknown;
  let boundAuthEpoch = getCollaborationAuthEpoch();
  let operationCoordinator = createOperationCoordinator();
  const requests = new Set<AbortController>();
  const stopAuthEpoch = subscribeCollaborationAuthEpoch(() => {
    loadRequestId += 1;
    clearAndExpireWorkspace('登录状态已变化，已停止原操作，请重新进入项目。');
  });
  const resume = () => {
    if (resumeEvents?.document.visibilityState !== 'visible') return;
    if (pageState.value === 'ready'
      && Date.parse(workspaceSession.value?.expiresAt ?? '') <= now() + 120_000) {
      void renewWorkspace();
    }
  };
  resumeEvents?.document.addEventListener('visibilitychange', resume);
  resumeEvents?.page.addEventListener('pageshow', resume);

  watch(projectId, () => {
    void loadWorkspace();
  }, { immediate: true });
  onScopeDispose(() => {
    disposed = true;
    cancelRenewalTimer();
    resumeEvents?.document.removeEventListener('visibilitychange', resume);
    resumeEvents?.page.removeEventListener('pageshow', resume);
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
        if (!(error instanceof ApiError)
          || !['COLLAB_SESSION_EXPIRED', 'COLLABORATION_SESSION_INVALID'].includes(error.code)) throw error;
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
        clearAndExpireWorkspace(errorMessage.value);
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
      scheduleRenewal();
      return { ok: true };
    } catch (cause) {
      if (!isCurrentRequest(requestId, current.projectId)) return { ok: false, code: 'SCOPE_CHANGED' };
      renewalError.value = friendlyCollaborationError(cause);
      if (isWorkspaceSessionInvalid(cause)
        || (cause instanceof ApiError && (cause.status === 401 || cause.status === 403))) {
        clearAndExpireWorkspace(renewalError.value);
        return { ok: false, code: 'AUTHORIZATION_INVALID', cause };
      }
      return { ok: false, code: cause instanceof ApiError && cause.code === 'COLLAB_WORKSPACE_RENEWAL_INVALID'
        ? 'RENEWAL_INVALID'
        : cause instanceof ApiError && cause.code === 'COLLAB_WORKSPACE_RENEWAL_TIMEOUT'
          ? 'TIMEOUT' : 'REQUEST_FAILED', cause };
    }
  }

  function createOperationCoordinator(): ProjectWorkspaceRenewalCoordinator {
    const coordinator = new ProjectWorkspaceRenewalCoordinator({
      isCurrent: () => !disposed && boundAuthEpoch === getCollaborationAuthEpoch()
        && pageState.value === 'ready' && !!workspaceSession.value
        && workspaceSession.value.projectId === projectId.value,
      isRenewalDue: () => Date.parse(workspaceSession.value?.expiresAt ?? '') <= now() + 120_000,
      renew: revalidateWorkspace,
      onPending: (pending) => {
        if (operationCoordinator === coordinator) {
          renewing.value = pending;
          if (pending) cancelRenewalTimer();
        }
      }
    });
    return coordinator;
  }

  async function renewWorkspace(): Promise<boolean> {
    return (await operationCoordinator.renew()).ok;
  }

  function withWorkspaceOperation<T>(operation: () => Promise<T>): Promise<T> {
    return operationCoordinator.run(operation);
  }

  function clearAndExpireWorkspace(
    message: string
  ): void {
    cancelRenewalTimer();
    abortRequests();
    operationCoordinator.invalidate();
    lifecycleStore.release(lifecycleGeneration);
    clearActiveProjectSession(storage);
    workspaceSession.value = null;
    context.value = null;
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
    loadWorkspace,
    renewWorkspace,
    renewing,
    renewalError,
    withWorkspaceOperation
  };
}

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

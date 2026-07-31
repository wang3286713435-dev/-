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
import { fetchCollaborationProjectContext } from '@/api/projects';
import {
  clearActiveProjectSession,
  isWorkspaceSessionInvalid,
  readProjectSession,
  saveProjectSession
} from '@/lib/session';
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
    projectId: number
  ) => Promise<CollaborationProjectContext>;
  lifecycleStore?: ReturnType<typeof createProjectWorkspaceLifecycleStore>;
};

export function useProjectWorkspace(options: UseProjectWorkspaceOptions = {}) {
  const route = options.projectId === undefined ? useRoute() : null;
  const projectSource = options.projectId
    ?? computed(() => route?.params.projectId as ProjectIdSource);
  const storage = options.storage ?? window.sessionStorage;
  const fetchContext = options.fetchContext ?? fetchCollaborationProjectContext;
  const lifecycleStore = options.lifecycleStore ?? projectWorkspaceLifecycleStore;

  const projectId = computed(() => parseProjectId(toValue(projectSource)));
  const validProjectId = computed(
    () => Number.isSafeInteger(projectId.value) && projectId.value > 0
  );
  const pageState = ref<ProjectWorkspacePageState>('loading');
  const workspaceSession = ref<CollaborationProjectSession | null>(null);
  const context = ref<CollaborationProjectContext | null>(null);
  const errorMessage = ref('');
  let loadRequestId = 0;
  let lifecycleGeneration = 0;

  watch(projectId, () => {
    void loadWorkspace();
  }, { immediate: true });
  onScopeDispose(() => {
    loadRequestId += 1;
    lifecycleStore.release(lifecycleGeneration);
  });

  async function loadWorkspace(): Promise<void> {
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
    const cachedSession = readProjectSession(storage, requestedProjectId);
    workspaceSession.value = cachedSession;
    try {
      const nextContext = await fetchContext(requestedProjectId);
      if (!isCurrentRequest(requestId, requestedProjectId)) return;
      if (nextContext.projectId !== requestedProjectId) {
        clearAndExpireWorkspace(
          '服务返回的项目与当前工作区不一致，请从项目大厅重新进入。'
        );
        return;
      }
      const publicSession = publicSessionFromContext(nextContext, cachedSession);
      if (!publicSession) {
        clearAndExpireWorkspace('服务返回的项目会话信息不完整，请重新进入项目。');
        return;
      }
      saveProjectSession(storage, publicSession);
      workspaceSession.value = publicSession;
      context.value = nextContext;
      lifecycleStore.publish(lifecycleGeneration, publicSession, nextContext);
      pageState.value = 'ready';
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
    return requestId === loadRequestId && projectId.value === requestedProjectId;
  }

  function clearAndExpireWorkspace(
    message: string
  ): void {
    clearActiveProjectSession(storage);
    workspaceSession.value = null;
    context.value = null;
    errorMessage.value = message;
    pageState.value = 'expired';
  }

  return {
    projectId,
    validProjectId,
    pageState,
    workspaceSession,
    context,
    errorMessage,
    loadWorkspace
  };
}

function publicSessionFromContext(
  context: CollaborationProjectContext,
  cached: CollaborationProjectSession | null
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

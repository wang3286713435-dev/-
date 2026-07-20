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
  activeProjectSessionWasReplaced,
  clearActiveProjectSession,
  isWorkspaceSessionInvalid,
  readProjectSession
} from '@/lib/session';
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
    session: CollaborationProjectSession
  ) => Promise<CollaborationProjectContext>;
};

export function useProjectWorkspace(options: UseProjectWorkspaceOptions = {}) {
  const route = options.projectId === undefined ? useRoute() : null;
  const projectSource = options.projectId
    ?? computed(() => route?.params.projectId as ProjectIdSource);
  const storage = options.storage ?? window.sessionStorage;
  const fetchContext = options.fetchContext ?? fetchCollaborationProjectContext;

  const projectId = computed(() => parseProjectId(toValue(projectSource)));
  const validProjectId = computed(
    () => Number.isSafeInteger(projectId.value) && projectId.value > 0
  );
  const pageState = ref<ProjectWorkspacePageState>('loading');
  const workspaceSession = ref<CollaborationProjectSession | null>(null);
  const context = ref<CollaborationProjectContext | null>(null);
  const errorMessage = ref('');
  let loadRequestId = 0;

  watch(projectId, () => {
    void loadWorkspace();
  }, { immediate: true });
  onScopeDispose(() => {
    loadRequestId += 1;
  });

  async function loadWorkspace(): Promise<void> {
    const requestedProjectId = projectId.value;
    const requestId = ++loadRequestId;
    workspaceSession.value = null;
    context.value = null;
    errorMessage.value = '';
    if (!Number.isSafeInteger(requestedProjectId) || requestedProjectId <= 0) {
      pageState.value = 'invalid';
      return;
    }

    pageState.value = 'loading';
    const session = readProjectSession(storage, requestedProjectId);
    if (!session) {
      pageState.value = 'expired';
      errorMessage.value = '当前标签页没有可用的项目会话，请从项目大厅重新进入。';
      return;
    }

    workspaceSession.value = session;
    try {
      const nextContext = await fetchContext(session);
      if (!isCurrentRequest(requestId, requestedProjectId)) return;
      if (reloadIfSessionWasReplaced(session)) return;
      if (nextContext.projectId !== requestedProjectId) {
        clearAndExpireWorkspace(
          '服务返回的项目与当前工作区不一致，请从项目大厅重新进入。',
          session
        );
        return;
      }
      context.value = nextContext;
      pageState.value = 'ready';
    } catch (error) {
      if (!isCurrentRequest(requestId, requestedProjectId)) return;
      if (reloadIfSessionWasReplaced(session)) return;
      errorMessage.value = friendlyCollaborationError(error);
      if (isWorkspaceSessionInvalid(error)) {
        clearAndExpireWorkspace(errorMessage.value, session);
        return;
      }
      pageState.value = 'error';
    }
  }

  function isCurrentRequest(requestId: number, requestedProjectId: number): boolean {
    return requestId === loadRequestId && projectId.value === requestedProjectId;
  }

  function clearAndExpireWorkspace(
    message: string,
    rejectedSession: CollaborationProjectSession
  ): void {
    if (reloadIfSessionWasReplaced(rejectedSession)) return;
    clearActiveProjectSession(storage);
    workspaceSession.value = null;
    context.value = null;
    errorMessage.value = message;
    pageState.value = 'expired';
  }

  function reloadIfSessionWasReplaced(
    requestSession: CollaborationProjectSession
  ): boolean {
    if (!activeProjectSessionWasReplaced(storage, requestSession)) return false;
    void loadWorkspace();
    return true;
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

function parseProjectId(source: ProjectIdSource): number {
  const value = Array.isArray(source) ? source[0] : source;
  return Number(value);
}

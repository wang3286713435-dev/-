import { shallowReactive, shallowReadonly } from 'vue';
import type { ReadyModelPage, ReadyModelSummary } from '@zhuoyu/platform-contracts';
import { createProjectOverlayBootstrap, type ProjectOverlayBootstrap, type ProjectOverlaySelection } from '@/api/project-overlay-bootstrap';
import { readProjectReadyModels } from '@/api/project-ready-models';
import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

type Workspace = Pick<ActiveCollaborationWorkspace, 'projectId'>;
type PickerPage = Readonly<Omit<ReadyModelPage, 'items'>> & { readonly items: readonly ReadyModelSummary[] };

export interface ProjectOverlayPickerState {
  projectId: number | null;
  items: readonly ReadyModelSummary[];
  selected: readonly ReadyModelSummary[];
  reference: ReadyModelSummary | null;
  nextCursor: string | null;
  loading: boolean;
  preparing: boolean;
  error: string | null;
}

interface PickerDependencies {
  read?: (workspace: Workspace, query: { cursor: string | null; pageSize: number }, signal: AbortSignal) => Promise<PickerPage>;
  createBootstrap?: (workspace: Workspace, selection: ProjectOverlaySelection, options: { signal: AbortSignal }) => Promise<ProjectOverlayBootstrap>;
}

const EMPTY: readonly ReadyModelSummary[] = Object.freeze([]);

const samePin = (first: ReadyModelSummary, second: ReadyModelSummary) => first.modelId === second.modelId
  && first.revisionId === second.revisionId && first.artifactSetDigest === second.artifactSetDigest;

export function createProjectOverlayPickerController({
  read = (workspace, query, signal) => readProjectReadyModels(workspace, query, undefined, signal),
  createBootstrap = createProjectOverlayBootstrap,
}: PickerDependencies = {}) {
  const state = shallowReactive<ProjectOverlayPickerState>({
    projectId: null, items: EMPTY, selected: EMPTY,
    get reference(): ReadyModelSummary | null { return this.selected[0] ?? null; },
    nextCursor: null, loading: false, preparing: false, error: null,
  });
  let currentWorkspace: Workspace | null = null;
  let listRequest: AbortController | null = null;
  let prepareRequest: AbortController | null = null;
  const seenCursors = new Set<string>();

  const cancelPrepare = () => {
    const request = prepareRequest;
    prepareRequest = null;
    request?.abort();
    state.preparing = false;
  };

  const requireRefresh = (message = '已就绪模型有变化，请刷新列表') => {
    state.items = EMPTY;
    state.selected = EMPTY;
    state.nextCursor = null;
    state.error = message;
  };

  const dispose = () => {
    currentWorkspace = null;
    listRequest?.abort();
    listRequest = null;
    seenCursors.clear();
    cancelPrepare();
    Object.assign(state, { projectId: null, items: EMPTY, selected: EMPTY, nextCursor: null,
      loading: false, preparing: false, error: null });
  };
  const readPage = async (scope: Workspace, cursor: string | null) => {
    const request = new AbortController();
    listRequest = request;
    const isCurrent = () => currentWorkspace === scope && listRequest === request && !request.signal.aborted;
    state.loading = true;
    state.error = null;
    try {
      const loaded = await read(scope, { cursor, pageSize: 50 }, request.signal);
      if (!isCurrent()) return;
      if (loaded.projectId !== String(scope.projectId)) {
        requireRefresh('项目会话已变化，请刷新列表');
        return;
      }
      const nextCursor = loaded.nextCursor;
      if (nextCursor !== null && seenCursors.has(nextCursor)) {
        requireRefresh();
        return;
      }
      const distinct = new Map(state.items.map(item => [item.modelId, item]));
      for (const item of loaded.items) {
        const previous = distinct.get(item.modelId);
        if (previous && !samePin(previous, item)) {
          requireRefresh();
          return;
        }
        if (!previous) distinct.set(item.modelId, Object.freeze({ ...item }));
      }
      if (nextCursor !== null && distinct.size === state.items.length) {
        requireRefresh();
        return;
      }
      state.items = Object.freeze([...distinct.values()]);
      if (nextCursor !== null) seenCursors.add(nextCursor);
      state.nextCursor = nextCursor;
    } catch {
      if (isCurrent()) state.error = '无法读取项目的已就绪模型，请重试';
    } finally {
      if (isCurrent()) {
        listRequest = null;
        state.loading = false;
      }
    }
  };

  return {
    state: shallowReadonly(state),
    async open(workspace: Workspace): Promise<void> {
      dispose();
      if (!Number.isSafeInteger(workspace.projectId) || workspace.projectId < 1) {
        state.error = '项目会话已变化，请重新打开';
        return;
      }
      currentWorkspace = Object.freeze({ projectId: workspace.projectId });
      state.projectId = currentWorkspace.projectId;
      await readPage(currentWorkspace, null);
    },
    async loadMore(): Promise<void> {
      if (currentWorkspace && state.nextCursor !== null && !state.loading && !state.preparing) {
        await readPage(currentWorkspace, state.nextCursor);
      }
    },
    toggle(requested: ReadyModelSummary): void {
      if (!currentWorkspace || state.loading) return;
      const item = state.items.find(candidate => samePin(candidate, requested));
      if (!item) return;
      const exists = state.selected.some(candidate => samePin(candidate, item));
      if (!exists && state.selected.length >= 12) return;
      cancelPrepare();
      state.error = null;
      state.selected = Object.freeze(exists ? state.selected.filter(candidate => !samePin(candidate, item))
        : [...state.selected, item]);
    },
    async prepare(): Promise<ProjectOverlayBootstrap | null> {
      const scope = currentWorkspace;
      const members = state.selected;
      const reference = members[0];
      if (!scope || !reference || members.length < 2 || state.loading || state.preparing) return null;
      const request = new AbortController();
      prepareRequest = request;
      const isCurrent = () => currentWorkspace === scope && prepareRequest === request && !request.signal.aborted;
      state.preparing = true;
      state.error = null;
      try {
        if (!isCurrent()) return null;
        const payload = await createBootstrap(scope, { members, reference }, { signal: request.signal });
        if (!isCurrent()) return null;
        if (payload.projectId !== String(scope.projectId)) {
          requireRefresh('项目会话已变化，请刷新列表');
          return null;
        }
        return payload;
      } catch (error) {
        if (!isCurrent()) return null;
        const code = error instanceof ApiError ? error.code : null;
        if (code === 'OVERLAY_SOURCE_CHANGED') requireRefresh();
        else if (code === 'OVERLAY_SOURCE_NOT_AUTHORIZED') requireRefresh('模型会话已失效或权限已变更，请刷新列表');
        else if (code === 'OVERLAY_FRAGMENT_BUDGET_EXCEEDED') state.error = '所选模型的体积超过叠图上限，请减少选择';
        else state.error = '无法准备叠图预览，请重试';
        return null;
      } finally {
        if (isCurrent()) {
          prepareRequest = null;
          state.preparing = false;
        }
      }
    },
    dispose,
  };
}

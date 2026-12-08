import type {
  AutomationPolicyView,
  ModelPreviewAction,
  ProjectBimLwDashboard,
  ProjectBimLwItem,
  ProjectBimLwQueueSummary,
  ProjectBimLwSummary,
  WorkerNodeView
} from '@zhuoyu/platform-contracts';
import type { ProjectMacExecutionCapability } from './project-mac-execution-capability';

export type BimLwProjectItemState = ProjectBimLwItem['state'];
export type BimLwProjectAllowedAction = ModelPreviewAction;
export type BimLwProjectSummaryView = ProjectBimLwSummary;
export type BimLwProjectItemView = ProjectBimLwItem;

export interface BimLwProjectDashboardPage extends Omit<
  ProjectBimLwDashboard,
  'items' | 'nextCursor' | 'executionCapability'
> {
  items: readonly ProjectBimLwItem[];
  nextCursor: string | null;
  executionCapability?: ProjectMacExecutionCapability | null;
}

export interface BimLwProjectDashboardReadPort {
  read(input: {
    projectId: number;
    cursor: string | null;
    pageSize: number;
  }): Promise<BimLwProjectDashboardPage>;
}

export interface BimLwProjectDashboardState {
  projectId: number | null;
  loading: boolean;
  loadingMore: boolean;
  refreshing: boolean;
  summary: BimLwProjectSummaryView | null;
  automation: AutomationPolicyView | null;
  queue: ProjectBimLwQueueSummary | null;
  executionCapability: ProjectMacExecutionCapability | null;
  workers: WorkerNodeView[];
  items: BimLwProjectItemView[];
  nextCursor: string | null;
  hasMore: boolean;
}

export interface BimLwProjectDashboardController {
  readonly state: BimLwProjectDashboardState;
  openProject(projectId: number): Promise<boolean>;
  loadMore(): Promise<boolean>;
  refresh(): Promise<boolean>;
  dispose(): void;
}

export function createBimLwProjectDashboardController(
  port: BimLwProjectDashboardReadPort,
  pageSize = 50
): BimLwProjectDashboardController {
  let generation = 0;
  let capabilityRequest = 0;
  let capabilityApplied = 0;
  const state: BimLwProjectDashboardState = {
    projectId: null,
    loading: false,
    loadingMore: false,
    refreshing: false,
    summary: null,
    automation: null,
    queue: null,
    executionCapability: null,
    workers: [],
    items: [],
    nextCursor: null,
    hasMore: false
  };

  function applyExecutionCapability(page: BimLwProjectDashboardPage, request: number): void {
    // Refresh and pagination can overlap. An older page must not reintroduce
    // a capability that the newest validated snapshot has cleared.
    if (request < capabilityApplied) return;
    capabilityApplied = request;
    state.executionCapability = page.executionCapability ? { ...page.executionCapability } : null;
  }

  return {
    state,
    async openProject(projectId: number): Promise<boolean> {
      const requestGeneration = ++generation;
      const requestCapability = ++capabilityRequest;
      state.projectId = projectId;
      state.loading = true;
      state.loadingMore = false;
      state.refreshing = false;
      state.summary = null;
      state.automation = null;
      state.queue = null;
      state.executionCapability = null;
      state.workers = [];
      state.items = [];
      state.nextCursor = null;
      state.hasMore = false;
      try {
        const page = await port.read({ projectId, cursor: null, pageSize });
        if (requestGeneration !== generation || state.projectId !== projectId) {
          return false;
        }
        requireMatchingProject(page, projectId);
        state.summary = page.summary;
        applyControlPlane(state, page);
        applyExecutionCapability(page, requestCapability);
        state.items = [...page.items];
        state.nextCursor = page.nextCursor;
        state.hasMore = page.hasMore;
        return true;
      } finally {
        if (requestGeneration === generation && state.projectId === projectId) {
          state.loading = false;
        }
      }
    },
    async loadMore(): Promise<boolean> {
      const projectId = state.projectId;
      const cursor = state.nextCursor;
      if (
        projectId === null
        || cursor === null
        || !state.hasMore
        || state.loading
        || state.loadingMore
      ) {
        return false;
      }
      const requestGeneration = generation;
      const requestCapability = ++capabilityRequest;
      state.loadingMore = true;
      try {
        const page = await port.read({ projectId, cursor, pageSize });
        if (requestGeneration !== generation || state.projectId !== projectId) {
          return false;
        }
        requireMatchingProject(page, projectId);
        state.summary = page.summary;
        applyControlPlane(state, page);
        applyExecutionCapability(page, requestCapability);
        state.items = mergeItems(state.items, page.items);
        state.nextCursor = page.nextCursor;
        state.hasMore = page.hasMore;
        return true;
      } finally {
        if (requestGeneration === generation && state.projectId === projectId) {
          state.loadingMore = false;
        }
      }
    },
    async refresh(): Promise<boolean> {
      const projectId = state.projectId;
      if (projectId === null || state.loading || state.refreshing) return false;
      const requestGeneration = generation;
      const requestCapability = ++capabilityRequest;
      state.refreshing = true;
      try {
        const page = await port.read({ projectId, cursor: null, pageSize });
        if (requestGeneration !== generation || state.projectId !== projectId) {
          return false;
        }
        requireMatchingProject(page, projectId);
        state.summary = page.summary;
        applyControlPlane(state, page);
        applyExecutionCapability(page, requestCapability);
        state.items = [...page.items];
        state.nextCursor = page.nextCursor;
        state.hasMore = page.hasMore;
        return true;
      } finally {
        if (requestGeneration === generation && state.projectId === projectId) {
          state.refreshing = false;
        }
      }
    },
    dispose(): void {
      generation += 1;
      state.projectId = null;
      state.loading = false;
      state.loadingMore = false;
      state.refreshing = false;
      state.summary = null;
      state.automation = null;
      state.queue = null;
      state.executionCapability = null;
      state.workers = [];
      state.items = [];
      state.nextCursor = null;
      state.hasMore = false;
    }
  };
}

function applyControlPlane(
  state: BimLwProjectDashboardState,
  page: BimLwProjectDashboardPage
): void {
  state.automation = { ...page.automation };
  state.queue = { ...page.queue };
  state.workers = page.workers.map((worker) => ({
    ...worker,
    sourceFormats: [...worker.sourceFormats]
  }));
}

function mergeItems(
  current: readonly BimLwProjectItemView[],
  incoming: readonly BimLwProjectItemView[]
): BimLwProjectItemView[] {
  const byFile = new Map(current.map((item) => [item.fileId, item]));
  incoming.forEach((item) => byFile.set(item.fileId, item));
  return [...byFile.values()];
}

function requireMatchingProject(
  page: BimLwProjectDashboardPage,
  projectId: number
): void {
  if (page.projectId !== String(projectId)) {
    throw new Error('轻量化面板响应不属于当前项目');
  }
  if (page.hasMore !== (page.nextCursor !== null)) {
    throw new Error('轻量化面板分页响应无效');
  }
}

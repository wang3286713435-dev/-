import type {
  ModelPreviewAction,
  ProjectBimLwDashboard,
  ProjectBimLwItem,
  ProjectBimLwSummary
} from '@zhuoyu/platform-contracts';

export type BimLwProjectItemState = ProjectBimLwItem['state'];
export type BimLwProjectAllowedAction = ModelPreviewAction;
export type BimLwProjectSummaryView = ProjectBimLwSummary;
export type BimLwProjectItemView = ProjectBimLwItem;

export interface BimLwProjectDashboardPage extends Omit<
  ProjectBimLwDashboard,
  'items' | 'nextCursor'
> {
  items: readonly ProjectBimLwItem[];
  nextCursor: string | null;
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
  const state: BimLwProjectDashboardState = {
    projectId: null,
    loading: false,
    loadingMore: false,
    refreshing: false,
    summary: null,
    items: [],
    nextCursor: null,
    hasMore: false
  };

  return {
    state,
    async openProject(projectId: number): Promise<boolean> {
      const requestGeneration = ++generation;
      state.projectId = projectId;
      state.loading = true;
      state.loadingMore = false;
      state.refreshing = false;
      state.summary = null;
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
      state.loadingMore = true;
      try {
        const page = await port.read({ projectId, cursor, pageSize });
        if (requestGeneration !== generation || state.projectId !== projectId) {
          return false;
        }
        requireMatchingProject(page, projectId);
        state.summary = page.summary;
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
      state.refreshing = true;
      try {
        const page = await port.read({ projectId, cursor: null, pageSize });
        if (requestGeneration !== generation || state.projectId !== projectId) {
          return false;
        }
        requireMatchingProject(page, projectId);
        state.summary = page.summary;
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
      state.items = [];
      state.nextCursor = null;
      state.hasMore = false;
    }
  };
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

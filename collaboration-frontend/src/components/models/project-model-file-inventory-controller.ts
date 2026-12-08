import type { ModelFileInventoryItem, ModelFileInventorySummary } from '@zhuoyu/platform-contracts';
import type { ModelFileInventoryQuery, ValidModelFileInventoryPage } from '@/api/project-model-file-inventory';

export interface ProjectModelFileInventoryReadPort { read(input: ModelFileInventoryQuery): Promise<ValidModelFileInventoryPage> }

function canReadModelSource(item: ModelFileInventoryItem): boolean {
  const access = item.file.access;
  if (access.contentSafety?.scanState === 'REJECTED') return false;
  if (access.availabilityReason === 'AVAILABLE') return true;
  // A raw IFC has no ordinary file preview. Its lightened version has its own access grant.
  return access.availabilityReason === 'UNSUPPORTED_PREVIEW'
    && access.lifecycleState === 'ACTIVE' && access.storageState === 'OBJECT_STORED'
    && item.sourceFormat === 'IFC' && item.conversion?.sourceFormat === 'IFC'
    && Boolean(access.identity.revisionId) && item.conversion.sourceRevisionId === access.identity.revisionId;
}

export function canPreviewInventoryModel(item: ModelFileInventoryItem, projectId: number | null): boolean {
  return projectId !== null && item.file.access.projectId === String(projectId)
    && item.file.access.resourceType === 'FILE' && !!item.file.access.identity.fileId
    && canReadModelSource(item) && item.file.access.allowedActions.includes('VIEW')
    && item.state === 'READY' && item.conversion?.state === 'READY'
    && item.conversion.fileId === item.file.access.identity.fileId
    && item.conversion.allowedActions.includes('VIEW_MODEL');
}
export type InventoryModelPreviewAction = { intent: 'OPEN'; label: '打开预览' } | { intent: 'REQUEST'; label: '轻量化并预览' };
export function getInventoryModelPreviewAction(item: ModelFileInventoryItem, projectId: number | null): InventoryModelPreviewAction | null {
  const conversion = item.conversion;
  const access = item.file.access;
  if (!conversion || conversion.sourceFormat !== item.sourceFormat
    || (conversion.sourceRevisionId != null && access.identity.revisionId != null
      && conversion.sourceRevisionId !== access.identity.revisionId)) return null;
  if (canPreviewInventoryModel(item, projectId)) return { intent: 'OPEN', label: '打开预览' };
  if (projectId === null || access.projectId !== String(projectId) || access.resourceType !== 'FILE'
    || !access.identity.fileId || !canReadModelSource(item) || !access.allowedActions.includes('VIEW')
    || conversion.fileId !== access.identity.fileId || conversion.sourceFormat !== 'IFC'
    || !access.identity.revisionId || conversion.sourceRevisionId !== access.identity.revisionId
    || item.sourceFormat !== 'IFC' || !item.conversionSupported
    || item.state !== 'NOT_LIGHTWEIGHTED' || conversion.state !== 'NOT_LIGHTWEIGHTED'
    || !conversion.allowedActions.includes('SUBMIT_LIGHTWEIGHT')) return null;
  return { intent: 'REQUEST', label: '轻量化并预览' };
}
export interface ProjectModelFileInventoryState {
  projectId: number | null;
  status: 'idle' | 'loading' | 'ready' | 'error';
  refreshing: boolean; loadingMore: boolean;
  query: string; format: string; formats: string[];
  summary: ModelFileInventorySummary | null;
  items: ModelFileInventoryItem[];
  nextCursor: string | null; hasMore: boolean;
  error: unknown | null;
}

function emptyState(): ProjectModelFileInventoryState {
  return { projectId: null, status: 'idle', refreshing: false, loadingMore: false, query: '', format: '', formats: [],
    summary: null, items: [], nextCursor: null, hasMore: false, error: null };
}
export function createProjectModelFileInventoryController(port: ProjectModelFileInventoryReadPort) {
  let generation = 0;
  let consumedCursors = new Set<string>();
  let state = emptyState();
  function apply(page: ValidModelFileInventoryPage): void {
    state = { ...state, status: 'ready', summary: page.summary, items: [...page.items], nextCursor: page.nextCursor,
      hasMore: page.hasMore, error: null, formats: [...new Set([...state.formats, ...Object.keys(page.summary.formats)])].sort() };
  }
  async function replace(projectId: number, query: string, format: string): Promise<boolean> {
    const version = ++generation;
    consumedCursors = new Set();
    state = { ...state, projectId, query, format, status: 'loading', summary: null, items: [], refreshing: false, loadingMore: false, nextCursor: null, hasMore: false, error: null };
    try {
      const page = await port.read({ projectId, cursor: null, limit: 50, query, format });
      if (version !== generation || state.projectId !== projectId) return false;
      apply(page); return true;
    } catch (error) {
      if (version !== generation || state.projectId !== projectId) return false;
      state = { ...state, status: 'error', error }; return false;
    }
  }
  return {
    get state(): ProjectModelFileInventoryState { return { ...state, items: [...state.items], formats: [...state.formats] }; },
    async openProject(projectId: number): Promise<boolean> {
      state = emptyState();
      return replace(projectId, '', '');
    },
    async setFilters(query: string, format: string): Promise<boolean> {
      if (state.projectId === null) return false;
      return replace(state.projectId, query.trim(), format.trim().toUpperCase());
    },
    async refresh(): Promise<boolean> {
      if (state.projectId === null || state.refreshing || state.status === 'loading') return false;
      const version = ++generation;
      const { projectId, query, format } = state;
      state = { ...state, refreshing: true, loadingMore: false, error: null };
      try {
        const page = await port.read({ projectId, cursor: null, limit: 50, query, format });
        if (version !== generation || state.projectId !== projectId) return false;
        consumedCursors = new Set();
        apply(page); state = { ...state, refreshing: false }; return true;
      } catch (error) {
        if (version !== generation || state.projectId !== projectId) return false;
        state = { ...state, refreshing: false, error }; return false;
      }
    },
    async loadMore(): Promise<boolean> {
      if (state.projectId === null || state.status !== 'ready' || state.loadingMore || state.refreshing || !state.hasMore || !state.nextCursor) return false;
      const version = generation;
      const { projectId, query, format, nextCursor: cursor } = state;
      state = { ...state, loadingMore: true, error: null };
      try {
        const page = await port.read({ projectId, cursor, limit: 50, query, format });
        if (version !== generation || state.projectId !== projectId) return false;
        const identities = new Set(state.items.map(item => item.file.access.identity.fileId));
        if (page.projectId !== String(projectId) || (page.nextCursor !== null && (page.nextCursor === cursor || consumedCursors.has(page.nextCursor)))
          || page.items.some(item => identities.has(item.file.access.identity.fileId))) throw new Error('模型清单分页响应无效，请重试');
        const items = [...state.items, ...page.items];
        consumedCursors.add(cursor);
        apply(page); state = { ...state, items, loadingMore: false }; return true;
      } catch (error) {
        if (version !== generation || state.projectId !== projectId) return false;
        state = { ...state, loadingMore: false, error }; return false;
      }
    },
    dispose(): void { generation += 1; consumedCursors.clear(); state = emptyState(); }
  };
}

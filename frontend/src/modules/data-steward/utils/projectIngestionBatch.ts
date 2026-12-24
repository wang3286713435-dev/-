import type { NasProjectCurrentRunBatch, NasProjectCurrentRunItem } from '../api/nasInitialization';
import type { ProjectIngestionSnapshot } from './projectIngestionProgress';
import { validateProjectFileIngestionSnapshot } from './projectFileIngestionStatus';

export interface ProjectIngestionBatchProject {
  projectId: number;
  projectName: string;
  assetSource?: string | null;
  fileCount?: number | null;
  totalSizeBytes?: number | null;
}
export interface ProjectIngestionBatchRow extends ProjectIngestionBatchProject {
  item: NasProjectCurrentRunItem | null;
  snapshot: ProjectIngestionSnapshot | null;
  stale: boolean;
  error: string;
}
export interface ProjectIngestionBatchState {
  rows: ProjectIngestionBatchRow[];
  page: number;
  pageCount: number;
  totalProjects: number;
  loading: boolean;
  error: string;
  permissionDenied: boolean;
}
export interface ProjectIngestionBatchPort {
  fetch(projectIds: number[], signal: AbortSignal): Promise<NasProjectCurrentRunBatch>;
  onChange?(state: ProjectIngestionBatchState): void;
  setTimer?(callback: () => void, delay: number): unknown;
  clearTimer?(handle: unknown): void;
}
type CachedItem = Pick<ProjectIngestionBatchRow, 'item' | 'snapshot' | 'stale' | 'error'>;
const PAGE_SIZE = 20;

export function createProjectIngestionBatch(port: ProjectIngestionBatchPort) {
  const state: ProjectIngestionBatchState = {
    rows: [], page: 1, pageCount: 1, totalProjects: 0,
    loading: false, error: '', permissionDenied: false
  };
  const cache = new Map<number, CachedItem>();
  let projects: ProjectIngestionBatchProject[] = [];
  let visible = false;
  let disposed = false;
  let inFlight: Promise<void> | null = null;
  let epoch = 0;
  let controller: AbortController | null = null;
  let timer: unknown = null;
  const setTimer = port.setTimer ?? ((callback: () => void, delay: number) => setTimeout(callback, delay));
  const clearTimer = port.clearTimer ?? ((handle: unknown) => clearTimeout(handle as ReturnType<typeof setTimeout>));

  function publish() {
    state.rows = projects.slice((state.page - 1) * PAGE_SIZE, state.page * PAGE_SIZE).map(project => ({
      ...project, ...(cache.get(project.projectId) ?? { item: null, snapshot: null, stale: false, error: state.error })
    }));
    port.onChange?.({ ...state, rows: [...state.rows] });
  }

  function refresh(): Promise<void> {
    if (disposed || !visible || state.permissionDenied || !state.rows.length) return Promise.resolve();
    if (inFlight) return inFlight;
    clearPoll();
    const ids = state.rows.map(row => row.projectId);
    const requestEpoch = epoch;
    const requestController = new AbortController();
    controller = requestController;
    state.loading = true; publish();
    const request = (async () => { try {
      const value = await port.fetch(ids, requestController.signal);
      if (requestEpoch !== epoch) return;
      const accepted = validateBatch(value, ids, cache);
      for (const entry of accepted) cache.set(entry.item!.projectId, entry);
      state.error = '';
    } catch (error) {
      if (requestEpoch !== epoch) return;
      if ([401, 403].includes(httpStatus(error))) {
        cache.clear(); state.permissionDenied = true;
        state.error = '当前账号无权查看项目接入进度，请重新登录或联系管理员';
        return;
      }
      state.error = '文件接入进度暂时无法更新';
      for (const id of ids) {
        const prior = cache.get(id);
        cache.set(id, { item: prior?.item ?? null, snapshot: prior?.snapshot ?? null,
          stale: Boolean(prior?.item), error: state.error });
      }
    } finally {
      if (requestEpoch === epoch) { state.loading = false; publish(); schedulePoll(); }
    }
    })();
    const tracked = request.finally(() => { if (inFlight === tracked) inFlight = null; });
    inFlight = tracked;
    return tracked;
  }

  async function setProjects(value: ProjectIngestionBatchProject[]) {
    if (disposed) return;
    if (value.length === projects.length && value.every((project, index) =>
      project.projectId === projects[index].projectId
      && project.projectName === projects[index].projectName
      && project.assetSource === projects[index].assetSource
      && project.fileCount === projects[index].fileCount
      && project.totalSizeBytes === projects[index].totalSizeBytes)) return;
    invalidate();
    const ids = new Set(value.map(project => project.projectId));
    if (ids.size !== value.length || value.some(project => !Number.isSafeInteger(project.projectId)
      || project.projectId <= 0 || typeof project.projectName !== 'string')) {
      projects = []; cache.clear(); state.totalProjects = 0; state.pageCount = 1; state.page = 1;
      state.error = '项目清单无效，请刷新后重试'; publish(); return;
    }
    for (const id of cache.keys()) if (!ids.has(id)) cache.delete(id);
    if (!state.permissionDenied) state.error = '';
    projects = value.map(project => ({ ...project }));
    state.totalProjects = projects.length;
    state.pageCount = Math.max(1, Math.ceil(projects.length / PAGE_SIZE));
    state.page = 1; publish();
    await refresh();
  }

  async function setPage(page: number) {
    if (disposed) return;
    if (!Number.isSafeInteger(page) || page < 1 || page > state.pageCount || page === state.page) return;
    invalidate();
    state.page = Math.max(1, Math.min(page, state.pageCount));
    publish(); await refresh();
  }

  async function setVisible(value: boolean) {
    if (disposed || value === visible) return;
    visible = value; invalidate(); publish(); if (visible) await refresh();
  }
  function invalidate() {
    epoch += 1; controller?.abort(); controller = null; inFlight = null; state.loading = false; clearPoll();
  }
  function clearPoll() { if (timer !== null) clearTimer(timer); timer = null; }
  function schedulePoll() {
    clearPoll();
    if (disposed || !visible || state.permissionDenied || !state.rows.length) return;
    const active = state.rows.some(row => ['QUEUED', 'RUNNING', 'PAUSING'].includes(row.item?.currentRun?.status ?? ''));
    timer = setTimer(() => { timer = null; void refresh(); }, active ? 5000 : 30000);
  }
  function dispose() { disposed = true; invalidate(); }
  return { state, setProjects, setPage, setVisible, refresh, dispose };
}

function validateBatch(value: NasProjectCurrentRunBatch, ids: number[], cache: Map<number, CachedItem>): CachedItem[] {
  if (!value || !Array.isArray(value.items) || value.items.length !== ids.length) throw new Error('项目集合不完整');
  const expected = new Set(ids);
  const handles = new Map<string, number>();
  const runHandles = new Map<string, number>();
  for (const [id, cached] of cache) {
    if (cached.item?.projectHandle) handles.set(cached.item.projectHandle, id);
    if (cached.item?.currentRun) runHandles.set(cached.item.currentRun.runHandle, id);
  }
  const accepted: CachedItem[] = [];
  for (const item of value.items) {
    if (!item || !expected.delete(item.projectId)) throw new Error('项目集合不一致');
    if (typeof item.canInitialize !== 'boolean'
      || item.projectHandle !== null && !validProjectHandle(item.projectHandle)
      || item.currentRun !== null && (!item.currentRun || typeof item.currentRun !== 'object')
      || item.currentRun && item.currentRun.projectHandle !== item.projectHandle) throw new Error('项目接入关联不一致');
    if (item.projectHandle !== null) {
      if (handles.has(item.projectHandle) && handles.get(item.projectHandle) !== item.projectId) throw new Error('项目接入关联重复');
      handles.set(item.projectHandle, item.projectId);
    }
    const prior = cache.get(item.projectId)?.item;
    if (prior?.projectHandle && item.projectHandle !== prior.projectHandle) throw new Error('项目接入关联已变化');
    const previousRun = prior?.currentRun;
    const currentRun = item.currentRun;
    if (currentRun) {
      if (runHandles.has(currentRun.runHandle) && runHandles.get(currentRun.runHandle) !== item.projectId) throw new Error('任务接入关联重复');
      runHandles.set(currentRun.runHandle, item.projectId);
    }
    if (previousRun && (!currentRun || currentRun.generation < previousRun.generation
      || currentRun.generation === previousRun.generation && currentRun.runHandle !== previousRun.runHandle
      || currentRun.runHandle === previousRun.runHandle
        && (currentRun.generation !== previousRun.generation || currentRun.rowVersion < previousRun.rowVersion))) {
      throw new Error('接入状态尚未更新');
    }
    accepted.push({ item: structuredClone(item), snapshot: item.currentRun ? validateProjectFileIngestionSnapshot(item.currentRun) : null,
      stale: false, error: '' });
  }
  return accepted;
}

function validProjectHandle(value: unknown): value is string {
  return typeof value === 'string'
    && /^nsp_[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(value)
    && value.slice(4) !== '00000000-0000-0000-0000-000000000000';
}

function httpStatus(error: unknown): number {
  if (!error || typeof error !== 'object') return 0;
  const value = error as { status?: unknown; response?: { status?: unknown } };
  return Number(value.status ?? value.response?.status ?? 0);
}

import { reactive } from 'vue';
import type { NasInitializationRun, NasProjectCurrentRun } from '../api/nasInitialization';
import { toProjectIngestionSnapshot } from './nasInitializationProgress';
import { buildProjectIngestionProgress, type ProjectIngestionSnapshot } from './projectIngestionProgress';

export interface ProjectFileIngestionStatusPort {
  fetch(projectId: number, signal: AbortSignal): Promise<NasProjectCurrentRun>;
}

function validCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function validHandle(value: unknown, prefix: 'nsp' | 'nsr'): value is string {
  return typeof value === 'string'
    && new RegExp(`^${prefix}_[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$`).test(value)
    && value.slice(4) !== '00000000-0000-0000-0000-000000000000';
}

export function validateProjectFileIngestionSnapshot(run: NasInitializationRun): ProjectIngestionSnapshot {
  const progress = run.progress;
  if (!progress || !validHandle(run.projectHandle, 'nsp') || !validHandle(run.runHandle, 'nsr')
    || !validCount(run.rowVersion) || !validCount(run.generation) || run.generation === 0
    || !Number.isFinite(Date.parse(run.updatedAt))
    || ![progress.observed, progress.eligible, progress.objectified, progress.verified, progress.excluded,
      progress.waiting, progress.problem, progress.observedBytes, progress.verifiedBytes].every(validCount)
    || progress.objectified > progress.eligible || progress.eligible > progress.observed || progress.verified > progress.objectified
    || progress.inventoryComplete !== undefined && typeof progress.inventoryComplete !== 'boolean'
    || [progress.totalFiles, progress.totalBytes, progress.transferredBytes]
      .some(value => value !== undefined && value !== null && !validCount(value))
    || progress.inventoryComplete === true && (!validCount(progress.totalFiles) || !validCount(progress.totalBytes))) {
    throw new Error('接入进度暂不一致，保留最近结果');
  }
  const snapshot = toProjectIngestionSnapshot(run);
  if (!buildProjectIngestionProgress(snapshot).valid) throw new Error('接入进度暂不一致，保留最近结果');
  return snapshot;
}

export function createProjectFileIngestionStatus(port: ProjectFileIngestionStatusPort) {
  const state = reactive<{
    projectId: number | null;
    projectHandle: string | null;
    currentRun: NasInitializationRun | null;
    snapshot: ProjectIngestionSnapshot | null;
    canInitialize: boolean;
    busy: boolean;
    loaded: boolean;
    stale: boolean;
    permissionDenied: boolean;
    error: string;
  }>({ projectId: null, projectHandle: null, currentRun: null, snapshot: null,
    canInitialize: false, busy: false, loaded: false, stale: false, permissionDenied: false, error: '' });
  let epoch = 0;
  let controller: AbortController | null = null;
  let inFlight: Promise<void> | null = null;
  let disposed = false;

  function refresh(options: { retryPermission?: boolean } = {}): Promise<void> {
    if (disposed || state.projectId === null || state.permissionDenied && !options.retryPermission) return Promise.resolve();
    if (inFlight) return inFlight;
    const projectId = state.projectId;
    const requestEpoch = epoch;
    const requestController = new AbortController();
    controller = requestController;
    state.busy = true;
    const request = (async () => { try {
      const value = await (async () => port.fetch(projectId, requestController.signal))();
      if (requestEpoch !== epoch) return;
      if (!value || typeof value.canInitialize !== 'boolean'
        || value.projectHandle !== null && !validHandle(value.projectHandle, 'nsp')
        || value.currentRun !== null && (!value.currentRun || typeof value.currentRun !== 'object')) {
        throw new Error('接入状态返回不完整，请稍后重试');
      }
      const snapshot = value.currentRun ? validateProjectFileIngestionSnapshot(value.currentRun) : null;
      if (value.currentRun && value.currentRun.projectHandle !== value.projectHandle
        || state.projectHandle && value.projectHandle !== state.projectHandle) {
        throw new Error('接入状态与当前项目不一致');
      }
      if (value.currentRun && state.currentRun?.runHandle === value.currentRun.runHandle
        && (value.currentRun.generation !== state.currentRun.generation
          || value.currentRun.rowVersion < state.currentRun.rowVersion)) {
        throw new Error('接入状态尚未更新，保留最近结果');
      }
      if (state.currentRun && (!value.currentRun || value.currentRun.generation < state.currentRun.generation
        || value.currentRun.generation === state.currentRun.generation && value.currentRun.runHandle !== state.currentRun.runHandle)) {
        throw new Error('接入任务已更新，保留最近结果');
      }
      state.projectHandle = value.projectHandle;
      state.currentRun = value.currentRun;
      state.snapshot = snapshot;
      state.canInitialize = value.canInitialize;
      state.loaded = true;
      state.permissionDenied = false;
      state.stale = false; state.error = '';
    } catch (error) {
      if (requestEpoch !== epoch) return;
      if (error && typeof error === 'object' && 'status' in error && [401, 403].includes(Number(error.status))) {
        state.projectHandle = null; state.currentRun = null; state.snapshot = null;
        state.canInitialize = false; state.loaded = false;
        state.permissionDenied = true;
      }
      state.error = error instanceof Error ? error.message : '文件接入状态暂时无法更新';
      state.stale = true;
    } finally { if (requestEpoch === epoch) { state.busy = false; inFlight = null; } }
    })();
    inFlight = request;
    return request;
  }

  async function select(projectId: number, load = true) {
    if (disposed) return;
    ++epoch;
    controller?.abort();
    inFlight = null;
    state.projectId = validCount(projectId) && projectId > 0 ? projectId : null;
    state.projectHandle = null; state.currentRun = null; state.snapshot = null;
    state.canInitialize = false; state.loaded = false; state.busy = false;
    state.stale = false; state.permissionDenied = false; state.error = '';
    if (state.projectId === null) { state.error = '项目编号无效，无法查询接入状态'; return; }
    if (load) await refresh();
  }

  function dispose() {
    disposed = true; ++epoch; controller?.abort(); inFlight = null; state.busy = false;
  }

  return { state, select, refresh, dispose };
}

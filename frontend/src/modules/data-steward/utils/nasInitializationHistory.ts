import { reactive } from 'vue';
import type { NasInitializationRun, NasInitializationRunPage } from '../api/nasInitialization';
import { NAS_INITIALIZATION_MODES, NAS_INITIALIZATION_PHASES, NAS_INITIALIZATION_STATUSES } from '@zhuoyu/platform-contracts';

interface HistoryPort {
  list(project: string, beforeGeneration: number | null, limit: number, signal: AbortSignal): Promise<NasInitializationRunPage>;
}

function validate(page: NasInitializationRunPage, project: string, before: number | null) {
  const validCount = (value: number) => Number.isSafeInteger(value) && value >= 0;
  if (!page || !Array.isArray(page.items) || page.items.length > 20 || page.nextBeforeGeneration !== null
    && (!Number.isSafeInteger(page.nextBeforeGeneration) || page.nextBeforeGeneration < 1 || page.items.length !== 20)) throw new Error('invalid history');
  let prior = before;
  const handles = new Set<string>();
  for (const run of page.items) {
    const p = run?.progress;
    if (!run || run.projectHandle !== project || !/^nsr_[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(run.runHandle)
      || handles.has(run.runHandle) || !Number.isSafeInteger(run.generation) || run.generation < 1 || prior !== null && run.generation >= prior
      || !validCount(run.rowVersion) || !NAS_INITIALIZATION_MODES.includes(run.mode)
      || ![...NAS_INITIALIZATION_STATUSES, 'PAUSING', 'COMPLETED_WITH_ISSUES'].includes(run.status)
      || !NAS_INITIALIZATION_PHASES.includes(run.phase) || !Number.isFinite(Date.parse(run.updatedAt)) || !p
      || ![p.observed, p.eligible, p.objectified, p.verified, p.excluded, p.waiting, p.problem, p.observedBytes, p.verifiedBytes].every(validCount)
      || p.eligible > p.observed || p.objectified > p.eligible || p.verified > p.objectified || p.excluded > p.observed - p.eligible
      || p.waiting > p.observed - p.eligible - p.excluded || p.problem > p.eligible || p.verifiedBytes > p.observedBytes) throw new Error('invalid history');
    handles.add(run.runHandle); prior = run.generation;
  }
  if (page.nextBeforeGeneration !== null && page.nextBeforeGeneration !== prior) throw new Error('invalid history');
}

export function createNasInitializationHistory(port: HistoryPort) {
  const state = reactive<{ project: string | null; items: NasInitializationRun[]; nextBeforeGeneration: number | null;
    busy: boolean; loaded: boolean; error: string }>({ project: null, items: [], nextBeforeGeneration: null, busy: false, loaded: false, error: '' });
  let epoch = 0;
  let controller: AbortController | null = null;
  let disposed = false;

  async function load(before: number | null, append: boolean) {
    if (disposed || !state.project) return;
    controller?.abort(); controller = new AbortController();
    const request = ++epoch;
    const project = state.project;
    state.busy = true; state.error = '';
    try {
      const page = await port.list(project, before, 20, controller.signal);
      if (!disposed && request === epoch && project === state.project) {
        validate(page, project, before);
        if (append && page.items.some(run => state.items.some(existing => existing.runHandle === run.runHandle))) throw new Error('invalid history');
        state.items = append ? [...state.items, ...page.items] : [...page.items];
        state.nextBeforeGeneration = page.nextBeforeGeneration; state.loaded = true;
      }
    } catch (error) {
      if (!disposed && request === epoch) {
        if (error && typeof error === 'object' && 'status' in error
          && (error.status === 401 || error.status === 403 || error.status === 404)) {
          state.items = []; state.nextBeforeGeneration = null; state.loaded = false;
        }
        state.error = '运行历史暂时无法加载，请稍后重试';
      }
    } finally { if (!disposed && request === epoch) state.busy = false; }
  }

  async function refresh() { await load(null, false); }
  async function more() {
    if (!state.busy && state.loaded && state.nextBeforeGeneration !== null) await load(state.nextBeforeGeneration, true);
  }

  async function select(project: string | null) {
    if (disposed) return;
    ++epoch; controller?.abort();
    state.project = project; state.items = []; state.nextBeforeGeneration = null; state.loaded = false; state.busy = false; state.error = '';
    if (project) await refresh();
  }

  function dispose() { disposed = true; ++epoch; controller?.abort(); state.busy = false; }
  return { state, select, refresh, more, dispose };
}

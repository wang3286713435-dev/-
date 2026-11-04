import { reactive } from 'vue';
import type {
  NasProjectDiscovery, NasInitializationMode,
  NasInitializationStartRequest, NasInitializationVersionRequest, NasInitializationResumeRequest, NasInitializationRoot, NasRootRebindRequest
} from '@zhuoyu/platform-contracts';
import type { NasInitializationRun, NasProjectPreflight } from '../api/nasInitialization';
import { nasInitializationFailureMessage } from './nasInitializationPresentation';

export interface NasInitializationPanelPort {
  discover(signal?: AbortSignal): Promise<NasProjectDiscovery>;
  preflight(handle: string, signal?: AbortSignal): Promise<NasProjectPreflight>;
  initialize(handle: string, request: NasInitializationStartRequest, key: string, signal?: AbortSignal): Promise<NasInitializationRun>;
  getRun(project: string, run: string, signal?: AbortSignal): Promise<NasInitializationRun>;
  cancel(project: string, run: string, request: NasInitializationVersionRequest, signal?: AbortSignal): Promise<NasInitializationRun>;
  resume(project: string, run: string, request: NasInitializationResumeRequest, signal?: AbortSignal): Promise<NasInitializationRun>;
  rebind(handle: string, request: NasRootRebindRequest, signal?: AbortSignal): Promise<NasInitializationRoot>;
  pause?(project: string, run: string, request: NasInitializationVersionRequest, signal?: AbortSignal): Promise<NasInitializationRun>;
  retryFailed?(project: string, run: string, request: NasInitializationVersionRequest, signal?: AbortSignal): Promise<NasInitializationRun>;
  key(): string;
  now(): number;
}

export function createNasInitializationPanel(port: NasInitializationPanelPort) {
  const state = reactive<{
    discovery: NasProjectDiscovery | null; selectedHandle: string | null; preflight: NasProjectPreflight | null;
    run: NasInitializationRun | null; busy: boolean; error: string; proofRequiresRefresh: boolean;
  }>({ discovery: null, selectedHandle: null, preflight: null, run: null, busy: false, error: '', proofRequiresRefresh: false });
  let epoch = 0;
  let controller: AbortController | null = null;
  let disposed = false;
  const requestKeys = new Map<string, string>();

  function begin() {
    controller?.abort(); controller = new AbortController();
    state.busy = true; state.error = '';
    return { current: ++epoch, signal: controller.signal };
  }
  function active(current: number) { return !disposed && current === epoch; }
  async function request<T>(work: (signal: AbortSignal) => Promise<T>, apply: (value: T) => void) {
    if (disposed) return;
    const context = begin();
    try {
      const value = await work(context.signal);
      if (active(context.current)) apply(value);
    } catch (error) {
      if (active(context.current)) {
        if (error && typeof error === 'object' && 'status' in error
          && (error.status === 401 || error.status === 403 || error.status === 404)) {
          state.discovery = null; state.selectedHandle = null; state.preflight = null; state.run = null;
          state.proofRequiresRefresh = true;
        }
        state.error = nasInitializationFailureMessage(error)
          ?? (error instanceof Error ? error.message : '文件接入服务暂时不可用');
      }
    } finally {
      if (active(context.current)) state.busy = false;
    }
  }
  function applyRun(value: NasInitializationRun, prior: NasInitializationRun | null = state.run) {
    validateRunIdentity(value);
    const project = prior?.projectHandle ?? state.preflight?.projectHandle;
    if ((project && project !== value.projectHandle) || (prior && prior.runHandle !== value.runHandle)) {
      throw new Error('运行标识不一致，请重新预检');
    }
    if (!Number.isSafeInteger(value.rowVersion) || value.rowVersion < 0 || (prior && value.rowVersion < prior.rowVersion)) {
      throw new Error('运行版本已变化，请重新预检');
    }
    state.run = value;
    if (state.preflight) state.preflight.currentRun = value;
    if (prior && ['QUEUED', 'RUNNING', 'PAUSING', 'PAUSED'].includes(prior.status)
      && !['QUEUED', 'RUNNING', 'PAUSING', 'PAUSED'].includes(value.status)) state.proofRequiresRefresh = true;
  }
  function validateRunIdentity(value: NasInitializationRun) {
    const uuid = '[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}';
    if (!value || !new RegExp(`^nsp_${uuid}$`).test(value.projectHandle)
      || !new RegExp(`^nsr_${uuid}$`).test(value.runHandle)
      || !Number.isSafeInteger(value.generation) || value.generation < 1
      || !Number.isSafeInteger(value.rowVersion) || value.rowVersion < 0) {
      throw new Error('项目运行标识或版本无效，请重新检查');
    }
  }
  function validatePreflightRun(value: NasProjectPreflight) {
    if (!value.currentRun) return;
    validateRunIdentity(value.currentRun);
    if (!value.projectHandle || value.currentRun.projectHandle !== value.projectHandle) {
      throw new Error('项目检查结果与当前运行不一致，请重新检查');
    }
  }
  async function discover() {
    state.selectedHandle = null; state.preflight = null; state.run = null; state.proofRequiresRefresh = false;
    await request(signal => port.discover(signal), value => { state.discovery = value; });
  }
  async function inspect(handle: string) {
    state.selectedHandle = handle; state.preflight = null; state.run = null; state.proofRequiresRefresh = false;
    await request(signal => port.preflight(handle, signal), value => {
      if (value.candidateHandle !== handle) throw new Error('项目预检标识不一致，请重新发现');
      validatePreflightRun(value);
      state.preflight = value; state.run = value.currentRun; state.proofRequiresRefresh = false;
    });
  }
  function liveProof() {
    const proof = state.preflight;
    if (state.proofRequiresRefresh || !proof || proof.candidateHandle !== state.selectedHandle || !Number.isFinite(Date.parse(proof.proofExpiresAt))
      || Date.parse(proof.proofExpiresAt) <= port.now()) throw new Error('预检已过期，请重新预检');
    return proof;
  }
  async function start(mode: NasInitializationMode, managerUserId: number | null,
    options?: Pick<NasInitializationStartRequest, 'creationKind' | 'projectAttributes'>) {
    if (state.busy || disposed) return;
    if (hasActiveRun()) { state.error = '项目已有运行，请先取消或等待当前运行完成'; return; }
    let proof: NasProjectPreflight;
    let payload: NasInitializationStartRequest;
    try {
      proof = liveProof();
      const create = proof.disposition === 'NEW_PROJECT' && proof.canCreateProject;
      if (options && !create) throw new Error('项目属性仅用于新增项目，请从项目总览修改已有项目');
      if ((!create && !proof.canInitialize) || (create && mode !== 'INITIALIZE')) throw new Error('当前项目不允许此操作，请重新预检');
      if (create && (!Number.isSafeInteger(managerUserId) || Number(managerUserId) <= 0)) throw new Error('请选择项目负责人账号');
      if (!create && (proof.rootRowVersion == null || (!proof.projectHandle
        && (proof.disposition !== 'EXISTING_PROJECT' || proof.rootRowVersion !== 0 || mode !== 'INITIALIZE')))) {
        throw new Error('项目绑定尚未确认，请重新预检');
      }
      payload = { expectedCandidateRowVersion: proof.candidateRowVersion, expectedRootRowVersion: create ? 0 : proof.rootRowVersion!,
        mode, createProject: create, ...(create ? { projectManagerUserId: managerUserId } : {}) };
      if (create && options) {
        payload.creationKind = options.creationKind;
        payload.projectAttributes = options.projectAttributes ? { ...options.projectAttributes } : options.projectAttributes;
      }
    } catch (error) { state.error = error instanceof Error ? error.message : '预检无效'; return; }
    const scope = `${proof.candidateHandle}:${JSON.stringify(payload)}`;
    let key = requestKeys.get(scope);
    try {
      if (!key) { key = port.key(); requestKeys.set(scope, key); }
    } catch (error) { state.error = error instanceof Error ? error.message : '请求标识生成失败，请刷新页面'; return; }
    const exactKey = key;
    await request(signal => port.initialize(proof.candidateHandle, payload, exactKey, signal), value => {
      if (proof.projectHandle && proof.projectHandle !== value.projectHandle) throw new Error('运行标识不一致，请重新预检');
      applyRun(value, null);
      state.proofRequiresRefresh = true;
    });
  }
  async function refreshRun() {
    const run = state.run;
    if (!run || state.busy || disposed) return;
    await request(signal => port.getRun(run.projectHandle, run.runHandle, signal), value => {
      if (value.projectHandle !== run.projectHandle || value.runHandle !== run.runHandle) throw new Error('运行标识不一致，请重新预检');
      applyRun(value);
    });
  }
  async function cancel() {
    const run = state.run;
    if (!run?.canCancel || state.busy || disposed) return;
    await request(signal => port.cancel(run.projectHandle, run.runHandle, { expectedRowVersion: run.rowVersion }, signal), value => {
      applyRun(value); state.proofRequiresRefresh = true;
    });
  }
  async function pause() {
    const run = state.run;
    if (!run?.canPause || !port.pause || state.busy || disposed) return;
    await request(signal => port.pause!(run.projectHandle, run.runHandle, { expectedRowVersion: run.rowVersion }, signal), applyRun);
  }
  async function retryFailed() {
    const run = state.run;
    if (!run?.canRetry || !port.retryFailed || state.busy || disposed) return;
    await request(signal => port.retryFailed!(run.projectHandle, run.runHandle, { expectedRowVersion: run.rowVersion }, signal), applyRun);
  }
  async function resume() {
    const run = state.run;
    if (!run?.canResume || state.busy || disposed) return;
    let proof: NasProjectPreflight;
    try {
      proof = liveProof();
      if (proof.projectHandle !== run.projectHandle || !proof.canInitialize) throw new Error('项目当前绑定不允许恢复，请重新预检');
    } catch (error) { state.error = error instanceof Error ? error.message : '预检无效'; return; }
    await request(signal => port.resume(run.projectHandle, run.runHandle, { candidateHandle: proof.candidateHandle,
      expectedCandidateRowVersion: proof.candidateRowVersion, expectedRowVersion: run.rowVersion }, signal), value => {
      applyRun(value); state.proofRequiresRefresh = true;
    });
  }
  async function rebind() {
    if (state.busy || disposed) return;
    let proof: NasProjectPreflight;
    try {
      proof = liveProof();
      if (proof.disposition !== 'RENAME_REVIEW' || !proof.projectHandle || proof.rootRowVersion == null) {
        throw new Error('当前项目不允许重绑，请重新预检');
      }
    } catch (error) { state.error = error instanceof Error ? error.message : '预检无效'; return; }
    const projectHandle = proof.projectHandle!;
    const rootVersion = proof.rootRowVersion!;
    await request(async signal => {
      const root = await port.rebind(proof.candidateHandle, { projectHandle, expectedCandidateRowVersion: proof.candidateRowVersion,
        expectedRootRowVersion: rootVersion }, signal);
      if (root.projectHandle !== projectHandle || !Number.isSafeInteger(root.rowVersion) || root.rowVersion <= rootVersion) throw new Error('重绑结果未确认，请重新预检项目绑定');
      const current = await port.preflight(proof.candidateHandle, signal);
      if (current.candidateHandle !== proof.candidateHandle || current.projectHandle !== projectHandle
        || current.disposition !== 'EXISTING_PROJECT' || !current.canInitialize || !Number.isSafeInteger(current.rootRowVersion) || current.rootRowVersion == null
        || current.rootRowVersion < root.rowVersion) throw new Error('重绑结果未确认，请重新预检项目绑定');
      return current;
    }, value => { validatePreflightRun(value); state.preflight = value; state.run = value.currentRun; state.proofRequiresRefresh = false; });
  }
  function dispose() { disposed = true; ++epoch; controller?.abort(); state.busy = false; }
  function hasActiveRun() { return Boolean(state.run && ['QUEUED', 'RUNNING', 'PAUSING', 'PAUSED'].includes(state.run.status)); }
  return { state, discover, inspect, start, refreshRun, cancel, pause, retryFailed, resume, rebind, dispose, hasActiveRun };
}

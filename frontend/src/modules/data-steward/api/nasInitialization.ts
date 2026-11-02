import type { AxiosResponse } from 'axios';
import type {
  NasProjectDiscovery, NasProjectPreflight as GeneratedNasProjectPreflight, NasInitializationRun as GeneratedNasInitializationRun, NasInitializationRoot,
  NasInitializationStartRequest, NasInitializationResumeRequest, NasInitializationVersionRequest, NasRootRebindRequest
} from '@zhuoyu/platform-contracts';
import { http } from '@/app/http';
import type { ApiResponse } from '@/modules/core/api/types';
import { invalidateAssetProjectsCache } from './dataSteward';

// Additive F1 fields are optional so an older response cannot fabricate a known total or an allowed action.
export type NasInitializationRun = Omit<GeneratedNasInitializationRun, 'status' | 'progress' | 'canPause' | 'canRetry' | 'projectNavigationPath'> & {
  status: GeneratedNasInitializationRun['status'] | 'PAUSING' | 'COMPLETED_WITH_ISSUES';
  canPause?: boolean;
  canRetry?: boolean;
  projectNavigationPath?: string | null;
  progress: Omit<GeneratedNasInitializationRun['progress'], 'inventoryComplete' | 'totalFiles' | 'totalBytes' | 'transferredBytes'> & {
    inventoryComplete?: boolean;
    totalFiles?: number | null;
    totalBytes?: number | null;
    transferredBytes?: number | null;
  };
};
export type NasProjectPreflight = Omit<GeneratedNasProjectPreflight, 'currentRun'> & {
  currentRun: NasInitializationRun | null;
};
export interface NasInitializationRunPage { items: NasInitializationRun[]; nextBeforeGeneration: number | null }

export interface NasProjectCurrentRun {
  projectHandle: string | null;
  currentRun: NasInitializationRun | null;
  canInitialize: boolean;
}
export interface NasProjectCurrentRunItem extends NasProjectCurrentRun { projectId: number }
export interface NasProjectCurrentRunBatch { items: NasProjectCurrentRunItem[] }

const base = '/api/data-steward/nas-initialization';

function handle(value: string, prefix: 'nsc' | 'nsp' | 'nsr') {
  if (typeof value !== 'string' || !value.startsWith(`${prefix}_`)
    || !/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(value.slice(4))
    || value.slice(4) === '00000000-0000-0000-0000-000000000000') {
    throw new Error('项目初始化标识无效，请刷新后重试');
  }
  return encodeURIComponent(value);
}

async function result<T>(request: Promise<AxiosResponse<ApiResponse<T>>>): Promise<T> {
  const response = await request;
  if (response.data?.code !== 'OK' || response.data.data == null) {
    throw new Error('项目初始化服务返回无效结果，请刷新后重试');
  }
  return response.data.data;
}

function runPath(project: string, run: string) {
  return `${base}/projects/${handle(project, 'nsp')}/runs/${handle(run, 'nsr')}`;
}

export async function discoverNasProjects(signal?: AbortSignal) {
  return result(http.post<ApiResponse<NasProjectDiscovery>>(`${base}/discoveries`, undefined, { signal }));
}

export async function preflightNasProject(candidate: string, signal?: AbortSignal) {
  return result(http.post<ApiResponse<NasProjectPreflight>>(`${base}/candidates/${handle(candidate, 'nsc')}:preflight`, undefined, { signal }));
}

export async function initializeNasProject(candidate: string, request: NasInitializationStartRequest, idempotencyKey: string, signal?: AbortSignal) {
  if (typeof idempotencyKey !== 'string' || !/^[A-Za-z0-9._-]{8,128}$/.test(idempotencyKey)) {
    throw new Error('项目初始化请求标识无效，请重新预检');
  }
  const run = await result(http.post<ApiResponse<NasInitializationRun>>(`${base}/candidates/${handle(candidate, 'nsc')}:initialize`, request,
    { signal, headers: { 'Idempotency-Key': idempotencyKey } }));
  invalidateAssetProjectsCache();
  return run;
}

export async function getNasInitializationRun(project: string, run: string, signal?: AbortSignal) {
  return result(http.get<ApiResponse<NasInitializationRun>>(runPath(project, run), { signal }));
}

export async function getNasInitializationHistory(project: string, beforeGeneration: number | null = null, limit = 20, signal?: AbortSignal) {
  const encoded = handle(project, 'nsp');
  if (!Number.isSafeInteger(limit) || limit < 1 || limit > 100 || beforeGeneration !== null
    && (!Number.isSafeInteger(beforeGeneration) || beforeGeneration < 1)) throw new Error('运行历史分页参数无效，请刷新后重试');
  return result(http.get<ApiResponse<NasInitializationRunPage>>(`${base}/projects/${encoded}/runs`,
    { signal, params: { ...(beforeGeneration === null ? {} : { beforeGeneration }), limit } }));
}

export async function cancelNasInitializationRun(project: string, run: string, request: NasInitializationVersionRequest, signal?: AbortSignal) {
  return result(http.post<ApiResponse<NasInitializationRun>>(`${runPath(project, run)}:cancel`, request, { signal }));
}

export async function pauseNasInitializationRun(project: string, run: string, request: NasInitializationVersionRequest, signal?: AbortSignal) {
  return result(http.post<ApiResponse<NasInitializationRun>>(`${runPath(project, run)}:pause`, request, { signal }));
}

export async function retryFailedNasInitializationRun(project: string, run: string, request: NasInitializationVersionRequest, signal?: AbortSignal) {
  return result(http.post<ApiResponse<NasInitializationRun>>(`${runPath(project, run)}:retry-failed`, request, { signal }));
}

export async function getCurrentNasInitializationRun(projectId: number, signal?: AbortSignal) {
  if (!Number.isSafeInteger(projectId) || projectId <= 0) throw new Error('项目编号无效');
  return result(http.get<ApiResponse<NasProjectCurrentRun>>(`${base}/projects/by-id/${projectId}/current`, { signal }));
}

export async function getCurrentNasInitializationRuns(projectIds: number[], signal?: AbortSignal) {
  if (projectIds.length < 1 || projectIds.length > 50 || new Set(projectIds).size !== projectIds.length
    || projectIds.some(id => !Number.isSafeInteger(id) || id <= 0)) throw new Error('项目列表无效，请刷新后重试');
  return result(http.post<ApiResponse<NasProjectCurrentRunBatch>>(`${base}/projects:current`, { projectIds }, { signal }));
}

export async function resumeNasInitializationRun(project: string, run: string, request: NasInitializationResumeRequest, signal?: AbortSignal) {
  handle(request.candidateHandle, 'nsc');
  return result(http.post<ApiResponse<NasInitializationRun>>(`${runPath(project, run)}:resume`, request, { signal }));
}

export async function rebindNasProject(candidate: string, request: NasRootRebindRequest, signal?: AbortSignal) {
  handle(request.projectHandle, 'nsp');
  return result(http.post<ApiResponse<NasInitializationRoot>>(`${base}/candidates/${handle(candidate, 'nsc')}:rebind`, request, { signal }));
}

import type { AxiosResponse } from 'axios';
import {
  NAS_INITIALIZATION_CURRENT_BATCH_PATH,
  NAS_INITIALIZATION_DISCOVERIES_PATH,
  nasInitializationCandidatePath,
  nasInitializationCurrentPath,
  nasInitializationHistoryPath,
  nasInitializationRunPath,
  type NasInitializationResumeRequest,
  type NasInitializationRoot,
  type NasInitializationRun,
  type NasInitializationRunPage,
  type NasInitializationStartRequest,
  type NasInitializationVersionRequest,
  type NasProjectDiscovery,
  type NasProjectInitializationBatch,
  type NasProjectInitializationCurrent,
  type NasProjectInitializationSummary,
  type NasProjectPreflight,
  type NasRootRebindRequest
} from '@zhuoyu/platform-contracts';
import { http } from '@/app/http';
import type { ApiResponse } from '@/modules/core/api/types';
import { invalidateAssetProjectsCache } from './dataSteward';

export type {
  NasInitializationResumeRequest,
  NasInitializationRoot,
  NasInitializationRun,
  NasInitializationRunPage,
  NasInitializationStartRequest,
  NasInitializationVersionRequest,
  NasProjectDiscovery,
  NasProjectInitializationBatch,
  NasProjectInitializationCurrent,
  NasProjectInitializationSummary,
  NasProjectPreflight,
  NasRootRebindRequest
};

export type NasProjectCurrentRun = NasProjectInitializationCurrent;
export type NasProjectCurrentRunItem = NasProjectInitializationSummary;
export type NasProjectCurrentRunBatch = NasProjectInitializationBatch;

function requireHandle(value: string, prefix: 'nsc' | 'nsp' | 'nsr'): string {
  if (typeof value !== 'string' || !value.startsWith(`${prefix}_`)
    || !/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(value.slice(4))
    || value.slice(4) === '00000000-0000-0000-0000-000000000000') {
    throw new Error('项目初始化标识无效，请刷新后重试');
  }
  return value;
}

async function result<T>(request: Promise<AxiosResponse<ApiResponse<T>>>): Promise<T> {
  const response = await request;
  if (response.data?.code !== 'OK' || response.data.data == null) {
    throw new Error('项目初始化服务返回无效结果，请刷新后重试');
  }
  return response.data.data;
}

export async function discoverNasProjects(signal?: AbortSignal) {
  return result(http.post<ApiResponse<NasProjectDiscovery>>(NAS_INITIALIZATION_DISCOVERIES_PATH, undefined, { signal }));
}

export async function preflightNasProject(candidate: string, signal?: AbortSignal) {
  return result(http.post<ApiResponse<NasProjectPreflight>>(
    nasInitializationCandidatePath(requireHandle(candidate, 'nsc'), 'preflight'),
    undefined,
    { signal }
  ));
}

export async function initializeNasProject(candidate: string, request: NasInitializationStartRequest, idempotencyKey: string, signal?: AbortSignal) {
  if (typeof idempotencyKey !== 'string' || !/^[A-Za-z0-9._-]{8,128}$/.test(idempotencyKey)) {
    throw new Error('项目初始化请求标识无效，请重新预检');
  }
  const run = await result(http.post<ApiResponse<NasInitializationRun>>(
    nasInitializationCandidatePath(requireHandle(candidate, 'nsc'), 'initialize'),
    request,
    { signal, headers: { 'Idempotency-Key': idempotencyKey } }
  ));
  invalidateAssetProjectsCache();
  return run;
}

export async function getNasInitializationRun(project: string, run: string, signal?: AbortSignal) {
  return result(http.get<ApiResponse<NasInitializationRun>>(
    nasInitializationRunPath(requireHandle(project, 'nsp'), requireHandle(run, 'nsr')),
    { signal }
  ));
}

export async function getNasInitializationHistory(project: string, beforeGeneration: number | null = null, limit = 20, signal?: AbortSignal) {
  const projectHandle = requireHandle(project, 'nsp');
  if (!Number.isSafeInteger(limit) || limit < 1 || limit > 100 || beforeGeneration !== null
    && (!Number.isSafeInteger(beforeGeneration) || beforeGeneration < 1)) throw new Error('运行历史分页参数无效，请刷新后重试');
  return result(http.get<ApiResponse<NasInitializationRunPage>>(
    nasInitializationHistoryPath(projectHandle),
    { signal, params: { ...(beforeGeneration === null ? {} : { beforeGeneration }), limit } }
  ));
}

export async function cancelNasInitializationRun(project: string, run: string, request: NasInitializationVersionRequest, signal?: AbortSignal) {
  return result(http.post<ApiResponse<NasInitializationRun>>(
    nasInitializationRunPath(requireHandle(project, 'nsp'), requireHandle(run, 'nsr'), 'cancel'),
    request,
    { signal }
  ));
}

export async function pauseNasInitializationRun(project: string, run: string, request: NasInitializationVersionRequest, signal?: AbortSignal) {
  return result(http.post<ApiResponse<NasInitializationRun>>(
    nasInitializationRunPath(requireHandle(project, 'nsp'), requireHandle(run, 'nsr'), 'pause'),
    request,
    { signal }
  ));
}

export async function retryFailedNasInitializationRun(project: string, run: string, request: NasInitializationVersionRequest, signal?: AbortSignal) {
  return result(http.post<ApiResponse<NasInitializationRun>>(
    nasInitializationRunPath(requireHandle(project, 'nsp'), requireHandle(run, 'nsr'), 'retry-failed'),
    request,
    { signal }
  ));
}

export async function getCurrentNasInitializationRun(projectId: number, signal?: AbortSignal) {
  if (!Number.isSafeInteger(projectId) || projectId <= 0) throw new Error('项目编号无效');
  return result(http.get<ApiResponse<NasProjectCurrentRun>>(nasInitializationCurrentPath(projectId), { signal }));
}

export async function getCurrentNasInitializationRuns(projectIds: number[], signal?: AbortSignal) {
  if (projectIds.length < 1 || projectIds.length > 50 || new Set(projectIds).size !== projectIds.length
    || projectIds.some(id => !Number.isSafeInteger(id) || id <= 0)) throw new Error('项目列表无效，请刷新后重试');
  return result(http.post<ApiResponse<NasProjectCurrentRunBatch>>(NAS_INITIALIZATION_CURRENT_BATCH_PATH, { projectIds }, { signal }));
}

export async function resumeNasInitializationRun(project: string, run: string, request: NasInitializationResumeRequest, signal?: AbortSignal) {
  requireHandle(request.candidateHandle, 'nsc');
  return result(http.post<ApiResponse<NasInitializationRun>>(
    nasInitializationRunPath(requireHandle(project, 'nsp'), requireHandle(run, 'nsr'), 'resume'),
    request,
    { signal }
  ));
}

export async function rebindNasProject(candidate: string, request: NasRootRebindRequest, signal?: AbortSignal) {
  requireHandle(request.projectHandle, 'nsp');
  return result(http.post<ApiResponse<NasInitializationRoot>>(
    nasInitializationCandidatePath(requireHandle(candidate, 'nsc'), 'rebind'),
    request,
    { signal }
  ));
}

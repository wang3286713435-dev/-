import {
  collaborationFileModelPreviewOpenPath,
  collaborationFileModelPreviewRetryPath,
  collaborationFileModelPreviewStatusPath,
  type FileModelPreviewResult,
  type ModelPreviewAction,
  type ModelPreviewState,
  type ViewerLaunch
} from '@zhuoyu/platform-contracts';

import { collaborationRequest } from './client';
import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const STATES = new Set<ModelPreviewState>([
  'READY',
  'QUEUED',
  'RUNNING',
  'FAILED',
  'SOURCE_NOT_READY',
  'UNSUPPORTED',
  'QUEUE_PAUSED',
  'WORKER_UNAVAILABLE'
]);
const ACTIONS = new Set<ModelPreviewAction>([
  'VIEW_MODEL',
  'SUBMIT_LIGHTWEIGHT',
  'RETRY_LIGHTWEIGHT'
]);

export type ValidFileModelPreviewResult = FileModelPreviewResult & {
  projectId: string;
  fileId: string;
  state: ModelPreviewState;
  allowedActions: ModelPreviewAction[];
};

export function openFileModelPreview(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  fetcher: typeof fetch = globalThis.fetch,
  expectedSourceRevisionId?: string
): Promise<ValidFileModelPreviewResult> {
  return requestFileModelPreview(
    workspace,
    fileId,
    collaborationFileModelPreviewOpenPath,
    'POST',
    fetcher,
    expectedSourceRevisionId
  );
}

export function readFileModelPreviewStatus(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  fetcher: typeof fetch = globalThis.fetch,
  expectedSourceRevisionId?: string
): Promise<ValidFileModelPreviewResult> {
  return requestFileModelPreview(
    workspace,
    fileId,
    collaborationFileModelPreviewStatusPath,
    'GET',
    fetcher,
    expectedSourceRevisionId
  );
}

export function retryFileModelPreview(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  fetcher: typeof fetch = globalThis.fetch,
  expectedSourceRevisionId?: string,
  expectedJobId?: string
): Promise<ValidFileModelPreviewResult> {
  return requestFileModelPreview(
    workspace,
    fileId,
    collaborationFileModelPreviewRetryPath,
    'POST',
    fetcher,
    expectedSourceRevisionId,
    expectedJobId
  );
}

async function requestFileModelPreview(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  path: (projectId: string, fileId: string) => string,
  method: 'GET' | 'POST',
  fetcher: typeof fetch,
  expectedSourceRevisionId?: string,
  expectedJobId?: string
): Promise<ValidFileModelPreviewResult> {
  const normalizedFileId = fileId.trim();
  if (!normalizedFileId) throw unavailable();
  const projectId = String(workspace.projectId);
  const result = await collaborationRequest<FileModelPreviewResult>(
    forRevision(path(projectId, normalizedFileId), expectedSourceRevisionId, expectedJobId),
    { method },
    fetcher
  );
  return validateResult(result, projectId, normalizedFileId, method === 'GET' ? 'status' : 'open', expectedSourceRevisionId);
}

function forRevision(path: string, expectedSourceRevisionId?: string, expectedJobId?: string): string {
  if (expectedJobId !== undefined && (!expectedJobId.trim() || !expectedSourceRevisionId?.trim())) throw unavailable();
  if (expectedSourceRevisionId === undefined) return path;
  if (!expectedSourceRevisionId.trim()) throw unavailable();
  const query = new URLSearchParams({ expectedSourceRevisionId });
  if (expectedJobId !== undefined) query.set('expectedJobId', expectedJobId);
  return path + '?' + query;
}

function validateResult(
  result: FileModelPreviewResult,
  projectId: string,
  fileId: string,
  operation: 'open' | 'status',
  expectedSourceRevisionId?: string
): ValidFileModelPreviewResult {
  if (result?.projectId !== projectId || result.fileId !== fileId) {
    throw unavailable();
  }
  if (!result.state || !STATES.has(result.state)) throw invalidResponse();
  if (expectedSourceRevisionId && result.sourceRevisionId !== expectedSourceRevisionId
    && (result.sourceRevisionId != null || !['SOURCE_NOT_READY', 'UNSUPPORTED'].includes(result.state))) {
    throw new ApiError('BIM_LW_SOURCE_CHANGED', '文件版本已变化，请返回目录刷新并重新选择。', '', undefined, 409);
  }
  const allowedActions = result.allowedActions;
  if (
    !Array.isArray(allowedActions)
    || allowedActions.some((action) => !ACTIONS.has(action))
  ) {
    throw invalidResponse();
  }
  if (result.state === 'READY') {
    if (!result.modelId || !result.revisionId || !allowedActions.includes('VIEW_MODEL')) throw invalidResponse();
    if (operation === 'status' && result.viewerLaunch != null) throw invalidResponse();
    if (operation === 'open' || result.viewerLaunch != null) {
      validateLaunch(result.viewerLaunch, projectId, result.modelId, result.revisionId);
    }
  } else if (result.viewerLaunch != null) {
    throw invalidResponse();
  }
  if (
    (result.state === 'QUEUED' || result.state === 'RUNNING')
    && (!Number.isInteger(result.pollAfterMs) || (result.pollAfterMs ?? 0) < 2000)
  ) {
    throw invalidResponse();
  }
  return {
    ...result,
    projectId,
    fileId,
    state: result.state,
    allowedActions
  };
}

function validateLaunch(
  launch: ViewerLaunch | undefined,
  projectId: string,
  modelId: string | undefined,
  revisionId: string | undefined
): asserts launch is ViewerLaunch {
  if (
    !launch
    || !launch.launchCode
    || launch.projectId !== projectId
    || !modelId
    || launch.modelId !== modelId
    || !revisionId
    || launch.revisionId !== revisionId
    || !launch.artifactSetDigest
    || !Number.isFinite(Date.parse(launch.expiresAt))
    || !Array.isArray(launch.allowedActions)
    || !launch.allowedActions.includes('VIEW_MODEL')
  ) {
    throw invalidResponse();
  }
}

function unavailable(): ApiError {
  return new ApiError(
    'BIM_LW_SOURCE_NOT_FOUND',
    '目标资源不存在或已无权访问'
  );
}

function invalidResponse(): ApiError {
  return new ApiError(
    'COLLAB_RESPONSE_INVALID',
    '模型预览响应无效，请刷新后重试'
  );
}

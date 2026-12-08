import {
  BIM_LW_VIEWER_ACTIONS,
  collaborationBimLwViewerLaunchPath,
  collaborationFileModelPreviewOpenPath,
  collaborationFileModelPreviewPrioritizePath,
  collaborationFileModelPreviewRetryPath,
  collaborationFileModelPreviewStatusPath,
  type FileModelPreviewResult,
  type ModelPreviewAction,
  type ModelPreviewState,
  type PriorityUpdateResult,
  type ViewerLaunch
} from '@zhuoyu/platform-contracts';

import { collaborationRequest } from './client';
import { matchesResolvedBimId, NUMERIC_BIM_ID as NUMERIC_ID } from './bim-lw-viewer-reference';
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
const VIEWER_ACTIONS = new Set<ViewerLaunch['allowedActions'][number]>(BIM_LW_VIEWER_ACTIONS);
const MODEL_ID = /^bmm_[a-f0-9]{64}$/;
const REVISION_ID = /^bmr_[a-f0-9]{64}$/;

const PREVIEW_ROUTES = {
  open: { path: collaborationFileModelPreviewOpenPath, method: 'POST' },
  status: { path: collaborationFileModelPreviewStatusPath, method: 'GET' },
  retry: { path: collaborationFileModelPreviewRetryPath, method: 'POST' }
} as const;

type FileModelPreviewWireResult = Omit<FileModelPreviewResult, 'viewerLaunch'> & {
  viewerLaunch?: ViewerLaunch | null;
};

export type ValidFileModelPreviewResult = FileModelPreviewWireResult & {
  projectId: string;
  fileId: string;
  state: ModelPreviewState;
  allowedActions: ModelPreviewAction[];
};

export type ValidPriorityUpdateResult = Omit<PriorityUpdateResult, 'preview'> & {
  preview: ValidFileModelPreviewResult;
};

export type FileModelPreviewSelection = Readonly<{ expectedSourceRevisionId: string }>;
export type FileModelPreviewRetrySelection = FileModelPreviewSelection & Readonly<{ expectedJobId: string }>;

export function openFileModelPreview(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  fetcher: typeof fetch = globalThis.fetch,
  selection?: FileModelPreviewSelection
): Promise<ValidFileModelPreviewResult> {
  return requestFileModelPreview(workspace, fileId, 'open', fetcher, selection);
}

export function readFileModelPreviewStatus(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  fetcher: typeof fetch = globalThis.fetch,
  selection?: FileModelPreviewSelection
): Promise<ValidFileModelPreviewResult> {
  return requestFileModelPreview(workspace, fileId, 'status', fetcher, selection);
}

export function retryFileModelPreview(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  fetcher: typeof fetch = globalThis.fetch,
  selection?: FileModelPreviewRetrySelection
): Promise<ValidFileModelPreviewResult> {
  return requestFileModelPreview(workspace, fileId, 'retry', fetcher, selection, selection?.expectedJobId);
}

export async function issueReadyFileModelViewerLaunch(
  workspace: ActiveCollaborationWorkspace,
  target: ValidFileModelPreviewResult,
  fetcher: typeof fetch = globalThis.fetch
): Promise<ViewerLaunch> {
  const projectId = String(workspace.projectId);
  const { modelId, revisionId } = target;
  if (
    target.projectId !== projectId || target.state !== 'READY'
    || !target.allowedActions.includes('VIEW_MODEL')
    || typeof modelId !== 'string' || !(MODEL_ID.test(modelId) || NUMERIC_ID.test(modelId))
    || typeof revisionId !== 'string' || !(REVISION_ID.test(revisionId) || NUMERIC_ID.test(revisionId))
  ) throw unavailable();

  // This endpoint can only issue a launch for an existing fixed version.
  // It does not open a file or submit/retry conversion.
  const launch = await collaborationRequest<ViewerLaunch>(
    collaborationBimLwViewerLaunchPath(projectId, modelId, revisionId),
    { method: 'POST' },
    fetcher
  );
  validateLaunch(launch, projectId, launch?.modelId, launch?.revisionId);
  if (
    !await matchesResolvedBimId(modelId, launch.modelId, 'model')
    || !await matchesResolvedBimId(revisionId, launch.revisionId, 'revision')
  ) throw invalidResponse();
  return launch;
}

export async function prioritizeFileModelPreview(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  idempotencyKey: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<ValidPriorityUpdateResult> {
  const normalizedFileId = fileId.trim();
  const normalizedKey = idempotencyKey.trim();
  if (!normalizedFileId || !normalizedKey) throw unavailable();
  const projectId = String(workspace.projectId);
  const result = await collaborationRequest<PriorityUpdateResult>(
    collaborationFileModelPreviewPrioritizePath(projectId, normalizedFileId),
    {
      method: 'POST',
      idempotencyKey: normalizedKey
    },
    fetcher
  );
  if (
    !result
    || !['MANUAL_HIGH', 'AUTO_NORMAL', 'LEGACY'].includes(result.priorityClass)
    || typeof result.promoted !== 'boolean'
    || (result.promoted && result.priorityClass !== 'MANUAL_HIGH')
  ) {
    throw invalidResponse();
  }
  return {
    ...result,
    // Priority returns READY only when the backend delegates to open.
    preview: validateResult(result.preview, projectId, normalizedFileId, 'required')
  };
}

async function requestFileModelPreview(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  route: keyof typeof PREVIEW_ROUTES,
  fetcher: typeof fetch,
  selection?: FileModelPreviewSelection,
  expectedJobId?: string
): Promise<ValidFileModelPreviewResult> {
  const normalizedFileId = fileId.trim();
  if (!normalizedFileId) throw unavailable();
  const projectId = String(workspace.projectId);
  const { path, method } = PREVIEW_ROUTES[route];
  const query = new URLSearchParams();
  const expected = selection?.expectedSourceRevisionId;
  if (selection) {
    if (!isNonBlankString(expected)) throw selectedRevisionChanged();
    query.set('expectedSourceRevisionId', expected);
    if (route === 'retry') {
      if (!isNonBlankString(expectedJobId)) throw invalidResponse();
      query.set('expectedJobId', expectedJobId);
    }
  }
  const result = await collaborationRequest<FileModelPreviewWireResult>(
    path(projectId, normalizedFileId) + (query.size ? `?${query}` : ''),
    { method },
    fetcher
  );
  const preview = validateResult(result, projectId, normalizedFileId, route === 'open' ? 'required' : 'optional');
  if (expected !== undefined && preview.sourceRevisionId !== expected) throw selectedRevisionChanged();
  return preview;
}

function selectedRevisionChanged(): ApiError {
  return new ApiError('BIM_LW_SOURCE_CHANGED', '所选模型版本已变化，请返回文件列表刷新后重新选择', '', undefined, 409);
}

function validateResult(
  result: FileModelPreviewWireResult,
  projectId: string,
  fileId: string,
  readyLaunch: 'required' | 'optional'
): ValidFileModelPreviewResult {
  if (result?.projectId !== projectId || result.fileId !== fileId) {
    throw unavailable();
  }
  if (!result.state || !STATES.has(result.state)) throw invalidResponse();
  const allowedActions = result.allowedActions;
  if (
    !Array.isArray(allowedActions)
    || allowedActions.some((action) => !ACTIONS.has(action))
  ) {
    throw invalidResponse();
  }
  if (result.state === 'READY') {
    if (!isNonBlankString(result.modelId) || !isNonBlankString(result.revisionId)) {
      throw invalidResponse();
    }
    // Status and retry may observe READY without issuing a one-time launch.
    if (readyLaunch === 'required' || result.viewerLaunch != null) {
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
  launch: ViewerLaunch | null | undefined,
  projectId: string,
  modelId: string | undefined,
  revisionId: string | undefined
): asserts launch is ViewerLaunch {
  if (
    !launch
    || !isNonBlankString(launch.launchCode)
    || launch.projectId !== projectId
    || !modelId
    || launch.modelId !== modelId
    || !revisionId
    || launch.revisionId !== revisionId
    || !isNonBlankString(launch.artifactSetDigest)
    || typeof launch.expiresAt !== 'string'
    || !Number.isFinite(Date.parse(launch.expiresAt))
    || !Array.isArray(launch.allowedActions)
    || launch.allowedActions.some((action) => !VIEWER_ACTIONS.has(action))
    || !launch.allowedActions.includes('VIEW_MODEL')
  ) {
    throw invalidResponse();
  }
}

function isNonBlankString(value: unknown): value is string {
  return typeof value === 'string' && value.trim().length > 0;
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

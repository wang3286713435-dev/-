import {
  collaborationProjectBimLwDashboardPath,
  type ModelPreviewAction,
  type ProjectBimLwDashboard,
  type ProjectBimLwItem,
  type ProjectBimLwSummary
} from '@zhuoyu/platform-contracts';

import { collaborationRequest } from './client';
import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

export type ValidProjectBimLwDashboard = Omit<ProjectBimLwDashboard, 'nextCursor'> & {
  nextCursor: string | null;
};

const STATES = new Set<ProjectBimLwItem['state']>([
  'READY',
  'QUEUED',
  'RUNNING',
  'FAILED',
  'NOT_LIGHTWEIGHTED',
  'SOURCE_NOT_READY',
  'UNSUPPORTED',
  'QUEUE_PAUSED'
]);
const ACTIONS = new Set<ModelPreviewAction>([
  'VIEW_MODEL',
  'SUBMIT_LIGHTWEIGHT',
  'RETRY_LIGHTWEIGHT'
]);

export async function readProjectBimLwDashboard(
  workspace: ActiveCollaborationWorkspace,
  input: { cursor: string | null; pageSize: number },
  fetcher: typeof fetch = globalThis.fetch
): Promise<ValidProjectBimLwDashboard> {
  if (!Number.isSafeInteger(input.pageSize) || input.pageSize < 1 || input.pageSize > 100) {
    throw new ApiError(
      'BIM_LW_DASHBOARD_QUERY_INVALID',
      '轻量化面板查询参数无效'
    );
  }
  const projectId = String(workspace.projectId);
  const query = new URLSearchParams();
  if (input.cursor !== null) {
    const cursor = input.cursor.trim();
    if (!cursor) throw invalidResponse();
    query.set('cursor', cursor);
  }
  query.set('pageSize', String(input.pageSize));
  const result = await collaborationRequest<ProjectBimLwDashboard>(
    `${collaborationProjectBimLwDashboardPath(projectId)}?${query.toString()}`,
    { method: 'GET' },
    fetcher
  );
  return validateDashboard(result, projectId);
}

function validateDashboard(
  result: ProjectBimLwDashboard,
  projectId: string
): ValidProjectBimLwDashboard {
  if (result?.projectId !== projectId) throw unavailable();
  validateSummary(result.summary);
  if (!Array.isArray(result.items)) throw invalidResponse();
  const fileIds = new Set<string>();
  result.items.forEach((item) => {
    validateItem(item);
    if (fileIds.has(item.fileId)) throw invalidResponse();
    fileIds.add(item.fileId);
  });
  const nextCursor = optionalNonBlankString(result.nextCursor) ?? null;
  if (result.hasMore !== (nextCursor !== null)) throw invalidResponse();
  return {
    ...result,
    nextCursor
  };
}

function validateSummary(summary: ProjectBimLwSummary): void {
  if (!summary || [
    summary.ifcTotal,
    summary.rvtTotal,
    summary.ready,
    summary.queued,
    summary.running,
    summary.failed,
    summary.notLightweighted,
    summary.sourceNotReady
  ].some((value) => !isNonNegativeInteger(value))) {
    throw invalidResponse();
  }
}

function validateItem(item: ProjectBimLwItem): void {
  if (
    !item
    || !nonBlankString(item.fileId)
    || !nonBlankString(item.fileName)
    || (item.sourceFormat !== 'IFC' && item.sourceFormat !== 'RVT')
    || !isNonNegativeInteger(item.sourceSizeBytes)
    || !STATES.has(item.state)
    || !Array.isArray(item.allowedActions)
    || item.allowedActions.some((action) => !ACTIONS.has(action))
    || !validOptionalString(item.sourceRevisionId)
    || !validOptionalString(item.sourceChecksum)
    || !validOptionalString(item.modelId)
    || !validOptionalString(item.revisionId)
    || !validOptionalString(item.jobId)
    || !validOptionalString(item.phase)
    || !validOptionalString(item.failureCode)
    || !validOptionalString(item.failureSummary)
    || !validOptionalInteger(item.queuePosition, 1)
    || !validOptionalInteger(item.progressBasisPoints, 0, 10_000)
    || !validOptionalInteger(item.completedUnits, 0)
    || !validOptionalInteger(item.totalUnits, 1)
    || !validOptionalInteger(item.loadedBytes, 0)
    || !validOptionalInteger(item.totalBytes, 1)
    || !validOptionalInteger(item.progressStaleAfterMs, 1)
    || !validOptionalTimestamp(item.progressUpdatedAt)
  ) {
    throw invalidResponse();
  }
  if (
    item.completedUnits != null
    && item.totalUnits != null
    && item.completedUnits > item.totalUnits
  ) throw invalidResponse();
  if (
    item.loadedBytes != null
    && item.totalBytes != null
    && item.loadedBytes > item.totalBytes
  ) throw invalidResponse();
}

function nonBlankString(value: unknown): value is string {
  return typeof value === 'string' && value.trim().length > 0;
}

function optionalNonBlankString(value: unknown): string | undefined {
  if (value === undefined || value === null) return undefined;
  if (!nonBlankString(value)) throw invalidResponse();
  return value;
}

function validOptionalString(value: unknown): boolean {
  return value === undefined || value === null || nonBlankString(value);
}

function validOptionalInteger(value: unknown, min: number, max = Number.MAX_SAFE_INTEGER): boolean {
  return value === undefined || value === null
    || (Number.isSafeInteger(value) && Number(value) >= min && Number(value) <= max);
}

function validOptionalTimestamp(value: unknown): boolean {
  return value === undefined || value === null
    || (typeof value === 'string' && Number.isFinite(Date.parse(value)));
}

function isNonNegativeInteger(value: unknown): boolean {
  return Number.isSafeInteger(value) && Number(value) >= 0;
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
    '轻量化面板响应无效，请刷新后重试'
  );
}

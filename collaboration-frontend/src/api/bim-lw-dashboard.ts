import {
  collaborationProjectBimLwDashboardPath,
  collaborationProjectBimLwAutomationPolicyPath,
  type AutomationPolicyUpdateRequest,
  type ModelPreviewAction,
  type AutomationPolicyView,
  type ProjectBimLwDashboard,
  type ProjectBimLwItem,
  type ProjectBimLwQueueSummary,
  type ProjectBimLwSummary,
  type WorkerNodeView
} from '@zhuoyu/platform-contracts';

import { collaborationRequest } from './client';
import {
  normalizeProjectMacExecutionCapability,
  type ProjectMacExecutionCapability
} from '@/components/models/project-mac-execution-capability';
import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

type ProjectBimLwDashboardResponse = ProjectBimLwDashboard & { executionCapability?: unknown };

export type ValidProjectBimLwDashboard = Omit<ProjectBimLwDashboard, 'nextCursor' | 'executionCapability'> & {
  nextCursor: string | null;
  executionCapability: ProjectMacExecutionCapability | null;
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
const WORKER_STATES = new Set<WorkerNodeView['status']>([
  'ACTIVE',
  'PAUSED',
  'DRAINING',
  'OFFLINE'
]);
const AUTOMATION_SCOPES = new Set<AutomationPolicyView['modifiableScopes'][number]>([
  'GLOBAL',
  'PROJECT'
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
  const result = await collaborationRequest<ProjectBimLwDashboardResponse>(
    `${collaborationProjectBimLwDashboardPath(projectId)}?${query.toString()}`,
    { method: 'GET' },
    fetcher
  );
  return validateDashboard(result, projectId);
}

export async function updateProjectBimLwAutomationPolicy(
  workspace: ActiveCollaborationWorkspace,
  input: AutomationPolicyUpdateRequest & { idempotencyKey: string },
  fetcher: typeof fetch = globalThis.fetch
): Promise<AutomationPolicyView> {
  const reason = input.reason.trim();
  const idempotencyKey = input.idempotencyKey.trim();
  if (
    typeof input.enabled !== 'boolean'
    || !isNonNegativeInteger(input.expectedRowVersion)
    || !reason
    || reason.length > 512
    || !idempotencyKey
  ) {
    throw new ApiError(
      'BIM_LW_AUTOMATION_POLICY_INVALID',
      '轻量化自动化设置无效'
    );
  }
  const result = await collaborationRequest<AutomationPolicyView>(
    collaborationProjectBimLwAutomationPolicyPath(String(workspace.projectId)),
    {
      method: 'PATCH',
      idempotencyKey,
      body: {
        enabled: input.enabled,
        expectedRowVersion: input.expectedRowVersion,
        reason
      } satisfies AutomationPolicyUpdateRequest
    },
    fetcher
  );
  validateAutomation(result);
  return result;
}

function validateDashboard(
  result: ProjectBimLwDashboardResponse,
  projectId: string
): ValidProjectBimLwDashboard {
  if (result?.projectId !== projectId) throw unavailable();
  validateSummary(result.summary);
  if (!Array.isArray(result.items)) throw invalidResponse();
  const fileIds = new Set<string>();
  const queuePositions = new Set<number>();
  const items = result.items.map((item) => {
    const normalized = normalizeNullableItem(item);
    validateItem(normalized);
    if (fileIds.has(normalized.fileId)) throw invalidResponse();
    fileIds.add(normalized.fileId);
    if (normalized.queuePosition != null) {
      if (queuePositions.has(normalized.queuePosition)) throw invalidResponse();
      queuePositions.add(normalized.queuePosition);
    }
    return normalized;
  });
  if (!Array.isArray(result.workers)) throw invalidResponse();
  result.workers.forEach(validateWorker);
  validateAutomation(result.automation);
  validateQueue(result.queue);
  const nextCursor = optionalNonBlankString(result.nextCursor) ?? null;
  if (result.hasMore !== (nextCursor !== null)) throw invalidResponse();
  return {
    ...result,
    items,
    nextCursor,
    executionCapability: normalizeProjectMacExecutionCapability(result.executionCapability)
  };
}

function validateAutomation(automation: AutomationPolicyView): void {
  if (
    !automation
    || typeof automation.safetyEnabled !== 'boolean'
    || typeof automation.globalEnabled !== 'boolean'
    || typeof automation.projectEnabled !== 'boolean'
    || typeof automation.effectiveEnabled !== 'boolean'
    || !isNonNegativeInteger(automation.globalRowVersion)
    || !isNonNegativeInteger(automation.projectRowVersion)
    || !Array.isArray(automation.modifiableScopes)
    || automation.modifiableScopes.some((scope) => !AUTOMATION_SCOPES.has(scope))
    || new Set(automation.modifiableScopes).size !== automation.modifiableScopes.length
    || automation.effectiveEnabled !== (
      automation.safetyEnabled
      && automation.globalEnabled
      && automation.projectEnabled
    )
  ) {
    throw invalidResponse();
  }
}

function validateQueue(queue: ProjectBimLwQueueSummary): void {
  if (
    !queue
    || !isNonNegativeInteger(queue.manualHighWaiting)
    || !isNonNegativeInteger(queue.autoNormalWaiting)
    || !matchesQueueTimestamp(
      queue.manualHighWaiting,
      queue.nextManualQueuedAt
    )
    || !matchesQueueTimestamp(
      queue.autoNormalWaiting,
      queue.nextAutoQueuedAt
    )
  ) {
    throw invalidResponse();
  }
}

function matchesQueueTimestamp(
  waiting: number,
  queuedAt: string | null
): boolean {
  return waiting === 0
    ? queuedAt === null
    : queuedAt !== null && validOptionalTimestamp(queuedAt);
}

function validateWorker(worker: WorkerNodeView): void {
  if (
    !worker
    || !nonBlankString(worker.nodeHandle)
    || !nonBlankString(worker.displayName)
    || !WORKER_STATES.has(worker.status)
    || !Array.isArray(worker.sourceFormats)
    || worker.sourceFormats.some((format) => !nonBlankString(format))
    || !validTimestamp(worker.lastHeartbeatAt)
    || !Number.isSafeInteger(worker.maxConcurrency)
    || worker.maxConcurrency < 1
    || !isNonNegativeInteger(worker.activeAttempts)
    || worker.activeAttempts > worker.maxConcurrency
    || !(worker.currentAttemptHandle === null
      || nonBlankString(worker.currentAttemptHandle))
  ) {
    throw invalidResponse();
  }
}

const NULLABLE_ITEM_FIELDS = [
  'sourceRevisionId',
  'sourceChecksum',
  'modelId',
  'revisionId',
  'jobId',
  'phase',
  'progressBasisPoints',
  'completedUnits',
  'totalUnits',
  'loadedBytes',
  'totalBytes',
  'progressUpdatedAt',
  'progressStaleAfterMs',
  'failureCode',
  'failureSummary',
  'queuePosition',
  'priorityClass',
  'requestOrigin',
  'firstQueuedAt',
  'queuedForSeconds'
] as const satisfies ReadonlyArray<keyof ProjectBimLwItem>;

function normalizeNullableItem(item: ProjectBimLwItem): ProjectBimLwItem {
  const normalized = { ...item } as ProjectBimLwItem & Record<string, unknown>;
  NULLABLE_ITEM_FIELDS.forEach((field) => {
    if (normalized[field] === null) delete normalized[field];
  });
  return normalized;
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
    || !validOptionalInteger(item.progressBasisPoints, 0, 10_000)
    || !validOptionalInteger(item.completedUnits, 0)
    || !validOptionalInteger(item.totalUnits, 1)
    || !validOptionalInteger(item.loadedBytes, 0)
    || !validOptionalInteger(item.totalBytes, 1)
    || !validOptionalInteger(item.progressStaleAfterMs, 1)
    || !validOptionalTimestamp(item.progressUpdatedAt)
    || !validOptionalInteger(item.queuePosition, 1)
    || !validPriorityClass(item.priorityClass)
    || !validRequestOrigin(item.requestOrigin)
    || !validOptionalTimestamp(item.firstQueuedAt)
    || !validOptionalInteger(item.queuedForSeconds, 0)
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
  if (
    item.state === 'QUEUED'
    && [
      item.progressBasisPoints,
      item.completedUnits,
      item.totalUnits,
      item.loadedBytes,
      item.totalBytes
    ].some((value) => value != null)
  ) throw invalidResponse();
  if (
    item.state !== 'READY'
    && item.progressBasisPoints === 10_000
  ) throw invalidResponse();
}

function validPriorityClass(value: unknown): boolean {
  return value === undefined
    || value === 'MANUAL_HIGH'
    || value === 'AUTO_NORMAL'
    || value === 'LEGACY';
}

function validRequestOrigin(value: unknown): boolean {
  return value === undefined
    || value === 'MANUAL'
    || value === 'AUTO'
    || value === 'LEGACY';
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
  return value === undefined || nonBlankString(value);
}

function validOptionalInteger(value: unknown, min: number, max = Number.MAX_SAFE_INTEGER): boolean {
  return value === undefined
    || (Number.isSafeInteger(value) && Number(value) >= min && Number(value) <= max);
}

function validOptionalTimestamp(value: unknown): boolean {
  return value === undefined
    || validTimestamp(value);
}

function validTimestamp(value: unknown): value is string {
  return typeof value === 'string' && Number.isFinite(Date.parse(value));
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

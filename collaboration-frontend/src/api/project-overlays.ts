import { z } from 'zod';
import { collaborationRequest } from './client';
import { ApiError } from '@/lib/api';

const TransformSchema = z.object({
  dx: z.number().finite(),
  dy: z.number().finite(),
  dz: z.number().finite(),
  yawDeg: z.number().finite(),
  pivot: z.array(z.number().finite()).length(3).nullable().optional(),
  method: z.string().nullable().optional(),
  updatedBy: z.string().nullable().optional(),
  updatedAt: z.string().nullable().optional()
});

const DiagnosticSchema = z.object({
  strategy: z.string().nullable().optional(),
  reasonCode: z.string().nullable().optional(),
  message: z.string().nullable().optional(),
  estimatedDistanceMeters: z.number().nullable().optional(),
  storeyElevationDeltaMeters: z.number().nullable().optional(),
  suggestedBringNearOffset: z.array(z.number()).nullable().optional()
});

const OverlayMemberSchema = z.object({
  memberKey: z.string().min(1),
  fileId: z.string().min(1),
  revisionId: z.string().min(1),
  modelId: z.string().min(1),
  artifactSetDigest: z.string().min(1),
  displayName: z.string().min(1),
  disciplineCode: z.string().nullable().optional(),
  disciplineName: z.string().min(1),
  fileName: z.string().min(1),
  isReference: z.boolean(),
  visibleDefault: z.boolean(),
  sortOrder: z.number().int(),
  alignmentMode: z.enum([
    'AUTO_SHARED_COORDS',
    'AUTO_BUILDING_FRAME',
    'NEEDS_MANUAL_ALIGNMENT',
    'MANUAL_ALIGNED'
  ]),
  autoTransform: TransformSchema.nullable().optional(),
  manualTransform: TransformSchema.nullable().optional(),
  effectiveTransform: TransformSchema.nullable().optional(),
  diagnostic: DiagnosticSchema.nullable().optional(),
  updatedByLabel: z.string().nullable().optional()
});

const OverlaySummarySchema = z.object({
  overlayHandle: z.string().min(1),
  projectId: z.string().min(1),
  name: z.string().min(1),
  storeyLabel: z.string().nullable().optional(),
  workspaceMode: z.enum(['TEMPORARY', 'FORMAL']),
  status: z.string().min(1),
  overallAlignmentMode: z.string().min(1),
  memberCount: z.number().int(),
  disciplineNames: z.array(z.string()),
  viewerUrl: z.string().nullable().optional(),
  expiryDays: z.number().int(),
  generateQr: z.boolean(),
  expiresAt: z.string().nullable().optional(),
  expired: z.boolean(),
  createdAt: z.string().nullable().optional(),
  updatedAt: z.string().nullable().optional()
});

const OverlayDetailSchema = z.object({
  overlayHandle: z.string().min(1),
  projectId: z.string().min(1),
  name: z.string().min(1),
  storeyLabel: z.string().nullable().optional(),
  workspaceMode: z.enum(['TEMPORARY', 'FORMAL']),
  status: z.string().min(1),
  overallAlignmentMode: z.string().min(1),
  shareHandle: z.string().min(1),
  viewerUrl: z.string().nullable().optional(),
  expiryDays: z.number().int(),
  generateQr: z.boolean(),
  expiresAt: z.string().nullable().optional(),
  expired: z.boolean(),
  members: z.array(OverlayMemberSchema),
  createdAt: z.string().nullable().optional(),
  updatedAt: z.string().nullable().optional()
});

const HandoffSchema = z.object({
  handoffToken: z.string().min(16),
  expiresInSeconds: z.number().int().positive()
});

const OverlayCandidateSchema = z.object({
  fileId: z.string().min(1),
  name: z.string().min(1),
  directoryPath: z.string().optional().default(''),
  versionLabel: z.string().min(1),
  sizeBytes: z.number().nonnegative().default(0),
  disciplineCode: z.string().nullable().optional(),
  disciplineName: z.string().nullable().optional(),
  storeyLabel: z.string().nullable().optional(),
  lightweightState: z.enum(['READY', 'IN_PROGRESS', 'FAILED', 'NOT_LIGHTWEIGHTED']),
  cosReady: z.boolean().default(false),
  progressPercent: z.number().int().min(0).max(100).nullable().optional(),
  stageMessage: z.string().nullable().optional(),
  updatedAt: z.string().nullable().optional()
});

const OverlayJobMemberStatusSchema = z.object({
  fileId: z.string().min(1),
  name: z.string().min(1),
  disciplineCode: z.string().nullable().optional(),
  disciplineName: z.string().nullable().optional(),
  lightweightState: z.string().min(1),
  progressPercent: z.number().int().min(0).max(100).default(0),
  stageMessage: z.string().nullable().optional()
});

const OverlayJobSchema = z.object({
  jobHandle: z.string().min(1),
  projectId: z.string().min(1),
  name: z.string().min(1),
  storeyLabel: z.string().nullable().optional(),
  workspaceMode: z.enum(['TEMPORARY', 'FORMAL']),
  status: z.enum(['PREPARING', 'FINALIZING', 'COMPLETED', 'FAILED', 'CANCELLED']),
  totalMemberCount: z.number().int(),
  readyMemberCount: z.number().int(),
  progressPercent: z.number().int().min(0).max(100),
  stageMessage: z.string().nullable().optional(),
  failureCode: z.string().nullable().optional(),
  failureMessage: z.string().nullable().optional(),
  overlayHandle: z.string().nullable().optional(),
  members: z.array(OverlayJobMemberStatusSchema).default([]),
  createdAt: z.string().nullable().optional(),
  updatedAt: z.string().nullable().optional()
});

const OverlayJobSubmissionSchema = z.object({
  mode: z.enum(['IMMEDIATE', 'QUEUED']),
  overlay: OverlayDetailSchema.nullable().optional(),
  job: OverlayJobSchema.nullable().optional()
});

export type OverlaySummary = z.infer<typeof OverlaySummarySchema>;
export type OverlayDetail = z.infer<typeof OverlayDetailSchema>;
export type OverlayMember = z.infer<typeof OverlayMemberSchema>;
export type OverlayCandidateItem = z.infer<typeof OverlayCandidateSchema>;
export type OverlayJobMemberStatus = z.infer<typeof OverlayJobMemberStatusSchema>;
export type OverlayJob = z.infer<typeof OverlayJobSchema>;
export type OverlayJobSubmission = z.infer<typeof OverlayJobSubmissionSchema>;

export type CreateOverlayInput = {
  name: string;
  storeyLabel?: string | null;
  fileIds: string[];
  referenceFileId?: string | null;
  expiryDays?: number;
  generateQr?: boolean;
};

function requireProjectId(projectId: number): string {
  if (!Number.isSafeInteger(projectId) || projectId <= 0) {
    throw new ApiError('OVERLAY_PROJECT_INVALID', '项目标识无效');
  }
  return String(projectId);
}

export async function listProjectOverlays(
  projectId: number,
  signal?: AbortSignal,
  fetcher: typeof fetch = globalThis.fetch
): Promise<OverlaySummary[]> {
  const id = requireProjectId(projectId);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/overlays`,
    { method: 'GET', signal },
    fetcher
  );
  const parsed = z.array(OverlaySummarySchema).safeParse(raw);
  if (!parsed.success) {
    throw new ApiError('OVERLAY_RESPONSE_INVALID', '叠图列表响应无效');
  }
  return parsed.data;
}

export async function listOverlayCandidates(
  projectId: number,
  signal?: AbortSignal,
  fetcher: typeof fetch = globalThis.fetch
): Promise<OverlayCandidateItem[]> {
  const id = requireProjectId(projectId);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/overlays/candidates`,
    { method: 'GET', signal },
    fetcher
  );
  const parsed = z.array(OverlayCandidateSchema).safeParse(raw);
  if (!parsed.success) {
    throw new ApiError('OVERLAY_CANDIDATES_INVALID', '可选叠图模型列表响应无效');
  }
  return parsed.data;
}

export async function listOverlayJobs(
  projectId: number,
  signal?: AbortSignal,
  fetcher: typeof fetch = globalThis.fetch
): Promise<OverlayJob[]> {
  const id = requireProjectId(projectId);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/overlays/jobs`,
    { method: 'GET', signal },
    fetcher
  );
  const parsed = z.array(OverlayJobSchema).safeParse(raw);
  if (!parsed.success) {
    throw new ApiError('OVERLAY_JOBS_INVALID', '叠图编排任务列表响应无效');
  }
  return parsed.data;
}

export async function submitOverlayJob(
  projectId: number,
  input: CreateOverlayInput,
  fetcher: typeof fetch = globalThis.fetch
): Promise<OverlayJobSubmission> {
  const id = requireProjectId(projectId);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/overlays/jobs`,
    {
      method: 'POST',
      body: {
        name: input.name.trim(),
        storeyLabel: input.storeyLabel?.trim() || null,
        fileIds: input.fileIds,
        referenceFileId: input.referenceFileId || null,
        expiryDays: input.expiryDays ?? 14,
        generateQr: input.generateQr ?? true
      }
    },
    fetcher
  );
  const parsed = OverlayJobSubmissionSchema.safeParse(raw);
  if (!parsed.success) {
    throw new ApiError('OVERLAY_JOB_RESPONSE_INVALID', '提交叠图编排任务响应无效');
  }
  return parsed.data;
}

export async function retryOverlayJob(
  projectId: number,
  jobHandle: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<OverlayJob> {
  const id = requireProjectId(projectId);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/overlays/jobs/${encodeURIComponent(jobHandle)}:retry`,
    { method: 'POST', body: {} },
    fetcher
  );
  const parsed = OverlayJobSchema.safeParse(raw);
  if (!parsed.success) {
    throw new ApiError('OVERLAY_JOB_RESPONSE_INVALID', '重试叠图编排任务响应无效');
  }
  return parsed.data;
}

export async function cancelOverlayJob(
  projectId: number,
  jobHandle: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<void> {
  const id = requireProjectId(projectId);
  await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/overlays/jobs/${encodeURIComponent(jobHandle)}`,
    { method: 'DELETE' },
    fetcher
  );
}

export async function createProjectOverlay(
  projectId: number,
  input: CreateOverlayInput,
  fetcher: typeof fetch = globalThis.fetch
): Promise<OverlayDetail> {
  const id = requireProjectId(projectId);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/overlays`,
    {
      method: 'POST',
      body: {
        name: input.name.trim(),
        storeyLabel: input.storeyLabel?.trim() || null,
        fileIds: input.fileIds,
        referenceFileId: input.referenceFileId || null,
        expiryDays: input.expiryDays ?? 14,
        generateQr: input.generateQr ?? true
      }
    },
    fetcher
  );
  const parsed = OverlayDetailSchema.safeParse(raw);
  if (!parsed.success) {
    throw new ApiError('OVERLAY_RESPONSE_INVALID', '创建叠图响应无效');
  }
  return parsed.data;
}

export async function extendProjectOverlay(
  projectId: number,
  overlayHandle: string,
  input: { expiryDays: number; generateQr?: boolean },
  fetcher: typeof fetch = globalThis.fetch
): Promise<OverlayDetail> {
  const id = requireProjectId(projectId);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/overlays/${encodeURIComponent(overlayHandle)}:extend`,
    { method: 'POST', body: input },
    fetcher
  );
  const parsed = OverlayDetailSchema.safeParse(raw);
  if (!parsed.success) {
    throw new ApiError('OVERLAY_RESPONSE_INVALID', '延长叠图有效期响应无效');
  }
  return parsed.data;
}

export async function deleteProjectOverlay(
  projectId: number,
  overlayHandle: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<void> {
  const id = requireProjectId(projectId);
  await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/overlays/${encodeURIComponent(overlayHandle)}`,
    { method: 'DELETE' },
    fetcher
  );
}

export async function issueOverlayReviewHandoff(
  projectId: number,
  signal?: AbortSignal,
  fetcher: typeof fetch = globalThis.fetch
): Promise<{ handoffToken: string; expiresInSeconds: number }> {
  const id = requireProjectId(projectId);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/overlays/review-handoff`,
    { method: 'POST', signal },
    fetcher
  );
  const parsed = HandoffSchema.safeParse(raw);
  if (!parsed.success) {
    throw new ApiError('OVERLAY_HANDOFF_INVALID', '无法签发协同登录凭证');
  }
  return parsed.data;
}

export function overlayAlignmentLabel(mode: string): { label: string; tone: 'ok' | 'manual' | 'warn' } {
  switch (mode) {
    case 'MANUAL_ALIGNED':
      return { label: '手动已对齐', tone: 'manual' };
    case 'AUTO_BUILDING_FRAME':
      return { label: '基点自动对齐', tone: 'ok' };
    case 'NEEDS_MANUAL_ALIGNMENT':
      return { label: '需手动对齐', tone: 'warn' };
    default:
      return { label: '自动已对齐', tone: 'ok' };
  }
}

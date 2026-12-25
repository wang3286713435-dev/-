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

export type OverlaySummary = z.infer<typeof OverlaySummarySchema>;
export type OverlayDetail = z.infer<typeof OverlayDetailSchema>;
export type OverlayMember = z.infer<typeof OverlayMemberSchema>;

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

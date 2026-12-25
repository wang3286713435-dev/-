import { z } from 'zod';
import { collaborationRequest } from './client';
import { ApiError } from '@/lib/api';

const TemporaryPublicationStageSchema = z.enum([
  'QUEUED',
  'CONVERTING',
  'UPLOADING_COS',
  'VERIFYING_VIEWER',
  'PUBLISHED',
  'FAILED',
  'EXPIRED'
]);

const TemporaryPublicationItemSchema = z.object({
  publicationId: z.string().min(1).max(128),
  projectId: z.string().min(1).max(64),
  fileId: z.string().min(1).max(200),
  revisionId: z.string().min(1).max(200),
  modelName: z.string().min(1).max(512),
  versionLabel: z.string().min(1).max(128),
  stage: TemporaryPublicationStageSchema,
  stageMessage: z.string().max(512),
  failureCode: z.string().max(128).nullable(),
  expiryDays: z.number().int().min(1).max(30),
  generateQr: z.boolean(),
  cosReady: z.boolean(),
  cosCleaned: z.boolean(),
  verifiedViewerBuildId: z.string().max(128).nullable(),
  viewerVerifiedAt: z.string().nullable(),
  viewerUrl: z.string().max(512).nullable(),
  expiresAt: z.string().nullable(),
  cosCleanupAfter: z.string().nullable(),
  createdAt: z.string().nullable(),
  updatedAt: z.string().nullable(),
  active: z.boolean(),
  expired: z.boolean(),
  canExtend: z.boolean(),
  canRepublish: z.boolean(),
  progressPercent: z.number().int().min(0).max(100).nullable().optional(),
  progressDetail: z.string().max(512).nullable().optional()
}).strict();

const TemporaryPublicationListResponseSchema = z.object({
  projectId: z.string().min(1).max(64),
  expectedViewerBuildId: z.string().max(128),
  activeItems: z.array(TemporaryPublicationItemSchema),
  inProgressItems: z.array(TemporaryPublicationItemSchema),
  expiredItems: z.array(TemporaryPublicationItemSchema),
  workerAvailable: z.boolean().optional(),
  workerStatusMessage: z.string().max(512).optional()
}).strict();

export type TemporaryPublicationStage = z.infer<typeof TemporaryPublicationStageSchema>;
export type TemporaryPublicationItem = z.infer<typeof TemporaryPublicationItemSchema>;
export type TemporaryPublicationListResponse = z.infer<typeof TemporaryPublicationListResponseSchema>;

export type CreateTemporaryPublicationInput = {
  fileId: string;
  expectedSourceRevisionId: string;
  expiryDays: number;
  generateQr: boolean;
};

export type RenewTemporaryPublicationInput = {
  expiryDays: number;
  generateQr?: boolean;
};

function requireProjectId(projectId: number): string {
  if (!Number.isSafeInteger(projectId) || projectId <= 0) {
    throw new ApiError('TEMP_PUBLICATION_PROJECT_INVALID', '项目标识无效');
  }
  return String(projectId);
}

function validateExpiryDays(expiryDays: number): number {
  if (!Number.isSafeInteger(expiryDays) || expiryDays < 1 || expiryDays > 30) {
    throw new ApiError('BIM_LW_PREVIEW_SHARE_EXPIRY_INVALID', '链接有效期必须在 1 到 30 天之间');
  }
  return expiryDays;
}

export async function listTemporaryPublications(
  projectId: number,
  signal?: AbortSignal,
  fetcher: typeof fetch = globalThis.fetch
): Promise<TemporaryPublicationListResponse> {
  const id = requireProjectId(projectId);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/temporary-publications`,
    { method: 'GET', signal },
    fetcher
  );
  const parsed = TemporaryPublicationListResponseSchema.safeParse(raw);
  if (!parsed.success || parsed.data.projectId !== id) {
    throw new ApiError('TEMP_PUBLICATION_RESPONSE_INVALID', '临时项目轻量化列表响应无效');
  }
  return parsed.data;
}

export async function createTemporaryPublication(
  projectId: number,
  input: CreateTemporaryPublicationInput,
  fetcher: typeof fetch = globalThis.fetch
): Promise<TemporaryPublicationItem> {
  const id = requireProjectId(projectId);
  const expiryDays = validateExpiryDays(input.expiryDays);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/temporary-publications`,
    {
      method: 'POST',
      body: {
        fileId: input.fileId,
        expectedSourceRevisionId: input.expectedSourceRevisionId,
        expiryDays,
        generateQr: input.generateQr
      }
    },
    fetcher
  );
  const parsed = TemporaryPublicationItemSchema.safeParse(raw);
  if (!parsed.success || parsed.data.projectId !== id) {
    throw new ApiError('TEMP_PUBLICATION_RESPONSE_INVALID', '临时项目轻量化发布响应无效');
  }
  return parsed.data;
}

export async function extendTemporaryPublication(
  projectId: number,
  publicationId: string,
  input: RenewTemporaryPublicationInput,
  fetcher: typeof fetch = globalThis.fetch
): Promise<TemporaryPublicationItem> {
  const id = requireProjectId(projectId);
  const expiryDays = validateExpiryDays(input.expiryDays);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/temporary-publications/${encodeURIComponent(publicationId)}:extend`,
    {
      method: 'POST',
      body: {
        expiryDays,
        ...(input.generateQr === undefined ? {} : { generateQr: input.generateQr })
      }
    },
    fetcher
  );
  const parsed = TemporaryPublicationItemSchema.safeParse(raw);
  if (!parsed.success || parsed.data.projectId !== id) {
    throw new ApiError('TEMP_PUBLICATION_RESPONSE_INVALID', '续期响应无效');
  }
  return parsed.data;
}

export async function republishTemporaryPublication(
  projectId: number,
  publicationId: string,
  input: RenewTemporaryPublicationInput,
  fetcher: typeof fetch = globalThis.fetch
): Promise<TemporaryPublicationItem> {
  const id = requireProjectId(projectId);
  const expiryDays = validateExpiryDays(input.expiryDays);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/temporary-publications/${encodeURIComponent(publicationId)}:republish`,
    {
      method: 'POST',
      body: {
        expiryDays,
        ...(input.generateQr === undefined ? {} : { generateQr: input.generateQr })
      }
    },
    fetcher
  );
  const parsed = TemporaryPublicationItemSchema.safeParse(raw);
  if (!parsed.success || parsed.data.projectId !== id) {
    throw new ApiError('TEMP_PUBLICATION_RESPONSE_INVALID', '重新发布响应无效');
  }
  return parsed.data;
}

const ReviewHandoffResponseSchema = z.object({
  handoffToken: z.string().min(16).max(256),
  expiresInSeconds: z.number().int().positive()
});

const DeleteTemporaryPublicationResultSchema = z.object({
  publicationId: z.string().min(1).max(128),
  shareRevoked: z.boolean(),
  cosCleaned: z.boolean(),
  message: z.string().max(512)
});

export type ReviewHandoffResponse = z.infer<typeof ReviewHandoffResponseSchema>;
export type DeleteTemporaryPublicationResult = z.infer<typeof DeleteTemporaryPublicationResultSchema>;

export async function deleteTemporaryPublication(
  projectId: number,
  publicationId: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<DeleteTemporaryPublicationResult> {
  const id = requireProjectId(projectId);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/temporary-publications/${encodeURIComponent(publicationId)}`,
    { method: 'DELETE' },
    fetcher
  );
  const parsed = DeleteTemporaryPublicationResultSchema.safeParse(raw);
  if (!parsed.success || parsed.data.publicationId !== publicationId) {
    throw new ApiError('TEMP_PUBLICATION_RESPONSE_INVALID', '删除轻量化链接响应无效');
  }
  return parsed.data;
}

export async function issueTemporaryPublicationReviewHandoff(
  projectId: number,
  signal?: AbortSignal,
  fetcher?: typeof fetch
): Promise<ReviewHandoffResponse> {
  const id = requireProjectId(projectId);
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${encodeURIComponent(id)}/temporary-publications/review-handoff`,
    {
      method: 'POST',
      signal
    },
    fetcher
  );
  const parsed = ReviewHandoffResponseSchema.safeParse(raw);
  if (!parsed.success) {
    throw new ApiError('TEMP_PUBLICATION_HANDOFF_INVALID', '无法签发协同登录凭证');
  }
  return parsed.data;
}

export function formatRemainingValidity(
  expiresAt: string | null | undefined,
  nowMs = Date.now()
): { label: string; expired: boolean; expiringSoon: boolean } {
  if (!expiresAt) {
    return { label: '待生成', expired: false, expiringSoon: false };
  }
  const targetMs = Date.parse(expiresAt);
  if (!Number.isFinite(targetMs)) {
    return { label: '有效期未知', expired: false, expiringSoon: false };
  }
  const diffMs = targetMs - nowMs;
  if (diffMs <= 0) {
    return { label: '已过期', expired: true, expiringSoon: false };
  }
  const totalMinutes = Math.max(1, Math.floor(diffMs / 60_000));
  const days = Math.floor(totalMinutes / (60 * 24));
  const hours = Math.floor((totalMinutes % (60 * 24)) / 60);
  const minutes = totalMinutes % 60;
  if (days > 0) {
    return {
      label: hours > 0 ? `剩余 ${days} 天 ${hours} 小时` : `剩余 ${days} 天`,
      expired: false,
      expiringSoon: days < 1
    };
  }
  if (hours > 0) {
    return {
      label: minutes > 0 ? `剩余 ${hours} 小时 ${minutes} 分钟` : `剩余 ${hours} 小时`,
      expired: false,
      expiringSoon: true
    };
  }
  return {
    label: `剩余 ${minutes} 分钟`,
    expired: false,
    expiringSoon: true
  };
}

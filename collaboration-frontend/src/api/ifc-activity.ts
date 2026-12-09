import { z } from 'zod';
import {
  collaborationBimLwActivityPath,
  type CollaborationModelActivityItem,
  type CollaborationModelActivityPage,
  type CollaborationModelActivityStatus
} from '@zhuoyu/platform-contracts';
import { collaborationRequest } from './client';
import { ApiError } from '@/lib/api';

const status = z.enum(['QUEUED', 'RUNNING', 'READY', 'FAILED', 'CANCELLED']) satisfies z.ZodType<CollaborationModelActivityStatus>;
const item = z.object({
  id: z.string().trim().min(1).max(160),
  status,
  title: z.string().trim().min(1).max(512),
  message: z.string().max(1024),
  updatedAt: z.string().datetime({ offset: true }),
  progressPercent: z.number().int().min(0).max(100).nullable()
}) satisfies z.ZodType<CollaborationModelActivityItem>;
const activity = z.object({
  projectId: z.string(),
  items: z.array(item).max(20)
}) satisfies z.ZodType<CollaborationModelActivityPage>;
export type IfcActivity = CollaborationModelActivityItem;

export async function readIfcActivity(
  projectId: number,
  signal: AbortSignal,
  fetcher: typeof fetch = globalThis.fetch
): Promise<IfcActivity[]> {
  if (!Number.isSafeInteger(projectId) || projectId <= 0) {
    throw new ApiError('COLLAB_IFC_ACTIVITY_SCOPE_INVALID', '无效的项目');
  }
  const result = await collaborationRequest<unknown>(
    `${collaborationBimLwActivityPath(String(projectId))}?limit=20`,
    { method: 'GET', signal }, fetcher
  );
  const parsed = activity.safeParse(result);
  if (!parsed.success
    || parsed.data.projectId !== String(projectId)
    || new Set(parsed.data.items.map((row) => row.id)).size !== parsed.data.items.length) {
    throw new ApiError('COLLAB_IFC_ACTIVITY_INVALID', '轻量化活动响应无效');
  }
  return parsed.data.items;
}

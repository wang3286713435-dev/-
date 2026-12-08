import { collaborationBimLwReadyModelsPath, type ReadyModelPage } from '@zhuoyu/platform-contracts';
import { z } from 'zod';
import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import { collaborationRequest } from './client';

const cursor = z.string().min(1).max(4096)
  .refine(value => value === value.trim() && !/[\u0000-\u001f\u007f]/.test(value));
const id = z.string().regex(/^[1-9][0-9]{0,18}$/)
  .refine(value => value.length < 19 || value <= '9223372036854775807');
const count = z.number().int().nonnegative().safe();
const label = z.string().min(1).max(4096);

const querySchema = z.object({
  pageSize: z.number().int().min(1).max(100),
  cursor: cursor.nullable()
});
const pageSchema = z.object({
  projectId: id,
  items: z.array(z.object({
    modelId: id,
    revisionId: id,
    modelName: label,
    revisionLabel: label,
    originalName: label,
    componentCount: count,
    artifactSetDigest: z.string().regex(/^[0-9a-f]{64}$/),
    readyAt: z.string().datetime({ offset: true })
  })).max(100),
  nextCursor: cursor.nullish(),
  hasMore: z.boolean(),
  total: count
});

/** Read the project's eligible revisions; this does not grant a Viewer session. */
export async function readProjectReadyModels(
  workspace: Pick<ActiveCollaborationWorkspace, 'projectId'>,
  query: z.input<typeof querySchema>,
  fetcher: typeof fetch = globalThis.fetch,
  signal?: AbortSignal
): Promise<ReadyModelPage> {
  const parsed = querySchema.safeParse(query);
  if (!parsed.success || !Number.isSafeInteger(workspace.projectId) || workspace.projectId < 1) {
    throw new ApiError('READY_MODEL_QUERY_INVALID', '已轻量化模型查询参数无效');
  }
  const request = parsed.data;
  const projectId = String(workspace.projectId);
  const params = new URLSearchParams({ pageSize: String(request.pageSize) });
  if (request.cursor !== null) params.set('cursor', request.cursor);
  const raw = await collaborationRequest<unknown>(
    `${collaborationBimLwReadyModelsPath(projectId)}?${params}`,
    { method: 'GET', ...(signal ? { signal } : {}) }, fetcher
  );
  const result = pageSchema.safeParse(raw);
  const page = result.success ? result.data : null;
  const nextCursor = page?.nextCursor ?? null;
  if (!page || page.projectId !== projectId || page.items.length > request.pageSize || page.total < page.items.length
    || page.hasMore !== (nextCursor !== null)
    || (page.hasMore && (!page.items.length || nextCursor === request.cursor))
    || new Set(page.items.map(item => item.modelId)).size !== page.items.length) {
    throw new ApiError('READY_MODEL_RESPONSE_INVALID', '已轻量化模型列表响应无效，请刷新后重试');
  }
  return { ...page, nextCursor };
}

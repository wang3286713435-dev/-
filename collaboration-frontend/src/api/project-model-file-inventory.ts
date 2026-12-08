import { collaborationModelFileInventoryPath, FILE_ACTIONS, FILE_AVAILABILITY_REASONS, FILE_SEARCH_MATCH_TYPES,
  MODEL_FILE_INVENTORY_STATES, type ModelFileInventoryPage, type UnifiedFileContentSafety } from '@zhuoyu/platform-contracts';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import { z } from 'zod';
import { ApiError } from '@/lib/api';
import { collaborationRequest } from './client';

export type ModelFileInventoryQuery = { projectId: number; cursor: string | null; limit: number; query: string; format: string };
export type ValidModelFileInventoryPage = Omit<ModelFileInventoryPage, 'nextCursor'> & { nextCursor: string | null };
const opaqueCursor = z.string().min(1).max(4096).refine(value => value === value.trim() && !/[\u0000-\u001f\u007f]/.test(value));
const querySchema = z.object({ projectId: z.number().int().positive().safe(), cursor: opaqueCursor.nullable(),
  limit: z.number().int().min(1).max(100), query: z.string().trim().max(100),
  format: z.string().trim().transform(value => value.toUpperCase()).pipe(z.string().regex(/^[A-Z0-9]{0,12}$/)) }).strict();
const text = z.string().min(1).max(4096);
const count = z.number().int().min(0).max(Number.MAX_SAFE_INTEGER);
const contentSafety: z.ZodType<UnifiedFileContentSafety> = z.object({
  integrityState: z.enum(['VERIFIED', 'UNKNOWN']),
  scanState: z.enum(['SAFE', 'NOT_SCANNED', 'REJECTED', 'UNKNOWN']),
  scannedAt: z.string().datetime({ offset: true }).nullable()
}).strict();
const identity = z.object({ directoryId: text.nullable(), parentId: text.nullable(), fileId: text.nullable(), revisionId: text.nullable(),
  trashEntryId: text.nullable(), copyTaskId: text.nullable(), zipTaskId: text.nullable(), uploadSessionId: text.nullable() }).strict();
const file = z.object({ access: z.object({ projectId: text, identity, resourceType: z.literal('FILE'), lifecycleState: text,
  storageState: text, availabilityReason: z.enum(FILE_AVAILABILITY_REASONS), allowedActions: z.array(z.enum(FILE_ACTIONS)),
  rowVersion: count.nullable(), contentSafety: contentSafety.nullish() }).strict(), name: text, extension: z.string().nullable(), mimeType: z.string().nullable(),
  sizeBytes: count.nullable(), revisionNumber: count.nullable(), modifiedAt: z.string().nullable(), hasChildren: z.boolean(),
  locationLabel: z.string().nullable(), platformAssetCode: z.string().nullable(), matchType: z.enum(FILE_SEARCH_MATCH_TYPES).nullable(),
  matchedValue: z.string().nullable(), breadcrumbs: z.array(z.object({ directoryId: text, name: text }).strict()).nullable() }).strict();
const conversion = z.object({ fileId: text, fileName: text, sourceFormat: z.enum(['IFC', 'RVT']), sourceSizeBytes: count,
  state: z.enum(['READY', 'QUEUED', 'RUNNING', 'FAILED', 'NOT_LIGHTWEIGHTED', 'SOURCE_NOT_READY', 'UNSUPPORTED', 'QUEUE_PAUSED']),
  allowedActions: z.array(z.enum(['VIEW_MODEL', 'SUBMIT_LIGHTWEIGHT', 'RETRY_LIGHTWEIGHT'])),
  sourceRevisionId: text.nullish(), modelId: text.nullish(), revisionId: text.nullish(), jobId: text.nullish(),
  progressBasisPoints: count.max(10000).nullish() }).passthrough();
const summary = z.object({ total: count, ifc: count, rvt: count, other: count, notLightweighted: count,
  formats: z.record(count), states: z.record(count) }).strict();
const pageSchema = z.object({ projectId: text, summary, items: z.array(z.object({ file, sourceFormat: z.string().max(32),
  conversionSupported: z.boolean(), state: z.enum(MODEL_FILE_INVENTORY_STATES), conversion: conversion.nullish() }).strict()).max(100),
  nextCursor: opaqueCursor.nullish(), hasMore: z.boolean() }).strict();

export async function readProjectModelFileInventory(
  workspace: ActiveCollaborationWorkspace,
  input: ModelFileInventoryQuery,
  fetcher: typeof fetch = globalThis.fetch
): Promise<ValidModelFileInventoryPage> {
  const parsed = querySchema.safeParse(input);
  if (!parsed.success || !Number.isSafeInteger(workspace.projectId) || workspace.projectId !== parsed.data.projectId) {
    throw new ApiError('MODEL_FILE_INVENTORY_QUERY_INVALID', '模型清单查询参数无效');
  }
  const request = parsed.data;
  const projectId = String(request.projectId);
  const query = new URLSearchParams();
  if (request.cursor !== null) query.set('cursor', request.cursor);
  query.set('limit', String(request.limit));
  query.set('query', request.query);
  query.set('format', request.format);
  const raw = await collaborationRequest<unknown>(`${collaborationModelFileInventoryPath(projectId)}?${query}`, { method: 'GET' }, fetcher);
  const result = pageSchema.safeParse(raw);
  if (!result.success) throw invalidResponse();
  const page = result.data;
  const nextCursor = page.nextCursor ?? null;
  const totals = page.summary;
  if (page.projectId !== projectId || page.items.length > request.limit || totals.total < page.items.length
    || totals.ifc + totals.rvt + totals.other !== totals.total || totals.notLightweighted > totals.ifc
    || Object.values(totals.formats).reduce((sum, value) => sum + value, 0) !== totals.total
    || Object.values(totals.states).reduce((sum, value) => sum + value, 0) !== totals.total
    || (totals.formats.IFC ?? 0) !== totals.ifc || (totals.formats.RVT ?? 0) !== totals.rvt
    || Object.keys(totals.states).some(key => !MODEL_FILE_INVENTORY_STATES.includes(key as typeof MODEL_FILE_INVENTORY_STATES[number]))
    || page.hasMore !== (nextCursor !== null) || (page.hasMore && (!page.items.length || nextCursor === request.cursor))
    || new Set(page.items.map(item => item.file.access.identity.fileId)).size !== page.items.length
    || page.items.some(item => item.file.access.projectId !== projectId || !item.file.access.identity.fileId
      || (item.state === 'READY' && item.conversion?.state !== 'READY')
      || (item.conversion != null && (item.conversion.fileId !== item.file.access.identity.fileId
        || item.conversion.sourceFormat !== item.sourceFormat
        || (item.conversion.sourceRevisionId != null && item.file.access.identity.revisionId != null
          && item.conversion.sourceRevisionId !== item.file.access.identity.revisionId))))) throw invalidResponse();
  return { ...page, nextCursor } as ValidModelFileInventoryPage;
}

function invalidResponse(): ApiError { return new ApiError('MODEL_FILE_INVENTORY_RESPONSE_INVALID', '模型清单响应无效，请刷新后重试'); }

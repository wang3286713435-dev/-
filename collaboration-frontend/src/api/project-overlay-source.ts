import {
  BIM_LW_VIEWER_ARTIFACT_CODES,
  BIM_LW_VIEWER_ACTIONS,
  BIM_LW_VIEWER_SESSION_HEADER,
  collaborationBimLwViewerCatalogPath,
  collaborationBimLwViewerExchangePath,
  collaborationBimLwViewerLaunchPath,
  type ReadyModelSummary
} from '@zhuoyu/platform-contracts';
import { z } from 'zod';
import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import { collaborationRequest } from './client';

const longId = z.string().regex(/^[1-9][0-9]{0,18}$/)
  .refine(value => value.length < 19 || value <= '9223372036854775807');
const sha256 = z.string().regex(/^[a-f0-9]{64}$/);
const sourceScope = z.object({ projectId: longId, modelId: longId, revisionId: longId, artifactSetDigest: sha256 });
type SourceScope = z.infer<typeof sourceScope>;
const grant = sourceScope.extend({
  expiresAt: z.string().datetime({ offset: true }),
  allowedActions: z.array(z.enum(BIM_LW_VIEWER_ACTIONS)).max(BIM_LW_VIEWER_ACTIONS.length)
});
const launch = grant.extend({ launchCode: z.string().regex(/^bimlaunch_[A-Za-z0-9_-]{1,128}$/) });
const session = grant.extend({ sessionHandle: z.string().regex(/^bimsession_[A-Za-z0-9_-]{1,128}$/) });
const artifact = z.object({
  artifactCode: z.enum(BIM_LW_VIEWER_ARTIFACT_CODES),
  artifactHandle: z.string().regex(/^bimart_[a-f0-9]{64}$/),
  checksum: sha256,
  sizeBytes: z.number().int().safe().positive(),
  contentType: z.string().min(1).max(255),
  rangeSupported: z.boolean()
});
const catalog = sourceScope.extend({ artifacts: z.array(artifact).max(BIM_LW_VIEWER_ARTIFACT_CODES.length) });
const catalogEnvelope = z.object({ code: z.literal('OK'), data: catalog });

function requireSameSource(expected: SourceScope, received: SourceScope) {
  if (received.projectId !== expected.projectId || received.modelId !== expected.modelId
    || received.revisionId !== expected.revisionId || received.artifactSetDigest !== expected.artifactSetDigest) {
    throw new ApiError('OVERLAY_SOURCE_CHANGED', '选中的模型版本或产物已变化，请刷新列表');
  }
}

/** Authorizes a single explicit selection. Does not fetch model bytes or open Viewer. */
export async function authorizeProjectOverlaySource(
  workspace: Pick<ActiveCollaborationWorkspace, 'projectId'>,
  selection: ReadyModelSummary,
  fetcher: typeof fetch = globalThis.fetch,
  signal?: AbortSignal
) {
  const expected = sourceScope.safeParse({
    projectId: String(workspace.projectId), modelId: selection.modelId,
    revisionId: selection.revisionId, artifactSetDigest: selection.artifactSetDigest
  });
  if (!Number.isSafeInteger(workspace.projectId) || !expected.success) {
    throw new ApiError('OVERLAY_SELECTION_INVALID', '选中的模型版本无效，请刷新列表');
  }
  const scope = expected.data;
  const fixedFetcher: typeof fetch = (input, init) => fetcher(input, { ...init, redirect: 'error', signal });
  const launchResult = launch.safeParse(await requestSafely(() => collaborationRequest<unknown>(
    collaborationBimLwViewerLaunchPath(scope.projectId, scope.modelId, scope.revisionId),
    { method: 'POST', signal }, fixedFetcher
  ), signal));
  if (!launchResult.success) throw invalidResponse();
  requireSameSource(scope, launchResult.data);
  requireViewerGrant(launchResult.data);

  const sessionResult = session.safeParse(await requestSafely(() => collaborationRequest<unknown>(
    collaborationBimLwViewerExchangePath(scope.projectId),
    { method: 'POST', body: { launchCode: launchResult.data.launchCode }, signal }, fixedFetcher
  ), signal));
  if (!sessionResult.success) throw invalidResponse();
  const granted = sessionResult.data;
  requireSameSource(scope, granted);
  requireViewerGrant(granted);

  const catalogResult = catalogEnvelope.safeParse(await requestSafely(async () => {
    const response = await fixedFetcher(collaborationBimLwViewerCatalogPath(scope.projectId), {
      method: 'GET', credentials: 'omit', cache: 'no-store',
      headers: { Accept: 'application/json', [BIM_LW_VIEWER_SESSION_HEADER]: granted.sessionHandle }
    });
    if (!response.ok) throw new ApiError('OVERLAY_SOURCE_REQUEST_FAILED', '无法读取模型资源目录', '', undefined, response.status);
    return response.json() as Promise<unknown>;
  }, signal));
  if (!catalogResult.success) throw invalidResponse();
  const current = catalogResult.data.data;
  requireSameSource(scope, current);
  const codes = new Map(current.artifacts.map(item => [item.artifactCode, item]));
  const fragment = codes.get('FRAGMENTS_MODEL');
  const componentIndex = codes.get('COMPONENT_INDEX');
  const relations = codes.get('RELATIONS');
  if (codes.size !== current.artifacts.length
    || new Set(current.artifacts.map(item => item.artifactHandle)).size !== current.artifacts.length
    || !fragment || !componentIndex || !relations) throw invalidResponse();

  requireViewerGrant(granted);
  const allowedActions = granted.allowedActions.filter(action => launchResult.data.allowedActions.includes(action));
  const hasPropertyAccess = allowedActions.includes('VIEW_COMPONENT_PROPERTIES');
  const properties = hasPropertyAccess ? codes.get('PROPERTIES') : undefined;
  const manifest = properties ? codes.get('MANIFEST') : undefined;
  if (hasPropertyAccess && !properties) throw invalidResponse();
  return { ...scope, sessionHandle: granted.sessionHandle, expiresAt: granted.expiresAt, allowedActions,
    fragment, componentIndex, relations, ...(properties ? { properties } : {}), ...(manifest ? { manifest } : {}) };
}

function invalidResponse() {
  return new ApiError('OVERLAY_SOURCE_RESPONSE_INVALID', '叠图模型会话响应无效，请重新选择');
}

function requireViewerGrant(value: z.infer<typeof grant>) {
  if (new Set(value.allowedActions).size !== value.allowedActions.length) throw invalidResponse();
  if (!value.allowedActions.includes('VIEW_MODEL') || Date.parse(value.expiresAt) <= Date.now()) {
    throw new ApiError('OVERLAY_SOURCE_NOT_AUTHORIZED', '无权查看此模型，或模型会话已过期');
  }
}

async function requestSafely<T>(request: () => Promise<T>, signal?: AbortSignal): Promise<T> {
  try {
    signal?.throwIfAborted();
    const result = await request();
    signal?.throwIfAborted();
    return result;
  } catch (error) {
    if (signal?.aborted || (error instanceof DOMException && error.name === 'AbortError')) {
      throw new DOMException('已取消读取叠图模型', 'AbortError');
    }
    // Never surface request credentials, remote error bodies or fetch URLs in a user-facing error.
    const status = error instanceof ApiError ? error.status : 0;
    if (status === 401 || status === 403 || status === 410) {
      throw new ApiError('OVERLAY_SOURCE_NOT_AUTHORIZED', '无权查看此模型，或模型会话已过期', '', undefined, status);
    }
    if (error instanceof ApiError && error.code === 'BIM_LW_VIEWER_SOURCE_CHANGED') {
      throw new ApiError('OVERLAY_SOURCE_CHANGED', '选中的模型版本或产物已变化，请刷新列表', '', undefined, status);
    }
    throw new ApiError('OVERLAY_SOURCE_REQUEST_FAILED', '暂时无法授权此叠图模型，请稍后重试', '', undefined, status);
  }
}

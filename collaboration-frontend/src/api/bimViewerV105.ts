import type {
  ComponentPage,
  CreatePreviewShareRequest,
  ExtendPreviewShareRequest,
  ModelTimeline,
  PreviewShare,
  PreviewComponentPage,
  PreviewComponentProperties,
  PublicViewerContext,
  PublicViewerResourceCatalog,
  ViewerArtifactCatalog,
  ViewerLaunch,
  ViewerSession
} from '@zhuoyu/platform-contracts';
import {
  BIM_LW_VIEWER_SESSION_HEADER,
  PUBLIC_BIM_LW_PREVIEW_PATHS,
  collaborationBimLwModelTimelinePath,
  collaborationBimLwPreviewShareCollectionPath,
  collaborationBimLwPreviewShareExpiryPath,
  collaborationBimLwPreviewSharePath,
  collaborationBimLwViewerArtifactContentPath,
  collaborationBimLwViewerCatalogPath,
  collaborationBimLwViewerComponentsPath,
  collaborationBimLwViewerExchangePath,
  collaborationBimLwViewerLaunchPath,
  mobileBimLwViewerArtifactContentPath,
  mobileBimLwViewerCatalogPath,
  mobileBimLwViewerComponentsPath,
  publicBimLwPreviewComponentPropertiesPath,
  publicBimLwPreviewResourceContentPath
} from '@zhuoyu/platform-contracts';

import { ApiError, type ApiResponse, unwrapApiResponse } from '@/lib/api';
import { collaborationRequest } from '@/api/client';

export type EmployeeViewerSurface = 'mobile' | 'collaboration';
export type EmployeeViewerContext = {
  surface: EmployeeViewerSurface;
  projectId: string;
  sessionHandle: string;
};

type PageQuery = {
  search?: string;
  parentComponentRef?: string;
  pageSize?: number;
  cursor?: string;
};

export type ViewerBinaryResource = {
  handle: string;
  sizeBytes: number;
};

export async function createCollaborationViewerSession(
  projectId: string,
  modelId: string,
  revisionId: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<ViewerSession> {
  const launch = await collaborationRequest<ViewerLaunch>(
    collaborationBimLwViewerLaunchPath(projectId, modelId, revisionId),
    { method: 'POST' },
    fetcher
  );
  return collaborationRequest<ViewerSession>(
    collaborationBimLwViewerExchangePath(projectId),
    { method: 'POST', body: { launchCode: launch.launchCode } },
    fetcher
  );
}

export function readCollaborationModelTimeline(
  projectId: string,
  modelId: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<ModelTimeline> {
  return collaborationRequest<ModelTimeline>(
    collaborationBimLwModelTimelinePath(projectId, modelId),
    {},
    fetcher
  );
}

export function createCollaborationPreviewShare(
  projectId: string,
  modelId: string,
  revisionId: string,
  request: CreatePreviewShareRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<PreviewShare> {
  return collaborationRequest<PreviewShare>(
    collaborationBimLwPreviewShareCollectionPath(projectId, modelId, revisionId),
    { method: 'POST', body: request },
    fetcher
  );
}

export function extendCollaborationPreviewShare(
  projectId: string,
  shareId: string,
  request: ExtendPreviewShareRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<PreviewShare> {
  return collaborationRequest<PreviewShare>(
    collaborationBimLwPreviewShareExpiryPath(projectId, shareId),
    { method: 'PATCH', body: request },
    fetcher
  );
}

export function revokeCollaborationPreviewShare(
  projectId: string,
  shareId: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<void> {
  return collaborationRequest<void>(
    collaborationBimLwPreviewSharePath(projectId, shareId),
    { method: 'DELETE' },
    fetcher
  );
}

export function createEmployeeViewerGateway(
  context: EmployeeViewerContext,
  fetcher: typeof fetch = globalThis.fetch
) {
  const headers = () => ({
    Accept: 'application/json',
    [BIM_LW_VIEWER_SESSION_HEADER]: context.sessionHandle
  });
  return {
    resources: () => apiGet<ViewerArtifactCatalog>(
      context.surface === 'mobile'
        ? mobileBimLwViewerCatalogPath(context.projectId)
        : collaborationBimLwViewerCatalogPath(context.projectId),
      headers(), fetcher
    ),
    components: (query: Omit<PageQuery, 'parentComponentRef'> = {}) => apiGet<ComponentPage>(
      withQuery(
        context.surface === 'mobile'
          ? mobileBimLwViewerComponentsPath(context.projectId)
          : collaborationBimLwViewerComponentsPath(context.projectId),
        query
      ),
      headers(), fetcher
    ),
    resourceBytes: (resource: ViewerBinaryResource, signal?: AbortSignal) => readBytes(
      context.surface === 'mobile'
        ? mobileBimLwViewerArtifactContentPath(context.projectId, resource.handle)
        : collaborationBimLwViewerArtifactContentPath(context.projectId, resource.handle),
      resource.sizeBytes, headers(), 'same-origin', fetcher, signal
    )
  };
}

export function createPublicViewerGateway(
  fetcher: typeof fetch = globalThis.fetch
) {
  return {
    exchange: (shareToken: string) => apiRequest<PublicViewerContext>(
      PUBLIC_BIM_LW_PREVIEW_PATHS.exchange,
      { method: 'POST', body: JSON.stringify({ shareToken }) },
      fetcher
    ),
    context: () => apiRequest<PublicViewerContext>(
      PUBLIC_BIM_LW_PREVIEW_PATHS.context, {}, fetcher
    ),
    resources: () => apiRequest<PublicViewerResourceCatalog>(
      PUBLIC_BIM_LW_PREVIEW_PATHS.resources, {}, fetcher
    ),
    components: (query: PageQuery = {}) => apiRequest<PreviewComponentPage>(
      withQuery(PUBLIC_BIM_LW_PREVIEW_PATHS.components, query), {}, fetcher
    ),
    properties: (componentRef: string) => apiRequest<PreviewComponentProperties>(
      publicBimLwPreviewComponentPropertiesPath(componentRef), {}, fetcher
    ),
    resourceBytes: (resource: ViewerBinaryResource, signal?: AbortSignal) => readPublicResourceBytes(
      publicBimLwPreviewResourceContentPath(resource.handle), resource.sizeBytes,
      fetcher, signal
    )
  };
}

async function apiGet<T>(
  path: string,
  headers: HeadersInit,
  fetcher: typeof fetch
): Promise<T> {
  const response = await fetcher(path, {
    headers,
    credentials: 'same-origin',
    cache: 'no-store'
  });
  return readEnvelope<T>(response);
}

async function apiRequest<T>(
  path: string,
  options: Pick<RequestInit, 'method' | 'body'>,
  fetcher: typeof fetch
): Promise<T> {
  const response = await fetcher(path, {
    ...options,
    headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
    credentials: 'include',
    cache: 'no-store'
  });
  return readEnvelope<T>(response);
}

async function readEnvelope<T>(response: Response): Promise<T> {
  let payload: ApiResponse<T>;
  try {
    payload = await response.json() as ApiResponse<T>;
  } catch {
    throw new ApiError(`HTTP_${response.status}`, 'Viewer 服务返回了无法识别的数据');
  }
  return unwrapApiResponse(payload);
}

async function readBytes(
  path: string,
  expectedBytes: number,
  headers: HeadersInit,
  credentials: RequestCredentials,
  fetcher: typeof fetch,
  signal?: AbortSignal
): Promise<Uint8Array> {
  if (!Number.isSafeInteger(expectedBytes) || expectedBytes < 1 || expectedBytes > 1_073_741_824) {
    throw new Error('模型资源大小不在安全范围内');
  }
  const response = await fetcher(path, {
    headers,
    credentials,
    cache: 'no-store',
    redirect: 'error',
    signal
  });
  if ([401, 403, 410].includes(response.status)) {
    throw new Error('模型查看会话已失效，请重新打开');
  }
  if (!response.ok) throw new Error('模型资源暂时无法读取');
  const declared = Number(response.headers.get('content-length'));
  if (Number.isFinite(declared) && declared > expectedBytes) {
    throw new Error('模型资源与已签发版本不一致');
  }
  const bytes = new Uint8Array(await response.arrayBuffer());
  if (bytes.byteLength < 1 || bytes.byteLength > expectedBytes) {
    throw new Error('模型资源与已签发版本不一致');
  }
  return bytes;
}

async function readPublicResourceBytes(
  path: string,
  expectedBytes: number,
  fetcher: typeof fetch,
  signal?: AbortSignal
): Promise<Uint8Array> {
  if (!Number.isSafeInteger(expectedBytes) || expectedBytes < 1 || expectedBytes > 1_073_741_824) {
    throw new Error('模型资源大小不在安全范围内');
  }
  try {
    const primary = await fetcher(path, {
      credentials: 'same-origin',
      cache: 'no-store',
      redirect: 'follow',
      signal
    });
    if (!primary.redirected && [401, 403, 410].includes(primary.status)) {
      throw new Error('模型查看会话已失效，请重新打开');
    }
    if (primary.ok) {
      const declared = Number(primary.headers.get('content-length'));
      if (!Number.isFinite(declared) || declared <= expectedBytes) {
        const bytes = new Uint8Array(await primary.arrayBuffer());
        if (bytes.byteLength >= 1 && bytes.byteLength <= expectedBytes) {
          return bytes;
        }
      }
    }
  } catch (error) {
    if (signal?.aborted || (error instanceof Error && error.message === '模型查看会话已失效，请重新打开')) {
      throw error;
    }
    // COS 307直连出现跨域、网络或流校验异常时，自动回退同源 ?delivery=local 本地流读取
  }
  const separator = path.includes('?') ? '&' : '?';
  return readBytes(`${path}${separator}delivery=local`, expectedBytes, {}, 'same-origin', fetcher, signal);
}

function withQuery(path: string, query: PageQuery): string {
  const params = new URLSearchParams();
  if (query.parentComponentRef) params.set('parentComponentRef', query.parentComponentRef);
  if (query.search) params.set('search', query.search);
  if (query.pageSize) params.set('pageSize', String(query.pageSize));
  if (query.cursor) params.set('cursor', query.cursor);
  const encoded = params.toString();
  return encoded ? `${path}?${encoded}` : path;
}

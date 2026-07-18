import {
  ApiError,
  collaborationHeaders,
  type ApiResponse,
  unwrapApiResponse
} from '@/lib/api';

export type CollaborationRequestOptions = {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH';
  body?: unknown;
  workspaceToken?: string;
};

export async function collaborationRequest<T>(
  path: string,
  options: CollaborationRequestOptions = {},
  fetcher: typeof fetch = globalThis.fetch
): Promise<T> {
  const response = await fetcher(path, {
    method: options.method ?? 'GET',
    headers: collaborationHeaders(options.workspaceToken),
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
    credentials: 'same-origin',
    cache: 'no-store'
  });

  let payload: ApiResponse<T>;
  try {
    payload = (await response.json()) as ApiResponse<T>;
  } catch {
    throw new ApiError(
      response.ok ? 'COLLAB_RESPONSE_INVALID' : `HTTP_${response.status}`,
      response.ok ? '服务返回了无法识别的数据' : '协同服务暂时无法访问'
    );
  }

  if (!payload || typeof payload.code !== 'string') {
    throw new ApiError('COLLAB_RESPONSE_INVALID', '服务返回了无法识别的数据');
  }
  return unwrapApiResponse(payload);
}

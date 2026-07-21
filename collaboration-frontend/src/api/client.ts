import {
  ApiError,
  collaborationHeaders,
  type ApiResponse,
  unwrapApiResponse
} from '@/lib/api';
import {
  COLLABORATION_SESSION_HEADER,
  COLLABORATION_UPLOAD_TICKET_HEADER
} from '@/types/protocol';

export type CollaborationRequestOptions = {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
  body?: unknown;
  workspaceToken?: string;
};

export type CollaborationRawPutOptions = {
  workspaceToken: string;
  uploadTicket: string;
  contentType?: string;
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
  return readApiResponse<T>(response);
}

export async function collaborationRawPut<T>(
  path: string,
  body: BodyInit,
  options: CollaborationRawPutOptions,
  fetcher: typeof fetch = globalThis.fetch
): Promise<T> {
  const headers = new Headers({
    Accept: 'application/json',
    'Content-Type': options.contentType
      || (body instanceof Blob ? body.type : '')
      || 'application/octet-stream',
    [COLLABORATION_SESSION_HEADER]: options.workspaceToken,
    [COLLABORATION_UPLOAD_TICKET_HEADER]: options.uploadTicket
  });
  const response = await fetcher(path, {
    method: 'PUT',
    headers,
    body,
    credentials: 'same-origin',
    cache: 'no-store'
  });

  return readApiResponse<T>(response);
}

async function readApiResponse<T>(response: Response): Promise<T> {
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

import {
  ApiError,
  collaborationHeaders,
  type ApiResponse,
  unwrapApiResponse
} from '@/lib/api';
import {
  clearCollaborationCsrf,
  getCollaborationCsrf,
  setCollaborationCsrf
} from '@/lib/session';
import {
  COLLABORATION_CSRF_HEADER,
  COLLABORATION_UPLOAD_TICKET_HEADER
} from '@/types/protocol';
import type { CollaborationCsrfToken } from '@/types/collaboration';

type CollaborationMethod = 'GET' | 'HEAD' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';

export type CollaborationRequestOptions = {
  method?: CollaborationMethod;
  body?: unknown;
  csrf?: 'required' | 'omit';
  signal?: AbortSignal;
  idempotencyKey?: string;
  headers?: HeadersInit;
};

export type CollaborationRawPutOptions = {
  uploadTicket: string;
  contentType?: string;
};

export type CollaborationBinaryPutOptions = {
  contentType?: string;
  headers?: HeadersInit;
  signal?: AbortSignal;
};

export async function collaborationRequest<T>(
  path: string,
  options: CollaborationRequestOptions = {},
  fetcher: typeof fetch = globalThis.fetch
): Promise<T> {
  const method = options.method ?? 'GET';
  const csrfToken = isUnsafeMethod(method)
    && options.csrf !== 'omit'
    ? getCollaborationCsrf()?.csrfToken
    : undefined;
  const serializedBody = options.body === undefined
    ? undefined
    : JSON.stringify(options.body);
  const response = await fetcher(path, {
    method,
    headers: requestHeaders(csrfToken, options.idempotencyKey, options.headers),
    body: serializedBody,
    signal: options.signal,
    credentials: 'include',
    cache: 'no-store'
  });
  try {
    return await readApiResponse<T>(response);
  } catch (error) {
    if (!shouldRetryAfterCsrfFailure(error, method, options.csrf)) {
      throw error;
    }
  }

  const refreshedCsrf = await bootstrapCollaborationCsrf(fetcher);
  const retryResponse = await fetcher(path, {
    method,
    headers: requestHeaders(
      refreshedCsrf.csrfToken,
      options.idempotencyKey,
      options.headers
    ),
    body: serializedBody,
    signal: options.signal,
    credentials: 'include',
    cache: 'no-store'
  });
  return readApiResponse<T>(retryResponse);
}

function requestHeaders(
  csrfToken?: string,
  idempotencyKey?: string,
  additional?: HeadersInit
): Headers {
  const headers = collaborationHeaders({ csrfToken });
  new Headers(additional).forEach((value, key) => headers.set(key, value));
  if (idempotencyKey) {
    headers.set('Idempotency-Key', idempotencyKey);
  }
  return headers;
}

export async function bootstrapCollaborationCsrf(
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationCsrfToken> {
  const response = await fetcher('/api/collaboration/auth/csrf:bootstrap', {
    method: 'POST',
    headers: collaborationHeaders(),
    credentials: 'include',
    cache: 'no-store'
  });
  const csrf = await readApiResponse<CollaborationCsrfToken>(response);
  if (
    typeof csrf?.csrfToken !== 'string'
    || csrf.csrfToken.length === 0
    || typeof csrf.expiresAt !== 'string'
    || !Number.isFinite(Date.parse(csrf.expiresAt))
  ) {
    clearCollaborationCsrf();
    throw new ApiError(
      'COLLAB_RESPONSE_INVALID',
      '协同服务未返回有效的 CSRF 凭据'
    );
  }
  setCollaborationCsrf(csrf);
  return csrf;
}

export async function collaborationRawPut<T>(
  path: string,
  body: BodyInit,
  options: CollaborationRawPutOptions,
  fetcher: typeof fetch = globalThis.fetch
): Promise<T> {
  const csrfToken = getCollaborationCsrf()?.csrfToken;
  const response = await fetcher(path, {
    method: 'PUT',
    headers: rawPutHeaders(body, options, csrfToken),
    body,
    credentials: 'include',
    cache: 'no-store'
  });

  try {
    return await readApiResponse<T>(response);
  } catch (error) {
    if (!shouldRetryAfterCsrfFailure(error, 'PUT', 'required')) {
      throw error;
    }
  }

  const refreshedCsrf = await bootstrapCollaborationCsrf(fetcher);
  const retryResponse = await fetcher(path, {
    method: 'PUT',
    headers: rawPutHeaders(body, options, refreshedCsrf.csrfToken),
    body,
    credentials: 'include',
    cache: 'no-store'
  });
  return readApiResponse<T>(retryResponse);
}

export async function collaborationBinaryPut<T>(
  path: string,
  body: BodyInit,
  options: CollaborationBinaryPutOptions = {},
  fetcher: typeof fetch = globalThis.fetch
): Promise<T> {
  const send = async (csrfToken?: string): Promise<T> => {
    const headers = new Headers(options.headers);
    headers.set(
      'Content-Type',
      options.contentType
        || (body instanceof Blob ? body.type : '')
        || 'application/octet-stream'
    );
    headers.set('Accept', 'application/json');
    if (csrfToken) headers.set(COLLABORATION_CSRF_HEADER, csrfToken);
    const response = await fetcher(path, {
      method: 'PUT',
      headers,
      body,
      signal: options.signal,
      credentials: 'include',
      cache: 'no-store'
    });
    return readApiResponse<T>(response);
  };

  try {
    return await send(getCollaborationCsrf()?.csrfToken);
  } catch (error) {
    if (!shouldRetryAfterCsrfFailure(error, 'PUT', 'required')) throw error;
  }
  const refreshedCsrf = await bootstrapCollaborationCsrf(fetcher);
  return send(refreshedCsrf.csrfToken);
}

export async function readApiResponse<T>(response: Response): Promise<T> {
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
  return unwrapApiResponse(payload, response.status);
}

function isUnsafeMethod(method: CollaborationMethod): boolean {
  return method === 'POST'
    || method === 'PUT'
    || method === 'PATCH'
    || method === 'DELETE';
}

function shouldRetryAfterCsrfFailure(
  error: unknown,
  method: CollaborationMethod,
  csrfMode: CollaborationRequestOptions['csrf']
): boolean {
  return csrfMode !== 'omit'
    && isUnsafeMethod(method)
    && error instanceof ApiError
    && error.code === 'COLLABORATION_CSRF_INVALID';
}

function rawPutHeaders(
  body: BodyInit,
  options: CollaborationRawPutOptions,
  csrfToken?: string
): Headers {
  const headers = new Headers({
    Accept: 'application/json',
    'Content-Type': options.contentType
      || (body instanceof Blob ? body.type : '')
      || 'application/octet-stream',
    [COLLABORATION_UPLOAD_TICKET_HEADER]: options.uploadTicket
  });
  if (csrfToken) {
    headers.set(COLLABORATION_CSRF_HEADER, csrfToken);
  }
  return headers;
}

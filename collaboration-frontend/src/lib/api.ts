import type { ApiResponse } from '@/types/collaboration';

export type { ApiResponse } from '@/types/collaboration';

export class ApiError<T = unknown> extends Error {
  readonly code: string;
  readonly traceId: string;
  readonly data?: T;
  readonly status: number;

  constructor(
    code: string,
    message: string,
    traceId = '',
    data?: T,
    status = 0
  ) {
    super(message || '请求未成功');
    this.name = 'ApiError';
    this.code = code;
    this.traceId = traceId;
    this.data = data;
    this.status = status;
  }
}

export function unwrapApiResponse<T>(response: ApiResponse<T>, status = 0): T {
  if (response.code !== 'OK') {
    throw new ApiError(
      response.code,
      response.message,
      response.traceId,
      response.data,
      status
    );
  }
  return response.data;
}

export type CollaborationHeaderOptions = {
  csrfToken?: string;
};

export function collaborationHeaders(
  options: CollaborationHeaderOptions = {}
): Headers {
  const headers = new Headers({
    Accept: 'application/json',
    'Content-Type': 'application/json'
  });
  if (options.csrfToken) {
    headers.set('X-CSRF-Token', options.csrfToken);
  }
  return headers;
}

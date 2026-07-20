import type { ApiResponse } from '@/types/collaboration';

export type { ApiResponse } from '@/types/collaboration';

export class ApiError<T = unknown> extends Error {
  readonly code: string;
  readonly traceId: string;
  readonly data?: T;

  constructor(code: string, message: string, traceId = '', data?: T) {
    super(message || '请求未成功');
    this.name = 'ApiError';
    this.code = code;
    this.traceId = traceId;
    this.data = data;
  }
}

export function unwrapApiResponse<T>(response: ApiResponse<T>): T {
  if (response.code !== 'OK') {
    throw new ApiError(response.code, response.message, response.traceId, response.data);
  }
  return response.data;
}

export function collaborationHeaders(sessionToken?: string): Headers {
  const headers = new Headers({
    Accept: 'application/json',
    'Content-Type': 'application/json'
  });
  if (sessionToken) {
    headers.set('X-Collaboration-Session', sessionToken);
  }
  return headers;
}

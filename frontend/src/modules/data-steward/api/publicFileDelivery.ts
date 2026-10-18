import type { ApiResponse } from '@/modules/core/api/types';

const PUBLIC_SHARE_UNAVAILABLE_MESSAGE = '分享服务暂时不可用，请稍后重试';
const TRANSIENT_GATEWAY_STATUSES = new Set([502, 503, 504]);
const PUBLIC_REQUEST_ATTEMPTS = 2;
const PUBLIC_REQUEST_RETRY_DELAY_MS = 150;

export type PublicFileShareState =
  | 'PENDING_CACHE'
  | 'PREPARATION_FAILED'
  | 'ACTIVE'
  | 'REVOKED'
  | 'EXPIRED'
  | 'EXHAUSTED'
  | 'SOURCE_INVALID';

export interface PublicFileShareSummary {
  shareId: string;
  fileName: string;
  sizeBytes: number;
  mimeType: string | null;
  expiresAt: string | null;
  remainingDownloads: number;
  state: PublicFileShareState;
  codeRequired: boolean;
  cacheState: 'NOT_CACHED' | 'QUEUED' | 'UPLOADING' | 'VERIFYING' | 'READY'
    | 'EVICTABLE' | 'EVICTING' | 'DELETED' | 'FAILED';
  uploadedBytes: number;
  totalBytes: number;
  progressPercent: number | null;
  lastProgressAt: string | null;
  activatedAt: string | null;
}

export interface PublicFileShareAccessSession {
  accessSessionId: string;
  shareId: string;
  fileName: string;
  sizeBytes: number;
  mimeType: string | null;
  expiresAt: string;
}

export interface PublicFileShareDownloadSession {
  downloadSessionId: string;
  shareId: string;
  downloadUrl: string;
  expiresAt: string;
  rangeSupported: boolean;
  countedDownload: boolean;
  remainingDownloads: number;
}

export class PublicFileDeliveryError extends Error {
  constructor(
    message: string,
    readonly code: string,
    readonly status: number,
    readonly traceId: string | null
  ) {
    super(message);
    this.name = 'PublicFileDeliveryError';
  }
}

export function normalizeExtractCode(value: string): string | null {
  const normalized = value.trim();
  return /^\d{6}$/.test(normalized) ? normalized : null;
}

export function readPublicFileShare(
  shareToken: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<PublicFileShareSummary> {
  return publicRequest(
    `/api/public/file-shares/${encodeURIComponent(requireShareToken(shareToken))}`,
    {},
    fetcher
  );
}

export function createPublicFileShareAccessSession(
  shareToken: string,
  extractCode: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<PublicFileShareAccessSession> {
  const normalizedCode = normalizeExtractCode(extractCode);
  if (!normalizedCode) throw new TypeError('请输入 6 位数字提取码');
  return publicRequest(
    `/api/public/file-shares/${encodeURIComponent(requireShareToken(shareToken))}/access-sessions`,
    {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ extractCode: normalizedCode })
    },
    fetcher
  );
}

export function createPublicFileShareDownloadSession(
  shareToken: string,
  accessSessionId: string,
  idempotencyKey: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<PublicFileShareDownloadSession> {
  const accessId = accessSessionId.trim();
  const requestKey = idempotencyKey.trim();
  if (!accessId || !requestKey) throw new TypeError('下载会话参数无效');
  return publicRequest(
    `/api/public/file-shares/${encodeURIComponent(requireShareToken(shareToken))}`
      + `/access-sessions/${encodeURIComponent(accessId)}/download-sessions`,
    {
      method: 'POST',
      headers: { 'Idempotency-Key': requestKey }
    },
    fetcher
  );
}

async function publicRequest<T>(
  path: string,
  init: RequestInit,
  fetcher: typeof fetch
): Promise<T> {
  for (let attempt = 1; attempt <= PUBLIC_REQUEST_ATTEMPTS; attempt += 1) {
    let response: Response;
    try {
      response = await fetcher(path, {
        ...init,
        credentials: 'omit',
        cache: 'no-store',
        redirect: 'error',
        referrerPolicy: 'no-referrer',
        headers: {
          Accept: 'application/json',
          'Cache-Control': 'no-store',
          ...init.headers
        }
      });
    } catch {
      if (attempt < PUBLIC_REQUEST_ATTEMPTS) {
        await retryDelay();
        continue;
      }
      throw unavailableResponse(0);
    }
    if (TRANSIENT_GATEWAY_STATUSES.has(response.status)) {
      if (attempt < PUBLIC_REQUEST_ATTEMPTS) {
        await retryDelay();
        continue;
      }
      throw unavailableResponse(response.status);
    }
    const payload = await readPayload<T>(response);
    if (!response.ok || payload.code !== 'OK') {
      throw new PublicFileDeliveryError(
        payload.message || '文件分享暂时无法访问',
        payload.code || 'PUBLIC_FILE_SHARE_FAILED',
        response.status,
        payload.traceId || null
      );
    }
    return payload.data;
  }
  throw unavailableResponse(0);
}

function retryDelay(): Promise<void> {
  return new Promise(resolve => globalThis.setTimeout(resolve, PUBLIC_REQUEST_RETRY_DELAY_MS));
}

async function readPayload<T>(response: Response): Promise<ApiResponse<T>> {
  const contentType = response.headers.get('Content-Type')?.toLowerCase() ?? '';
  if (!contentType.includes('application/json') && !contentType.includes('+json')) {
    throw unavailableResponse(response.status);
  }

  let body: string;
  try {
    body = await response.text();
  } catch {
    throw unavailableResponse(response.status);
  }
  if (!body.trim()) throw unavailableResponse(response.status);

  let payload: unknown;
  try {
    payload = JSON.parse(body);
  } catch {
    throw unavailableResponse(response.status);
  }
  if (!isApiResponse<T>(payload)) throw unavailableResponse(response.status);
  return payload;
}

function isApiResponse<T>(value: unknown): value is ApiResponse<T> {
  if (!value || typeof value !== 'object') return false;
  const candidate = value as Record<string, unknown>;
  return typeof candidate.code === 'string'
    && typeof candidate.message === 'string'
    && 'data' in candidate;
}

function unavailableResponse(status: number): PublicFileDeliveryError {
  return new PublicFileDeliveryError(
    PUBLIC_SHARE_UNAVAILABLE_MESSAGE,
    'PUBLIC_FILE_SHARE_UNAVAILABLE',
    status,
    null
  );
}

function requireShareToken(value: string): string {
  const token = value.trim();
  if (!/^[A-Za-z0-9_-]{32,128}$/.test(token)) {
    throw new TypeError('分享地址无效');
  }
  return token;
}

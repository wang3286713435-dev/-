import {
  collaborationOfficeUploadGrantPath,
  officeUploadPartPath,
  type OfficeUploadGrant
} from '@zhuoyu/platform-contracts';
import { ApiError } from '@/lib/api';
import { binaryPutWithProgress, collaborationBinaryPut, collaborationRequest, readApiResponse, type CollaborationBinaryPutOptions } from './client';

export const TEMP_IFC_INTRANET_REQUIRED_MESSAGE =
  '临时项目 IFC 模型当前仅支持公司内网快速通道上传，暂不支持外网上传。';

export type OfficeUploadPutOptions = CollaborationBinaryPutOptions & {
  requireOfficeRoute?: boolean;
};

const officeOrigin = 'https://files-lan.zhuoyusmart.top';
const partPath = /^\/api\/collaboration\/projects\/([1-9]\d*)\/files-v2\/uploads\/([A-Za-z0-9_-]{1,128})\/entries\/([1-9]\d*)\/parts\/([1-9]\d*)$/;

export function isLocalIntranetOrigin(origin: string | undefined): boolean {
  if (!origin) return false;
  try {
    const host = new URL(origin).hostname.toLowerCase();
    if (host === 'localhost' || host === '127.0.0.1' || host === '[::1]' || host === '::1') return true;
    const ipv4 = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(host);
    if (!ipv4) return false;
    const [a, b] = [Number(ipv4[1]), Number(ipv4[2])];
    return a === 10
      || (a === 192 && b === 168)
      || (a === 172 && b >= 16 && b <= 31);
  } catch {
    return false;
  }
}

// Discover uploads separately from downloads: an older, download-only gateway
// is a valid public-route fallback. Ordinary page visits never run this probe.
export function createOfficeUploadTransport(
  fetcher: typeof fetch,
  enabled = () => globalThis.location?.origin === 'https://collab.zhuoyusmart.top',
  sameOrigin = () => isLocalIntranetOrigin(globalThis.location?.origin)
) {
  let officeReady = false;
  let nextProbe = 0;
  let probing: Promise<boolean> | undefined;
  const grants = new Map<string, { expires: number; value: Promise<OfficeUploadGrant> }>();
  const crossOrigin: RequestInit = {
    mode: 'cors', credentials: 'omit', redirect: 'error', cache: 'no-store', referrerPolicy: 'no-referrer'
  };
  function rememberRoute(ready: boolean) {
    officeReady = ready;
    nextProbe = Date.now() + (ready ? 60000 : 12000);
    return ready;
  }
  function probe(): Promise<boolean> {
    if (!enabled()) return Promise.resolve(false);
    if (nextProbe > Date.now()) return Promise.resolve(officeReady);
    if (!probing) {
      probing = fetcher(officeOrigin + '/.well-known/datahub-upload-route', {
        ...crossOrigin, signal: AbortSignal.timeout(3500)
      }).then(r => rememberRoute(r.status === 204 && r.headers.get('X-Zhuoyu-File-Route') === 'office-upload-v1'),
        () => rememberRoute(false)).finally(() => { probing = undefined; });
    }
    return probing;
  }
  function sessionGrant(grantPath: string): Promise<OfficeUploadGrant> {
    const cached = grants.get(grantPath);
    if (cached && cached.expires > Date.now() + 2000) return cached.value;
    // A newly granted session can displace only a local cache entry; the
    // server-side upload and its already stored parts survive eviction.
    if (!cached && grants.size >= 32) grants.delete(grants.keys().next().value!);
    const entry = { expires: Infinity, value: collaborationRequest<OfficeUploadGrant>(
      grantPath, { method: 'POST' }, fetcher
    ).then(grant => {
      const expiry = Date.parse(grant?.expiresAt);
      if (!grant?.grant || typeof grant.grant !== 'string' || !Number.isFinite(expiry) || expiry <= Date.now()) {
        throw new ApiError('COLLAB_RESPONSE_INVALID', '内网上传凭证无效，请重试');
      }
      entry.expires = expiry;
      return grant;
    }).catch(error => {
      if (grants.get(grantPath) === entry) grants.delete(grantPath);
      throw error;
    }) };
    grants.set(grantPath, entry);
    return entry.value;
  }
  async function put<T>(path: string, body: Blob, options: OfficeUploadPutOptions): Promise<T> {
    const useSameOrigin = sameOrigin();
    const requireOfficeRoute = options.requireOfficeRoute === true && (enabled() || useSameOrigin);
    const publicPut = () => {
      if (requireOfficeRoute) {
        return Promise.reject(
          new ApiError('TEMP_IFC_INTRANET_REQUIRED', TEMP_IFC_INTRANET_REQUIRED_MESSAGE, '', undefined, 403)
        );
      }
      return collaborationBinaryPut<T>(path, body, options, fetcher);
    };
    options.signal?.throwIfAborted();
    const target = partPath.exec(path);
    if (!target || (!useSameOrigin && !await probe())) return publicPut();
    const [, projectId, sessionId, entryOrdinalRaw, partNumberRaw] = target;
    const grantPath = collaborationOfficeUploadGrantPath(projectId, sessionId);
    const partSuffix = officeUploadPartPath(
      projectId,
      sessionId,
      Number(entryOrdinalRaw),
      Number(partNumberRaw)
    );
    const originPrefix = useSameOrigin
      ? (globalThis.location?.origin ?? '')
      : officeOrigin;
    const url = originPrefix + partSuffix;
    for (let attempt = 0; ; attempt++) {
      options.signal?.throwIfAborted();
      const grant = await sessionGrant(grantPath);
      options.signal?.throwIfAborted();
      const headers = new Headers({ Accept: 'application/json', 'Content-Type': 'application/octet-stream',
        'X-Zhuoyu-Upload-Grant': grant.grant });
      const partHeaders = new Headers(options.headers);
      for (const name of ['X-Upload-Part-Checksum', 'X-Upload-Content-Type']) {
        const value = partHeaders.get(name);
        if (value) headers.set(name, value);
      }
      let response: Pick<Response, 'ok' | 'status' | 'json' | 'headers'>;
      try {
        response = options.onUploadProgress && fetcher === globalThis.fetch && typeof XMLHttpRequest === 'function'
          ? await binaryPutWithProgress(url, body, headers, options.onUploadProgress, options.signal, 'omit')
          : await fetcher(url, { ...crossOrigin, method: 'PUT', body, headers, signal: options.signal });
      } catch (error) {
        options.signal?.throwIfAborted();
        if (!(error instanceof TypeError)) throw error;
        if (!useSameOrigin) rememberRoute(false);
        // The response can be lost after the server committed the part. Replay
        // the exact same session, ordinal, part and checksum for idempotency.
        return publicPut();
      }
      if (!useSameOrigin && [502, 503, 504].includes(response.status) && !response.headers.get('Content-Type')?.includes('json')) {
        rememberRoute(false);
        return publicPut();
      }
      try {
        return await readApiResponse<T>(response);
      } catch (error) {
        if (attempt !== 0 || !(error instanceof ApiError) || error.code !== 'OFFICE_UPLOAD_GRANT_EXPIRED' || error.status !== 410) throw error;
        // Another part may already have replaced the expired grant.
        const current = grants.get(grantPath);
        if (current && await current.value === grant && grants.get(grantPath) === current) grants.delete(grantPath);
      }
    }
  }
  return { probe, put };
}

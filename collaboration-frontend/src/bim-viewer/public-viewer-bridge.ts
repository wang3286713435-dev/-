import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import type { PublicViewerContext, ViewerArtifactCode } from '@zhuoyu/platform-contracts';
import { BIM_LW_VIEWER_SESSION_HEADER } from '@zhuoyu/platform-contracts';
import { createPublicViewerGateway, type ViewerBinaryResource } from '@/api/bimViewerV105';
import type { ProjectSingleViewerCapability } from '@/api/project-single-viewer-bootstrap';
import { employeeViewerReleaseInput } from '@/lib/employee-viewer-release-input';

export type PublicUnifiedViewerAccessValidity = Readonly<{
  expiresAtUnix: number;
  serverNowUnix: number;
}>;

export type PublicViewerGeometryUnit = Readonly<{
  evidence: 'CONVERTER_GEOMETRY_FRAME';
  symbol: string;
  metersPerUnit: number;
  fragmentSha256: string;
}>;

export type PublicViewerManifestArtifact = Readonly<{
  resourceHandle: string;
  artifactCode: string;
  contentType: string;
  sizeBytes: number;
  checksum?: string | null;
  directUrl?: string | null;
}>;

export type PublicViewerManifestResponse = Readonly<{
  projectId: string;
  shareHandle: string;
  modelName: string;
  versionLabel: string;
  expiresAt: string;
  serverNow?: string;
  geometryUnit?: PublicViewerGeometryUnit | null;
  artifacts: ReadonlyArray<PublicViewerManifestArtifact>;
}>;

export type PublicOverlayMemberManifest = Readonly<{
  key: string;
  name: string;
  discipline: string;
  disciplineCode?: string | null;
  fileName: string;
  modelId: string;
  revisionId: string;
  sourceSha256: string;
  isReference: boolean;
  visibleDefault: boolean;
  alignmentMode: string;
  alignmentTransform?: Record<string, unknown> | null;
  autoTransform?: Record<string, unknown> | null;
  diagnostic?: Record<string, unknown> | null;
  geometryUnit?: PublicViewerGeometryUnit | null;
  artifacts: ReadonlyArray<PublicViewerManifestArtifact>;
}>;

export type PublicOverlayManifestResponse = Readonly<{
  mode: 'FEDERATION';
  projectId: string;
  overlayHandle: string;
  shareHandle: string;
  modelName: string;
  versionLabel: string;
  expiresAt: string;
  serverNow?: string;
  coordinateSystemKey: string;
  members: ReadonlyArray<PublicOverlayMemberManifest>;
}>;

export type PreparedPublicUnifiedViewer = Readonly<{
  title: string;
  buildId: string;
  projectId?: string;
  context?: PublicViewerContext;
  sampleFetch: typeof fetch;
  geometryUnit?: PublicViewerGeometryUnit;
  accessValidity?: PublicUnifiedViewerAccessValidity;
  isFederation?: boolean;
  overlayHandle?: string;
  previewSessionToken?: string;
}>;

export type PublicViewerGatewayLike = Readonly<{
  exchange: (shareToken: string) => Promise<PublicViewerContext>;
  resources: () => Promise<{
    resources: ReadonlyArray<{
      artifactCode: ViewerArtifactCode | string;
      resourceHandle: string;
      sizeBytes: number;
      contentType?: string;
    }>;
  }>;
  resourceBytes: (resource: ViewerBinaryResource, signal?: AbortSignal) => Promise<Uint8Array>;
}>;

const encoder = new TextEncoder();

const MINIMAL_COMPONENT_INDEX = encoder.encode(
  JSON.stringify({
    schemaVersion: 'bim-lw-component-index/1',
    sourceSystem: 'IFC_GLOBAL_ID',
    components: []
  })
);
const MINIMAL_RELATIONS = encoder.encode(
  JSON.stringify({
    schemaVersion: 'bim-lw-relations/1',
    relations: []
  })
);
const MINIMAL_PROPERTIES = encoder.encode(
  JSON.stringify({
    schemaVersion: 'bim-lw-properties/1',
    records: []
  })
);
const MINIMAL_MODEL_METADATA = encoder.encode(
  JSON.stringify({
    schemaVersion: 'bim-lw-model-metadata/1',
    lengthUnit: 'UNKNOWN'
  })
);

export async function sha256HexBytes(bytes: Uint8Array): Promise<string> {
  if (bytes.byteLength >= 65_536 && globalThis.crypto?.subtle) {
    try {
      const digestInput = new Uint8Array(bytes);
      const digest = await globalThis.crypto.subtle.digest('SHA-256', digestInput);
      return bytesToHex(new Uint8Array(digest));
    } catch {
      // Fall through to pure-JS SHA-256 (e.g. non-secure HTTP LAN origin).
    }
  }
  return bytesToHex(sha256(bytes));
}

function buildAccessValidity(
  expiresAt: string | null | undefined,
  nowMs: number
): PublicUnifiedViewerAccessValidity | undefined {
  if (!expiresAt) return undefined;
  const expiresMs = Date.parse(expiresAt);
  if (!Number.isFinite(expiresMs) || expiresMs <= nowMs) return undefined;
  return Object.freeze({
    expiresAtUnix: Math.floor(expiresMs / 1000),
    serverNowUnix: Math.floor(nowMs / 1000)
  });
}

function toBytesResponse(bytes: Uint8Array, contentType: string): Response {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  return new Response(copy, {
    status: 200,
    headers: {
      'Content-Type': contentType,
      'Content-Length': String(copy.byteLength)
    }
  });
}

function requestPathname(input: RequestInfo | URL): string {
  const raw = typeof input === 'string'
    ? input
    : input instanceof URL
      ? input.href
      : input.url;
  try {
    return new URL(raw, 'https://viewer.local').pathname;
  } catch {
    return raw;
  }
}

type SamplePropertiesSource =
  | { bytes: Uint8Array }
  | { sizeBytes: number; load: () => Promise<Uint8Array> };

async function buildSampleManifestAndFetch(
  artifacts: {
    fragmentBytes: Uint8Array;
    componentIndexBytes: Uint8Array;
    relationsBytes: Uint8Array;
    properties: SamplePropertiesSource;
    metadataBytes: Uint8Array;
  },
  signal?: AbortSignal
): Promise<typeof fetch> {
  const { fragmentBytes, componentIndexBytes, relationsBytes, properties, metadataBytes } = artifacts;
  const [fragmentSha, componentIndexSha, relationsSha, propertiesSha, metadataSha] =
    await Promise.all([
      sha256HexBytes(fragmentBytes),
      sha256HexBytes(componentIndexBytes),
      sha256HexBytes(relationsBytes),
      'bytes' in properties ? sha256HexBytes(properties.bytes) : Promise.resolve('0'.repeat(64)),
      sha256HexBytes(metadataBytes)
    ]);
  signal?.throwIfAborted();

  const propertiesSizeBytes = 'bytes' in properties ? properties.bytes.byteLength : properties.sizeBytes;
  const manifest = {
    profile: 'BIM_VIEW',
    publicationState: 'CANDIDATE_UNBOUND',
    source: {
      checksum: fragmentSha,
      sizeBytes: fragmentBytes.byteLength,
      ifcSchema: 'IFC4'
    },
    artifacts: [
      { slot: 'FRAGMENTS_MODEL', path: 'model.frag', sizeBytes: fragmentBytes.byteLength, checksum: fragmentSha },
      { slot: 'COMPONENT_INDEX', path: 'component-index.json', sizeBytes: componentIndexBytes.byteLength, checksum: componentIndexSha },
      { slot: 'RELATIONS', path: 'relations.json', sizeBytes: relationsBytes.byteLength, checksum: relationsSha },
      { slot: 'PROPERTIES', path: 'properties.json', sizeBytes: propertiesSizeBytes, checksum: propertiesSha },
      { slot: 'MODEL_METADATA', path: 'model-metadata.json', sizeBytes: metadataBytes.byteLength, checksum: metadataSha }
    ]
  };
  const manifestBytes = encoder.encode(JSON.stringify(manifest));

  const files = new Map<string, { bytes: Uint8Array; contentType: string }>([
    ['/assets/manifest.json', { bytes: manifestBytes, contentType: 'application/json' }],
    ['/assets/model.frag', { bytes: fragmentBytes, contentType: 'application/octet-stream' }],
    ['/assets/component-index.json', { bytes: componentIndexBytes, contentType: 'application/json' }],
    ['/assets/relations.json', { bytes: relationsBytes, contentType: 'application/json' }],
    ['/assets/model-metadata.json', { bytes: metadataBytes, contentType: 'application/json' }]
  ]);
  if ('bytes' in properties) {
    files.set('/assets/properties.json', { bytes: properties.bytes, contentType: 'application/json' });
  }

  let pendingProperties: Promise<Uint8Array> | null = null;

  return async (input) => {
    signal?.throwIfAborted();
    const pathname = requestPathname(input);
    const entry = files.get(pathname);
    if (entry) {
      return toBytesResponse(entry.bytes, entry.contentType);
    }
    if (pathname === '/assets/properties.json' && 'load' in properties) {
      if (!pendingProperties) {
        pendingProperties = properties.load().catch((error) => {
          pendingProperties = null;
          throw error;
        });
      }
      const bytes = await pendingProperties;
      signal?.throwIfAborted();
      return toBytesResponse(bytes, 'application/json');
    }
    return new Response('Not Found', { status: 404 });
  };
}

export async function preparePublicUnifiedViewer(
  publicToken: string,
  options: {
    signal?: AbortSignal;
    gateway?: PublicViewerGatewayLike;
    nowMs?: number;
    onProgress?: (phase: string) => void;
  } = {}
): Promise<PreparedPublicUnifiedViewer> {
  const token = publicToken?.trim();
  if (!token) {
    throw new Error('公开预览链接无效或已被浏览器清除');
  }
  const signal = options.signal;
  signal?.throwIfAborted();
  const gateway = options.gateway ?? createPublicViewerGateway();
  options.onProgress?.('正在兑换安全预览会话…');
  const context = await gateway.exchange(token);
  signal?.throwIfAborted();

  options.onProgress?.('正在读取模型资源清单…');
  const catalog = await gateway.resources();
  signal?.throwIfAborted();

  const byCode = new Map(catalog.resources.map((item) => [item.artifactCode, item]));
  const fragmentItem = byCode.get('FRAGMENTS_MODEL');
  if (!fragmentItem) {
    throw new Error('该版本没有可用的轻量化几何');
  }

  async function readOptionalArtifact(code: string, fallbackBytes: Uint8Array): Promise<Uint8Array> {
    const item = byCode.get(code);
    if (!item || !Number.isSafeInteger(item.sizeBytes) || item.sizeBytes <= 0) {
      return fallbackBytes;
    }
    try {
      const bytes = await gateway.resourceBytes(
        { handle: item.resourceHandle, sizeBytes: item.sizeBytes },
        signal
      );
      signal?.throwIfAborted();
      return bytes.byteLength > 0 ? bytes : fallbackBytes;
    } catch (error) {
      if (signal?.aborted) throw error;
      if (error instanceof Error && error.message === '模型查看会话已失效，请重新打开') {
        throw error;
      }
      return fallbackBytes;
    }
  }

  options.onProgress?.('正在下载轻量化几何与构件索引…');
  const [fragmentBytes, componentIndexBytes, relationsBytes, metadataBytes] = await Promise.all([
    gateway.resourceBytes(
      { handle: fragmentItem.resourceHandle, sizeBytes: fragmentItem.sizeBytes },
      signal
    ),
    readOptionalArtifact('COMPONENT_INDEX', MINIMAL_COMPONENT_INDEX),
    readOptionalArtifact('RELATIONS', MINIMAL_RELATIONS),
    readOptionalArtifact('MODEL_METADATA', MINIMAL_MODEL_METADATA)
  ]);
  signal?.throwIfAborted();

  const propertiesItem = byCode.get('PROPERTIES');
  const properties: SamplePropertiesSource =
    propertiesItem && Number.isSafeInteger(propertiesItem.sizeBytes) && propertiesItem.sizeBytes > 0
      ? {
          sizeBytes: propertiesItem.sizeBytes,
          load: () =>
            gateway.resourceBytes(
              { handle: propertiesItem.resourceHandle, sizeBytes: propertiesItem.sizeBytes },
              signal
            )
        }
      : { bytes: MINIMAL_PROPERTIES };

  const sampleFetch = await buildSampleManifestAndFetch(
    { fragmentBytes, componentIndexBytes, relationsBytes, properties, metadataBytes },
    signal
  );

  const title = [context.modelName, context.versionLabel]
    .filter((value) => typeof value === 'string' && value.trim().length > 0)
    .join(' · ') || '轻量化模型预览';
  const accessValidity = buildAccessValidity(context.expiresAt, options.nowMs ?? Date.now());

  return Object.freeze({
    title,
    buildId: employeeViewerReleaseInput.buildId,
    context,
    sampleFetch,
    ...(accessValidity ? { accessValidity } : {})
  });
}

function isSha256Hex(value: unknown): value is string {
  return typeof value === 'string' && /^[a-f0-9]{64}$/.test(value);
}

const PREVIEW_SESSION_HEADER = 'X-Bim-Preview-Session';

function isDirectCosUrl(raw: unknown): raw is string {
  if (typeof raw !== 'string' || !raw.startsWith('https://')) return false;
  try {
    const parsed = new URL(raw);
    return parsed.protocol === 'https:' && parsed.username === '' && parsed.password === '' && !parsed.hash;
  } catch {
    return false;
  }
}

async function fetchPublicResourceStream(
  fetcher: typeof fetch,
  item: Pick<PublicViewerManifestArtifact, 'resourceHandle' | 'directUrl'>,
  previewSessionToken?: string,
  signal?: AbortSignal
): Promise<Response> {
  if (isDirectCosUrl(item.directUrl)) {
    try {
      const directRes = await fetcher(item.directUrl, {
        method: 'GET',
        mode: 'cors',
        credentials: 'omit',
        cache: 'default',
        signal
      });
      if (directRes.ok) {
        return directRes;
      }
    } catch (error) {
      if (signal?.aborted) throw error;
    }
  }
  const path = `/api/public/bim-lw/model-preview/session/resources/${encodeURIComponent(item.resourceHandle)}/content`;
  const headers: Record<string, string> = {};
  if (previewSessionToken) {
    headers[PREVIEW_SESSION_HEADER] = previewSessionToken;
  }
  const init: RequestInit = {
    method: 'GET',
    credentials: 'same-origin',
    cache: 'no-store',
    redirect: 'follow',
    ...(Object.keys(headers).length ? { headers } : {}),
    signal
  };
  let response: Response;
  try {
    response = await fetcher(path, init);
  } catch (error) {
    if (signal?.aborted) throw error;
    response = await fetcher(`${path}?delivery=local`, init);
  }
  if ([401, 403, 410].includes(response.status)) {
    throw new Error('模型查看会话已失效，请重新打开');
  }
  if (!response.ok) {
    response = await fetcher(`${path}?delivery=local`, init);
    if ([401, 403, 410].includes(response.status)) {
      throw new Error('模型查看会话已失效，请重新打开');
    }
  }
  return response;
}

export async function prepareFastPublicUnifiedViewer(
  publicToken: string,
  options: {
    signal?: AbortSignal;
    fetcher?: typeof fetch;
    nowMs?: number;
  } = {}
): Promise<PreparedPublicUnifiedViewer> {
  const token = publicToken?.trim();
  if (!token) {
    throw new Error('公开预览链接无效或已被浏览器清除');
  }
  const signal = options.signal;
  signal?.throwIfAborted();
  const fetcher = options.fetcher ?? globalThis.fetch;

  let previewSessionToken: string | undefined;
  let rawManifest: PublicViewerManifestResponse | PublicOverlayManifestResponse | null = null;

  // 1-round-trip fast path: exchange + manifest + COS presigned directUrls in a single request.
  const bootstrapRes = await fetcher('/api/public/bim-lw/model-preview/session/bootstrap', {
    method: 'POST',
    credentials: 'same-origin',
    cache: 'no-store',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify({ shareToken: token }),
    signal
  });
  if (bootstrapRes.ok) {
    const headerToken = bootstrapRes.headers.get(PREVIEW_SESSION_HEADER)?.trim();
    const envelope = (await bootstrapRes.json()) as {
      data?: { sessionToken?: string; manifest?: PublicViewerManifestResponse | PublicOverlayManifestResponse };
    };
    const bodyToken = envelope?.data?.sessionToken?.trim();
    previewSessionToken = bodyToken || headerToken || undefined;
    rawManifest = envelope?.data?.manifest ?? null;
  } else if ([401, 403, 410].includes(bootstrapRes.status)) {
    throw new Error('该公开预览链接无效或已过期');
  } else if (bootstrapRes.status !== 404 && bootstrapRes.status !== 405) {
    throw new Error('无法建立公开预览会话，请稍后重试');
  }

  if (!rawManifest) {
    signal?.throwIfAborted();
    const exchangeRes = await fetcher('/api/public/bim-lw/model-preview/shares:exchange', {
      method: 'POST',
      credentials: 'same-origin',
      cache: 'no-store',
      headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
      body: JSON.stringify({ shareToken: token }),
      signal
    });
    if ([401, 403, 404, 410].includes(exchangeRes.status)) {
      throw new Error('该公开预览链接无效或已过期');
    }
    if (!exchangeRes.ok) {
      throw new Error('无法建立公开预览会话，请稍后重试');
    }
    previewSessionToken = exchangeRes.headers.get(PREVIEW_SESSION_HEADER)?.trim() || undefined;
    signal?.throwIfAborted();

    const manifestHeaders: Record<string, string> = { Accept: 'application/json' };
    if (previewSessionToken) {
      manifestHeaders[PREVIEW_SESSION_HEADER] = previewSessionToken;
    }
    const manifestRes = await fetcher('/api/public/bim-lw/model-preview/session/manifest', {
      method: 'GET',
      credentials: 'same-origin',
      cache: 'no-store',
      headers: manifestHeaders,
      signal
    });
    if ([401, 403, 410].includes(manifestRes.status)) {
      throw new Error('该公开预览链接无效或已过期');
    }
    if (!manifestRes.ok) {
      throw new Error('无法读取模型资源清单，请稍后重试');
    }
    const manifestEnvelope = (await manifestRes.json()) as
      | { data?: PublicViewerManifestResponse | PublicOverlayManifestResponse }
      | PublicViewerManifestResponse
      | PublicOverlayManifestResponse;
    rawManifest =
      'data' in manifestEnvelope && manifestEnvelope.data
        ? manifestEnvelope.data
        : (manifestEnvelope as PublicViewerManifestResponse | PublicOverlayManifestResponse);
  }
  signal?.throwIfAborted();

  if (
    'mode' in rawManifest
    && rawManifest.mode === 'FEDERATION'
    && Array.isArray(rawManifest.members)
    && rawManifest.members.length >= 2
  ) {
    return buildPreparedPublicFederation(rawManifest, fetcher, signal, options.nowMs, previewSessionToken);
  }

  const manifestData = rawManifest as PublicViewerManifestResponse;

  const byCode = new Map(manifestData.artifacts.map((item) => [item.artifactCode, item]));
  const fragmentItem = byCode.get('FRAGMENTS_MODEL');
  if (!fragmentItem || !Number.isSafeInteger(fragmentItem.sizeBytes) || fragmentItem.sizeBytes <= 0) {
    throw new Error('该版本没有可用的轻量化几何');
  }

  const fallbackSha = '0'.repeat(64);
  const fragmentSha = isSha256Hex(fragmentItem.checksum) ? fragmentItem.checksum : fallbackSha;
  const componentIndexItem = byCode.get('COMPONENT_INDEX');
  const relationsItem = byCode.get('RELATIONS');
  const propertiesItem = byCode.get('PROPERTIES');
  const metadataItem = byCode.get('MODEL_METADATA');

  const sampleManifest = {
    profile: 'BIM_VIEW',
    publicationState: 'CANDIDATE_UNBOUND',
    source: {
      checksum: fragmentSha,
      sizeBytes: fragmentItem.sizeBytes,
      ifcSchema: 'IFC4'
    },
    artifacts: [
      {
        slot: 'FRAGMENTS_MODEL',
        path: 'model.frag',
        sizeBytes: fragmentItem.sizeBytes,
        checksum: fragmentSha
      },
      {
        slot: 'COMPONENT_INDEX',
        path: 'component-index.json',
        sizeBytes: componentIndexItem && componentIndexItem.sizeBytes > 0
          ? componentIndexItem.sizeBytes
          : MINIMAL_COMPONENT_INDEX.byteLength,
        checksum: isSha256Hex(componentIndexItem?.checksum) ? componentIndexItem.checksum : fallbackSha
      },
      {
        slot: 'RELATIONS',
        path: 'relations.json',
        sizeBytes: relationsItem && relationsItem.sizeBytes > 0
          ? relationsItem.sizeBytes
          : MINIMAL_RELATIONS.byteLength,
        checksum: isSha256Hex(relationsItem?.checksum) ? relationsItem.checksum : fallbackSha
      },
      {
        slot: 'PROPERTIES',
        path: 'properties.json',
        sizeBytes: propertiesItem && propertiesItem.sizeBytes > 0
          ? propertiesItem.sizeBytes
          : MINIMAL_PROPERTIES.byteLength,
        checksum: isSha256Hex(propertiesItem?.checksum) ? propertiesItem.checksum : fallbackSha
      },
      {
        slot: 'MODEL_METADATA',
        path: 'model-metadata.json',
        sizeBytes: metadataItem && metadataItem.sizeBytes > 0
          ? metadataItem.sizeBytes
          : MINIMAL_MODEL_METADATA.byteLength,
        checksum: isSha256Hex(metadataItem?.checksum) ? metadataItem.checksum : fallbackSha
      }
    ]
  };
  const manifestBytes = encoder.encode(JSON.stringify(sampleManifest));

  const routeMap = new Map<
    string,
    { item?: PublicViewerManifestArtifact; fallback?: Uint8Array; contentType: string; required: boolean }
  >([
    ['/assets/model.frag', { item: fragmentItem, contentType: 'application/octet-stream', required: true }],
    ['/assets/component-index.json', { item: componentIndexItem, fallback: MINIMAL_COMPONENT_INDEX, contentType: 'application/json', required: false }],
    ['/assets/relations.json', { item: relationsItem, fallback: MINIMAL_RELATIONS, contentType: 'application/json', required: false }],
    ['/assets/properties.json', { item: propertiesItem, fallback: MINIMAL_PROPERTIES, contentType: 'application/json', required: false }],
    ['/assets/model-metadata.json', { item: metadataItem, fallback: MINIMAL_MODEL_METADATA, contentType: 'application/json', required: false }]
  ]);

  const sampleFetch: typeof fetch = async (input, init) => {
    const reqSignal = init?.signal ?? signal;
    reqSignal?.throwIfAborted();
    const pathname = requestPathname(input);
    if (pathname === '/assets/manifest.json') {
      return toBytesResponse(manifestBytes, 'application/json');
    }
    const route = routeMap.get(pathname);
    if (!route) {
      return new Response('Not Found', { status: 404 });
    }
    if (!route.item || !Number.isSafeInteger(route.item.sizeBytes) || route.item.sizeBytes <= 0) {
      if (route.fallback) {
        return toBytesResponse(route.fallback, route.contentType);
      }
      return new Response('Not Found', { status: 404 });
    }
    try {
      const response = await fetchPublicResourceStream(fetcher, route.item, previewSessionToken, reqSignal);
      if (!response.ok && !route.required && route.fallback) {
        return toBytesResponse(route.fallback, route.contentType);
      }
      return response;
    } catch (error) {
      if (reqSignal?.aborted || route.required) throw error;
      if (error instanceof Error && error.message === '模型查看会话已失效，请重新打开') {
        throw error;
      }
      if (route.fallback) {
        return toBytesResponse(route.fallback, route.contentType);
      }
      throw error;
    }
  };

  const title = [manifestData.modelName, manifestData.versionLabel]
    .filter((value) => typeof value === 'string' && value.trim().length > 0)
    .join(' · ') || '轻量化模型预览';
  const serverNowMs = manifestData.serverNow ? Date.parse(manifestData.serverNow) : NaN;
  const effectiveNowMs = Number.isFinite(serverNowMs) ? serverNowMs : (options.nowMs ?? Date.now());
  const accessValidity = buildAccessValidity(manifestData.expiresAt, effectiveNowMs);
  const geometryUnit =
    manifestData.geometryUnit
    && manifestData.geometryUnit.evidence === 'CONVERTER_GEOMETRY_FRAME'
    && isSha256Hex(manifestData.geometryUnit.fragmentSha256)
    && Number.isFinite(manifestData.geometryUnit.metersPerUnit)
    && manifestData.geometryUnit.metersPerUnit > 0
      ? Object.freeze({
          evidence: 'CONVERTER_GEOMETRY_FRAME' as const,
          symbol: manifestData.geometryUnit.symbol || 'm',
          metersPerUnit: manifestData.geometryUnit.metersPerUnit,
          fragmentSha256: manifestData.geometryUnit.fragmentSha256
        })
      : undefined;

  return Object.freeze({
    title,
    buildId: employeeViewerReleaseInput.buildId,
    projectId: manifestData.projectId,
    sampleFetch,
    ...(previewSessionToken ? { previewSessionToken } : {}),
    ...(geometryUnit ? { geometryUnit } : {}),
    ...(accessValidity ? { accessValidity } : {})
  });
}

async function buildPreparedPublicFederation(
  manifestData: PublicOverlayManifestResponse,
  fetcher: typeof fetch,
  signal: AbortSignal | undefined,
  nowMs?: number,
  previewSessionToken?: string
): Promise<PreparedPublicUnifiedViewer> {
  const fallbackSha = '0'.repeat(64);
  const routes = new Map<
    string,
    { item?: PublicViewerManifestArtifact; fallback?: Uint8Array; contentType: string; required: boolean }
  >();
  const staticJson = new Map<string, Uint8Array>();
  const catalogMembers: Array<Record<string, unknown>> = [];

  for (const member of manifestData.members) {
    const byCode = new Map(member.artifacts.map((item) => [item.artifactCode, item]));
    const fragmentItem = byCode.get('FRAGMENTS_MODEL');
    if (!fragmentItem || !Number.isSafeInteger(fragmentItem.sizeBytes) || fragmentItem.sizeBytes <= 0) {
      throw new Error(`专业「${member.name}」没有可用的轻量化几何`);
    }
    const componentIndexItem = byCode.get('COMPONENT_INDEX');
    const relationsItem = byCode.get('RELATIONS');
    const propertiesItem = byCode.get('PROPERTIES');
    const metadataItem = byCode.get('MODEL_METADATA');

    const fragmentSha = isSha256Hex(member.geometryUnit?.fragmentSha256)
      ? member.geometryUnit.fragmentSha256
      : isSha256Hex(fragmentItem.checksum)
        ? fragmentItem.checksum
        : fallbackSha;
    const sourceSha = isSha256Hex(member.sourceSha256) ? member.sourceSha256 : fragmentSha;
    const componentIndexSha = isSha256Hex(componentIndexItem?.checksum)
      ? componentIndexItem.checksum
      : fallbackSha;
    const relationsSha = isSha256Hex(relationsItem?.checksum)
      ? relationsItem.checksum
      : fallbackSha;
    const propertiesSha = isSha256Hex(propertiesItem?.checksum)
      ? propertiesItem.checksum
      : fallbackSha;
    const metadataSha = isSha256Hex(metadataItem?.checksum)
      ? metadataItem.checksum
      : fallbackSha;

    const memberManifest = {
      profile: 'BIM_VIEW',
      publicationState: 'CANDIDATE_UNBOUND',
      source: {
        checksum: sourceSha,
        sizeBytes: fragmentItem.sizeBytes,
        ifcSchema: 'IFC4'
      },
      artifacts: [
        { slot: 'FRAGMENTS_MODEL', path: 'model.frag', sizeBytes: fragmentItem.sizeBytes, checksum: fragmentSha },
        {
          slot: 'COMPONENT_INDEX',
          path: 'component-index.json',
          sizeBytes: componentIndexItem && componentIndexItem.sizeBytes > 0
            ? componentIndexItem.sizeBytes
            : MINIMAL_COMPONENT_INDEX.byteLength,
          checksum: componentIndexSha
        },
        {
          slot: 'RELATIONS',
          path: 'relations.json',
          sizeBytes: relationsItem && relationsItem.sizeBytes > 0
            ? relationsItem.sizeBytes
            : MINIMAL_RELATIONS.byteLength,
          checksum: relationsSha
        },
        {
          slot: 'PROPERTIES',
          path: 'properties.json',
          sizeBytes: propertiesItem && propertiesItem.sizeBytes > 0
            ? propertiesItem.sizeBytes
            : MINIMAL_PROPERTIES.byteLength,
          checksum: propertiesSha
        },
        {
          slot: 'MODEL_METADATA',
          path: 'model-metadata.json',
          sizeBytes: metadataItem && metadataItem.sizeBytes > 0
            ? metadataItem.sizeBytes
            : MINIMAL_MODEL_METADATA.byteLength,
          checksum: metadataSha
        }
      ]
    };
    const memberManifestBytes = encoder.encode(JSON.stringify(memberManifest));
    const memberManifestSha = await sha256HexBytes(memberManifestBytes);
    signal?.throwIfAborted();

    const resourcePrefix = `/models/${member.key}`;
    staticJson.set(`${resourcePrefix}/assets/manifest.json`, memberManifestBytes);
    routes.set(`${resourcePrefix}/assets/model.frag`, {
      item: fragmentItem,
      contentType: 'application/octet-stream',
      required: true
    });
    routes.set(`${resourcePrefix}/assets/component-index.json`, {
      item: componentIndexItem,
      fallback: MINIMAL_COMPONENT_INDEX,
      contentType: 'application/json',
      required: false
    });
    routes.set(`${resourcePrefix}/assets/relations.json`, {
      item: relationsItem,
      fallback: MINIMAL_RELATIONS,
      contentType: 'application/json',
      required: false
    });
    routes.set(`${resourcePrefix}/assets/properties.json`, {
      item: propertiesItem,
      fallback: MINIMAL_PROPERTIES,
      contentType: 'application/json',
      required: false
    });
    routes.set(`${resourcePrefix}/assets/model-metadata.json`, {
      item: metadataItem,
      fallback: MINIMAL_MODEL_METADATA,
      contentType: 'application/json',
      required: false
    });

    const metersPerUnit =
      member.geometryUnit
      && Number.isFinite(member.geometryUnit.metersPerUnit)
      && member.geometryUnit.metersPerUnit > 0
        ? member.geometryUnit.metersPerUnit
        : 1;

    catalogMembers.push({
      key: member.key,
      name: member.name.slice(0, 128),
      fileName: member.fileName.slice(0, 256),
      discipline: (member.discipline || '模型').slice(0, 64),
      resourcePrefix,
      sourceSha256: sourceSha,
      manifestSha256: memberManifestSha,
      isReference: member.isReference === true,
      alignmentMode: member.alignmentMode || 'AUTO_SHARED_COORDS',
      ...(member.alignmentTransform ? { alignmentTransform: member.alignmentTransform } : {}),
      ...(member.autoTransform ? { autoTransform: member.autoTransform } : {}),
      ...(member.diagnostic ? { diagnostic: member.diagnostic } : {}),
      geometryUnit: {
        evidence: 'CONVERTER_GEOMETRY_FRAME',
        symbol: member.geometryUnit?.symbol || 'm',
        metersPerUnit,
        fragmentSha256: fragmentSha
      }
    });
  }

  const federationCatalog = {
    schemaVersion: 'bim-viewer-federation-preview/1',
    publicationState: 'LOCAL_PREVIEW_ONLY',
    coordinateSystemKey: (manifestData.coordinateSystemKey || 'platform-overlay').slice(0, 256),
    members: catalogMembers
  };
  staticJson.set('/assets/federation.json', encoder.encode(JSON.stringify(federationCatalog)));

  const sampleFetch: typeof fetch = async (input, init) => {
    const reqSignal = init?.signal ?? signal;
    reqSignal?.throwIfAborted();
    const pathname = requestPathname(input);
    const jsonBytes = staticJson.get(pathname);
    if (jsonBytes) {
      return toBytesResponse(jsonBytes, 'application/json');
    }
    const route = routes.get(pathname);
    if (!route) {
      return new Response('Not Found', { status: 404 });
    }
    if (!route.item || !Number.isSafeInteger(route.item.sizeBytes) || route.item.sizeBytes <= 0) {
      if (route.fallback) {
        return toBytesResponse(route.fallback, route.contentType);
      }
      return new Response('Not Found', { status: 404 });
    }
    try {
      const response = await fetchPublicResourceStream(fetcher, route.item, previewSessionToken, reqSignal);
      if (!response.ok && !route.required && route.fallback) {
        return toBytesResponse(route.fallback, route.contentType);
      }
      return response;
    } catch (error) {
      if (reqSignal?.aborted || route.required) throw error;
      if (error instanceof Error && error.message === '模型查看会话已失效，请重新打开') {
        throw error;
      }
      if (route.fallback) {
        return toBytesResponse(route.fallback, route.contentType);
      }
      throw error;
    }
  };

  const title = [manifestData.modelName, manifestData.versionLabel]
    .filter((value) => typeof value === 'string' && value.trim().length > 0)
    .join(' · ') || '多专业叠图预览';
  const serverNowMs = manifestData.serverNow ? Date.parse(manifestData.serverNow) : NaN;
  const effectiveNowMs = Number.isFinite(serverNowMs) ? serverNowMs : (nowMs ?? Date.now());
  const accessValidity = buildAccessValidity(manifestData.expiresAt, effectiveNowMs);

  return Object.freeze({
    title,
    buildId: employeeViewerReleaseInput.buildId,
    projectId: manifestData.projectId,
    sampleFetch,
    isFederation: true,
    overlayHandle: manifestData.overlayHandle,
    ...(previewSessionToken ? { previewSessionToken } : {}),
    ...(accessValidity ? { accessValidity } : {})
  });
}

export async function prepareEmployeeIntranetViewer(
  payload: ProjectSingleViewerCapability,
  options: {
    signal?: AbortSignal;
    fetcher?: typeof fetch;
    title?: string;
  } = {}
): Promise<PreparedPublicUnifiedViewer> {
  const signal = options.signal;
  signal?.throwIfAborted();
  const fetcher = options.fetcher ?? globalThis.fetch;
  const basePath = `/api/collaboration/projects/${encodeURIComponent(payload.projectId)}/bim-lw/viewer/artifacts`;
  const headers: HeadersInit = {
    Accept: '*/*',
    [BIM_LW_VIEWER_SESSION_HEADER]: payload.session
  };

  async function readEmployeeArtifact(handle: string | undefined, required: boolean, fallbackBytes: Uint8Array): Promise<Uint8Array> {
    if (!handle) {
      if (required) throw new Error('该版本没有可用的轻量化几何');
      return fallbackBytes;
    }
    try {
      const response = await fetcher(`${basePath}/${encodeURIComponent(handle)}/content`, {
        method: 'GET',
        headers,
        credentials: 'omit',
        cache: 'no-store',
        redirect: 'error',
        signal
      });
      if ([401, 403, 410].includes(response.status)) {
        throw new Error('模型查看会话已失效，请重新打开');
      }
      if (!response.ok) {
        if (required) throw new Error('模型资源暂时无法读取');
        return fallbackBytes;
      }
      const bytes = new Uint8Array(await response.arrayBuffer());
      if (bytes.byteLength === 0) {
        if (required) throw new Error('模型资源为空');
        return fallbackBytes;
      }
      return bytes;
    } catch (error) {
      if (signal?.aborted || required) throw error;
      if (error instanceof Error && error.message === '模型查看会话已失效，请重新打开') {
        throw error;
      }
      return fallbackBytes;
    }
  }

  const fragmentBytes = await readEmployeeArtifact(payload.fragment, true, new Uint8Array());
  signal?.throwIfAborted();
  const [componentIndexBytes, relationsBytes, propertiesBytes] = await Promise.all([
    readEmployeeArtifact(payload.componentIndex, false, MINIMAL_COMPONENT_INDEX),
    readEmployeeArtifact(payload.relations, false, MINIMAL_RELATIONS),
    readEmployeeArtifact(payload.properties, false, MINIMAL_PROPERTIES)
  ]);

  const sampleFetch = await buildSampleManifestAndFetch(
    {
      fragmentBytes,
      componentIndexBytes,
      relationsBytes,
      properties: { bytes: propertiesBytes },
      metadataBytes: MINIMAL_MODEL_METADATA
    },
    signal
  );

  return Object.freeze({
    title: options.title?.trim() || '轻量化模型预览',
    buildId: employeeViewerReleaseInput.buildId,
    sampleFetch
  });
}

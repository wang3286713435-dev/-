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

export type PreparedPublicUnifiedViewer = Readonly<{
  title: string;
  buildId: string;
  context?: PublicViewerContext;
  sampleFetch: typeof fetch;
  accessValidity?: PublicUnifiedViewerAccessValidity;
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

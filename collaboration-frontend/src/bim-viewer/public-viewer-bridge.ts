import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import type { PublicViewerContext, ViewerArtifactCode } from '@zhuoyu/platform-contracts';
import { createPublicViewerGateway, type ViewerBinaryResource } from '@/api/bimViewerV105';
import { employeeViewerReleaseInput } from '@/lib/employee-viewer-release-input';

export type PublicUnifiedViewerAccessValidity = Readonly<{
  expiresAtUnix: number;
  serverNowUnix: number;
}>;

export type PreparedPublicUnifiedViewer = Readonly<{
  title: string;
  buildId: string;
  context: PublicViewerContext;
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

function toJsonResponse(bytes: Uint8Array, contentType: string): Response {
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

  options.onProgress?.('正在下载轻量化几何包…');
  const fragmentBytes = await gateway.resourceBytes(
    { handle: fragmentItem.resourceHandle, sizeBytes: fragmentItem.sizeBytes },
    signal
  );
  signal?.throwIfAborted();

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

  options.onProgress?.('正在读取构件索引与属性…');
  const [componentIndexBytes, relationsBytes, propertiesBytes, metadataBytes] = await Promise.all([
    readOptionalArtifact('COMPONENT_INDEX', MINIMAL_COMPONENT_INDEX),
    readOptionalArtifact('RELATIONS', MINIMAL_RELATIONS),
    readOptionalArtifact('PROPERTIES', MINIMAL_PROPERTIES),
    readOptionalArtifact('MODEL_METADATA', MINIMAL_MODEL_METADATA)
  ]);

  const [fragmentSha, componentIndexSha, relationsSha, propertiesSha, metadataSha] =
    await Promise.all([
      sha256HexBytes(fragmentBytes),
      sha256HexBytes(componentIndexBytes),
      sha256HexBytes(relationsBytes),
      sha256HexBytes(propertiesBytes),
      sha256HexBytes(metadataBytes)
    ]);
  signal?.throwIfAborted();

  const manifest = {
    profile: 'BIM_VIEW',
    publicationState: 'CANDIDATE_UNBOUND',
    source: {
      checksum: fragmentSha,
      sizeBytes: fragmentBytes.byteLength,
      ifcSchema: 'IFC4'
    },
    artifacts: [
      {
        slot: 'FRAGMENTS_MODEL',
        path: 'model.frag',
        sizeBytes: fragmentBytes.byteLength,
        checksum: fragmentSha
      },
      {
        slot: 'COMPONENT_INDEX',
        path: 'component-index.json',
        sizeBytes: componentIndexBytes.byteLength,
        checksum: componentIndexSha
      },
      {
        slot: 'RELATIONS',
        path: 'relations.json',
        sizeBytes: relationsBytes.byteLength,
        checksum: relationsSha
      },
      {
        slot: 'PROPERTIES',
        path: 'properties.json',
        sizeBytes: propertiesBytes.byteLength,
        checksum: propertiesSha
      },
      {
        slot: 'MODEL_METADATA',
        path: 'model-metadata.json',
        sizeBytes: metadataBytes.byteLength,
        checksum: metadataSha
      }
    ]
  };
  const manifestBytes = encoder.encode(JSON.stringify(manifest));

  const files = new Map<string, { bytes: Uint8Array; contentType: string }>([
    ['/assets/manifest.json', { bytes: manifestBytes, contentType: 'application/json' }],
    ['/assets/model.frag', { bytes: fragmentBytes, contentType: 'application/octet-stream' }],
    ['/assets/component-index.json', { bytes: componentIndexBytes, contentType: 'application/json' }],
    ['/assets/relations.json', { bytes: relationsBytes, contentType: 'application/json' }],
    ['/assets/properties.json', { bytes: propertiesBytes, contentType: 'application/json' }],
    ['/assets/model-metadata.json', { bytes: metadataBytes, contentType: 'application/json' }]
  ]);

  const sampleFetch: typeof fetch = async (input) => {
    signal?.throwIfAborted();
    const pathname = requestPathname(input);
    const entry = files.get(pathname);
    if (!entry) {
      return new Response('Not Found', { status: 404 });
    }
    return toJsonResponse(entry.bytes, entry.contentType);
  };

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

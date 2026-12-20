import { sha256Hex } from './viewer-sha256.mjs';
import { readInspectionArtifact } from './viewer-inspection-artifact.mjs';
import { sampleArtifactPath, sampleShardPath } from './viewer-sample-source.mjs';

const MAX_COMPONENT_BYTES = 268_435_456;
const digest = (bytes) => sha256Hex(bytes);

async function readBoundJson(path, descriptor, { fetchArtifact, signal, timeoutMs, cache = null }) {
  signal?.throwIfAborted();
  try {
    const cacheable = Boolean(
      cache
      && typeof descriptor?.checksum === 'string' && /^[a-f0-9]{64}$/.test(descriptor.checksum)
      && Number.isSafeInteger(descriptor?.sizeBytes) && descriptor.sizeBytes > 0,
    );
    const cacheDescriptor = cacheable
      ? { sha256: descriptor.checksum, sizeBytes: descriptor.sizeBytes, authorized: true }
      : null;
    if (cacheDescriptor) {
      const cached = await cache.get(cacheDescriptor, { signal });
      signal?.throwIfAborted();
      if (cached) {
        return JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(cached));
      }
    }
    const buffer = await readInspectionArtifact({ allowed: true, url: path, expectedBytes: descriptor.sizeBytes,
      maxBytes: MAX_COMPONENT_BYTES, timeoutMs, fetchArtifact: (url, options) => fetchArtifact(url, {
        ...options, signal: signal ? AbortSignal.any([signal, options.signal]) : options.signal,
      }) });
    signal?.throwIfAborted();
    const actualSha = await digest(buffer);
    signal?.throwIfAborted();
    if (actualSha !== descriptor.checksum) throw Object.assign(new Error('样例属性分片完整性校验失败'),{code:'CHECKSUM_MISMATCH'});
    const parsed = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(buffer));
    if (cacheDescriptor && !signal?.aborted) {
      await cache.put(cacheDescriptor, buffer, { signal });
      signal?.throwIfAborted();
    }
    return parsed;
  } catch (error) {
    if (signal?.aborted || error?.name === 'AbortError') throw new DOMException('属性读取已取消', 'AbortError');
    const reason=error.code??error.message;
    throw Object.assign(new Error('样例属性分片读取或校验失败，请重试',{cause:error}),{
      code:'SAMPLE_PROPERTY_READ_FAILED',reasonCode:typeof reason==='string'&&/^[A-Z][A-Z0-9_]{0,79}$/.test(reason)?reason:
        error instanceof SyntaxError?'JSON_INVALID':error instanceof TypeError?'NETWORK_READ_FAILED':'ARTIFACT_READ_FAILED',
    });
  }
}

/** Reads only the selected component's complete original records, never the summary. */
export async function readSampleComponentRecords(request, component, { fetchArtifact, signal } = {}) {
  const layout = request?.localPreviewProperties;
  if (!layout || !request.allowedActions?.includes('VIEW_COMPONENT_PROPERTIES')) throw new Error('未授权读取样例构件属性');
  if (!component?.stableId || !Array.isArray(component.localIds) || component.localIds.length === 0
    || new Set(component.localIds).size !== component.localIds.length) throw new Error('所选构件分片标识无效');
  const records = [];
  let bytes = 0;
  for (const localId of component.localIds) {
    signal?.throwIfAborted();
    const descriptor = layout.shards.find((item) => item.localId === localId);
    if (!descriptor || descriptor.sourceStableId !== component.stableId) throw new Error('构件属性分片与所选构件不一致');
    bytes += descriptor.sizeBytes;
    if (bytes > MAX_COMPONENT_BYTES) throw new Error('所选构件属性超过当前设备读取上限');
    const payload = await readBoundJson(sampleShardPath(localId), descriptor, { fetchArtifact, signal });
    if (payload?.schemaVersion !== 'bim-lw-local-component-properties/1'
      || payload.record?.localId !== localId || payload.record?.sourceStableId !== component.stableId
      || !payload.record.attributes || typeof payload.record.attributes !== 'object' || Array.isArray(payload.record.attributes)
      || !Array.isArray(payload.record.propertySets)) throw new Error('构件属性分片与所选构件不一致');
    records.push(payload.record);
  }
  signal?.throwIfAborted();
  const buffer = new TextEncoder().encode(JSON.stringify({ schemaVersion: 'bim-lw-properties/1', records })).buffer;
  if (buffer.byteLength > MAX_COMPONENT_BYTES) throw new Error('所选构件属性超过当前设备读取上限');
  return { buffer, expectedBytes: buffer.byteLength, recordCount: records.length };
}

/** Scalar names/types are search data only; this payload cannot satisfy a detail request. */
export async function readSamplePropertySummary(request, { fetchArtifact, signal, timeoutMs, cache = null } = {}) {
  const layout = request?.localPreviewProperties;
  if (!layout || !request.allowedActions?.includes('VIEW_COMPONENT_LIST')) return null;
  const summary = await readBoundJson(sampleArtifactPath('properties.json'), layout.summary, { fetchArtifact, signal, timeoutMs, cache });
  if (summary?.schemaVersion !== 'bim-lw-properties/1' || summary.contentScope !== 'SUMMARY_ONLY'
    || summary.complete !== false || !Array.isArray(summary.records) || summary.records.length !== layout.recordCount) {
    throw new Error('样例构件摘要格式无效');
  }
  const descriptors = new Map(layout.shards.map((item) => [item.localId, item]));
  const seen = new Set();
  for (const record of summary.records) {
    const descriptor = descriptors.get(record?.localId);
    if (!descriptor || seen.has(record.localId) || record.sourceStableId !== descriptor.sourceStableId
      || typeof record.ifcType !== 'string' || !record.ifcType.trim()
      || !record.attributes || typeof record.attributes !== 'object' || Array.isArray(record.attributes)
      || Object.values(record.attributes).some((value) => value !== null && typeof value === 'object')
      || !Array.isArray(record.propertySets) || record.propertySets.length !== 0) throw new Error('样例构件摘要身份或内容无效');
    seen.add(record.localId);
  }
  return summary;
}

export function applySampleSummary(sources, summary) {
  if (!sources || !summary) return sources;
  const names = new Map(summary.records.map((record) => [record.localId, record]));
  return { ...sources, componentIndex: { ...sources.componentIndex,
    components: sources.componentIndex.components.map((record) => {
      const item = names.get(record.localId);
      if (!item || item.sourceStableId !== record.sourceStableId || item.ifcType !== record.ifcClass) {
        throw new Error('样例构件摘要与几何目录不一致');
      }
      return { ...record, name: typeof item.attributes.Name === 'string' ? item.attributes.Name : null };
    }) } };
}

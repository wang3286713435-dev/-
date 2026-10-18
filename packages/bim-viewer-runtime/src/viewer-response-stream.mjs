export async function readViewerResponseBuffer(response, { onProgress } = {}) {
  const totalBytes = parseContentLength(response?.headers?.get?.('content-length'));
  if (!response?.body?.getReader) {
    const buffer = await response.arrayBuffer();
    notify(onProgress, buffer.byteLength, totalBytes);
    return buffer;
  }

  const reader = response.body.getReader();
  const chunks = [];
  let loadedBytes = 0;
  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    if (!(value instanceof Uint8Array) || value.byteLength === 0) continue;
    chunks.push(value);
    loadedBytes += value.byteLength;
    notify(onProgress, loadedBytes, totalBytes);
  }

  const bytes = new Uint8Array(loadedBytes);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  if (loadedBytes === 0) notify(onProgress, 0, totalBytes);
  return bytes.buffer;
}

function notify(onProgress, loadedBytes, totalBytes) {
  if (typeof onProgress !== 'function') return;
  if (totalBytes === null) {
    onProgress({ loadedBytes, totalBytes: null, progressBasisPoints: null });
    return;
  }
  onProgress({
    loadedBytes,
    totalBytes,
    progressBasisPoints: Math.round(
      Math.min(1, loadedBytes / totalBytes) * 10_000,
    ),
  });
}

function parseContentLength(value) {
  if (typeof value !== 'string' || !/^\d+$/.test(value)) return null;
  const parsed = Number(value);
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : null;
}

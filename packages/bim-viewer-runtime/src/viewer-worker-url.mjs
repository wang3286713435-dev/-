export async function createViewerWorkerUrl({
  workerPath,
  fetchImpl = globalThis.fetch,
  createObjectUrl = globalThis.URL?.createObjectURL?.bind(globalThis.URL),
} = {}) {
  if (!workerPath || typeof workerPath !== 'string') {
    throw new Error('Viewer worker path is required');
  }
  if (typeof fetchImpl !== 'function' || typeof createObjectUrl !== 'function') {
    throw new Error('Viewer worker bootstrap is unavailable');
  }

  const response = await fetchImpl(workerPath, {
    cache: 'no-store',
    credentials: 'omit',
  });
  if (!response.ok) {
    throw new Error(`Viewer worker read failed (HTTP ${response.status})`);
  }

  const workerBlob = await response.blob();
  if (workerBlob.size === 0) {
    throw new Error('Viewer worker is empty');
  }
  return createObjectUrl(workerBlob);
}

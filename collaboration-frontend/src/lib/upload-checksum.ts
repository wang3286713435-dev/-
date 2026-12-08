// Small parts use the browser's native digest. For a whole large file the
// incremental worker receives a Blob handle, so it never copies the entire file.
export async function uploadChecksum(blob: Blob): Promise<string> {
  if (blob.size <= 32 * 1024 * 1024 && globalThis.crypto?.subtle) {
    const digest = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer());
    return Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('');
  }
  if (typeof Worker !== 'undefined') {
    let worker: Worker | undefined;
    try {
      worker = new Worker(new URL('./upload-checksum.worker.ts', import.meta.url), { type: 'module' });
      const digest = await new Promise<string | undefined>((resolve, reject) => {
        worker!.onmessage = ({ data }: MessageEvent<string | null>) => {
          if (typeof data === 'string' && /^[a-f0-9]{64}$/.test(data)) resolve(data);
          else reject(new Error('读取文件失败，请重新选择文件后重试'));
        };
        worker!.onerror = event => { event.preventDefault(); resolve(undefined); };
        worker!.postMessage(blob);
      });
      if (digest) return digest;
    } catch (error) {
      if (worker) throw error;
      // Some managed browsers disable dedicated workers; fall back to slices.
    } finally {
      worker?.terminate();
    }
  }
  const { hashUploadSlices } = await import('./upload-checksum-stream');
  return hashUploadSlices(blob);
}

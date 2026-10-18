/// <reference lib="webworker" />

type HashRequest = {
  id: string;
  bytes: ArrayBuffer;
};

self.onmessage = async (event: MessageEvent<HashRequest>) => {
  try {
    const digest = await crypto.subtle.digest('SHA-256', event.data.bytes);
    const checksum = Array.from(new Uint8Array(digest))
      .map((byte) => byte.toString(16).padStart(2, '0'))
      .join('');
    self.postMessage({ id: event.data.id, checksum });
  } catch (error) {
    self.postMessage({ id: event.data.id, error: error instanceof Error ? error.message : 'HASH_FAILED' });
  }
};

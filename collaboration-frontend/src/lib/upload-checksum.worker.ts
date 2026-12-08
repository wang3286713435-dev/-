import { hashUploadSlices } from './upload-checksum-stream';

self.onmessage = async (event: MessageEvent<Blob>) => {
  try {
    self.postMessage(await hashUploadSlices(event.data));
  } catch {
    self.postMessage(null);
  }
};

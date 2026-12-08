import { sha256 } from '@noble/hashes/sha2';
import { bytesToHex } from '@noble/hashes/utils';

export async function hashUploadSlices(blob: Blob): Promise<string> {
  const blockSize = 4 * 1024 * 1024;
  const hash = sha256.create();
  try {
    for (let start = 0; start < blob.size; start += blockSize) {
      const block = await blob.slice(start, start + blockSize).arrayBuffer();
      hash.update(new Uint8Array(block));
    }
    return bytesToHex(hash.digest());
  } finally {
    hash.destroy();
  }
}

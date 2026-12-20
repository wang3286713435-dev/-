import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';

function toUint8Array(input) {
  if (input instanceof Uint8Array) return input;
  if (ArrayBuffer.isView(input)) {
    return new Uint8Array(input.buffer, input.byteOffset, input.byteLength);
  }
  if (input instanceof ArrayBuffer) {
    return new Uint8Array(input);
  }
  throw new TypeError('SHA-256 input must be an ArrayBuffer or ArrayBufferView');
}

const SUBTLE_MIN_BYTES = 65_536;

/** Computes lowercase hex SHA-256 via Web Crypto hardware acceleration for >=64 KiB buffers, falling back to noble/hashes. */
export async function sha256Hex(input) {
  const view = toUint8Array(input);
  const subtle = view.byteLength >= SUBTLE_MIN_BYTES ? globalThis.crypto?.subtle : null;
  if (typeof subtle?.digest === 'function') {
    try {
      const digest = await subtle.digest('SHA-256', view);
      return bytesToHex(new Uint8Array(digest));
    } catch {
      // Fall back to synchronous pure-JS SHA-256 when Web Crypto rejects in restricted contexts.
    }
  }
  return bytesToHex(sha256(view));
}

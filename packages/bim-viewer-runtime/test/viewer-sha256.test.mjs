import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import test from 'node:test';
import { sha256Hex } from '../src/viewer-sha256.mjs';

const nodeSha = (bytes) => createHash('sha256').update(bytes).digest('hex');

test('sha256Hex computes matching SHA-256 for small, sliced, large (>=64KiB Web Crypto), and ArrayBuffer inputs', async () => {
  const full = new Uint8Array([10, 20, 30, 40, 50, 60, 70]);
  const sliced = full.subarray(2, 5);
  assert.equal(await sha256Hex(full), nodeSha(full));
  assert.equal(await sha256Hex(sliced), nodeSha(new Uint8Array([30, 40, 50])));
  assert.equal(await sha256Hex(sliced.buffer.slice(2, 5)), nodeSha(new Uint8Array([30, 40, 50])));

  const large = new Uint8Array(128 * 1024);
  for (let i = 0; i < large.length; i++) large[i] = i & 0xff;
  assert.equal(await sha256Hex(large), nodeSha(large));
});

test('sha256Hex falls back seamlessly when crypto.subtle is unavailable or rejects', async () => {
  const bytes = new Uint8Array(96 * 1024).fill(0x5a);
  const expected = nodeSha(bytes);
  const originalCrypto = Object.getOwnPropertyDescriptor(globalThis, 'crypto');
  try {
    Object.defineProperty(globalThis, 'crypto', {
      configurable: true,
      value: {
        subtle: {
          async digest() {
            throw new Error('subtle unavailable');
          },
        },
      },
    });
    assert.equal(await sha256Hex(bytes), expected);
    Object.defineProperty(globalThis, 'crypto', { configurable: true, value: undefined });
    assert.equal(await sha256Hex(bytes), expected);
  } finally {
    if (originalCrypto) Object.defineProperty(globalThis, 'crypto', originalCrypto);
  }
});

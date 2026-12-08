import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import test from 'node:test';
import { uploadChecksum } from './upload-checksum';

test('metadata and part checksums use SHA-256 of the exact bytes', async () => {
  const payload = new TextEncoder().encode('汇报文档\n');
  assert.equal(await uploadChecksum(new Blob([payload])), createHash('sha256').update(payload).digest('hex'));
});

test('large uploads hash in bounded windows including the final partial window', async () => {
  let biggestRead = 0;
  class MeasuredBlob extends Blob {
    override async arrayBuffer(): Promise<ArrayBuffer> { throw new Error('whole-file allocation'); }
    override slice(start?: number, end?: number): Blob {
      const slice = super.slice(start, end);
      biggestRead = Math.max(biggestRead, slice.size);
      return slice;
    }
  }
  const block = new Uint8Array(1024 * 1024).fill(0x5a);
  const chunks = [...Array(37).fill(block), new Uint8Array([0, 1, 2])];
  const expected = createHash('sha256');
  for (const chunk of chunks) expected.update(chunk);
  assert.equal(await uploadChecksum(new MeasuredBlob(chunks)), expected.digest('hex'));
  assert.ok(biggestRead > 0 && biggestRead <= 4 * 1024 * 1024);
});

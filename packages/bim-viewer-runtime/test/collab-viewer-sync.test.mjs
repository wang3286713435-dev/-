import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { verifyCollabViewerSync } from '../scripts/verify-collab-viewer-sync.mjs';
import { packageCollabViewerReceiver } from '../scripts/package-collab-receiver.mjs';

const runtimeRoot = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const repoRoot = resolve(runtimeRoot, '../..');
const sriSha256 = (bytes) => `sha256-${createHash('sha256').update(bytes).digest('base64')}`;

test('verifyCollabViewerSync enforces runtime-collab parity and share-host mirror consistency', async () => {
  const report = await verifyCollabViewerSync({ repoRoot });
  assert.equal(report.result, 'OK');
  assert.equal(report.runtimeVersion, '0.4.0');
  assert.equal(report.channelSha256, '42e8761fe73ce98c5900c708c855d964c5ee331a0282c75550bc4e6e3cb8f462');
  assert.equal(report.workerSha256, 'b943c3bfd31793b9fdac0a2eca94176447d44624173b51c60bcb45834e62050b');
  assert.equal(report.checkedPairs.length, 5);
});

test('packageCollabViewerReceiver builds an SRI-verified immutable receiver from unified runtime sources', async () => {
  const tmpRoot = await mkdtemp(join(tmpdir(), 'collab-receiver-test-'));
  try {
    const packaged = await packageCollabViewerReceiver({ outputParent: tmpRoot });
    assert.match(packaged.receipt.buildId, /^viewer-0\.4\.0-[0-9a-f]{16}$/);
    assert.equal(packaged.receipt.staticReceiverAssets.length, 13);
    assert.equal(packaged.releaseInput.channelSha256, '42e8761fe73ce98c5900c708c855d964c5ee331a0282c75550bc4e6e3cb8f462');

    const html = await readFile(join(packaged.receipt.outputDir, 'bim-viewer.html'), 'utf8');
    const hostEntry = await readFile(join(packaged.receipt.outputDir, 'collab-employee-entry.mjs'));
    assert.ok(html.includes(`data-viewer-build="${packaged.receipt.buildId}"`));
    assert.ok(html.includes(`integrity="${sriSha256(hostEntry)}"`));

    const cssAsset = packaged.receipt.staticReceiverAssets.find((asset) => asset.path.endsWith('.css'));
    assert.ok(cssAsset);
    const cssBytes = await readFile(join(packaged.receipt.outputDir, cssAsset.path));
    assert.ok(html.includes(`href="./${cssAsset.path}" integrity="${sriSha256(cssBytes)}"`));
  } finally {
    await rm(tmpRoot, { recursive: true, force: true });
  }
});

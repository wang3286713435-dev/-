import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { buildShareHost } from '../build-share-host.mjs';

const testsDir = dirname(fileURLToPath(import.meta.url));
const shareHostDir = resolve(testsDir, '..');

test('buildShareHost builds both single and federation immutable releases with pre-gzipped core assets', async () => {
  const scratch = mkdtempSync(join(tmpdir(), 'share-host-test-'));
  try {
    const fedOut = join(scratch, 'fed-out');
    const fedReceipt = await buildShareHost({
      outDir: fedOut,
      mode: 'federation',
      title: '测试叠图项目',
      projectId: '2026120901',
      shareId: 'test-fed-share',
    });
    assert.equal(fedReceipt.mode, 'federation');
    assert.ok(existsSync(join(fedOut, 'viewer/index.html')));
    assert.ok(existsSync(join(fedOut, 'viewer/fragments-worker.mjs')));
    assert.ok(existsSync(join(fedOut, 'viewer/assets/branch-views.mjs')));
    assert.ok(existsSync(join(fedOut, 'viewer/assets/section-floating.mjs')));
    assert.ok(existsSync(join(fedOut, 'viewer/assets/view-reset.mjs')));
    assert.ok(existsSync(join(fedOut, 'code', fedReceipt.coreTreeSha256, 'viewer-core.mjs.gz')));
    assert.ok(fedReceipt.hostTreeSha256);
    assert.ok(existsSync(join(fedOut, 'host', fedReceipt.hostTreeSha256, 'model-viewer.mjs.gz')));
    const html = readFileSync(join(fedOut, 'viewer/index.html'), 'utf8');
    assert.match(html, /data-viewer-mode="federation"/);
    assert.match(html, /data-review-project-id="2026120901"/);
    assert.match(html, new RegExp(`/p/test-fed-share/_code/${fedReceipt.coreTreeSha256}/`));
    assert.match(html, new RegExp(`rel="modulepreload" href="/p/test-fed-share/_code/${fedReceipt.coreTreeSha256}/viewer-core\\.mjs"`));
    assert.match(html, new RegExp(`/p/test-fed-share/_host/${fedReceipt.hostTreeSha256}/model-viewer\\.mjs`));
    const nginxConf = readFileSync(join(fedOut, 'static-locations.conf'), 'utf8');
    assert.match(nginxConf, /gzip_static on;/);
    assert.match(nginxConf, /immutable/);
    assert.match(nginxConf, new RegExp(`/p/test-fed-share/_host/${fedReceipt.hostTreeSha256}/model-viewer\\.mjs`));

    const singleOut = join(scratch, 'single-out');
    const unitJson = JSON.stringify({ evidence: 'CONVERTER_GEOMETRY_FRAME', fragmentSha256: 'a'.repeat(64), metersPerUnit: 1, symbol: 'm' });
    const singleReceipt = await buildShareHost({
      outDir: singleOut,
      mode: 'single',
      title: '单模型项目',
      projectId: '2026120401',
      shareId: 'test-single-share',
      geometryUnitJson: unitJson,
    });
    assert.equal(singleReceipt.mode, 'single');
    const singleHtml = readFileSync(join(singleOut, 'viewer/index.html'), 'utf8');
    assert.match(singleHtml, /data-viewer-mode="single"/);
    assert.match(singleHtml, /data-geometry-unit=/);
  } finally {
    rmSync(scratch, { recursive: true, force: true });
  }
});

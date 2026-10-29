import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const apiSource = readFileSync(
  new URL('../api/dataSteward.ts', import.meta.url),
  'utf8'
);
const browserSource = readFileSync(
  new URL('../components/AssetProjectFileBrowser.vue', import.meta.url),
  'utf8'
);
const dialogSource = readFileSync(
  new URL('../components/FileDeliveryShareDialog.vue', import.meta.url),
  'utf8'
);
const routerSource = readFileSync(
  new URL('../../../router/index.ts', import.meta.url),
  'utf8'
);

test('wires DataHub file delivery to the frozen preparation and share routes', () => {
  assert.match(apiSource, /\/file-delivery\/projects\/\$\{projectId\}\/files\/\$\{fileId\}\/preparations/);
  assert.match(apiSource, /\/file-delivery\/projects\/\$\{projectId\}\/files\/\$\{fileId\}\/download-sessions/);
  assert.match(apiSource, /\/file-delivery\/projects\/\$\{projectId\}\/files\/\$\{fileId\}\/download-decisions/);
  assert.match(apiSource, /'Idempotency-Key': idempotencyKey/);
  assert.match(apiSource, /\/file-delivery\/projects\/\$\{projectId\}\/files\/\$\{fileId\}\/shares/);
  assert.match(apiSource, /\/file-delivery\/projects\/\$\{projectId\}\/shares\/\$\{encodeURIComponent\(shareId\)\}:revoke/);
  assert.match(browserSource, /command: 'high-speed-share'/);
  assert.match(browserSource, /文件对象化后可生成高速分享/);
});

test('uses one server download decision and keeps its retry key', () => {
  assert.match(browserSource, /decideCurrentFileDownload/);
  assert.match(browserSource, /fileDeliveryDownloadRetryKeys/);
  assert.match(browserSource, /accessUrl:\s*decision\.downloadUrl/);
  assert.match(browserSource, /downloadMode:\s*decision\.mode/);
  assert.match(browserSource, /function downloadActionLabel[\s\S]*?return '下载'/);
  assert.doesNotMatch(browserSource, /strategy\?\.cloudCacheHit/);
  assert.match(browserSource, /fileDeliveryDownloadRetryKeys\.delete\(row\.fileId\)/);
});

test('reveals the extraction code only after creating a share and supports revocation', () => {
  assert.match(dialogSource, /v-if="createdShare"/);
  assert.match(dialogSource, /createdShare\.extractCode/);
  assert.match(dialogSource, /revokeFileDeliveryShare/);
  assert.doesNotMatch(dialogSource, /NAS|MinIO|SecretKey|storageUri/);
});

test('share options stay within the backend-approved download limits', () => {
  for (const limit of [1, 5, 10, 30]) {
    assert.match(dialogSource, new RegExp(`:value="${limit}"`));
  }
  assert.doesNotMatch(dialogSource, /:value="50"/);
  assert.doesNotMatch(dialogSource, /:value="100"/);
});

test('registers the single-file public download route without requiring authentication', () => {
  assert.match(routerSource, /path: '\/s\/:shareToken'/);
  assert.match(routerSource, /name: 'public-file-share'/);
  assert.match(routerSource, /PublicFileSharePage\.vue/);
  assert.match(routerSource, /meta: \{ publicShare: true \}/);
});

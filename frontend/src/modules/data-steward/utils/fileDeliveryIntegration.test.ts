import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import {
  dataHubCurrentFileDownloadDecisionPath,
  dataHubFileDeliveryDownloadSessionPath,
  dataHubFileDeliveryPreparationPath,
  dataHubFileSharePath,
  dataHubFileShareRevokePath
} from '@zhuoyu/platform-contracts';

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
  assert.match(apiSource, /dataHubFileDeliveryPreparationPath\(/);
  assert.match(apiSource, /dataHubFileDeliveryDownloadSessionPath\(/);
  assert.match(apiSource, /dataHubCurrentFileDownloadDecisionPath\(/);
  assert.match(apiSource, /'Idempotency-Key': idempotencyKey/);
  assert.match(apiSource, /dataHubFileSharePath\(/);
  assert.match(apiSource, /dataHubFileShareRevokePath\(/);
  assert.equal(
    dataHubFileDeliveryPreparationPath('101', '202'),
    '/api/data-steward/file-delivery/projects/101/files/202/preparations'
  );
  assert.equal(
    dataHubFileDeliveryDownloadSessionPath('101', '202'),
    '/api/data-steward/file-delivery/projects/101/files/202/download-sessions'
  );
  assert.equal(
    dataHubCurrentFileDownloadDecisionPath('101', '202'),
    '/api/data-steward/file-delivery/projects/101/files/202/download-decisions'
  );
  assert.equal(
    dataHubFileSharePath('101', '202'),
    '/api/data-steward/file-delivery/projects/101/files/202/shares'
  );
  assert.equal(
    dataHubFileShareRevokePath('101', 'share/1'),
    '/api/data-steward/file-delivery/projects/101/shares/share%2F1:revoke'
  );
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

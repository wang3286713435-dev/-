import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const gate = readFileSync(
  new URL('../../../../scripts/dev/check-fm1-readonly-file-manager.sh', import.meta.url),
  'utf8',
);

test('production gate builds the unified file manager without a feature flag', () => {
  assert.doesNotMatch(gate, /VITE_COLLAB_UNIFIED_FILE_MANAGER=true/);
  assert.match(gate, /VITE_DATAHUB_BASE_URL=https:\/\/datahub\.zhuoyusmart\.top\//);
  assert.match(gate, /files-v2\/root/);
  assert.match(gate, /按项目目录浏览、搜索、预览和下载你有权访问的文件/);
  assert.match(gate, /VITE_COLLAB_UNIFIED_FILE_MANAGER/);
});

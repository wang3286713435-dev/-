import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(
  new URL('./BimLwProjectDashboard.vue', import.meta.url),
  'utf8'
);

test('presents project BIM conversion totals as one compact status ledger', () => {
  assert.match(source, /aria-label="项目轻量化统计"/);
  assert.match(source, /IFC/);
  assert.match(source, /RVT/);
  assert.match(source, /未轻量化/);
  assert.match(source, /等待中/);
  assert.match(source, /转换中/);
  assert.match(source, /已就绪/);
  assert.match(source, /源文件未就绪/);
  assert.match(source, /summary\.sourceNotReady/);
  assert.doesNotMatch(source, /metric-card|stat-card/);
});

test('renders the real project queue as a dense list with truthful progress', () => {
  assert.match(source, /<table/);
  assert.match(source, /v-for="item in items"/);
  assert.match(source, /<BimProgressStrip/);
  assert.match(source, /item\.state === 'QUEUED' \|\| item\.state === 'RUNNING'/);
  assert.match(source, /暂无符合条件的模型文件/);
});

test('only exposes server-authorized actions and keeps double click as one activation event', () => {
  assert.match(source, /from '\.\/bim-lw-project-dashboard-controller'/);
  assert.match(source, /can\(item, 'VIEW_MODEL'\)/);
  assert.match(source, /can\(item, 'SUBMIT_LIGHTWEIGHT'\)/);
  assert.match(source, /can\(item, 'RETRY_LIGHTWEIGHT'\)/);
  assert.match(source, /@dblclick="\$emit\('activate', item\)"/);
  assert.match(source, /submit: \[item: BimLwProjectItemView\]/);
  assert.match(source, /retry: \[item: BimLwProjectItemView\]/);
  assert.doesNotMatch(source, /item\.state === 'NOT_LIGHTWEIGHTED'[^\n]*提交/);
});

test('loads the next server page explicitly without pretending all models are already present', () => {
  assert.match(source, /hasMore: boolean/);
  assert.match(source, /loadingMore: boolean/);
  assert.match(source, /v-if="hasMore"/);
  assert.match(source, /@click="\$emit\('loadMore'\)"/);
  assert.match(source, /loadingMore \? '加载中…' : '加载更多'/);
});

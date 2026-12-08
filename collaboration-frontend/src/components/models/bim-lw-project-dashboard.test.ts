import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import ts from 'typescript';
import * as vue from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';
import { renderToString } from 'vue/server-renderer';
import { normalizeProjectMacExecutionCapability } from './project-mac-execution-capability';
import type { BimLwProjectItemView } from './bim-lw-project-dashboard-controller';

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
  assert.match(source, /v-for="item in displayedItems"/);
  assert.match(source, /<BimProgressStrip/);
  assert.match(source, /v-if="item\.state === 'QUEUED'"/);
  assert.match(source, /queuePosition/);
  assert.match(source, /v-else-if="item\.state === 'RUNNING'"/);
  assert.doesNotMatch(source, /item\.state === 'QUEUED' \|\| item\.state === 'RUNNING'/);
  assert.match(source, /暂无符合条件的模型文件/);
});

test('optional queue-only mode preserves worker statistics and never infers empty queue from one filtered page', () => {
  assert.match(source, /queueOnly\?: boolean/);
  assert.match(source, /queueOnly: false/);
  assert.match(source, /v-if="!queueOnly" class="bim-lw-dashboard__ledger"/);
  assert.match(source, /props\.queueOnly \? props\.items\.filter/);
  assert.match(source, /当前页暂无队列记录，可加载更多/);
  assert.match(source, /summary\.queued \+ props\.summary\.running \+ props\.summary\.failed/);
  assert.match(source, /继续扫描任务页/);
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
  assert.match(source, /loadingMore \? '加载中…' : \(queueOnly \? '继续扫描任务页' : '加载更多'\)/);
});

test('shows the real automation queue and every worker node state', () => {
  assert.match(source, /automation\.effectiveEnabled/);
  assert.match(source, /queue\.manualHighWaiting/);
  assert.match(source, /queue\.autoNormalWaiting/);
  assert.match(source, /v-for="worker in workers"/);
  assert.match(source, /ACTIVE/);
  assert.match(source, /PAUSED/);
  assert.match(source, /DRAINING/);
  assert.match(source, /OFFLINE/);
  assert.match(source, /aria-label="轻量化 Worker 状态"/);
});

async function renderWorkers(executionCapability?: Record<string, unknown> | null, items: BimLwProjectItemView[] = []) {
  const script = compileScript(parse(source).descriptor, { id: 'dashboard-worker-route', inlineTemplate: true });
  const output = ts.transpileModule(script.content, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
  }).outputText;
  const module = { exports: {} as { default: vue.Component } };
  const modules: Record<string, unknown> = { vue, './BimProgressStrip.vue': { default: () => null } };
  new Function('require', 'module', 'exports', output)((name: string) => {
    assert.ok(name in modules, `unexpected dependency: ${name}`);
    return modules[name];
  }, module, module.exports);
  return renderToString(vue.createSSRApp(module.exports.default, {
    summary: { queued: 0, running: 0, failed: 0 }, automation: { effectiveEnabled: false, modifiableScopes: [] },
    queue: { manualHighWaiting: 0, autoNormalWaiting: 0 },
    workers: [{ nodeHandle: 'windows-old', displayName: 'Windows 旧节点', status: 'OFFLINE', sourceFormats: ['IFC'],
      activeAttempts: 0, maxConcurrency: 4 }],
    items, hasMore: false, loadingMore: false, policyUpdating: false, prioritizingFileId: null, queueOnly: items.length === 0,
    ...(executionCapability !== undefined && { executionCapability }),
  }));
}

test('a proven project Mac route replaces the global Windows status in the rendered menu', async () => {
  const html = await renderWorkers({ route: 'MAC_OCI', availability: 'BUSY', maxConcurrent: 1 });
  assert.match(html, /Mac 转换/);
  assert.match(html, /转换或清理中/);
  assert.match(html, /并发上限 1/);
  assert.doesNotMatch(html, /Windows 旧节点|离线|0\/4/);
});

test('does not invent capacity and keeps the legacy view when no project route was proven', async () => {
  const unknownCapacity = await renderWorkers({ route: 'MAC_OCI', availability: 'UNAVAILABLE', maxConcurrent: null });
  assert.match(unknownCapacity, /Mac 转换/);
  assert.match(unknownCapacity, /暂不可接单/);
  assert.doesNotMatch(unknownCapacity, /并发上限|Windows 旧节点/);

  const legacy = await renderWorkers(null);
  assert.match(legacy, /Windows 旧节点/);
  assert.doesNotMatch(legacy, /Mac 转换|并发上限/);
});

test('renders an explicit Mac route with missing live status without surfacing the old Windows node', async () => {
  const report = normalizeProjectMacExecutionCapability({ route: 'MAC_OCI', maxConcurrent: 1 });
  const html = await renderWorkers(report);
  assert.match(html, /Mac 转换/);
  assert.match(html, /运行状态待确认/);
  assert.match(html, /data-state="UNKNOWN"/);
  assert.doesNotMatch(html, /Windows 旧节点|离线|并发上限|可领取任务/);
});

test('Mac status does not hide an authorized READY preview or grant conversion actions', async () => {
  const items: BimLwProjectItemView[] = [
    { fileId: 'ready', fileName: '已就绪.ifc', sourceFormat: 'IFC', sourceSizeBytes: 1024,
      state: 'READY', allowedActions: ['VIEW_MODEL'] },
    { fileId: 'ungranted', fileName: '未就绪.ifc', sourceFormat: 'IFC', sourceSizeBytes: 1024,
      state: 'NOT_LIGHTWEIGHTED', allowedActions: [] },
    { fileId: 'failed', fileName: '失败.ifc', sourceFormat: 'IFC', sourceSizeBytes: 1024,
      state: 'FAILED', allowedActions: [] },
  ];
  for (const availability of [undefined, 'AVAILABLE']) {
    const report = normalizeProjectMacExecutionCapability({ route: 'MAC_OCI', availability });
    const html = await renderWorkers(report, items);
    assert.match(html, /打开预览/);
    assert.doesNotMatch(html, /加入队列|重新轻量化|启用本项目自动化/);
  }
});

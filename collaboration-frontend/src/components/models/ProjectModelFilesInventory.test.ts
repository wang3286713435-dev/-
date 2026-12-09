import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import test from 'node:test';
import type { ModelFileInventoryItem } from '@zhuoyu/platform-contracts';
import ts from 'typescript';
import { createRenderer, createSSRApp, nextTick, reactive, type Component } from 'vue';
import { renderToString } from 'vue/server-renderer';
import { parse, compileScript, compileTemplate } from 'vue/compiler-sfc';
import type { ProjectModelFileInventoryState } from './project-model-file-inventory-controller';

type SearchTimers = {
  setTimeout: (callback: () => void, delay: number) => unknown;
  clearTimeout: (timer: unknown) => void;
};

function inventoryComponent(timers?: SearchTimers): Component {
  const source = readFileSync(new URL('./ProjectModelFilesInventory.vue', import.meta.url), 'utf8');
  const { descriptor } = parse(source);
  const script = compileScript(descriptor, { id: 'inventory-behavior-test', inlineTemplate: true });
  const output = ts.transpileModule(script.content, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
  }).outputText;
  const module = { exports: {} as { default: Component } };
  new Function('require', 'module', 'exports', 'setTimeout', 'clearTimeout', output)(
    createRequire(import.meta.url), module, module.exports, timers?.setTimeout ?? setTimeout, timers?.clearTimeout ?? clearTimeout
  );
  return module.exports.default;
}

function renderInventory(state: ProjectModelFileInventoryState, errorMessage = ''): Promise<string> {
  return renderToString(createSSRApp(inventoryComponent(), { state, errorMessage }));
}

function model(revisionNumber: number | null = 7): ModelFileInventoryItem {
  return {
    file: {
      access: {
        projectId: '700', resourceType: 'FILE', lifecycleState: 'ACTIVE', storageState: 'OBJECT_STORED',
        availabilityReason: 'AVAILABLE', allowedActions: ['VIEW'], rowVersion: 1,
        identity: { fileId: 'model-a', revisionId: 'opaque-revision-991', directoryId: null, parentId: null,
          trashEntryId: null, copyTaskId: null, zipTaskId: null, uploadSessionId: null }
      },
      name: '建筑模型.ifc', extension: 'ifc', mimeType: null, sizeBytes: 1024, revisionNumber,
      modifiedAt: null, hasChildren: false, locationLabel: '建筑专业', platformAssetCode: null,
      matchType: null, matchedValue: null, breadcrumbs: null
    },
    sourceFormat: 'IFC', conversionSupported: true, state: 'NOT_LIGHTWEIGHTED', conversion: null
  };
}

function readyState(items = [model()]): ProjectModelFileInventoryState {
  return {
    projectId: 700, status: 'ready', refreshing: false, loadingMore: false,
    query: '', format: '', formats: ['IFC'],
    summary: { total: 21, ifc: 21, rvt: 0, other: 0, notLightweighted: 18, formats: { IFC: 21 },
      states: { SOURCE_NOT_READY: 0, NOT_LIGHTWEIGHTED: 18, QUEUED: 2, RUNNING: 0, READY: 1, FAILED: 0, UNSUPPORTED: 0 } },
    items, nextCursor: 'next-page', hasMore: true, error: null
  };
}

test('the compact inventory shows all permitted project model formats without cards or table metadata', async () => {
  const rvt = model(31);
  rvt.file.name = '机电模型.rvt';
  rvt.file.access.identity.fileId = 'model-rvt';
  rvt.sourceFormat = 'RVT';
  rvt.state = 'UNSUPPORTED';
  rvt.conversionSupported = false;
  const other = model(45);
  other.file.name = '存档模型.nwd';
  other.file.access.identity.fileId = 'model-nwd';
  other.sourceFormat = 'NWD';
  other.state = 'UNSUPPORTED';
  other.conversionSupported = false;
  const denied = model();
  denied.file.name = '无权限模型.ifc';
  denied.file.access.identity.fileId = 'model-denied';
  denied.file.access.allowedActions = [];
  const foreign = model();
  foreign.file.name = '其他项目.ifc';
  foreign.file.access.identity.fileId = 'model-foreign';
  foreign.file.access.projectId = '701';
  const html = await renderInventory(readyState([model(), rvt, other, denied, foreign]));
  assert.match(html, /<form[^>]*role="search"/);
  assert.match(html, /<input[^>]*type="search"/);
  assert.match(html, /建筑模型\.ifc/);
  assert.match(html, /机电模型\.rvt[\s\S]*?仅存档/);
  assert.match(html, /存档模型\.nwd[\s\S]*?仅存档/);
  assert.doesNotMatch(html, /<table|<select|<dl|V31|V45|opaque-revision|目录位置|定位原文件|模型总数|状态分布|其他项目\.ifc|无权限模型\.ifc/);
});

test('inventory keeps truthful states and named controls, without secondary file operations', async () => {
  const request = model();
  request.conversion = {
    fileId: request.file.access.identity.fileId!, fileName: request.file.name, sourceFormat: 'IFC',
    sourceRevisionId: request.file.access.identity.revisionId, sourceSizeBytes: 1024,
    state: 'NOT_LIGHTWEIGHTED', allowedActions: ['SUBMIT_LIGHTWEIGHT']
  };
  const ready = structuredClone(request);
  ready.file.name = '可预览模型.ifc';
  ready.file.access.identity.fileId = 'ready-model';
  ready.state = 'READY';
  ready.conversion = { ...request.conversion, fileId: 'ready-model', state: 'READY', allowedActions: ['VIEW_MODEL'] };
  const pending = structuredClone(request);
  pending.file.name = '待转换模型.ifc';
  pending.file.access.identity.fileId = 'pending-model';
  pending.state = 'QUEUED';
  pending.conversion = { ...request.conversion, fileId: 'pending-model', state: 'QUEUED', allowedActions: [] };
  const foreignRevision = structuredClone(ready);
  foreignRevision.file.name = '版本已变模型.ifc';
  foreignRevision.file.access.identity.fileId = 'changed-model';
  foreignRevision.conversion = { ...ready.conversion, fileId: 'changed-model', sourceRevisionId: 'old-source' };
  const html = await renderInventory(readyState([request, ready, pending, foreignRevision]));
  assert.match(html, /<button[^>]*aria-label="加入队列：建筑模型.ifc"[^>]*>加入队列<\/button>/);
  assert.match(html, /<button[^>]*aria-label="打开预览（新标签页）：可预览模型.ifc"[^>]*>打开预览<\/button>/);
  assert.match(html, /待转换模型\.ifc[\s\S]*?排队中/);
  assert.match(html, /版本已变模型\.ifc[\s\S]*?不可预览/);
  assert.doesNotMatch(html, /<button[^>]*>(?:重试转换|重试轻量化|下载|提升优先级|定位原文件)<\/button>/);
});

test('inventory keeps paging, filtered empty, initial error and retry states', async () => {
  const emptyPage = readyState([]);
  const page = await renderInventory(emptyPage);
  assert.match(page, /本页没有可显示的模型/);
  assert.match(page, />加载更多<\/button>/);
  const empty = await renderInventory({ ...emptyPage, hasMore: false, nextCursor: null, query: '综合管线' });
  assert.match(empty, /未找到匹配的模型/);
  assert.doesNotMatch(empty, />加载更多<\/button>/);
  const error = await renderInventory({ ...emptyPage, status: 'error' }, '服务不可用');
  assert.match(error, /role="alert"[\s\S]*?服务不可用[\s\S]*?>重新加载<\/button>/);
});

test('the connected project model pages and inventory compile as Vue templates', () => {
  for (const relative of ['./ProjectModelFilesInventory.vue', './BimLwProjectDashboard.vue', '../../views/ProjectModelsView.vue']) {
    const source = readFileSync(new URL(relative, import.meta.url), 'utf8');
    const result = parse(source);
    assert.deepEqual(result.errors, []);
    assert.deepEqual(compileTemplate({ source: result.descriptor.template!.content, filename: relative, id: 'model-page-test' }).errors, []);
  }
});

type Host = {
  tag: string;
  text: string;
  value: string;
  children: Host[];
  parent: Host | null;
  props: Record<string, unknown>;
  focus: () => void;
};

function host(tag: string, text = ''): Host {
  return { tag, text, value: '', children: [], parent: null, props: {}, focus: () => {} };
}

function remove(node: Host): void {
  if (node.parent) node.parent.children = node.parent.children.filter(child => child !== node);
  node.parent = null;
}

function find(root: Host, tag: string, text?: string): Host {
  const descendants = (current: Host): Host[] => [current, ...current.children.flatMap(descendants)];
  const found = descendants(root).find(node => node.tag === tag && (text === undefined || node.text === text));
  assert.ok(found, `missing ${tag} ${text ?? ''}`);
  return found;
}

function dispatch(target: Host, name: string, extra: Record<string, unknown> = {}): void {
  let stopped = false;
  const event = { target, currentTarget: target, detail: 0, stopPropagation() { stopped = true; }, preventDefault() {}, ...extra };
  for (let current: Host | null = target; current && !stopped; current = current.parent) {
    event.currentTarget = current;
    const handler = current.props[name] as ((event: unknown) => void) | undefined;
    handler?.(event);
  }
}

function mountInventory(items: ModelFileInventoryItem[]) {
  const state = reactive(readyState(items));
  const root = host('root');
  const requests: [string, string][] = [];
  const previews: ModelFileInventoryItem[] = [];
  let sequence = 0;
  const pending = new Map<number, () => void>();
  const renderer = createRenderer<Host, Host>({
    patchProp: (node, key, _previous, next) => { node.props[key] = next; },
    insert: (node, parent, before) => {
      remove(node);
      const index = before ? parent.children.indexOf(before) : -1;
      parent.children.splice(index < 0 ? parent.children.length : index, 0, node);
      node.parent = parent;
    },
    remove,
    createElement: host,
    createText: text => host('text', text),
    createComment: text => host('comment', text),
    setText: (node, text) => { node.text = text; },
    setElementText: (node, text) => { node.children = []; node.text = text; },
    parentNode: node => node.parent,
    nextSibling: node => node.parent?.children[node.parent.children.indexOf(node) + 1] ?? null
  });
  const app = renderer.createApp(inventoryComponent({
    setTimeout: (callback, delay) => { assert.equal(delay, 250); pending.set(++sequence, callback); return sequence; },
    clearTimeout: timer => { pending.delete(timer as number); }
  }), {
    state, errorMessage: '',
    onSearch: (keyword: string, format: string) => { requests.push([keyword, format]); state.query = keyword; },
    onPreview: (item: ModelFileInventoryItem) => { previews.push(item); }
  });
  app.mount(root);
  const flushTimers = () => {
    const callbacks = [...pending.values()];
    pending.clear();
    callbacks.forEach(callback => callback());
  };
  return { app, root, state, requests, previews, flushTimers };
}

test('quick search debounces to the latest term and always asks for all project model formats', async () => {
  const ui = mountInventory([]);
  const input = find(ui.root, 'input');
  input.value = 'A'; dispatch(input, 'onInput');
  input.value = ' B2 '; dispatch(input, 'onInput');
  assert.deepEqual(ui.requests, []);
  ui.flushTimers();
  assert.deepEqual(ui.requests, [['B2', '']]);
  input.value = '细部'; dispatch(input, 'onInput');
  dispatch(find(ui.root, 'form'), 'onSubmit');
  ui.flushTimers();
  assert.deepEqual(ui.requests, [['B2', ''], ['细部', '']]);
  await nextTick();
  let focused = false;
  input.focus = () => { focused = true; };
  dispatch(find(ui.root, 'button', '清空'), 'onClick');
  assert.deepEqual(ui.requests, [['B2', ''], ['细部', ''], ['', '']]);
  assert.equal(focused, true);
  ui.app.unmount();
});

test('IME composition and project changes cancel tentative search terms', async () => {
  const ui = mountInventory([]);
  const input = find(ui.root, 'input');
  input.value = 'd'; dispatch(input, 'onInput');
  input.value = '地'; dispatch(input, 'onInput', { isComposing: true });
  dispatch(find(ui.root, 'form'), 'onSubmit');
  ui.flushTimers();
  assert.deepEqual(ui.requests, []);
  input.value = '地下室'; dispatch(input, 'onCompositionend');
  ui.flushTimers();
  assert.deepEqual(ui.requests, [['地下室', '']]);
  input.value = '不应提交'; dispatch(input, 'onInput');
  ui.state.projectId = 701;
  ui.state.query = '';
  await nextTick();
  ui.flushTimers();
  assert.deepEqual(ui.requests, [['地下室', '']]);
  input.value = '卸载'; dispatch(input, 'onInput');
  ui.app.unmount();
  ui.flushTimers();
  assert.deepEqual(ui.requests, [['地下室', '']]);
});

test('double click activates ready or eligible IFC rows, while each named button fires once and only for current results', async () => {
  const submit = model();
  submit.conversion = {
    fileId: submit.file.access.identity.fileId!, fileName: submit.file.name, sourceFormat: 'IFC',
    sourceRevisionId: submit.file.access.identity.revisionId, sourceSizeBytes: 1024,
    state: 'NOT_LIGHTWEIGHTED', allowedActions: ['SUBMIT_LIGHTWEIGHT']
  };
  const ready = structuredClone(submit);
  ready.file.name = '已完成.ifc';
  ready.file.access.identity.fileId = 'ready-file';
  ready.state = 'READY';
  ready.conversion = { ...submit.conversion, fileId: 'ready-file', state: 'READY', allowedActions: ['VIEW_MODEL'] };
  const ui = mountInventory([submit, ready]);
  const submitRow = find(ui.root, 'strong', submit.file.name).parent!;
  const readyRow = find(ui.root, 'strong', ready.file.name).parent!;
  dispatch(submitRow, 'onDblclick', { detail: 2 });
  assert.deepEqual(ui.previews.map(item => item.file.name), ['建筑模型.ifc']);
  dispatch(readyRow, 'onDblclick', { detail: 2 });
  assert.deepEqual(ui.previews.map(item => item.file.name), ['建筑模型.ifc', '已完成.ifc']);

  const previewButton = find(readyRow, 'button', '打开预览');
  dispatch(previewButton, 'onClick', { detail: 1 });
  dispatch(previewButton, 'onClick', { detail: 2 });
  dispatch(previewButton, 'onDblclick', { detail: 2 });
  dispatch(find(submitRow, 'button', '加入队列'), 'onClick');
  assert.deepEqual(ui.previews.map(item => item.file.name), ['建筑模型.ifc', '已完成.ifc', '已完成.ifc', '建筑模型.ifc']);

  const input = find(ui.root, 'input');
  input.value = '其他模型'; dispatch(input, 'onInput');
  await nextTick();
  dispatch(readyRow, 'onDblclick', { detail: 2 });
  dispatch(previewButton, 'onClick');
  assert.equal(ui.previews.length, 4);
  ui.app.unmount();
});

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { setImmediate } from 'node:timers/promises';
import test from 'node:test';
import ts from 'typescript';
import * as vue from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';
import * as activity from '../../api/ifc-activity';
import * as appleMotion from '../../lib/apple-motion';
import * as auth from '../../lib/collaboration-auth-epoch';
import * as roles from '../../lib/project-roles';
import { projectWorkspaceLifecycleStore as lifecycle } from '../../stores/useProjectWorkspaceLifecycleStore';
import * as sizes from '../files/file-list';
import * as transferPresentation from '../files/transfer-ui/transfer-center-presentation';
import * as feed from './ifc-activity-feed';

class Element extends EventTarget {
  props: Record<string, unknown> = {};
  readonly style = { display: '' };
  children: Element[] = [];
  parent: Element | null = null;
  constructor(readonly tag: string, public text = '') { super(); vue.markRaw(this); }
  get content(): string { return this.text + this.children.map((n) => n.content).join(''); }
  contains(item: Element): boolean { return this === item || this.children.some((child) => child.contains(item)); }
  focus() {}
  nodes(): Element[] { return [this, ...this.children.flatMap((n) => n.nodes())]; }
}

function detach(node: Element) {
  if (node.parent) node.parent.children.splice(node.parent.children.indexOf(node), 1);
  node.parent = null;
}
const renderer = vue.createRenderer<Element, Element>({
  createElement: (tag) => new Element(tag),
  createText: (text) => new Element('#text', text),
  createComment: () => new Element('#comment'),
  setText: (n, v) => { n.text = v; },
  setElementText: (n, v) => { n.children = []; n.text = v; },
  patchProp: (n, k, _old, v) => { n.props[k] = v; },
  insert(n, parent, anchor) {
    detach(n);
    n.parent = parent;
    parent.children.splice(anchor ? parent.children.indexOf(anchor) : parent.children.length, 0, n);
  },
  remove: detach,
  parentNode: (n) => n.parent,
  nextSibling: (n) => n.parent?.children[n.parent.children.indexOf(n) + 1] ?? null
});

function sfc(path: string, deps: Record<string, unknown> = {}): vue.Component {
  const { descriptor, errors } = parse(readFileSync(new URL(path, import.meta.url), 'utf8'));
  assert.deepEqual(errors, []);
  const compiled = compileScript(descriptor, {
    id: path,
    inlineTemplate: true,
    templateOptions: { compilerOptions: { hoistStatic: false } }
  });
  const js = ts.transpileModule(compiled.content, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
  }).outputText;
  const result = { exports: {} as { default: vue.Component } };
  new Function('require', 'exports', js)((key: string) => {
    if (key === 'vue') return vue;
    assert.ok(key in deps, key);
    return deps[key];
  }, result.exports);
  return result.exports.default;
}

test('single top-bar queue tracks active progress and completed outcomes across projects without file-notification polling', async (t) => {
  const icon = { default: { render: () => null } };
  const menus = sfc('../files/FileActivityMenus.vue', {
    './FileManagerIcon.vue': icon,
    '@/lib/apple-motion': appleMotion
  });
  const center = sfc('../files/transfer-ui/TransferCenter.vue', {
    '../FileManagerIcon.vue': icon,
    '../file-list': sizes,
    './transfer-center-presentation': transferPresentation
  });
  const component = sfc('./WorkspaceIfcActivity.vue', {
    '@/api/ifc-activity': activity,
    '@/components/files/FileActivityMenus.vue': { default: menus },
    '@/components/files/project-transfer-scope': { useProjectTransfers: () => null },
    '@/components/files/transfer-ui/TransferCenter.vue': { default: center },
    '@/components/files/transfer-ui/transfer-center-presentation': transferPresentation,
    '@/lib/apple-motion': appleMotion,
    '@/lib/collaboration-auth-epoch': auth,
    '@/lib/project-roles': roles,
    '@/stores/useProjectWorkspaceLifecycleStore': { projectWorkspaceLifecycleStore: lifecycle },
    './ifc-activity-feed': feed
  });
  const root = new Element('root');
  const timers = new Map<number, () => void>();
  let timerId = 0;
  const win = Object.assign(new EventTarget(), {
    setTimeout(cb: () => void) { timers.set(++timerId, cb); return timerId; },
    clearTimeout(id: number) { timers.delete(id); }
  });
  const globals = new Map<string, PropertyDescriptor | undefined>();
  function install(name: string, value: unknown) {
    globals.set(name, Object.getOwnPropertyDescriptor(globalThis, name));
    Object.defineProperty(globalThis, name, { configurable: true, value });
  }
  let app: vue.App<Element> | undefined;
  let generation = 0;
  t.after(() => {
    app?.unmount();
    lifecycle.release(generation);
    auth.advanceCollaborationAuthEpoch();
    for (const [name, prior] of globals) {
      if (prior) Object.defineProperty(globalThis, name, prior);
      else Reflect.deleteProperty(globalThis, name);
    }
  });
  install('Node', Element);
  install('document', Object.assign(new EventTarget(), { visibilityState: 'visible' }));
  install('window', win);

  const when = '2026-12-02T10:00:00Z';
  const row = (id: string, status: activity.IfcActivity['status'], progressPercent: number | null = null) =>
    ({ id, status, title: '模型轻量化', message: '项目转换任务', updatedAt: when, progressPercent });
  let items = [row('source-a', 'QUEUED')];
  const requests: string[] = [];
  const unexpected: string[] = [];
  const fetcher: typeof fetch = async (input, init) => {
    const path = String(input);
    requests.push(path);
    const match = /^\/api\/collaboration\/projects\/(971|972)\/(.+)$/.exec(path);
    const project = match?.[1];
    const route = match?.[2];
    if (init?.method === 'GET' && route === 'bim-lw/activity?limit=20') {
      return Response.json({ code: 'OK', message: '', data: { projectId: project, items: project === '971' ? items : [] } });
    }
    unexpected.push(path);
    throw Error('Unexpected request: ' + path);
  };
  install('fetch', fetcher);
  const flush = async () => { await setImmediate(); await vue.nextTick(); };

  async function mount(projectId: number) {
    app?.unmount();
    generation = lifecycle.begin();
    const permissions = ['FILE:VIEW:PROJECT', 'BIM:VIEW:PROJECT'];
    const workspace = {
      projectId,
      projectName: '项目',
      roleCode: 'MEMBER',
      roleName: '成员',
      targetPath: `/p/${projectId}/files`,
      expiresAt: '2099-01-01T00:00:00Z'
    };
    lifecycle.publish(generation, workspace, { ...workspace, permissions });
    app = renderer.createApp(component, { projectId, permissions });
    app.mount(root);
    await flush();
  }
  function firstNode(find: (n: Element) => boolean) {
    const node = root.nodes().find(find);
    assert.ok(node, 'expected control exists in mounted queue');
    return node;
  }
  async function press(find: (n: Element) => boolean) {
    const button = firstNode((n) => n.tag === 'button' && find(n));
    (button.props.onClick as () => void)();
    await flush();
  }
  const badge = (label: string) => root.nodes().some((n) => n.props['aria-label'] === label);

  await mount(971);
  assert.ok(badge('1 个进行中'));
  await press((n) => n.content.startsWith('队列'));
  assert.match(root.content, /等待转换/);
  items = [row('source-a', 'RUNNING', 38)];
  assert.equal(timers.size, 1);
  [...timers.values()][0]!();
  await flush();
  assert.match(root.content, /正在转换/);
  assert.equal(firstNode((n) => n.tag === 'progress').props.value, 38);

  items = [row('source-a', 'READY'), row('source-b', 'FAILED')];
  win.dispatchEvent(new CustomEvent('collab:ifc-queue-changed', { detail: { projectId: 971 } }));
  await flush();
  await press((n) => n.content.trim().startsWith('最近完成'));
  assert.match(root.content, /转换完成/);
  assert.match(root.content, /转换失败/);

  await mount(972);
  await press((n) => n.content.trim().startsWith('队列'));
  assert.match(root.content, /暂无进行中的上传、打包或轻量化任务/);
  await press((n) => n.content.trim().startsWith('最近完成'));
  assert.match(root.content, /暂无最近完成记录/);
  assert.doesNotMatch(root.content, /转换失败|转换完成/);
  assert.ok(requests.includes('/api/collaboration/projects/972/bim-lw/activity?limit=20'));
  assert.deepEqual(unexpected, []);
});

test('unified top-bar queue combines local transfers & ZIP tasks with server tasks and deduplicates active session', async (t) => {
  const icon = { default: { render: () => null } };
  const menus = sfc('../files/FileActivityMenus.vue', {
    './FileManagerIcon.vue': icon,
    '@/lib/apple-motion': appleMotion
  });
  const center = sfc('../files/transfer-ui/TransferCenter.vue', {
    '../FileManagerIcon.vue': icon,
    '../file-list': sizes,
    './transfer-center-presentation': transferPresentation
  });
  const reconfirmCalls: unknown[] = [];
  const downloadZipCalls: string[] = [];
  const cancelSessionCalls: string[] = [];
  const uploadsState = vue.shallowReactive({
    activeSessionId: 'sess-local-1',
    items: [
      {
        id: 'item-local-1',
        batchId: 'batch-1',
        name: 'local-upload.ifc',
        state: 'TARGET_REQUIRES_CONFIRMATION',
        progress: 0,
        errorMessage: '请确认目录并继续',
        sizeBytes: 1024,
        relativePath: '',
        canRetry: false,
        entryOrdinal: null,
        targetDirectoryId: 'dir-1'
      }
    ]
  });
  const workspaceSession = vue.ref({
    projectId: 844,
    projectName: '测试项目',
    roleCode: 'PROJECT_OWNER',
    roleName: '项目负责人',
    targetPath: '/p/844/files',
    expiresAt: '2099-01-01T00:00:00Z'
  });
  const transferScope = {
    authority: { workspaceSession },
    transfers: vue.shallowRef({
      uploads: Object.assign(uploadsState, {
        reconfirm: (...args: unknown[]) => { reconfirmCalls.push(args); return true; },
        retry: () => {},
        discard: () => {},
        resolveConflict: () => {}
      }),
      downloads: { rows: [] },
      longTasks: {
        tasks: [{
          projectId: '844',
          taskId: 'zip-1',
          taskType: 'ZIP',
          state: 'SUCCEEDED',
          totalItems: 2,
          completedItems: 2,
          failedItems: 0,
          totalBytes: 100,
          completedBytes: 100,
          cancellable: false,
          expiresAt: null,
          rowVersion: 2,
          action: null,
          items: [],
          failures: []
        }],
        busyTaskId: null,
        errorMessage: null,
        add: () => {},
        refresh: async () => {},
        cancel: async () => {},
        downloadZip: async (id: string) => { downloadZipCalls.push(id); }
      },
      cancelUploadSession: async (sessionId: string) => { cancelSessionCalls.push(sessionId); }
    }),
    directoryBinding: vue.shallowRef({ directory: { id: 'dir-1', rowVersion: 7 }, locateDirectory: () => {} })
  };
  const component = sfc('./WorkspaceIfcActivity.vue', {
    '@/api/ifc-activity': activity,
    '@/components/files/FileActivityMenus.vue': { default: menus },
    '@/components/files/project-transfer-scope': { useProjectTransfers: () => transferScope },
    '@/components/files/transfer-ui/TransferCenter.vue': { default: center },
    '@/components/files/transfer-ui/transfer-center-presentation': transferPresentation,
    '@/lib/apple-motion': appleMotion,
    '@/lib/collaboration-auth-epoch': auth,
    '@/lib/project-roles': roles,
    '@/stores/useProjectWorkspaceLifecycleStore': { projectWorkspaceLifecycleStore: lifecycle },
    './ifc-activity-feed': feed
  });

  const root = new Element('root');
  const globals = new Map<string, PropertyDescriptor | undefined>();
  function install(name: string, value: unknown) {
    globals.set(name, Object.getOwnPropertyDescriptor(globalThis, name));
    Object.defineProperty(globalThis, name, { configurable: true, value });
  }
  const win = Object.assign(new EventTarget(), { setTimeout: () => 1, clearTimeout: () => {} });
  let app: vue.App<Element> | undefined;
  let generation = 0;
  t.after(() => {
    app?.unmount();
    lifecycle.release(generation);
    auth.advanceCollaborationAuthEpoch();
    for (const [name, prior] of globals) {
      if (prior) Object.defineProperty(globalThis, name, prior);
      else Reflect.deleteProperty(globalThis, name);
    }
  });
  install('Node', Element);
  install('document', Object.assign(new EventTarget(), { visibilityState: 'visible' }));
  install('window', win);
  const now = '2026-12-16T10:00:00Z';
  install('fetch', (async (input: string) => {
    if (String(input).includes('bim-lw/activity')) {
      return Response.json({
        code: 'OK',
        message: '',
        data: {
          projectId: '844',
          items: [
            { id: 'fup_sess-local-1:1', status: 'RUNNING', title: 'local-upload.ifc（文件上传中）', message: 'dup', updatedAt: now, progressPercent: 50 },
            { id: 'fup_sess-stuck-9:1', status: 'QUEUED', title: 'stuck.ifc（等待上传）', message: '等待上传', updatedAt: now, progressPercent: null },
            { id: 'tpub_pub1', status: 'QUEUED', title: 'temp.ifc（等待轻量化）', message: '排队中', updatedAt: now, progressPercent: null }
          ]
        }
      });
    }
    throw new Error('Unexpected fetch: ' + input);
  }) as typeof fetch);

  generation = lifecycle.begin();
  const permissions = ['FILE:VIEW:PROJECT', 'BIM:VIEW:PROJECT'];
  lifecycle.publish(generation, workspaceSession.value, { ...workspaceSession.value, permissions });
  app = renderer.createApp(component, { projectId: 844, permissions });
  app.mount(root);
  await setImmediate();
  await vue.nextTick();

  assert.ok(root.nodes().some((n) => n.props['aria-label'] === '3 个进行中'));
  const queueButton = root.nodes().find((n) => n.tag === 'button' && n.content.startsWith('队列'));
  assert.ok(queueButton);
  (queueButton.props.onClick as () => void)();
  await vue.nextTick();

  assert.match(root.content, /local-upload\.ifc/);
  assert.match(root.content, /stuck\.ifc（等待上传）/);
  assert.match(root.content, /temp\.ifc（等待轻量化）/);
  assert.doesNotMatch(root.content, /dup/, 'active local session is deduplicated from server active list');

  const cancelUploadBtn = root.nodes().find((n) => n.tag === 'button' && n.content.trim() === '取消上传');
  assert.ok(cancelUploadBtn);
  (cancelUploadBtn.props.onClick as () => void)();
  await setImmediate();
  assert.deepEqual(cancelSessionCalls, ['sess-stuck-9']);

  const reconfirmBtn = root.nodes().find((n) => n.tag === 'button' && n.content.trim() === '确认目录并继续');
  assert.ok(reconfirmBtn);
  (reconfirmBtn.props.onClick as () => void)();
  assert.equal(reconfirmCalls.length, 1);

  const completedTab = root.nodes().find((n) => n.tag === 'button' && n.content.trim().startsWith('最近完成'));
  assert.ok(completedTab);
  (completedTab.props.onClick as () => void)();
  await vue.nextTick();
  const downloadZipBtn = root.nodes().find((n) => n.tag === 'button' && n.content.trim() === '下载压缩包');
  assert.ok(downloadZipBtn);
  (downloadZipBtn.props.onClick as () => void)();
  assert.deepEqual(downloadZipCalls, ['zip-1']);
});

test('displays error message when cancelUploadSession rejects instead of failing silently', async (t) => {
  const icon = { default: { render: () => null } };
  const menus = sfc('../files/FileActivityMenus.vue', {
    './FileManagerIcon.vue': icon,
    '@/lib/apple-motion': appleMotion
  });
  const center = sfc('../files/transfer-ui/TransferCenter.vue', {
    '../FileManagerIcon.vue': icon,
    '../file-list': sizes,
    './transfer-center-presentation': transferPresentation
  });
  const workspaceSession = vue.ref({
    projectId: 844,
    projectName: '测试项目',
    roleCode: 'PROJECT_OWNER',
    roleName: '项目负责人',
    targetPath: '/p/844/files',
    expiresAt: '2099-01-01T00:00:00Z'
  });
  const transferScope = {
    authority: { workspaceSession },
    transfers: vue.shallowRef({
      uploads: { activeSessionId: null, items: [], retry: () => {}, reconfirm: () => true, discard: () => {}, resolveConflict: () => {}, cancel: async () => true },
      downloads: { rows: [] },
      longTasks: { tasks: [], busyTaskId: null, errorMessage: null, add: () => {}, refresh: async () => {}, cancel: async () => {}, downloadZip: async () => {} },
      cancelUploadSession: async () => { throw new Error('上传会话正在完成文件，暂不能取消'); }
    }),
    directoryBinding: vue.shallowRef(null)
  };
  const component = sfc('./WorkspaceIfcActivity.vue', {
    '@/api/ifc-activity': activity,
    '@/components/files/FileActivityMenus.vue': { default: menus },
    '@/components/files/project-transfer-scope': { useProjectTransfers: () => transferScope },
    '@/components/files/transfer-ui/TransferCenter.vue': { default: center },
    '@/components/files/transfer-ui/transfer-center-presentation': transferPresentation,
    '@/lib/apple-motion': appleMotion,
    '@/lib/collaboration-auth-epoch': auth,
    '@/lib/project-roles': roles,
    '@/stores/useProjectWorkspaceLifecycleStore': { projectWorkspaceLifecycleStore: lifecycle },
    './ifc-activity-feed': feed
  });

  const root = new Element('root');
  const globals = new Map<string, PropertyDescriptor | undefined>();
  function install(name: string, value: unknown) {
    globals.set(name, Object.getOwnPropertyDescriptor(globalThis, name));
    Object.defineProperty(globalThis, name, { configurable: true, value });
  }
  const win = Object.assign(new EventTarget(), { setTimeout: () => 1, clearTimeout: () => {} });
  let app: vue.App<Element> | undefined;
  let generation = 0;
  t.after(() => {
    app?.unmount();
    lifecycle.release(generation);
    auth.advanceCollaborationAuthEpoch();
    for (const [name, prior] of globals) {
      if (prior) Object.defineProperty(globalThis, name, prior);
      else Reflect.deleteProperty(globalThis, name);
    }
  });
  install('Node', Element);
  install('document', Object.assign(new EventTarget(), { visibilityState: 'visible' }));
  install('window', win);
  install('fetch', (async (input: string) => {
    if (String(input).includes('bim-lw/activity')) {
      return Response.json({
        code: 'OK',
        message: '',
        data: {
          projectId: '844',
          items: [
            { id: 'fup_sess-err-1:1', status: 'RUNNING', title: 'err.ifc（文件校验中）', message: '校验中', updatedAt: '2026-12-21T03:00:00Z', progressPercent: 99 }
          ]
        }
      });
    }
    throw new Error('Unexpected fetch: ' + input);
  }) as typeof fetch);

  generation = lifecycle.begin();
  const permissions = ['FILE:VIEW:PROJECT', 'BIM:VIEW:PROJECT'];
  lifecycle.publish(generation, workspaceSession.value, { ...workspaceSession.value, permissions });
  app = renderer.createApp(component, { projectId: 844, permissions });
  app.mount(root);
  await setImmediate();
  await vue.nextTick();

  const queueButton = root.nodes().find((n) => n.tag === 'button' && n.content.startsWith('队列'));
  assert.ok(queueButton);
  (queueButton.props.onClick as () => void)();
  await vue.nextTick();

  const cancelUploadBtn = root.nodes().find((n) => n.tag === 'button' && n.content.trim() === '取消上传');
  assert.ok(cancelUploadBtn);
  (cancelUploadBtn.props.onClick as () => void)();
  await setImmediate();
  await vue.nextTick();

  assert.match(root.content, /上传会话正在完成文件，暂不能取消/);
});

test('keeps failed duplicate local upload in active queue with highlight, retry, and cancel buttons', async (t) => {
  const icon = { default: { render: () => null } };
  const menus = sfc('../files/FileActivityMenus.vue', {
    './FileManagerIcon.vue': icon,
    '@/lib/apple-motion': appleMotion
  });
  const center = sfc('../files/transfer-ui/TransferCenter.vue', {
    '../FileManagerIcon.vue': icon,
    '../file-list': sizes,
    './transfer-center-presentation': transferPresentation
  });
  const highlighted: unknown[] = [];
  const retried: string[] = [];
  const dismissed: string[] = [];
  const workspaceSession = vue.ref({
    projectId: 844,
    projectName: '测试项目',
    roleCode: 'PROJECT_OWNER',
    roleName: '项目负责人',
    targetPath: '/p/844/files',
    expiresAt: '2099-01-01T00:00:00Z'
  });
  const transferScope = {
    authority: { workspaceSession },
    transfers: vue.shallowRef({
      uploads: {
        activeSessionId: null,
        items: [{
          id: 'b1:dup:0',
          batchId: 'b1',
          name: 'dup.ifc',
          state: 'FAILED',
          progress: 0,
          errorMessage: '当前目录已存在同名文件「dup.ifc」',
          sizeBytes: 123,
          relativePath: '',
          canRetry: true,
          entryOrdinal: null,
          targetDirectoryId: 'dir-1',
          conflictFileId: 'lfh_dup_1',
          conflictFileName: 'dup.ifc'
        }],
        retry: () => {},
        retryItem: (id: string) => { retried.push(id); return true; },
        dismiss: (id: string) => { dismissed.push(id); return true; },
        reconfirm: () => true,
        discard: () => {},
        resolveConflict: () => {},
        cancel: async () => true
      },
      downloads: { rows: [] },
      longTasks: { tasks: [], busyTaskId: null, errorMessage: null, add: () => {}, refresh: async () => {}, cancel: async () => {}, downloadZip: async () => {} }
    }),
    directoryBinding: vue.shallowRef({
      directory: { id: 'dir-1', rowVersion: 1 },
      locateDirectory: () => {},
      highlightFile: (payload: unknown) => { highlighted.push(payload); }
    })
  };
  const component = sfc('./WorkspaceIfcActivity.vue', {
    '@/api/ifc-activity': activity,
    '@/components/files/FileActivityMenus.vue': { default: menus },
    '@/components/files/project-transfer-scope': { useProjectTransfers: () => transferScope },
    '@/components/files/transfer-ui/TransferCenter.vue': { default: center },
    '@/components/files/transfer-ui/transfer-center-presentation': transferPresentation,
    '@/lib/apple-motion': appleMotion,
    '@/lib/collaboration-auth-epoch': auth,
    '@/lib/project-roles': roles,
    '@/stores/useProjectWorkspaceLifecycleStore': { projectWorkspaceLifecycleStore: lifecycle },
    './ifc-activity-feed': feed
  });

  const root = new Element('root');
  const globals = new Map<string, PropertyDescriptor | undefined>();
  function install(name: string, value: unknown) {
    globals.set(name, Object.getOwnPropertyDescriptor(globalThis, name));
    Object.defineProperty(globalThis, name, { configurable: true, value });
  }
  const win = Object.assign(new EventTarget(), { setTimeout: () => 1, clearTimeout: () => {} });
  let app: vue.App<Element> | undefined;
  let generation = 0;
  t.after(() => {
    app?.unmount();
    lifecycle.release(generation);
    auth.advanceCollaborationAuthEpoch();
    for (const [name, prior] of globals) {
      if (prior) Object.defineProperty(globalThis, name, prior);
      else Reflect.deleteProperty(globalThis, name);
    }
  });
  install('Node', Element);
  install('document', Object.assign(new EventTarget(), { visibilityState: 'visible' }));
  install('window', win);
  install('fetch', (async () => Response.json({ code: 'OK', message: '', data: { projectId: '844', items: [] } })) as typeof fetch);

  generation = lifecycle.begin();
  const permissions = ['FILE:VIEW:PROJECT', 'BIM:VIEW:PROJECT'];
  lifecycle.publish(generation, workspaceSession.value, { ...workspaceSession.value, permissions });
  app = renderer.createApp(component, { projectId: 844, permissions });
  app.mount(root);
  await setImmediate();
  await vue.nextTick();

  const queueButton = root.nodes().find((n) => n.tag === 'button' && n.content.startsWith('队列'));
  assert.ok(queueButton);
  (queueButton.props.onClick as () => void)();
  await vue.nextTick();

  assert.match(root.content, /当前目录已存在同名文件/);
  const highlightBtn = root.nodes().find((n) => n.tag === 'button' && n.content.trim() === '高亮重名文件');
  const retryBtn = root.nodes().find((n) => n.tag === 'button' && n.content.trim() === '重试');
  const cancelBtn = root.nodes().find((n) => n.tag === 'button' && n.content.trim() === '取消');
  assert.ok(highlightBtn);
  assert.ok(retryBtn);
  assert.ok(cancelBtn);

  (highlightBtn.props.onClick as () => void)();
  (retryBtn.props.onClick as () => void)();
  (cancelBtn.props.onClick as () => void)();
  assert.deepEqual(highlighted, [{ fileId: 'lfh_dup_1', directoryId: 'dir-1', fileName: 'dup.ifc' }]);
  assert.deepEqual(retried, ['b1:dup:0']);
  assert.deepEqual(dismissed, ['b1:dup:0']);
});

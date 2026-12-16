import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { setImmediate } from 'node:timers/promises';
import test from 'node:test';
import ts from 'typescript';
import * as vue from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';
import * as notifications from '../../api/file-notifications';
import * as activity from '../../api/ifc-activity';
import * as auth from '../../lib/collaboration-auth-epoch';
import * as roles from '../../lib/project-roles';
import { projectWorkspaceLifecycleStore as lifecycle } from '../../stores/useProjectWorkspaceLifecycleStore';
import * as sizes from '../files/file-list';
import * as transferPresentation from '../files/transfer-ui/transfer-center-presentation';
import * as feed from './ifc-activity-feed';

// Render the real Vue SFC templates/lifecycle into a small in-memory host. No browser or service.
class Element extends EventTarget {
  props: Record<string, unknown> = {};
  readonly style = { display: '' };
  children: Element[] = [];
  parent: Element | null = null;
  constructor(readonly tag: string, public text = '') { super(); vue.markRaw(this); }
  get content(): string { return this.text + this.children.map(n => n.content).join(''); }
  contains(item: Element): boolean { return this === item || this.children.some(child => child.contains(item)); }
  focus() {}
  nodes(): Element[] { return [this, ...this.children.flatMap(n => n.nodes())]; }
}

function detach(node: Element) {
  if (node.parent) node.parent.children.splice(node.parent.children.indexOf(node), 1);
  node.parent = null;
}
const renderer = vue.createRenderer<Element, Element>({
  createElement: tag => new Element(tag), createText: text => new Element('#text', text),
  createComment: () => new Element('#comment'), setText: (n, v) => { n.text = v; },
  setElementText: (n, v) => { n.children = []; n.text = v; },
  patchProp: (n, k, _old, v) => { n.props[k] = v; },
  insert(n, parent, anchor) {
    detach(n); n.parent = parent;
    parent.children.splice(anchor ? parent.children.indexOf(anchor) : parent.children.length, 0, n);
  },
  remove: detach, parentNode: n => n.parent, nextSibling: n => n.parent?.children[n.parent.children.indexOf(n) + 1] ?? null
});

function sfc(path: string, deps: Record<string, unknown> = {}): vue.Component {
  const { descriptor, errors } = parse(readFileSync(new URL(path, import.meta.url), 'utf8'));
  assert.deepEqual(errors, []);
  const compiled = compileScript(descriptor, { id: path, inlineTemplate: true,
    templateOptions: { compilerOptions: { hoistStatic: false } } });
  const js = ts.transpileModule(compiled.content, { compilerOptions: {
    module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022
  } }).outputText;
  const result = { exports: {} as { default: vue.Component } };
  new Function('require', 'exports', js)((key: string) => {
    if (key === 'vue') return vue;
    assert.ok(key in deps, key);
    return deps[key];
  }, result.exports);
  return result.exports.default;
}

test('mounted project top bar preserves queue progress, both outcomes, and file notices across pages without leaking projects', async (t) => {
  const icon = { default: { render: () => null } };
  const menus = sfc('../files/FileActivityMenus.vue', {
    '@/api/file-notifications': notifications, './FileManagerIcon.vue': icon
  });
  const center = sfc('../files/transfer-ui/TransferCenter.vue', {
    '../FileManagerIcon.vue': icon, '../file-list': sizes, './transfer-center-presentation': transferPresentation
  });
  const component = sfc('./WorkspaceIfcActivity.vue', {
    '@/api/ifc-activity': activity,
    '@/components/files/FileActivityMenus.vue': { default: menus },
    '@/components/files/project-transfer-scope': { useProjectTransfers: () => null },
    '@/components/files/transfer-ui/TransferCenter.vue': { default: center },
    '@/components/files/transfer-ui/transfer-center-presentation': transferPresentation,
    '@/lib/collaboration-auth-epoch': auth, '@/lib/project-roles': roles,
    '@/stores/useProjectWorkspaceLifecycleStore': { projectWorkspaceLifecycleStore: lifecycle }, './ifc-activity-feed': feed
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
    app?.unmount(); lifecycle.release(generation); auth.advanceCollaborationAuthEpoch();
    for (const [name, prior] of globals) {
      if (prior) Object.defineProperty(globalThis, name, prior); else Reflect.deleteProperty(globalThis, name);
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
    const project = match?.[1], route = match?.[2];
    const fileNotices = project === '971' ? [{ id: '16', title: '文件入库', message: '图纸入库成功', createdAt: when, readAt: null }] : [];
    let data: unknown;
    if (init?.method === 'GET' && route === 'bim-lw/activity?limit=20') data = { projectId: project, items: project === '971' ? items : [] };
    else if (init?.method === 'GET' && route === 'files-v2/notifications/unread-count') data = { unreadCount: fileNotices.length };
    else if (init?.method === 'GET' && route === 'files-v2/notifications?limit=20') data = { items: fileNotices, unreadCount: fileNotices.length };
    else { unexpected.push(path); throw Error('Unexpected request: ' + path); }
    return Response.json({ code: 'OK', message: '', data });
  };
  install('fetch', fetcher);
  const flush = async () => { await setImmediate(); await vue.nextTick(); };
  async function mount(projectId: number) {
    app?.unmount(); generation = lifecycle.begin();
    const permissions = ['FILE:VIEW:PROJECT', 'BIM:VIEW:PROJECT'];
    const workspace = { projectId, projectName: '项目', roleCode: 'MEMBER', roleName: '成员',
      targetPath: '/p/' + projectId, expiresAt: '2099-01-01T00:00:00Z' };
    lifecycle.publish(generation, workspace, { ...workspace, permissions });
    app = renderer.createApp(component, { projectId, permissions });
    app.mount(root); await flush();
  }
  function firstNode(find: (n: Element) => boolean) {
    const node = root.nodes().find(find);
    assert.ok(node, 'expected control exists in the mounted menu');
    return node;
  }
  async function press(find: (n: Element) => boolean) {
    const button = firstNode(n => n.tag === 'button' && find(n));
    (button.props.onClick as () => void)(); await flush();
  }
  const badge = (label: string) => root.nodes().some(n => n.props['aria-label'] === label);

  await mount(971);
  assert.ok(badge('1 个待处理'));
  await press(n => n.content.startsWith('队列'));
  assert.match(root.content, /等待转换/);
  items = [row('source-a', 'RUNNING', 38)];
  assert.equal(timers.size, 1);
  [...timers.values()][0]!(); await flush(); // actual handler normally invoked by the next poll
  assert.match(root.content, /正在转换/);
  assert.equal(firstNode(n => n.tag === 'progress').props.value, 38);

  app!.unmount(); app = undefined; // job A completes as the employee changes pages
  items = [row('source-a', 'READY'), row('source-b', 'RUNNING', 12)];
  await mount(971);
  assert.ok(badge('有新的轻量化结果'));
  await press(n => n.content.startsWith('通知'));
  assert.match(root.content, /转换完成/); assert.match(root.content, /图纸入库成功/);
  assert.equal(badge('有新的轻量化结果'), false);
  assert.ok(badge('1 条未读'), 'reading an IFC result must not mark a file notice read');
  await press(n => n.props['aria-label'] === '关闭通知');

  items = [row('source-a', 'READY'), row('source-b', 'FAILED')];
  win.dispatchEvent(new CustomEvent('collab:ifc-queue-changed', { detail: { projectId: 971 } }));
  await flush();
  assert.ok(badge('有新的轻量化结果'));
  await press(n => n.content.startsWith('队列'));
  assert.match(root.content, /暂无等待或转换中的任务/);
  await press(n => n.content.startsWith('通知'));
  assert.match(root.content, /转换完成/); assert.match(root.content, /转换失败/); assert.match(root.content, /图纸入库成功/);

  await mount(972);
  await press(n => n.content.startsWith('通知'));
  assert.match(root.content, /暂无转换结果/);
  assert.doesNotMatch(root.content, /转换失败|转换完成|图纸入库成功/);
  assert.equal(badge('有新的轻量化结果'), false);
  assert.ok(requests.includes('/api/collaboration/projects/972/bim-lw/activity?limit=20'));
  assert.deepEqual(unexpected, []);
});

test('unified top-bar queue combines local file transfers with server tasks, deduplicates active upload session, and supports reconfirm', async (t) => {
  const icon = { default: { render: () => null } };
  const menus = sfc('../files/FileActivityMenus.vue', {
    '@/api/file-notifications': notifications, './FileManagerIcon.vue': icon
  });
  const center = sfc('../files/transfer-ui/TransferCenter.vue', {
    '../FileManagerIcon.vue': icon, '../file-list': sizes, './transfer-center-presentation': transferPresentation
  });
  const reconfirmCalls: unknown[] = [];
  const uploadsState = vue.shallowReactive({
    activeSessionId: 'sess-local-1',
    items: [
      {
        id: 'item-local-1', batchId: 'batch-1', name: 'local-upload.ifc', state: 'TARGET_REQUIRES_CONFIRMATION',
        progress: 0, errorMessage: '请确认目录并继续', sizeBytes: 1024, relativePath: '',
        canRetry: false, entryOrdinal: null, targetDirectoryId: 'dir-1'
      }
    ]
  });
  const workspaceSession = vue.ref({
    projectId: 844, projectName: '测试项目', roleCode: 'PROJECT_OWNER',
    roleName: '项目负责人', targetPath: '/p/844/files', expiresAt: '2099-01-01T00:00:00Z'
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
      downloads: { rows: [] }
    }),
    directoryBinding: vue.shallowRef({ directory: { id: 'dir-1', rowVersion: 7 }, locateDirectory: () => {} })
  };
  const component = sfc('./WorkspaceIfcActivity.vue', {
    '@/api/ifc-activity': activity,
    '@/components/files/FileActivityMenus.vue': { default: menus },
    '@/components/files/project-transfer-scope': { useProjectTransfers: () => transferScope },
    '@/components/files/transfer-ui/TransferCenter.vue': { default: center },
    '@/components/files/transfer-ui/transfer-center-presentation': transferPresentation,
    '@/lib/collaboration-auth-epoch': auth, '@/lib/project-roles': roles,
    '@/stores/useProjectWorkspaceLifecycleStore': { projectWorkspaceLifecycleStore: lifecycle }, './ifc-activity-feed': feed
  });

  const root = new Element('root');
  const globals = new Map<string, PropertyDescriptor | undefined>();
  function install(name: string, value: unknown) {
    globals.set(name, Object.getOwnPropertyDescriptor(globalThis, name));
    Object.defineProperty(globalThis, name, { configurable: true, value });
  }
  const win = Object.assign(new EventTarget(), {
    setTimeout: () => 1,
    clearTimeout: () => {}
  });
  let app: vue.App<Element> | undefined;
  let generation = 0;
  t.after(() => {
    app?.unmount(); lifecycle.release(generation); auth.advanceCollaborationAuthEpoch();
    for (const [name, prior] of globals) {
      if (prior) Object.defineProperty(globalThis, name, prior); else Reflect.deleteProperty(globalThis, name);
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
            { id: 'tpub_pub1', status: 'QUEUED', title: 'temp.ifc（等待轻量化）', message: '排队中', updatedAt: now, progressPercent: null }
          ]
        }
      });
    }
    if (String(input).includes('unread-count')) return Response.json({ code: 'OK', message: '', data: { unreadCount: 0 } });
    return Response.json({ code: 'OK', message: '', data: { items: [], unreadCount: 0 } });
  }) as typeof fetch);

  generation = lifecycle.begin();
  const permissions = ['FILE:VIEW:PROJECT', 'BIM:VIEW:PROJECT'];
  lifecycle.publish(generation, workspaceSession.value, { ...workspaceSession.value, permissions });
  app = renderer.createApp(component, { projectId: 844, permissions });
  app.mount(root);
  await setImmediate();
  await vue.nextTick();

  // Badge counts 1 local pending upload + 1 non-duplicate server task = 2
  assert.ok(root.nodes().some(n => n.props['aria-label'] === '2 个待处理'));
  const queueButton = root.nodes().find(n => n.tag === 'button' && n.content.startsWith('队列'));
  assert.ok(queueButton);
  (queueButton.props.onClick as () => void)();
  await vue.nextTick();

  assert.match(root.content, /local-upload\.ifc/);
  assert.match(root.content, /temp\.ifc（等待轻量化）/);
  assert.doesNotMatch(root.content, /dup/, 'active local session is deduplicated from server active list');

  const reconfirmBtn = root.nodes().find(n => n.tag === 'button' && n.content.trim() === '确认目录并继续');
  assert.ok(reconfirmBtn);
  (reconfirmBtn.props.onClick as () => void)();
  assert.equal(reconfirmCalls.length, 1);
});

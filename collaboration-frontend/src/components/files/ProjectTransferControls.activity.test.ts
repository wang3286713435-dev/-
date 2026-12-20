import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import ts from 'typescript';
import * as vue from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';
import * as appleMotion from '../../lib/apple-motion';
import * as sizes from './file-list';
import * as presentation from './transfer-ui/transfer-center-presentation';

class Host {
  readonly props: Record<string, unknown> = {};
  readonly style = { display: '' };
  children: Host[] = [];
  parent: Host | null = null;
  constructor(readonly type: string, public text = '') { vue.markRaw(this); }
  get content(): string { return this.text + this.children.map((item) => item.content).join(''); }
  contains(item: Host): boolean { return this === item || this.children.some(child => child.contains(item)); }
}

function component(path: string, dependencies: Record<string, unknown>): vue.Component {
  const { descriptor, errors } = parse(readFileSync(new URL(path, import.meta.url), 'utf8'), { filename: path });
  assert.deepEqual(errors, []);
  const script = ts.transpileModule(compileScript(descriptor, { id: path, inlineTemplate: true }).content, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
  }).outputText;
  const module = { exports: {} as { default: vue.Component } };
  const load = (name: string) => {
    const value = name === 'vue' ? vue : dependencies[name];
    assert.ok(value, `unexpected component dependency: ${name}`);
    return value;
  };
  new Function('require', 'module', 'exports', script)(load, module, module.exports);
  return module.exports.default;
}

function match(root: Host, predicate: (node: Host) => boolean): Host[] {
  return [...(predicate(root) ? [root] : []), ...root.children.flatMap((child) => match(child, predicate))];
}

test('opening the file activity queue renders one shared list and in-panel actions do not close it', async (t) => {
  const root = new Host('root');
  const body = new Host('body');
  const listeners = new Map<string, Set<(event: { target: Host }) => void>>();
  const events = {
    addEventListener(name: string, handler: (event: { target: Host }) => void) {
      if (!listeners.has(name)) listeners.set(name, new Set());
      listeners.get(name)!.add(handler);
    },
    removeEventListener(name: string, handler: (event: { target: Host }) => void) { listeners.get(name)?.delete(handler); }
  };
  const restoreGlobals: Array<() => void> = [];
  let app: vue.App<Host> | undefined;
  t.after(() => {
    try { app?.unmount(); } finally { restoreGlobals.forEach((restore) => restore()); }
  });
  for (const [name, value] of Object.entries({ Node: Host, window: events,
    document: { ...events, visibilityState: 'visible' } })) {
    const old = Object.getOwnPropertyDescriptor(globalThis, name);
    Object.defineProperty(globalThis, name, { value, configurable: true });
    restoreGlobals.push(() => { if (old) Object.defineProperty(globalThis, name, old); else Reflect.deleteProperty(globalThis, name); });
  }
  const detach = (node: Host) => {
    if (node.parent) node.parent.children.splice(node.parent.children.indexOf(node), 1);
    node.parent = null;
  };
  const renderer = vue.createRenderer<Host, Host>({
    patchProp(node, key, _old, value) { node.props[key] = value; },
    insert(node, parent, anchor) {
      detach(node);
      node.parent = parent;
      parent.children.splice(anchor ? parent.children.indexOf(anchor) : parent.children.length, 0, node);
    },
    remove: detach,
    createElement: (tag) => new Host(tag),
    createText: (value) => new Host('#text', value),
    createComment: () => new Host('#comment'),
    setText(node, text) { node.text = text; },
    setElementText(node, text) { node.children = []; node.text = text; },
    parentNode: (node) => node.parent,
    nextSibling: (node) => node.parent?.children[node.parent.children.indexOf(node) + 1] ?? null,
    querySelector: () => body
  });
  const calls: string[] = [];
  const upload = { id: 'item-1', batchId: 'batch-1', name: '待恢复.pdf', state: 'FAILED', canRetry: true };
  const icon = { default: { render: () => null } };
  const menus = component('./FileActivityMenus.vue', {
    './FileManagerIcon.vue': icon,
    '@/api/file-notifications': { createFileNotificationsApi: () => ({ count: async () => 0 }) },
    '@/lib/apple-motion': appleMotion
  });
  const center = component('./transfer-ui/TransferCenter.vue', {
    '../FileManagerIcon.vue': icon, '../file-list': sizes, './transfer-center-presentation': presentation
  });
  const controls = component('./ProjectTransferControls.vue', {
    './FileActivityMenus.vue': { default: menus },
    './transfer-ui/TransferCenter.vue': { default: center },
    './transfer-ui/transfer-center-presentation': presentation,
    './project-transfer-scope': { useProjectTransfers: () => ({
      authority: { workspaceSession: vue.ref({ projectId: 844 }) },
      transfers: vue.shallowRef({ uploads: { items: [upload], notices: [],
        retry: (id: string) => calls.push(id), markNoticesRead: () => calls.push('local-read') },
      downloads: { rows: [] } })
    }) }
  });
  app = renderer.createApp(controls, { activityMenus: true });
  app.mount(root);
  await vue.nextTick();
  const [toggle] = match(root, (node) => node.type === 'button' && node.content.trim() === '文件传输队列');
  assert.ok(toggle, 'the file workspace has one queue menu');
  assert.equal(match(root, (node) => node.type === 'button' && node.content.trim() === '文件传输队列').length, 1);
  assert.equal(match(root, (node) => node.type === 'button' && node.content.trim() === '通知').length, 0, 'the workspace top bar owns project notifications');
  (toggle.props.onClick as () => void)();
  await vue.nextTick();
  const [panel] = match(root, (node) => node.props['aria-label'] === '文件传输队列');
  assert.ok(panel, 'the queue is expanded in the activity menu');
  const retry = match(panel, (node) => node.type === 'button' && node.content === '重试');
  assert.equal(retry.length, 1);
  assert.equal(match(body, (node) => node.type === 'button' && node.content === '重试').length, 0);
  for (const listener of listeners.get('pointerdown') ?? []) listener({ target: retry[0]! });
  await vue.nextTick();
  assert.ok(root.contains(retry[0]!), 'pointer interaction inside the queue does not close its menu');
  (retry[0]!.props.onClick as () => void)();
  assert.deepEqual(calls, ['batch-1']);
  assert.equal(toggle.props['aria-expanded'], true);
});

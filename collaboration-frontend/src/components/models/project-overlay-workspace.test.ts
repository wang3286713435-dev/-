import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import ts from 'typescript';
import * as vue from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';
import * as viewerReceiver from './project-overlay-receiver';
import type { ProjectOverlayBootstrap } from '@/api/project-overlay-bootstrap';

type Node = {
  type: string;
  text: string;
  props: Record<string, unknown>;
  children: Node[];
  parent: Node | null;
  contentWindow: object;
  focused: boolean;
  focus: () => void;
};

function makeNode(type: string, text = ''): Node {
  const node: Node = { type, text, props: {}, children: [], parent: null, contentWindow: {}, focused: false,
    focus: () => { node.focused = true; } };
  return node;
}

const renderer = vue.createRenderer<Node, Node>({
  createElement: type => makeNode(type),
  createText: text => makeNode('#text', text),
  createComment: text => makeNode('#comment', text),
  setText: (node, text) => { node.text = text; },
  setElementText: (node, text) => { node.text = text; node.children = []; },
  patchProp: (node, key, _prev, next) => { node.props[key] = next; },
  parentNode: node => node.parent,
  nextSibling: node => node.parent?.children[node.parent.children.indexOf(node) + 1] ?? null,
  insert: (node, parent, anchor = null) => {
    if (node.parent) node.parent.children.splice(node.parent.children.indexOf(node), 1);
    const i = anchor === null ? parent.children.length : parent.children.indexOf(anchor);
    node.parent = parent;
    parent.children.splice(i, 0, node);
  },
  remove: node => {
    if (node.parent) node.parent.children.splice(node.parent.children.indexOf(node), 1);
    node.parent = null;
  },
  insertStaticContent: content => { throw new Error(`Unexpected static fixture content: ${content}`); },
});

const workspace = () => ({ projectId: 844, roleCode: 'MEMBER', targetPath: '/p/844/models', expiresAt: '2099-01-01T00:00:00Z' });
const origin = 'https://overlay-candidate.example';
const frameUrl = `${origin}/releases/pinned/bim-viewer.html`;
const parentOrigin = 'https://collab-candidate.example';

function mount(t: { after(fn: () => void): void }, receiver?: unknown,
  prepare = async (): Promise<ProjectOverlayBootstrap | null> => null) {
  const source = readFileSync(new URL('./ProjectOverlayWorkspace.vue', import.meta.url), 'utf8');
  const compiled = compileScript(parse(source).descriptor, {
    id: 'overlay-iframe-workspace-test', inlineTemplate: true,
    templateOptions: { compilerOptions: { hoistStatic: false } },
  });
  const code = ts.transpileModule(compiled.content, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText;
  const module = { exports: {} as { default: vue.Component } };
  const requests = { open: [] as number[], prepare: 0, dispose: 0 };
  const scope = vue.ref(workspace());
  const binding = vue.shallowRef(receiver);
  const originalWindow = Object.getOwnPropertyDescriptor(globalThis, 'window');
  Object.defineProperty(globalThis, 'window', { configurable: true,
    value: { location: { origin: parentOrigin, protocol: 'https:' } } });
  t.after(() => {
    if (originalWindow) Object.defineProperty(globalThis, 'window', originalWindow);
    else Reflect.deleteProperty(globalThis, 'window');
  });
  const picker = vue.defineComponent({
    props: ['state'], emits: ['toggle', 'loadMore', 'reload', 'prepare'],
    setup(_props, { emit }) {
      return () => vue.h('div', { 'data-test': 'picker' }, [
        vue.h('button', { 'data-test': 'prepare', onClick: () => emit('prepare') }, '叠图'),
        vue.h('button', { 'data-test': 'reload', onClick: () => emit('reload') }, '重读'),
      ]);
    },
  });
  const modules: Record<string, unknown> = {
    vue,
    './project-overlay-receiver': viewerReceiver,
    './ProjectOverlayPicker.vue': { default: picker },
    './project-overlay-picker-controller': {
      createProjectOverlayPickerController() {
        return { state: {}, open: async (value: { projectId: number }) => { requests.open.push(value.projectId); },
          prepare: async () => { requests.prepare += 1; return prepare(); },
          dispose: () => { requests.dispose += 1; }, toggle() {}, async loadMore() {} };
      },
    },
  };
  new Function('require', 'module', 'exports', code)((name: string) => {
    assert.ok(name in modules, `unexpected fixture dependency: ${name}`);
    return modules[name];
  }, module, module.exports);
  const root = makeNode('root');
  const app = renderer.createApp({ render: () => vue.h(module.exports.default,
    { workspace: scope.value, attestedReceiver: binding.value }) });
  app.mount(root);
  t.after(() => app.unmount());
  const find = (node: Node, matches: (candidate: Node) => boolean): Node | undefined => {
    if (matches(node)) return node;
    for (const child of node.children) {
      const result = find(child, matches);
      if (result) return result;
    }
  };
  return { root, requests, scope, binding, find: (matches: (candidate: Node) => boolean) => find(root, matches) };
}

test('with no attested receiver the workspace does not open its picker, iframe, or read a project', async t => {
  const host = mount(t);
  await vue.nextTick();
  assert.deepEqual(host.requests.open, []);
  assert.equal(host.requests.prepare, 0);
  assert.equal(host.find(node => node.props['data-test'] === 'picker' || node.type === 'iframe'), undefined);
});

function bootstrap(projectId = '844'): ProjectOverlayBootstrap {
  const reference = { surface: 'collaboration', projectId, modelId: '1', revisionId: '2', session: 'viewer-test-secret',
    fragment: 'fragment-test-secret', fragmentSizeBytes: 1, componentIndex: 'index-test-secret', relations: 'relations-test-secret',
    allowedActions: ['VIEW_MODEL'] } as const;
  return { ...reference, modelSources: [
    { key: 'model-1', name: '机电', fileName: '机电.ifc', discipline: '项目模型', bootstrap: reference },
    { key: 'model-3', name: '结构', fileName: '结构.ifc', discipline: '项目模型',
      bootstrap: { ...reference, modelId: '3', revisionId: '4', session: 'other-test-secret' } },
  ] };
}

const activate = (node: Node | undefined, key: 'onClick' | 'onLoad') => {
  assert.ok(node, 'Missing control in rendered overlay');
  const handler = node.props[key];
  assert.equal(typeof handler, 'function');
  (handler as (event: { currentTarget: Node }) => void)({ currentTarget: node });
};

const flush = async () => { await new Promise<void>(resolve => setImmediate(resolve)); await vue.nextTick(); };

test('explicit prepare opens one token-free frame and delivers all authorized sources with the exact target origin', async t => {
  const payload = bootstrap();
  const connections: unknown[] = [];
  const host = mount(t, { origin, frameUrl, connect: async (input: unknown) => { connections.push(input); } }, async () => payload);
  await flush();
  assert.deepEqual(host.requests.open, [844]);
  assert.equal(host.requests.prepare, 0);
  assert.equal(host.find(node => node.type === 'iframe'), undefined);

  activate(host.find(node => node.props['data-test'] === 'prepare'), 'onClick');
  await flush();
  assert.equal(host.requests.prepare, 1);
  const iframe = host.find(node => node.type === 'iframe');
  assert.ok(iframe);
  assert.equal(iframe.props.src, frameUrl);
  assert.equal(iframe.props.sandbox, 'allow-scripts allow-same-origin');
  assert.equal(iframe.props.referrerpolicy, 'no-referrer');
  assert.equal(host.find(node => node.props['data-test'] === 'picker'), undefined);
  assert.deepEqual(connections, []);

  activate(iframe, 'onLoad');
  await flush();
  assert.equal(connections.length, 1);
  const connection = connections[0] as { targetWindow: unknown; targetOrigin: string; payload: ProjectOverlayBootstrap;
    signal: AbortSignal };
  assert.equal(connection.targetWindow, iframe.contentWindow);
  assert.equal(connection.targetOrigin, origin);
  assert.equal(connection.payload, payload);
  assert.equal(connection.signal.aborted, false);
});

test('rejects non-canonical, cross-binding, same-origin and credential-bearing iframe addresses', async t => {
  const cases = [
    { origin: parentOrigin, frameUrl: `${parentOrigin}/bim-viewer.html` },
    { origin, frameUrl: 'https://different.example/bim-viewer.html' },
    { origin, frameUrl: `${frameUrl}?` },
    { origin, frameUrl: `${frameUrl}#anchor` },
    { origin, frameUrl: 'https://name@overlay-candidate.example/releases/pinned/bim-viewer.html' },
    { origin, frameUrl: `${origin}/releases/../bim-viewer.html` },
    { origin, frameUrl: `${origin}/legacy.html` },
    { origin: origin + '/', frameUrl },
    { origin: 'http://overlay-candidate.example', frameUrl: 'http://overlay-candidate.example/bim-viewer.html' },
  ];
  const host = mount(t);
  for (const binding of cases) {
    host.binding.value = { ...binding, connect: async () => assert.fail('Unsafe receiver must never connect') };
    await vue.nextTick();
    assert.equal(host.find(node => node.props['data-test'] === 'picker' || node.type === 'iframe'), undefined);
  }
  assert.deepEqual(host.requests.open, []);
  assert.equal(host.requests.prepare, 0);
});

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(done => { resolve = done; });
  return { promise, resolve };
}

test('a workspace or receiver change cannot open an iframe from an old authorization', async t => {
  const old = deferred<ProjectOverlayBootstrap>();
  const receiver = { origin, frameUrl, connect: async () => assert.fail('Obsolete prepare must not connect') };
  const host = mount(t, receiver, () => old.promise);
  await flush();
  activate(host.find(node => node.props['data-test'] === 'prepare'), 'onClick');
  host.scope.value = { ...host.scope.value, projectId: 845 };
  host.binding.value = null;
  await vue.nextTick();
  old.resolve(bootstrap());
  await flush();
  assert.deepEqual(host.requests.open, [844]);
  assert.equal(host.find(node => node.type === 'iframe'), undefined);

  host.binding.value = receiver;
  await flush();
  assert.deepEqual(host.requests.open, [844, 845]);
  // Even if an upstream client unexpectedly cached the old project's authorization, the host rejects it.
  activate(host.find(node => node.props['data-test'] === 'prepare'), 'onClick');
  await flush();
  assert.equal(host.find(node => node.type === 'iframe'), undefined);
  assert.equal(host.find(node => node.props.role === 'alert')?.text, '未能连接叠图预览。请重新选择模型后再试。');
});

test('a second load never replays the ephemeral payload and a late connection closes after cancellation', async t => {
  const acknowledgement = deferred<{ close(): void }>();
  const signals: AbortSignal[] = [];
  let closes = 0;
  const host = mount(t, { origin, frameUrl, connect: ({ signal }: { signal: AbortSignal }) => {
    signals.push(signal);
    return acknowledgement.promise;
  } }, async () => bootstrap());
  await flush();
  activate(host.find(node => node.props['data-test'] === 'prepare'), 'onClick');
  await flush();
  const iframe = host.find(node => node.type === 'iframe');
  activate(iframe, 'onLoad');
  activate(iframe, 'onLoad');
  await vue.nextTick();
  assert.equal(signals.length, 1);
  assert.equal(signals[0]?.aborted, true);
  assert.equal(host.find(node => node.type === 'iframe'), undefined);
  acknowledgement.resolve({ close: () => { closes += 1; } });
  await flush();
  assert.equal(closes, 1);
  assert.equal(host.find(node => node.type === 'iframe'), undefined);
});

test('clock-only workspace expiry clears both a pending iframe load and a connecting frame', async t => {
  const acknowledgement = deferred<{ close(): void }>();
  const signals: AbortSignal[] = [];
  let closes = 0;
  let now = Date.parse('2026-11-20T00:00:00Z');
  t.mock.method(Date, 'now', () => now);
  const host = mount(t, { origin, frameUrl, connect: ({ signal }: { signal: AbortSignal }) => {
    signals.push(signal);
    return acknowledgement.promise;
  } }, async () => bootstrap());
  await flush();
  activate(host.find(node => node.props['data-test'] === 'prepare'), 'onClick');
  await flush();
  const frameBeforeExpiry = host.find(node => node.type === 'iframe');
  now = Date.parse(host.scope.value.expiresAt) + 1;
  activate(frameBeforeExpiry, 'onLoad');
  await flush();
  assert.equal(signals.length, 0);
  assert.equal(host.find(node => node.type === 'iframe'), undefined);

  now = Date.parse('2026-11-20T00:00:00Z');
  activate(host.find(node => node.props['data-test'] === 'prepare'), 'onClick');
  await flush();
  activate(host.find(node => node.type === 'iframe'), 'onLoad');
  now = Date.parse(host.scope.value.expiresAt) + 1;
  acknowledgement.resolve({ close: () => { closes += 1; } });
  await flush();
  assert.equal(signals.length, 1);
  assert.equal(signals[0]?.aborted, true);
  assert.equal(closes, 1);
  assert.equal(host.find(node => node.type === 'iframe'), undefined);
  assert.equal(host.find(node => node.props.role === 'alert')?.text, '项目会话已变化，请重新打开项目。');
});

test('late authorization after clock-only expiry is discarded and the owning handoff is released', async t => {
  let now = Date.parse('2026-11-20T00:00:00Z');
  t.mock.method(Date, 'now', () => now);
  const authorization = deferred<ProjectOverlayBootstrap>();
  const host = mount(t, { origin, frameUrl, connect: async () => assert.fail('Expired authorization must never connect') },
    () => authorization.promise);
  await flush();
  activate(host.find(node => node.props['data-test'] === 'prepare'), 'onClick');
  now = Date.parse(host.scope.value.expiresAt) + 1;
  authorization.resolve(bootstrap());
  await flush();
  assert.equal(host.find(node => node.type === 'iframe'), undefined);
  assert.equal(host.find(node => node.props.role === 'alert')?.text, '项目会话已变化，请重新打开项目。');

  now = Date.parse('2026-11-20T00:00:00Z');
  activate(host.find(node => node.props['data-test'] === 'prepare'), 'onClick');
  await flush();
  assert.equal(host.requests.prepare, 2);
  assert.ok(host.find(node => node.type === 'iframe'));
});

test('returning to model selection closes the connected frame and leaves the saved picker state in place', async t => {
  const signals: AbortSignal[] = [];
  let closes = 0;
  const host = mount(t, { origin, frameUrl, connect: async ({ signal }: { signal: AbortSignal }) => {
    signals.push(signal);
    return { close: () => { closes += 1; } };
  } }, async () => bootstrap());
  await flush();
  activate(host.find(node => node.props['data-test'] === 'prepare'), 'onClick');
  await flush();
  const back = host.find(node => node.type === 'button' && node.text === '返回模型选择');
  assert.equal(back?.focused, true);
  activate(host.find(node => node.type === 'iframe'), 'onLoad');
  await flush();
  assert.equal(host.find(node => node.props.role === 'status')?.text, '预览连接已建立，模型加载状态请在 Viewer 内查看。');
  activate(back, 'onClick');
  await flush();
  assert.equal(signals[0]?.aborted, true);
  assert.equal(closes, 1);
  assert.equal(host.find(node => node.type === 'iframe'), undefined);
  assert.ok(host.find(node => node.props['data-test'] === 'picker'));
  assert.equal(host.find(node => node.type === 'section')?.focused, true);
  assert.deepEqual(host.requests.open, [844]);
});

test('a receiver failure removes the frame without rendering diagnostic text that could include a credential', async t => {
  const host = mount(t, { origin, frameUrl, connect: async () => { throw new Error('viewer-test-secret'); } }, async () => bootstrap());
  await flush();
  activate(host.find(node => node.props['data-test'] === 'prepare'), 'onClick');
  await flush();
  activate(host.find(node => node.type === 'iframe'), 'onLoad');
  await flush();
  assert.equal(host.find(node => node.type === 'iframe'), undefined);
  assert.equal(host.find(node => node.props.role === 'alert')?.text, '未能连接叠图预览。请重新选择模型后再试。');
  assert.equal(host.find(node => node.text.includes('viewer-test-secret')), undefined);
});

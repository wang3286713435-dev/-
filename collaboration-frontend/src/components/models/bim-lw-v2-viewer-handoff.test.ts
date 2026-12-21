import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import test, { type TestContext } from 'node:test';
import ts from 'typescript';
import * as vue from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';
import type { ViewerLaunch } from '@zhuoyu/platform-contracts';
import type { ViewerProgressEvent } from '@zhuoyu/bim-viewer-runtime/bootstrap-channel';
import { exchangeViewerLaunchWithSingleRecovery } from './viewer-launch-recovery';
import * as viewerReceiver from './project-overlay-receiver';
import * as singleViewerBootstrap from '../../api/project-single-viewer-bootstrap';
import * as viewerReferences from '../../api/bim-lw-viewer-reference';
import { bindEmployeeViewerRelease } from '../../lib/employee-viewer-release';

interface Node {
  tag: string;
  text?: string;
  props: Record<string, unknown>;
  children: Node[];
  parent: Node | null;
  contentWindow: object;
}

const node = (tag: string): Node => ({ tag, props: {}, children: [], parent: null, contentWindow: {} });
const renderer = vue.createRenderer<Node, Node>({
  createElement: node,
  createText: () => node('#text'),
  createComment: () => node('#comment'),
  setText() {},
  setElementText: (target, text) => { target.children = []; target.text = text; },
  patchProp: (target, key, _previous, next) => { target.props[key] = next; },
  parentNode: target => target.parent,
  nextSibling: target => target.parent?.children[target.parent.children.indexOf(target) + 1] ?? null,
  insert: (target, parent, anchor = null) => {
    if (target.parent) target.parent.children.splice(target.parent.children.indexOf(target), 1);
    parent.children.splice(anchor ? parent.children.indexOf(anchor) : parent.children.length, 0, target);
    target.parent = parent;
  },
  remove: target => {
    if (target.parent) target.parent.children.splice(target.parent.children.indexOf(target), 1);
    target.parent = null;
  },
});

function find(root: Node, match: (target: Node) => boolean): Node | undefined {
  if (match(root)) return root;
  for (const child of root.children) {
    const found = find(child, match);
    if (found) return found;
  }
}

const launch = (id: string): ViewerLaunch => ({
  launchCode: `launch-${id}`, projectId: '951', modelId: '12', revisionId: id === 'a' ? '31' : '32',
  artifactSetDigest: 'a'.repeat(64), expiresAt: '2099-01-01T00:00:00Z', allowedActions: ['VIEW_MODEL']
});

type Connection = { close(): void };
type Handoff = { payload: { session: string; revisionId: string }; targetWindow: object; targetOrigin: string;
  onProgress?: (progress: ViewerProgressEvent) => void };

const progress = (phase: ViewerProgressEvent['phase']): ViewerProgressEvent => ({
  phase, progressBasisPoints: null, loadedBytes: null, totalBytes: null, completedUnits: null, totalUnits: null,
  progressUpdatedAt: '2026-12-03T00:00:00Z'
});

const fixedScope = { projectId: '844', modelId: '79', revisionId: '116068', artifactSetDigest: 'a'.repeat(64) };
const viewerGrant = ['VIEW_MODEL', 'VIEW_COMPONENT_LIST', 'VIEW_COMPONENT_PROPERTIES'] as const;
const artifact = (artifactCode: string, digest: string, sizeBytes: number) => ({
  artifactCode, artifactHandle: `bimart_${digest.repeat(64)}`, sizeBytes,
  checksum: 'b'.repeat(64), contentType: 'application/octet-stream', rangeSupported: true,
});
const viewerArtifacts = [artifact('FRAGMENTS_MODEL', '1', 1024), artifact('COMPONENT_INDEX', '2', 128),
  artifact('RELATIONS', '3', 32), artifact('PROPERTIES', '4', 2048)];

type FixtureOptions = {
  presentation?: 'CARD' | 'FULLSCREEN';
  reissueLaunch?: () => Promise<ViewerLaunch>;
  pair?: vue.ShallowRef<viewerReceiver.AttestedProjectOverlayReceiver | null>;
  missingRelease?: boolean;
  onFormalOrigin?: boolean;
  beforeExchangeReturns?: Promise<void>;
  expireFirstExchange?: boolean;
  sessionActions?: readonly string[];
  exchangedRevision?: string;
  opaqueLaunch?: boolean;
  catalog?: unknown;
};

function mountViewer(t: TestContext, connect: (handoff: Handoff) => Promise<Connection>, options: FixtureOptions = {}) {
  {
    const oldWindow = Object.getOwnPropertyDescriptor(globalThis, 'window');
    Object.defineProperty(globalThis, 'window', { configurable: true, value: { location: new URL(options.pair && !options.onFormalOrigin ? 'https://127.0.0.1:19341' : 'https://collab.zhuoyusmart.top') } });
    t.after(() => { if (oldWindow) Object.defineProperty(globalThis, 'window', oldWindow);
      else Reflect.deleteProperty(globalThis, 'window'); });
  }
  const source = readFileSync(new URL('./BimLwV2Viewer.vue', import.meta.url), 'utf8');
  const compiled = compileScript(parse(source).descriptor, {
    id: 'bim-viewer-handoff-test', inlineTemplate: true,
    templateOptions: { compilerOptions: { hoistStatic: false } },
  });
  const body = ts.transpileModule(compiled.content, { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 } }).outputText;
  const module = { exports: {} as { default: vue.Component } };
  const requests = { exchange: 0, catalog: 0 };
  const modules: Record<string, unknown> = {
    vue,
    '@/api/models': {
      exchangeBimLwV2ViewerLaunch: async (_workspace: unknown, code: string) => {
        requests.exchange += 1;
        if (options.expireFirstExchange && requests.exchange === 1) {
          throw Object.assign(new Error('launch expired'), { code: 'BIM_LW_VIEWER_LAUNCH_INVALID' });
        }
        if (options.beforeExchangeReturns) await options.beforeExchangeReturns;
        return options.pair
          ? { ...fixedScope, revisionId: options.exchangedRevision ?? fixedScope.revisionId,
            sessionHandle: 'bimsession_b2', expiresAt: '2099-01-01T00:00:00Z', allowedActions: options.sessionActions ?? viewerGrant }
          : { ...currentLaunch.value, sessionHandle: `bimsession_${code}`, allowedActions: options.sessionActions ?? ['VIEW_MODEL'] };
      },
      getBimLwV2ViewerCatalog: async () => {
        requests.catalog += 1;
        return options.pair ? (options.catalog ?? { ...fixedScope, artifacts: viewerArtifacts })
          : { ...currentLaunch.value, artifacts: viewerArtifacts };
      }
    },
    '@/api/collaboration': { friendlyCollaborationError: (error: Error) => error.message },
    '@/api/project-single-viewer-bootstrap': singleViewerBootstrap,
    '@/api/bim-lw-viewer-reference': viewerReferences,
    '@/api/office-upload': { isLocalIntranetOrigin: () => false },
    './viewer-launch-recovery': { exchangeViewerLaunchWithSingleRecovery },
    './project-overlay-receiver': viewerReceiver,
    '@/lib/employee-viewer-release': { readReleasedEmployeeViewer: (project: number) => bindEmployeeViewerRelease(
      options.missingRelease ? null : {
        buildId: 'viewer-synthetic', frameUrl: 'https://viewer.zhuoyusmart.top/employee-viewer/viewer-synthetic/bim-viewer.html',
        receiverReceiptSha256: 'e'.repeat(64), receiverTreeSha256: 'f'.repeat(64), channelSha256: '1'.repeat(64), connect,
      }, 'https://collab.zhuoyusmart.top', project) },
  };
  new Function('require', 'module', 'exports', body)((name: string) => {
    assert.ok(name in modules, `unexpected fixture dependency: ${name}`);
    return modules[name];
  }, module, module.exports);
  const root = node('root');
  const alias = (prefix: string, kind: string, id: string) => prefix + createHash('sha256').update(`${kind}:${id}`).digest('hex');
  const currentLaunch = vue.shallowRef<ViewerLaunch>(options.pair
    ? { ...launch('a'), ...fixedScope, launchCode: 'bimlaunch_b2', allowedActions: [...viewerGrant],
      ...(options.opaqueLaunch ? { modelId: alias('bmm_', 'model', fixedScope.modelId),
        revisionId: alias('bmr_', 'revision', fixedScope.revisionId) } : {}) }
    : launch('a'));
  const workspace = { projectId: Number(currentLaunch.value.projectId), expiresAt: '2099-01-01T00:00:00Z' };
  const app = renderer.createApp({ render: () => vue.h(module.exports.default, {
    workspace, initialLaunch: currentLaunch.value, presentation: options.presentation, reissueLaunch: options.reissueLaunch
  }) });
  if (options.pair) app.provide(viewerReceiver.projectOverlayReceiverKey, options.pair);
  app.mount(root);
  t.after(() => app.unmount());
  return {
    currentLaunch,
    requests,
    frame: () => find(root, target => target.tag === 'iframe'),
    status: () => find(root, target => target.props.role === 'status'),
    alert: () => find(root, target => target.props.role === 'alert'),
    async settle() {
      await new Promise<void>(resolve => setImmediate(resolve));
      await vue.nextTick();
    }
  };
}

function loadFrame(frame: Node): Promise<void> {
  const onLoad = frame.props.onLoad;
  assert.equal(typeof onLoad, 'function');
  return (onLoad as (event: { currentTarget: Node }) => Promise<void>)({ currentTarget: frame });
}

test('fullscreen keeps the opening status through handshake until the current viewer reports progress', async t => {
  let accept!: (value: Connection) => void;
  let current!: Handoff;
  const pending = new Promise<Connection>(resolve => { accept = resolve; });
  const view = mountViewer(t, handoff => { current = handoff; return pending; }, { presentation: 'FULLSCREEN' });
  await view.settle();
  const frame = view.frame();
  assert.ok(frame);
  assert.equal(view.status()?.text, '正在打开模型预览…');
  const handoff = loadFrame(frame);
  await view.settle();
  assert.ok(view.status(), 'iframe load on its own is not an accepted handoff');
  accept({ close() {} });
  await handoff;
  await view.settle();
  assert.equal(view.frame(), frame);
  assert.equal(view.status()?.text, '正在打开模型预览…', 'a channel acknowledgement is not a load progress event');
  current.onProgress!(progress('DOWNLOADING_GEOMETRY'));
  await view.settle();
  assert.equal(view.status(), undefined);
});

test('only current receiver progress can dismiss the fullscreen opening status', async t => {
  const handoffs: Handoff[] = [];
  let accept!: (value: Connection) => void;
  const pending = new Promise<Connection>(resolve => { accept = resolve; });
  const view = mountViewer(t, handoff => { handoffs.push(handoff); return pending; }, { presentation: 'FULLSCREEN' });
  await view.settle();
  const first = loadFrame(view.frame()!);
  view.currentLaunch.value = launch('b');
  await view.settle();
  const frame = view.frame()!;
  const second = loadFrame(frame);
  handoffs[0]!.onProgress!(progress('FAILED'));
  await view.settle();
  assert.ok(view.status() && !view.alert());
  handoffs[1]!.onProgress!(progress('DOWNLOADING_GEOMETRY'));
  await view.settle();
  assert.equal(Boolean(view.status()), false, 'current progress takes over the opening status');
  assert.equal(view.frame(), frame);
  accept({ close() {} });
  await Promise.all([first, second]);
});

test('a FAILED receiver retains the same interactive iframe and its own same-session retry', async t => {
  const handoffs: Handoff[] = [];
  const view = mountViewer(t, async handoff => { handoffs.push(handoff); return { close() {} }; }, {
    presentation: 'FULLSCREEN',
    reissueLaunch: async () => assert.fail('a receiver failure does not require a new session'),
  });
  await view.settle();
  const frame = view.frame()!;
  await loadFrame(frame);
  handoffs[0]!.onProgress!(progress('FAILED'));
  await view.settle();
  assert.ok(view.frame() === frame, 'the receiver owns its visible error and retry button');
  assert.ok(!view.alert() && !view.status(), 'no host overlay should outlive a terminal progress event');
  assert.deepEqual(view.requests, { exchange: 1, catalog: 1 });
});

test('a rejected handoff shows an actionable local message, not the receiver exception', async t => {
  const view = mountViewer(t, async () => { throw new Error('private receiver detail'); }, { presentation: 'FULLSCREEN' });
  await view.settle();
  await loadFrame(view.frame()!);
  await view.settle();
  const alert = view.alert();
  assert.ok(alert && !view.status());
  assert.equal(find(alert, n => n.tag === 'p')?.text, '模型预览连接失败，请重试。');
  assert.equal(find(alert, n => n.tag === 'button')?.text, '重试');
  assert.deepEqual(view.requests, { exchange: 1, catalog: 1 });
});

test('ordinary employee preview without an approved receiver does not exchange or open the old Viewer', async t => {
  const view = mountViewer(t, async () => assert.fail('there is no approved receiver'), { missingRelease: true });
  await view.settle();
  assert.equal(view.requests.exchange, 0);
  assert.ok(!view.frame() && view.alert());
});

test('a prior injected pair never overrides a missing formal release', async t => {
  const pair = vue.shallowRef<viewerReceiver.AttestedProjectOverlayReceiver | null>(Object.freeze({
    origin: 'https://viewer-new.test', frameUrl: 'https://viewer-new.test/previous/bim-viewer.html',
    async connect() { assert.fail('must not hand an employee session to the old receiver'); },
  }));
  const view = mountViewer(t, async () => assert.fail('no release'), { pair, missingRelease: true, onFormalOrigin: true });
  await view.settle();
  assert.equal(view.requests.exchange, 0);
  assert.ok(!view.frame() && view.alert());
});

test('a previous model handshake failure cannot unmount the current model frame', async t => {
  let failPrevious!: (error: Error) => void;
  const previous = new Promise<Connection>((_resolve, reject) => { failPrevious = reject; });
  const connected: string[] = [];
  const view = mountViewer(t, async ({ payload }) => {
    connected.push(payload.revisionId);
    return payload.revisionId === '31' ? previous : { close() {} };
  });
  await view.settle();
  const previousFrame = view.frame();
  assert.ok(previousFrame);
  const previousLoad = loadFrame(previousFrame);
  view.currentLaunch.value = launch('b');
  await view.settle();
  const currentFrame = view.frame();
  assert.ok(currentFrame && currentFrame !== previousFrame);
  await loadFrame(previousFrame);
  assert.deepEqual(connected, ['31'], 'an obsolete iframe cannot claim the replacement payload');
  await loadFrame(currentFrame);
  assert.deepEqual(connected, ['31', '32']);

  failPrevious(new Error('previous iframe handshake expired'));
  await previousLoad;
  await view.settle();
  assert.ok(!view.alert(), 'a late error from A must not replace Viewer B');
  assert.ok(view.frame() === currentFrame, 'Viewer B must retain its exact frame');
});

test('repeated load events while opening a frame send its session only once', async t => {
  let finish!: (value: Connection) => void;
  const pending = new Promise<Connection>(resolve => { finish = resolve; });
  const delivered: string[] = [];
  const view = mountViewer(t, ({ payload }) => {
    delivered.push(payload.session);
    return pending;
  });
  await view.settle();
  const frame = view.frame();
  assert.ok(frame);
  const original = loadFrame(frame);
  const duplicate = loadFrame(frame);
  finish({ close() {} });
  await Promise.all([original, duplicate]);
  assert.deepEqual(delivered, ['bimsession_launch-a']);
});

test('the single fixed revision uses the paired receiver and hands off authorized inspection data', async t => {
  const deliveries: Handoff[] = [];
  const pair = vue.shallowRef<viewerReceiver.AttestedProjectOverlayReceiver | null>(Object.freeze({
    origin: 'https://viewer-new.test', frameUrl: 'https://viewer-new.test/pinned/bim-viewer.html',
    async connect(input) { deliveries.push(input); return { close() {} }; },
  }));
  const view = mountViewer(t, async () => { assert.fail('the legacy channel must not be used in the paired build'); }, { pair });
  await view.settle();
  const frame = view.frame();
  assert.ok(frame);
  assert.equal(frame.props.src, 'https://viewer-new.test/pinned/bim-viewer.html');
  await loadFrame(frame);
  assert.equal(deliveries.length, 1);
  assert.equal(deliveries[0]?.targetOrigin, 'https://viewer-new.test');
  assert.deepEqual(deliveries[0]?.payload, {
    surface: 'collaboration', projectId: '844', modelId: '79', revisionId: '116068',
    session: 'bimsession_b2', fragment: viewerArtifacts[0]!.artifactHandle, fragmentSizeBytes: 1024,
    fragmentSha256: viewerArtifacts[0]!.checksum,
    componentIndex: viewerArtifacts[1]!.artifactHandle, relations: viewerArtifacts[2]!.artifactHandle,
    allowedActions: viewerGrant, properties: viewerArtifacts[3]!.artifactHandle, propertiesSizeBytes: 2048,
  });
});

test('revoking the pair during exchange stops further catalog reads without using the legacy Viewer', async t => {
  let releaseExchange!: () => void;
  const beforeExchangeReturns = new Promise<void>(resolve => { releaseExchange = resolve; });
  const pair = vue.shallowRef<viewerReceiver.AttestedProjectOverlayReceiver | null>(Object.freeze({
    origin: 'https://viewer-new.test', frameUrl: 'https://viewer-new.test/bim-viewer.html',
    async connect() { assert.fail('revoked pair cannot connect'); },
  }));
  const view = mountViewer(t, async () => { assert.fail('revoked pair cannot use the legacy channel'); }, { pair, beforeExchangeReturns });
  await view.settle();
  assert.equal(view.requests.exchange, 1);
  pair.value = null;
  await view.settle();
  releaseExchange();
  await view.settle();
  assert.equal(view.requests.catalog, 0);
  assert.ok(view.alert());
  assert.equal(view.frame(), undefined);
});

test('an invalid artifact handle type cannot mount the paired Viewer', async t => {
  const pair = vue.shallowRef<viewerReceiver.AttestedProjectOverlayReceiver | null>(Object.freeze({
    origin: 'https://viewer-new.test', frameUrl: 'https://viewer-new.test/bim-viewer.html',
    async connect() { assert.fail('invalid catalog cannot connect'); },
  }));
  const catalog = { ...fixedScope, artifacts: [
    { ...viewerArtifacts[0], artifactHandle: [viewerArtifacts[0]!.artifactHandle] }, ...viewerArtifacts.slice(1),
  ] };
  const view = mountViewer(t, async () => { assert.fail('invalid catalog cannot use the legacy channel'); }, { pair, catalog });
  await view.settle();
  assert.ok(!view.frame(), 'invalid catalog must not mount an iframe');
  assert.ok(view.alert());
});

test('properties are never delegated when the exchanged session lacks the action', async t => {
  const deliveries: Handoff[] = [];
  const pair = vue.shallowRef<viewerReceiver.AttestedProjectOverlayReceiver | null>(Object.freeze({
    origin: 'https://viewer-new.test', frameUrl: 'https://viewer-new.test/bim-viewer.html',
    async connect(input) { deliveries.push(input); },
  }));
  const view = mountViewer(t, async () => { assert.fail('not the paired channel'); },
    { pair, sessionActions: ['VIEW_MODEL'] });
  await view.settle();
  const frame = view.frame();
  assert.ok(frame);
  await loadFrame(frame);
  assert.equal(deliveries.length, 1);
  const payload = deliveries[0]!.payload;
  assert.deepEqual((payload as { allowedActions?: string[] }).allowedActions, ['VIEW_MODEL']);
  assert.ok(!('properties' in payload) && !('propertiesSizeBytes' in payload));
  assert.ok(!('componentIndex' in payload) && !('relations' in payload));
});

test('a VIEW_MODEL-only employee can draw geometry without receiving directory or property handles', async t => {
  const deliveries: Handoff[] = [];
  const pair = vue.shallowRef<viewerReceiver.AttestedProjectOverlayReceiver | null>(Object.freeze({
    origin: 'https://viewer-new.test', frameUrl: 'https://viewer-new.test/pinned/bim-viewer.html',
    async connect(input) { deliveries.push(input); },
  }));
  const view = mountViewer(t, async () => assert.fail('no fallback'), {
    pair, sessionActions: ['VIEW_MODEL'], catalog: { ...fixedScope, artifacts: [viewerArtifacts[0]] }
  });
  await view.settle();
  const frame = view.frame();
  assert.ok(frame);
  await loadFrame(frame);
  assert.equal(deliveries.length, 1);
  const { payload } = deliveries[0]!;
  assert.ok(!('componentIndex' in payload) && !('relations' in payload) && !('properties' in payload));
});

test('a catalog bound to a different artifact set is rejected before opening the frame', async t => {
  const pair = vue.shallowRef<viewerReceiver.AttestedProjectOverlayReceiver | null>(Object.freeze({
    origin: 'https://viewer-new.test', frameUrl: 'https://viewer-new.test/bim-viewer.html',
    async connect() { assert.fail('mismatched catalog cannot connect'); },
  }));
  const view = mountViewer(t, async () => { assert.fail('not the paired channel'); },
    { pair, catalog: { ...fixedScope, artifactSetDigest: 'c'.repeat(64), artifacts: viewerArtifacts } });
  await view.settle();
  assert.ok(!view.frame());
  assert.ok(view.alert());
});

test('an exchanged session for a different model revision is not used to read a catalog', async t => {
  const pair = vue.shallowRef<viewerReceiver.AttestedProjectOverlayReceiver | null>(Object.freeze({
    origin: 'https://viewer-new.test', frameUrl: 'https://viewer-new.test/bim-viewer.html',
    async connect() { assert.fail('mismatched session cannot connect'); },
  }));
  const view = mountViewer(t, async () => { assert.fail('not the paired channel'); },
    { pair, exchangedRevision: '125434' });
  await view.settle();
  assert.equal(view.requests.catalog, 0);
  assert.ok(!view.frame() && view.alert());
});

test('the opaque file-page launch resolves to the same numeric session and catalog revision', async t => {
  const deliveries: Handoff[] = [];
  const pair = vue.shallowRef<viewerReceiver.AttestedProjectOverlayReceiver | null>(Object.freeze({
    origin: 'https://viewer-new.test', frameUrl: 'https://viewer-new.test/bim-viewer.html',
    async connect(input) { deliveries.push(input); },
  }));
  const view = mountViewer(t, async () => { assert.fail('not the paired channel'); }, { pair, opaqueLaunch: true });
  // The real SHA verifier uses WebCrypto, which resolves on a later task.
  for (let attempts = 0; attempts < 50 && !view.frame() && !view.alert(); attempts += 1) {
    await new Promise(resolve => setTimeout(resolve, 2));
    await view.settle();
  }
  const frame = view.frame();
  assert.ok(frame, 'the confirmed opaque alias must not reject the fixed READY revision');
  await loadFrame(frame);
  assert.equal(deliveries[0]?.payload.revisionId, fixedScope.revisionId);
});
test('a fixed file launch may not exchange a replacement for a different revision', async t => {
  const view = mountViewer(t, async () => assert.fail('different revision cannot reach the viewer'), {
    expireFirstExchange: true, reissueLaunch: async () => launch('b'),
  });
  await view.settle();
  assert.equal(view.requests.exchange, 1);
  assert.equal(view.requests.catalog, 0);
  assert.ok(!view.frame() && view.alert());
});

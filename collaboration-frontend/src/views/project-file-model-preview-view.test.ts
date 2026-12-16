import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import ts from 'typescript';
import * as vue from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';
import type { ViewerLaunch } from '@zhuoyu/platform-contracts';
import type { FileModelPreviewRetrySelection, FileModelPreviewSelection, ValidFileModelPreviewResult } from '@/api/file-model-preview';
import { FileModelPreviewController } from '@/components/models/file-model-preview-controller';
import * as returnState from '@/components/files/file-model-preview-return-state';
import * as session from '@/lib/session';
import { ApiError } from '@/lib/api';

const source = readFileSync(
  new URL('./ProjectFileModelPreviewView.vue', import.meta.url),
  'utf8'
);

interface TestNode {
  type: string;
  text: string;
  props: Record<string, unknown>;
  children: TestNode[];
  parent: TestNode | null;
}

function node(type: string, text = ''): TestNode {
  return { type, text, props: {}, children: [], parent: null };
}

async function mountPreview(options: {
  initial: ValidFileModelPreviewResult | Error;
  status?: () => Promise<ValidFileModelPreviewResult>;
  retry?: () => Promise<ValidFileModelPreviewResult>;
  issueReadyLaunch?: (target: ValidFileModelPreviewResult) => Promise<ViewerLaunch>;
  returnState?: returnState.FileModelPreviewReturnState;
  from?: 'models';
  revisionQuery?: { readyOnly?: string; expectedSourceRevisionId: string };
  sharedAuthority?: boolean;
}) {
  const originalWindow = Object.getOwnPropertyDescriptor(globalThis, 'window');
  const originalDocument = Object.getOwnPropertyDescriptor(globalThis, 'document');
  const timers = new Map<number, () => void>();
  let timerId = 0;
  Object.defineProperty(globalThis, 'window', { configurable: true, value: {
    sessionStorage: { getItem: () => options.returnState ? JSON.stringify(options.returnState) : null,
      removeItem: () => undefined },
    history: { length: options.returnState ? 2 : 1 },
    setTimeout: (callback: () => void) => { timers.set(++timerId, callback); return timerId; },
    clearTimeout: (id: number) => timers.delete(id)
  } });
  Object.defineProperty(globalThis, 'document', { configurable: true, value: {
    visibilityState: 'visible', addEventListener: () => undefined, removeEventListener: () => undefined
  } });
  const calls = { open: 0, status: 0, retry: 0 };
  const selections: { open: unknown[]; status: unknown[]; retry: unknown[] } = { open: [], status: [], retry: [] };
  const navigations: string[] = [];
  const workspace = vue.ref({ projectId: 503, projectName: 'fixture', roleCode: 'ADMIN',
    roleName: '管理员', targetPath: '/p/503/files', expiresAt: '2099-01-01T00:00:00Z' });
  const pageState = vue.ref('ready');
  const context = vue.ref({ permissions: { allowed: true } });
  let renewals = 0;
  const authority = { projectId: vue.ref(503), validProjectId: vue.ref(true), pageState,
    workspaceSession: workspace, context, errorMessage: vue.ref(''),
    requiresLogin: vue.ref(false),
    loginLocation: vue.ref({ name: 'login', query: { returnTo: '/p/503/files/lfh_ifc/model-preview' } }),
    renewWorkspace: async () => { renewals++; return true; },
    recoverWorkspaceSession: async () => {
      if (options.sharedAuthority) {
        renewals++;
        return true;
      }
      workspace.value = null as never;
      context.value = null as never;
      pageState.value = 'expired';
      return false;
    } };
  const script = compileScript(parse(source).descriptor, {
    id: 'file-model-preview-behavior', inlineTemplate: true,
    templateOptions: { compilerOptions: { hoistStatic: false } }
  });
  const output = ts.transpileModule(script.content, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
  }).outputText;
  const module = { exports: {} as { default: vue.Component } };
  const child = (name: string) => ({ default: vue.defineComponent({ name,
    setup: () => () => vue.h('div', { 'data-component': name }) }) });
  const modules: Record<string, unknown> = {
    vue,
    'vue-router': { useRoute: () => ({ params: { fileId: 'lfh_ifc' }, query: { from: options.from, ...options.revisionQuery } }),
      useRouter: () => ({ replace: (target: { name: string }) => { navigations.push(target.name); },
        back: () => { navigations.push('back'); } }) },
    '@/api/file-model-preview': {
      openFileModelPreview: async (_w: unknown, _id: unknown, _fetcher: unknown, selected?: FileModelPreviewSelection) => { calls.open += 1;
        selections.open.push(selected);
        if (options.initial instanceof Error) throw options.initial;
        return options.initial; },
      readFileModelPreviewStatus: async (_w: unknown, _id: unknown, _fetcher: unknown, selected?: FileModelPreviewSelection) => { calls.status += 1;
        selections.status.push(selected);
        return options.status?.() ?? unavailable(); },
      issueReadyFileModelViewerLaunch: async (_workspace: unknown, target: ValidFileModelPreviewResult) => {
        if (!options.issueReadyLaunch) throw new Error('fixed launch not expected');
        return options.issueReadyLaunch(target);
      },
      retryFileModelPreview: async (_w: unknown, _id: unknown, _fetcher: unknown, selected?: FileModelPreviewRetrySelection) => {
        calls.retry += 1;
        selections.retry.push(selected);
        return options.retry?.() ?? unavailable();
      }
    },
    '@/api/collaboration': { friendlyCollaborationError: (error: Error) => error.message },
    '@/components/models/BimProgressStrip.vue': child('ProgressFixture'),
    '@/components/models/BimLwV2Viewer.vue': child('ViewerFixture'),
    '@/components/files/ProjectTransferControls.vue': child('TransferControlsFixture'),
    '@/components/files/project-transfer-scope': { useProjectTransfers: () => options.sharedAuthority ? { authority } : null },
    '@/components/models/file-model-preview-controller': { FileModelPreviewController },
    '@/composables/useProjectWorkspace': { useProjectWorkspace: () => {
      assert.ok(!options.sharedAuthority, 'a nested preview must not open a second authority scope');
      return authority;
    } },
    '@/lib/project-roles': { hasProjectPermission: (permissions: { allowed?: boolean }) => permissions?.allowed === true },
    '@/lib/session': session,
    '@/components/files/file-model-preview-return-state': returnState
  };
  new Function('require', 'module', 'exports', output)((name: string) => {
    assert.ok(name in modules, `unexpected fixture dependency: ${name}`);
    return modules[name];
  }, module, module.exports);
  const renderer = vue.createRenderer<TestNode, TestNode>({
    createElement: tag => node(tag), createText: text => node('#text', text),
    createComment: text => node('#comment', text),
    setText: (target, text) => { target.text = text; },
    setElementText: (target, text) => { target.text = text; target.children = []; },
    patchProp: (target, key, _previous, next) => { target.props[key] = next; },
    parentNode: target => target.parent,
    nextSibling: target => target.parent?.children[target.parent.children.indexOf(target) + 1] ?? null,
    insert: (target, parent, anchor = null) => {
      if (target.parent) target.parent.children.splice(target.parent.children.indexOf(target), 1);
      target.parent = parent;
      const index = anchor ? parent.children.indexOf(anchor) : -1;
      if (index < 0) parent.children.push(target); else parent.children.splice(index, 0, target);
    },
    remove: target => { if (target.parent) target.parent.children.splice(target.parent.children.indexOf(target), 1); },
    insertStaticContent: content => { throw new Error(`unexpected static fixture content: ${content}`); }
  });
  const root = node('root');
  const app = renderer.createApp(module.exports.default);
  const settle = async () => { for (let i = 0; i < 5; i += 1) { await Promise.resolve(); await vue.nextTick(); } };
  app.mount(root);
  await settle();
  const all = (target: TestNode = root): TestNode[] => [target, ...target.children.flatMap(child => all(child))];
  const text = (target: TestNode = root): string => target.type === '#comment' ? '' : target.text + target.children.map(child => text(child)).join('');
  return { calls, selections, navigations, root, all, text, settle, pageState, workspace, renewals: () => renewals,
    button: (label: string) => all().find(target => target.type === 'button' && text(target) === label),
    close: () => {
      app.unmount();
      if (originalWindow) Object.defineProperty(globalThis, 'window', originalWindow); else Reflect.deleteProperty(globalThis, 'window');
      if (originalDocument) Object.defineProperty(globalThis, 'document', originalDocument); else Reflect.deleteProperty(globalThis, 'document');
    }
  };
}

function unavailable(overrides: Partial<ValidFileModelPreviewResult> = {}): ValidFileModelPreviewResult {
  return { projectId: '503', fileId: 'lfh_ifc', state: 'WORKER_UNAVAILABLE',
    allowedActions: ['VIEW_MODEL', 'SUBMIT_LIGHTWEIGHT'], ...overrides };
}

test('opening a READY inventory revision never submits conversion if the file changed', async () => {
  const view = await mountPreview({ from: 'models', revisionQuery: { readyOnly: '1', expectedSourceRevisionId: 'original-revision' },
    initial: unavailable(), status: async () => unavailable({ state: 'READY', sourceRevisionId: 'replacement-revision' }),
    issueReadyLaunch: async () => { assert.fail('a replaced revision must not issue a launch'); },
  });
  try {
    assert.deepEqual(view.calls, { open: 0, status: 1, retry: 0 });
    assert.match(view.text(), /文件版本已变化/);
    assert.ok(!view.all().some(target => target.props['data-component'] === 'ViewerFixture'));
  } finally { view.close(); }
});

test('an explicitly requested conversion keeps its selected revision after a conflict', async () => {
  const expectedSourceRevisionId = 'lrh_selected';
  const view = await mountPreview({ from: 'models', revisionQuery: { expectedSourceRevisionId },
    initial: new ApiError('BIM_LW_SOURCE_CHANGED', '所选模型版本已变化，请返回文件列表刷新后重新选择', '', undefined, 409),
    status: async () => unavailable({ state: 'READY', sourceRevisionId: 'lrh_replacement' }),
    issueReadyLaunch: async () => { assert.fail('status recheck may not adopt a replacement version'); },
  });
  try {
    assert.deepEqual(view.selections.open, [{ expectedSourceRevisionId }]);
    assert.match(view.text(), /返回文件列表刷新/);
    (view.button('重新检查')!.props.onClick as () => void)();
    await view.settle();
    assert.deepEqual(view.selections.status, [{ expectedSourceRevisionId }]);
    assert.deepEqual(view.calls, { open: 1, status: 1, retry: 0 });
    assert.ok(!view.all().some(target => target.props['data-component'] === 'ViewerFixture'));
  } finally { view.close(); }
});

test('a failed Mac job retry names both the original source version and the original job', async () => {
  const sourceRevisionId = 'lrh_selected';
  const jobId = 'bmj_failed';
  const view = await mountPreview({
    initial: unavailable({ state: 'FAILED', sourceRevisionId, jobId, allowedActions: ['VIEW_MODEL', 'RETRY_LIGHTWEIGHT'] }),
    retry: async () => { throw new ApiError('BIM_LW_RETRY_NOT_AVAILABLE', '原任务已变化，请刷新文件后重新选择', '', undefined, 409); },
  });
  try {
    (view.button('重新轻量化')!.props.onClick as () => void)();
    await view.settle();
    assert.deepEqual(view.selections.retry, [{ expectedSourceRevisionId: sourceRevisionId, expectedJobId: jobId }]);
    assert.deepEqual(view.calls, { open: 1, status: 0, retry: 1 });
    assert.match(view.text(), /原任务已变化/);
  } finally { view.close(); }
});

test('the rendered error recheck button only reads status and preserves native busy feedback', async () => {
  let release: ((value: ValidFileModelPreviewResult) => void) | undefined;
  const pending = new Promise<ValidFileModelPreviewResult>((resolve) => { release = resolve; });
  const view = await mountPreview({ initial: new Error('fixture status unavailable'), status: () => pending });
  try {
    const button = view.button('重新检查');
    assert.ok(button, 'error state must offer an explicit native check button');
    assert.equal(button.props.type, 'button');
    (button.props.onClick as () => void)();
    await view.settle();
    assert.equal(view.calls.status, 1);
    assert.equal(view.calls.open, 1);
    assert.equal(view.calls.retry, 0);
    assert.ok(view.button('正在检查…')?.props.disabled);
    release?.(unavailable());
    await view.settle();
    assert.ok(view.button('重新检查'));
  } finally { view.close(); }
});

test('WORKER_UNAVAILABLE renders truthful registration copy only when the server returned a real job ID', async () => {
  for (const jobId of [undefined, '', '   ', 'job-existing']) {
    const view = await mountPreview({ initial: unavailable({ jobId }) });
    try {
      assert.match(view.text(), /转换服务不可用/);
      if (jobId === 'job-existing') {
        assert.match(view.text(), /任务已登记，等待转换服务恢复/);
        assert.doesNotMatch(view.text(), /尚未提交/);
      } else {
        assert.match(view.text(), /模型尚未提交/);
        assert.doesNotMatch(view.text(), /已登记|已加入|已排队|正在轻量化/);
      }
      assert.ok(view.button('重新检查'));
      assert.ok(view.all().some(target => target.props['aria-live'] === 'polite'));
      assert.equal(view.all().filter(target => target.props['data-component'] === 'ProgressFixture').length, 0);
    } finally { view.close(); }
  }
});

test('a paused registered job remains queued and the recheck does not resubmit it', async () => {
  const paused = unavailable({ state: 'QUEUE_PAUSED', jobId: 'job-existing' });
  const view = await mountPreview({ initial: paused, status: async () => paused });
  try {
    assert.match(view.text(), /暂停领取/);
    assert.match(view.text(), /任务已登记，无需重新提交/);
    assert.doesNotMatch(view.text(), /轻量化提交当前暂停/);
    assert.equal(view.all().filter(target => target.props['data-component'] === 'ProgressFixture').length, 0);
    const recheck = view.button('重新检查');
    assert.ok(recheck);
    (recheck.props.onClick as () => void)();
    await view.settle();
    assert.deepEqual(view.calls, { open: 1, status: 1, retry: 0 });
  } finally { view.close(); }

  const unsubmitted = await mountPreview({ initial: unavailable({ state: 'QUEUE_PAUSED', jobId: '  ' }) });
  try {
    assert.match(unsubmitted.text(), /轻量化提交当前暂停/);
    assert.doesNotMatch(unsubmitted.text(), /任务已登记/);
    assert.equal(unsubmitted.button('重新检查'), undefined);
  } finally { unsubmitted.close(); }
});

test('the worker-unavailable button can recover a real READY Viewer using GET without new submission', async () => {
  const view = await mountPreview({ initial: unavailable(), status: async () => unavailable({
    state: 'READY', viewerLaunch: { launchCode: 'fixture-launch', projectId: '503', modelId: 'model-fixture',
      revisionId: 'revision-fixture', artifactSetDigest: 'sha256:fixture', expiresAt: '2099-01-01T00:00:00Z',
      allowedActions: ['VIEW_MODEL'] }
  }) });
  try {
    const button = view.button('重新检查');
    assert.ok(button);
    (button.props.onClick as () => void)();
    await view.settle();
    assert.deepEqual(view.calls, { open: 1, status: 1, retry: 0 });
    assert.match(view.text(), /已轻量化/, 'the file status describes the saved result, not a rendered frame');
    assert.equal(view.all().filter(target => target.props['data-component'] === 'ViewerFixture').length, 1);
    assert.equal(view.button('重新检查'), undefined);
  } finally { view.close(); }
});

test('READY without a launch mounts the Viewer after one fixed-version launch and no new submission', async () => {
  let launchCalls = 0;
  const target = unavailable({ state: 'READY', sourceRevisionId: 'lfr_current', modelId: 'model-fixture',
    revisionId: 'revision-fixture', viewerLaunch: null });
  const view = await mountPreview({
    initial: unavailable({ sourceRevisionId: 'lfr_current' }),
    status: async () => target,
    issueReadyLaunch: async (ready) => {
      launchCalls += 1;
      assert.equal(ready, target);
      return { launchCode: 'fixture-launch', projectId: '503', modelId: 'model-fixture',
        revisionId: 'revision-fixture', artifactSetDigest: 'sha256:fixture', expiresAt: '2099-01-01T00:00:00Z',
        allowedActions: ['VIEW_MODEL'] };
    }
  });
  try {
    (view.button('重新检查')!.props.onClick as () => void)();
    await view.settle();
    assert.equal(launchCalls, 1);
    assert.deepEqual(view.calls, { open: 1, status: 1, retry: 0 });
    assert.equal(view.all().filter(target => target.props['data-component'] === 'ViewerFixture').length, 1);
  } finally { view.close(); }
});

test('existing QUEUED and RUNNING states still render real progress without submitting or retrying again', async () => {
  for (const state of ['QUEUED', 'RUNNING'] as const) {
    const view = await mountPreview({ initial: unavailable({ state, jobId: 'job-fixture' }) });
    try {
      assert.equal(view.all().filter(target => target.props['data-component'] === 'ProgressFixture').length, 1);
      assert.deepEqual(view.calls, { open: 1, status: 0, retry: 0 });
      assert.match(view.text(), state === 'QUEUED' ? /模型已加入轻量化队列/ : /模型正在生成轻量化包/);
    } finally { view.close(); }
  }
});

test('FAILED exposes retry only with explicit server permission and clicking it uses only the retry port', async () => {
  for (const allowed of [false, true]) {
    const view = await mountPreview({
      initial: unavailable({ state: 'FAILED', allowedActions: allowed ? ['VIEW_MODEL', 'RETRY_LIGHTWEIGHT'] : ['VIEW_MODEL'] }),
      retry: async () => unavailable({ state: 'QUEUED', jobId: 'job-fixture' })
    });
    try {
      const retry = view.button('重新轻量化');
      assert.equal(Boolean(retry), allowed);
      if (retry) {
        (retry.props.onClick as () => void)();
        await view.settle();
        assert.deepEqual(view.calls, { open: 1, status: 0, retry: 1 });
        assert.match(view.text(), /模型已加入轻量化队列/);
      } else assert.deepEqual(view.calls, { open: 1, status: 0, retry: 0 });
    } finally { view.close(); }
  }
});

test('a revoked project session expires the mounted view and removes all further status actions', async () => {
  const view = await mountPreview({ initial: unavailable(), status: async () => {
    throw new ApiError('COLLAB_SESSION_EXPIRED', 'fixture session expired');
  } });
  try {
    (view.button('重新检查')!.props.onClick as () => void)();
    await view.settle();
    assert.equal(view.pageState.value, 'expired');
    assert.equal(view.workspace.value, null);
    assert.match(view.text(), /项目会话已失效/);
    assert.match(view.text(), /重新登录/);
    assert.equal(view.button('重新检查'), undefined);
    assert.deepEqual(view.calls, { open: 1, status: 1, retry: 0 });
  } finally { view.close(); }
});

test('when hosted next to active file transfers the Viewer defers expiry to the shared authority', async () => {
  const view = await mountPreview({ sharedAuthority: true, initial: unavailable(), status: async () => {
    throw new ApiError('COLLAB_SESSION_EXPIRED', 'fixture recoverable scope');
  } });
  try {
    (view.button('重新检查')!.props.onClick as () => void)();
    await view.settle();
    assert.equal(view.renewals(), 1);
    assert.equal(view.pageState.value, 'ready');
    assert.equal(view.workspace.value?.projectId, 503);
    assert.deepEqual(view.calls, { open: 1, status: 1, retry: 0 });
  } finally { view.close(); }
});

function directoryReturn(fileId: string): returnState.FileModelPreviewReturnState {
  return { projectId: 503, fileId, fileName: '旧模型.ifc', savedAt: Date.now(), scrollY: 0,
    location: { directoryId: null, breadcrumbs: [{ directoryId: null, name: '项目文件' }] },
    query: { projectId: 503, directoryId: null, page: 1, pageSize: 50,
      keyword: '', searchScope: 'CURRENT', fileKind: '' } };
}

test('another file’s return receipt cannot name this preview or take it back through unrelated history', async () => {
  const view = await mountPreview({ initial: unavailable(), returnState: directoryReturn('lfh_old') });
  try {
    assert.doesNotMatch(view.text(), /旧模型\.ifc/);
    assert.match(view.text(), /当前 IFC 模型/);
    (view.button('返回文件目录')!.props.onClick as () => void)();
    assert.deepEqual(view.navigations, ['project-files']);
  } finally { view.close(); }
});

test('the same file keeps its directory return, but models-panel entry does not inherit it', async () => {
  const receipt = directoryReturn('lfh_ifc');
  const fromFiles = await mountPreview({ initial: unavailable(), returnState: receipt });
  try {
    assert.match(fromFiles.text(), /旧模型\.ifc/);
    (fromFiles.button('返回文件目录')!.props.onClick as () => void)();
    assert.deepEqual(fromFiles.navigations, ['back']);
  } finally { fromFiles.close(); }

  const fromModels = await mountPreview({ initial: unavailable(), returnState: receipt, from: 'models' });
  try {
    assert.doesNotMatch(fromModels.text(), /旧模型\.ifc/);
    (fromModels.button('返回轻量化模型')!.props.onClick as () => void)();
    assert.deepEqual(fromModels.navigations, ['project-models']);
  } finally { fromModels.close(); }
});

test('file model preview is a pure fullscreen route without the collaboration sidebar', () => {
  assert.doesNotMatch(source, /WorkspaceShell/);
  assert.match(source, /class="file-model-preview-page"/);
  assert.match(source, /presentation="FULLSCREEN"/);
  assert.match(source, /返回文件目录/);
});

test('the route opens once, polls only in the controller and exposes explicit retry', () => {
  assert.match(source, /openFileModelPreview/);
  assert.match(source, /readFileModelPreviewStatus/);
  assert.match(source, /retryFileModelPreview/);
  assert.match(source, /controller\.retry\(\)/);
  assert.match(source, /document\.visibilityState/);
  assert.doesNotMatch(source, /setInterval/);
});

test('QUEUED and RUNNING render the shared truthful conversion progress strip', () => {
  assert.match(source, /import BimProgressStrip/);
  assert.match(source, /<BimProgressStrip/);
  assert.match(source, /v-if="isProcessing && controller\.result"/);
  assert.match(source, /:progress="controller\.result"/);
  assert.doesNotMatch(source, /estimatedProgress|fakeProgress|Math\.random/);
});

test('READY consumes the one-time launch and can securely reissue it for recovery', () => {
  assert.match(source, /controller\.result\.viewerLaunch/);
  assert.match(source, /:initial-launch="controller\.result\.viewerLaunch"/);
  assert.match(source, /:reissue-launch="reissueViewerLaunch"/);
  assert.match(source, /async function reissueViewerLaunch\(\): Promise<ViewerLaunch>/);
  const reissue = source.match(/async function reissueViewerLaunch[\s\S]*?\n}/)?.[0] ?? '';
  assert.match(reissue, /controller\.fileId !== fileId\.value/);
  assert.match(reissue, /controller\.issueReadyViewerLaunch\(\)/);
  assert.doesNotMatch(reissue, /openFileModelPreview|retryFileModelPreview/);
  assert.doesNotMatch(source, /launchCode.*route|route.*launchCode/s);
});

test('membership revocation expires the workspace and stops background polling', () => {
  assert.match(source, /isWorkspaceSessionInvalid\(error\)/);
  assert.match(source, /clearActiveProjectSession\(window\.sessionStorage\)/);
  assert.match(source, /controller\.dispose\(\)/);
  assert.match(source, /pageState\.value = 'expired'/);
});

test('only a file-manager launch may navigate back through browser history', () => {
  assert.match(source, /if \(returnState\.value && window\.history\.length > 1\)/);
  assert.match(source, /name: 'project-files'/);
});

test('a lightweight dashboard launch returns to the project dashboard', () => {
  assert.match(source, /route\.query\.from === 'models'/);
  assert.match(source, /返回轻量化模型/);
  assert.match(source, /name: 'project-models'/);
});

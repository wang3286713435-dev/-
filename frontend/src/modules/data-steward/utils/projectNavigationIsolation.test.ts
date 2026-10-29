import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';
import ts from 'typescript';
import { parse } from 'vue/compiler-sfc';

function scriptAst(relativePath: string) {
  const source = readFileSync(new URL(relativePath, import.meta.url), 'utf8');
  const script = parse(source).descriptor.scriptSetup?.content;
  assert(script);
  return ts.createSourceFile('component.ts', script, ts.ScriptTarget.Latest, true, ts.ScriptKind.TS);
}

function functionSource(ast: ts.SourceFile, name: string) {
  const node = ast.statements.find((statement): statement is ts.FunctionDeclaration =>
    ts.isFunctionDeclaration(statement) && statement.name?.text === name);
  assert(node, `Production function ${name} not found`);
  return node.getText(ast);
}

function lifecycleSource(ast: ts.SourceFile, hook: string) {
  const node = ast.statements.find(statement => ts.isExpressionStatement(statement)
    && ts.isCallExpression(statement.expression)
    && statement.expression.expression.getText(ast) === hook);
  assert(node, `Production lifecycle ${hook} not found`);
  return node.getText(ast);
}

function compile(source: string) {
  return ts.transpileModule(source, { compilerOptions: { target: ts.ScriptTarget.ES2022 } }).outputText;
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(done => { resolve = done; });
  return { promise, resolve };
}

function pageHarness() {
  const ast = scriptAst('../pages/AssetProjectDetailPage.vue');
  const statistics = deferred<Record<string, unknown>>();
  const followups: unknown[][] = [];
  const navigations: unknown[] = [];
  let unmount = () => {};
  const ref = <T>(value: T) => ({ value });
  const state = {
    projectId: ref(503), loading: ref(false), project: ref<unknown>(null), statistics: ref<unknown>(null),
    storageInventory: ref<unknown>(null), businessProfile: ref<unknown>(null), activeTab: ref('files'),
    route: { query: {} }, router: { replace: (target: unknown) => { navigations.push(target); } },
    fetchAssetProjects: async () => [{ projectId: 503, name: 'A' }],
    fetchAssetStatistics: () => statistics.promise,
    fetchStorageObjectificationInventory: async () => ({}), fetchProjectBusinessProfile: async () => ({}),
    ensureAllowedWorkspaceTab: () => 'overview',
    loadDeferredProjectData: (...args: unknown[]) => { followups.push(args); },
    loadSupplementalProjectData: (...args: unknown[]) => { followups.push(args); },
    loadChecksumJobs: (...args: unknown[]) => { followups.push(args); },
    ElMessage: { error: (message: unknown) => { throw new Error(String(message)); } },
    stopChecksumJobPolling: () => {}, stopFileInspectorDrag: () => {}, unbindFileInspectorOutsideClose: () => {},
    inspectorPreviewCache: new Map(), onUnmounted: (callback: () => void) => { unmount = callback; }
  };
  const context = vm.createContext(state);
  const api = vm.runInContext(compile(`
    let pageLoadRequestId = 0, qualityFilesRequestId = 0, previewRequestId = 0,
      inspectorPreviewRequestId = 0, checksumJobRequestId = 0, checksumJobsRequestId = 0;
    ${functionSource(ast, 'loadPage')}
    ${lifecycleSource(ast, 'onUnmounted')}
    ({loadPage});
  `), context) as { loadPage: () => Promise<void> };
  return { state, statistics, followups, navigations, api, unmount: () => unmount() };
}

test('leaving the project while its request is pending cannot navigate or start follow-up requests', async () => {
  const harness = pageHarness();
  const pending = harness.api.loadPage();
  harness.unmount();
  harness.state.projectId.value = Number.NaN;
  harness.statistics.resolve({ totalFiles: 1 });
  await pending;
  assert.equal(harness.navigations.length, 0);
  assert.equal(harness.followups.length, 0);
  assert.equal(harness.state.project.value, null);
  assert.equal(harness.state.statistics.value, null);
});

test('a response for project A cannot change project B before its replacement request starts', async () => {
  const harness = pageHarness();
  const pending = harness.api.loadPage();
  harness.state.projectId.value = 506;
  harness.statistics.resolve({ totalFiles: 1 });
  await pending;
  assert.equal(harness.navigations.length, 0);
  assert.equal(harness.followups.length, 0);
  assert.equal(harness.state.statistics.value, null);
});

function browserStateHarness() {
  const ast = scriptAst('../components/AssetProjectFileBrowser.vue');
  const writes: unknown[][] = [];
  const navigations: unknown[] = [];
  const state = {
    props: { projectId: 503, active: true }, browserDisposed: false,
    route: { params: { projectId: '506' }, path: '/data-steward/assets/506', query: {} },
    window: { localStorage: { setItem: (...args: unknown[]) => { writes.push(args); } } },
    projectStateKey: () => 'project-state.503', currentBrowserState: () => ({ lastFileId: 3861 }),
    syncBrowserStateToRoute: (value: unknown) => { navigations.push(value); }
  };
  const context = vm.createContext(state);
  const api: { persistBrowserState: () => void } = vm.runInContext(
    compile(`${functionSource(ast, 'persistBrowserState')} ({persistBrowserState});`), context);
  return { state, writes, navigations, api };
}

test('an old file browser cannot persist its state into the newly selected project route', () => {
  const harness = browserStateHarness();
  harness.api.persistBrowserState();
  assert.equal(harness.writes.length, 0);
  assert.equal(harness.navigations.length, 0);
});

test('a recent-file query restores only when its explicit owner matches the current project', () => {
  const ast = scriptAst('../components/AssetProjectFileBrowser.vue');
  const state = {
    props: { projectId: 506, initialQualityIssue: undefined },
    route: { query: { lastFileId: '3861', lastFileProjectId: '503' } as Record<string, string> },
    QUERY_KEYS: ['lastFileId', 'lastFileProjectId'], DEFAULT_PAGE_SIZE: 50,
    queryString: (value: unknown) => typeof value === 'string' ? value : undefined,
    positiveNumber: (value: unknown, fallback: number) => Number(value) > 0 ? Number(value) : fallback,
    normalizePageSize: (value: unknown) => Number(value) || 50
  };
  const api = vm.runInContext(compile(`${functionSource(ast, 'readQueryState')} ({readQueryState});`),
    vm.createContext(state)) as { readQueryState: () => { lastFileId: number | null } };
  assert.equal(api.readQueryState().lastFileId, null);
  state.route.query.lastFileProjectId = '506';
  assert.equal(api.readQueryState().lastFileId, 3861);
  delete state.route.query.lastFileProjectId;
  assert.equal(api.readQueryState().lastFileId, null);
});

test('stored file-browser memory requires the current project owner and a versioned storage key', () => {
  const ast = scriptAst('../components/AssetProjectFileBrowser.vue');
  let stored = JSON.stringify({ projectId: 503, lastFileId: 3861 });
  const state = {
    props: { projectId: 506 }, STATE_KEY_PREFIX: 'delivery.dataSteward.fileBrowser.state.v2',
    window: { localStorage: { getItem: () => stored } }
  };
  const api = vm.runInContext(compile(`
    ${functionSource(ast, 'projectStateKey')}
    ${functionSource(ast, 'readStoredBrowserState')}
    ({readStoredBrowserState, projectStateKey});`), vm.createContext(state)) as {
      readStoredBrowserState: () => { lastFileId: number } | null;
      projectStateKey: () => string;
    };
  assert.equal(api.readStoredBrowserState(), null);
  stored = JSON.stringify({ projectId: 506, lastFileId: 3862 });
  assert.equal(api.readStoredBrowserState()?.lastFileId, 3862);
  stored = JSON.stringify({ lastFileId: 3861 });
  assert.equal(api.readStoredBrowserState(), null);
  assert.equal(api.projectStateKey(), 'delivery.dataSteward.fileBrowser.state.v2.506');
});

test('a delayed directory response cannot populate another project or an unmounted browser', async () => {
  const ast = scriptAst('../components/AssetProjectFileBrowser.vue');
  const response = deferred<unknown[]>();
  const ref = <T>(value: T) => ({ value });
  const state = {
    props: { projectId: 503 }, browserDisposed: false,
    route: { params: { projectId: '503' } },
    dirLoading: ref(false), dirLoadFailed: ref(false), directories: ref<unknown[]>([]), activeDir: ref(''),
    fetchCatalogDirectories: () => response.promise,
    mergeDirectories: (_old: unknown[], next: unknown[]) => next,
    ElMessage: { error: () => assert.fail('late request must not report errors') }
  };
  const context = vm.createContext(state);
  const helper = ast.statements.some(node => ts.isFunctionDeclaration(node) && node.name?.text === 'isCurrentProject')
    ? functionSource(ast, 'isCurrentProject') : '';
  const api = vm.runInContext(compile(`let directoryRequestId = 0; ${helper}
    ${functionSource(ast, 'loadDirectories')} ({loadDirectories});`), context) as {
      loadDirectories: () => Promise<void>;
    };
  const pending = api.loadDirectories();
  state.props.projectId = 506;
  state.route.params.projectId = '506';
  response.resolve([{ directoryPath: 'project-A-only' }]);
  await pending;
  assert.equal(state.directories.value.length, 0);
});

test('late file-list responses cannot apply results or start prefetch for a different project', async () => {
  const ast = scriptAst('../components/AssetProjectFileBrowser.vue');
  const response = deferred<unknown>();
  const applied: unknown[] = [];
  const state = {
    props: { projectId: 503 }, browserDisposed: false, route: { params: { projectId: '503' } },
    fileLoading: { value: false }, filters: { keyword: '', fileKind: 'ALL', qualityIssue: 'ALL', ownershipStatus: 'ALL' },
    pagination: { page: 1, pageSize: 50 }, normalizeExt: () => undefined,
    getDirectoryChildrenQuery: () => ({ projectId: 503 }), getDirectoryChildrenCacheKey: () => '503',
    applyDirectoryChildrenCache: () => false, fetchCatalogDirectoryChildren: () => response.promise,
    storeDirectoryChildrenCache: () => {}, applyDirectoryChildrenResult: (result: unknown) => { applied.push(result); },
    prefetchLikelyDirectories: () => assert.fail('late result must not prefetch'),
    ElMessage: { error: () => assert.fail('late result must not report errors') }
  };
  const api = vm.runInContext(compile(`let fileRequestId = 0;
    ${functionSource(ast, 'isCurrentProject')}
    ${functionSource(ast, 'loadFiles')} ({loadFiles});`), vm.createContext(state)) as {
      loadFiles: () => Promise<void>;
    };
  const pending = api.loadFiles();
  state.props.projectId = 506;
  state.route.params.projectId = '506';
  response.resolve({ files: { rows: [{ fileId: 3861 }] } });
  await pending;
  assert.equal(applied.length, 0);
});

test('a delayed quality response keeps its original project and cannot overwrite the next project', async () => {
  const ast = scriptAst('../pages/AssetProjectDetailPage.vue');
  const response = deferred<{ rows: unknown[]; total: number }>();
  const state = {
    projectId: { value: 503 }, activeFileSubtabKey: { value: 'quality' }, activeQualityIssue: { value: 'ALL' },
    qualityFilesLoading: { value: false }, qualityFiles: { value: [] as unknown[] },
    qualityFilesPage: { page: 1, pageSize: 50, total: 0 },
    fetchCatalogFiles: () => response.promise, ElMessage: { error: () => assert.fail('late error') }
  };
  const api = vm.runInContext(compile(`let qualityFilesRequestId = 0;
    ${functionSource(ast, 'loadQualityFiles')} ({loadQualityFiles});`), vm.createContext(state)) as {
      loadQualityFiles: () => Promise<void>;
    };
  const pending = api.loadQualityFiles();
  state.projectId.value = 506;
  response.resolve({ rows: [{ fileId: 3861 }], total: 1 });
  await pending;
  assert.equal(state.qualityFiles.value.length, 0);
  assert.equal(state.qualityFilesPage.total, 0);
});

test('late checksum list responses cannot populate the next project', async () => {
  const ast = scriptAst('../pages/AssetProjectDetailPage.vue');
  const response = deferred<unknown[]>();
  const state = {
    projectId: { value: 503 }, checksumJobsLoading: { value: false }, checksumJobs: { value: [] as unknown[] },
    fetchAssetJobs: () => response.promise, hydrateChecksumJobFiles: async () => {},
    ElMessage: { error: () => assert.fail('late error') }
  };
  const api = vm.runInContext(compile(`let pageLoadRequestId = 1, checksumJobsRequestId = 0;
    ${functionSource(ast, 'loadChecksumJobs')} ({loadChecksumJobs});`), vm.createContext(state)) as {
      loadChecksumJobs: () => Promise<void>;
    };
  const pending = api.loadChecksumJobs();
  state.projectId.value = 506;
  response.resolve([{ id: 1, targetId: 3861 }]);
  await pending;
  assert.equal(state.checksumJobs.value.length, 0);
});

test('normal same-project page loading still applies data and starts follow-up reads', async () => {
  const harness = pageHarness();
  const pending = harness.api.loadPage();
  harness.statistics.resolve({ totalFiles: 12 });
  await pending;
  assert.deepEqual(harness.state.statistics.value, { totalFiles: 12 });
  assert.equal(harness.navigations.length, 1);
  assert.equal(harness.followups.length, 3);
  assert.equal(harness.state.loading.value, false);
});

test('invalid project routes do not issue any page reads', async () => {
  const harness = pageHarness();
  harness.state.projectId.value = Number.NaN;
  await harness.api.loadPage();
  assert.equal(harness.state.loading.value, false);
  assert.equal(harness.navigations.length, 0);
  assert.equal(harness.followups.length, 0);
});

test('a matching active project can save memory, but disposed browsers cannot', () => {
  const harness = browserStateHarness();
  harness.state.route.params.projectId = '503';
  harness.api.persistBrowserState();
  assert.equal(harness.writes.length, 1);
  assert.equal(harness.navigations.length, 1);
  harness.state.browserDisposed = true;
  harness.api.persistBrowserState();
  assert.equal(harness.writes.length, 1);
});

test('route synchronization independently rejects state owned by another project', () => {
  const ast = scriptAst('../components/AssetProjectFileBrowser.vue');
  const navigations: unknown[] = [];
  const state = {
    props: { projectId: 506 }, browserDisposed: false,
    route: { params: { projectId: '506' }, query: {}, path: '/data-steward/assets/506' },
    QUERY_KEYS: ['tab', 'lastFileId', 'lastFileProjectId'], DEFAULT_PAGE_SIZE: 50,
    router: { replace: (target: unknown) => { navigations.push(target); } },
    assignQuery: (query: Record<string, string>, key: string, value: string) => { if (value) query[key] = value; },
    isSameQuery: () => false
  };
  const api = vm.runInContext(compile(`${functionSource(ast, 'isCurrentProject')}
    ${functionSource(ast, 'syncBrowserStateToRoute')} ({syncBrowserStateToRoute});`),
    vm.createContext(state)) as { syncBrowserStateToRoute: (value: Record<string, unknown>) => void };
  api.syncBrowserStateToRoute({ projectId: 503, lastFileId: 3861 });
  assert.equal(navigations.length, 0);
  api.syncBrowserStateToRoute({ projectId: 506, lastFileId: 4010 });
  assert.equal(navigations.length, 1);
  assert.equal((navigations[0] as { query: Record<string, string> }).query.lastFileProjectId, '506');
});

test('refreshing the same project does not strand the checksum-list loading state', async () => {
  const ast = scriptAst('../pages/AssetProjectDetailPage.vue');
  const response = deferred<unknown[]>();
  const state = {
    projectId: { value: 503 }, checksumJobsLoading: { value: false }, checksumJobs: { value: [] as unknown[] },
    fetchAssetJobs: () => response.promise, hydrateChecksumJobFiles: async () => {}, ElMessage: { error: () => {} }
  };
  const api = vm.runInContext(compile(`let pageLoadRequestId = 1, checksumJobsRequestId = 0;
    ${functionSource(ast, 'loadChecksumJobs')}
    ({loadChecksumJobs, refreshPage: () => { pageLoadRequestId += 1; }});`), vm.createContext(state)) as {
      loadChecksumJobs: () => Promise<void>; refreshPage: () => void;
    };
  const pending = api.loadChecksumJobs();
  api.refreshPage();
  response.resolve([]);
  await pending;
  assert.equal(state.checksumJobsLoading.value, false);
});

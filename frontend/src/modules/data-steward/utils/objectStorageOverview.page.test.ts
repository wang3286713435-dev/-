import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { parse, compileScript } from 'vue/compiler-sfc';
import ts from 'typescript';
import * as vue from 'vue';

const source = readFileSync(new URL('../pages/ObjectStorageOverviewPage.vue', import.meta.url), 'utf8');
const { descriptor } = parse(source);
const compiled = ts.transpileModule(compileScript(descriptor, { id: 'storage-overview-test' }).content, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
}).outputText;

function harness(overrides: Record<string, unknown> = {}) {
  let mounted!: () => Promise<void>;
  const calls = { projects: 0, coverage: 0, autopilot: 0, snapshot: 0, mutations: 0 };
  const api = {
    async fetchAssetProjects() { calls.projects++; return [{ projectId: 842, name: '测试项目' }]; },
    async fetchStorageObjectificationCoverage() { calls.coverage++; return { summary: {}, projects: [] }; },
    async fetchStorageObjectificationAutopilotStatus() { calls.autopilot++; return { configuredStatus: 'STOPPED', projects: [] }; },
    async startStorageObjectificationAutopilot() { calls.mutations++; },
    async pauseStorageObjectificationAutopilot() { calls.mutations++; },
    async resumeStorageObjectificationAutopilot() { calls.mutations++; },
    ...overrides
  };
  const modules: Record<string, unknown> = {
    vue: { ...vue, onMounted: (callback: typeof mounted) => { mounted = callback; } },
    '@element-plus/icons-vue': {}, 'element-plus': { ElMessage: {}, ElMessageBox: {} },
    'vue-router': { useRouter: () => ({ push() {} }) },
    '@/modules/data-steward/api/dataSteward': api,
    '@/modules/data-steward/state/viewSnapshots': {
      readStorageOverviewSnapshot() { calls.snapshot++; return null; }, writeStorageOverviewSnapshot() {}
    },
    '@/stores/auth': { useAuthStore: () => ({ currentUser: { userId: 1, systemRoleCodes: ['SUPER_ADMIN'], permissions: [] } }) }
  };
  const exports: { default?: { setup: (props: object, context: object) => Record<string, any> } } = {};
  new Function('require', 'exports', compiled)((name: string) => {
    if (name.endsWith('.vue')) return {};
    assert.ok(name in modules, `Unexpected dependency: ${name}`);
    return modules[name];
  }, exports);
  const page = exports.default!.setup({}, { expose() {} });
  return { page, calls, mount: () => mounted() };
}

test('actual object-storage page initially loads only the new project intake list', async () => {
  const { page, calls, mount } = harness();
  await mount();
  assert.deepEqual(calls, { projects: 1, coverage: 0, autopilot: 0, snapshot: 0, mutations: 0 });
  assert.equal(page.ingestionProjectsLoaded.value, true);
  assert.deepEqual(page.ingestionProjects.value, [{ projectId: 842, projectName: '测试项目' }]);
});

test('legacy statistics load only after explicit expansion and closing cannot restart them', async () => {
  const { page, calls, mount } = harness();
  await mount();
  await page.loadLegacyHistory();
  assert.equal(calls.coverage, 0);
  await page.onLegacyToggle({ currentTarget: { open: true } });
  assert.deepEqual(calls, { projects: 1, coverage: 1, autopilot: 1, snapshot: 1, mutations: 0 });
  assert.equal(page.loadState.value, 'ready');
  await page.onLegacyToggle({ currentTarget: { open: false } });
  await page.refresh();
  await page.loadLegacyHistory();
  assert.deepEqual(calls, { projects: 2, coverage: 1, autopilot: 1, snapshot: 1, mutations: 0 });
});

test('legacy read failures cannot replace or fail the new intake project list', async () => {
  const { page, mount } = harness({ fetchStorageObjectificationCoverage: async () => { throw new Error('旧统计不可用'); } });
  await mount();
  await page.onLegacyToggle({ currentTarget: { open: true } });
  assert.equal(page.loadState.value, 'error');
  assert.equal(page.ingestionProjectsLoaded.value, true);
  assert.equal(page.ingestionProjectsError.value, '');
  assert.deepEqual(page.ingestionProjects.value, [{ projectId: 842, projectName: '测试项目' }]);
});

test('overview offers neither legacy worker mutations nor the disabled maintenance endpoint', () => {
  const { page } = harness();
  assert.equal(page.runAction, undefined);
  assert.doesNotMatch(source, /startStorageObjectificationAutopilot|pauseStorageObjectificationAutopilot|resumeStorageObjectificationAutopilot|FileMaintenancePanel|maintenanceVisible/);
  assert.match(source, /<details[^>]+@toggle="onLegacyToggle"/);
  assert.match(source, /高级历史统计（旧任务）/);
  assert.match(source, /<ProjectIngestionBatchProgress/);
});

test('temporary projects pass assetSource and stored file counters through to batch progress', async () => {
  const { page, mount } = harness({
    async fetchAssetProjects() {
      return [
        { projectId: 842, name: '101-C塔', assetSource: 'NAS_INITIALIZATION', fileCount: 5784, totalSizeBytes: 1000 },
        { projectId: 844, name: '福城南', assetSource: 'TEMPORARY', fileCount: 12, totalSizeBytes: 477519872 }
      ];
    }
  });
  await mount();
  assert.deepEqual(page.ingestionProjects.value, [
    { projectId: 842, projectName: '101-C塔', assetSource: 'NAS_INITIALIZATION', fileCount: 5784, totalSizeBytes: 1000 },
    { projectId: 844, projectName: '福城南', assetSource: 'TEMPORARY', fileCount: 12, totalSizeBytes: 477519872 }
  ]);
});

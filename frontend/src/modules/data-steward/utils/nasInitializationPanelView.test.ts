import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import type { NasInitializationRun, NasProjectPreflight } from '../api/nasInitialization';
import { createNasInitializationPanel, type NasInitializationPanelPort } from './nasInitializationPanel';
import { nasInitializationPanelReason } from './nasInitializationPanelView';

const candidate = 'nsc_11111111-1111-4111-8111-111111111111';
const otherCandidate = 'nsc_22222222-2222-4222-8222-222222222222';
const project = 'nsp_33333333-3333-4333-8333-333333333333';
const run: NasInitializationRun = { projectHandle: project, runHandle: 'nsr_44444444-4444-4444-8444-444444444444', generation: 1,
  rowVersion: 1, mode: 'INITIALIZE', status: 'QUEUED', phase: 'DISCOVER', updatedAt: '2026-11-02T00:00:00Z', canCancel: true, canResume: false,
  canPause: false, canRetry: false, projectNavigationPath: null,
  progress: { observed: 0, eligible: 0, objectified: 0, verified: 0, excluded: 0, waiting: 0, problem: 0, observedBytes: 0, verifiedBytes: 0,
    inventoryComplete: false, totalFiles: null, totalBytes: null, transferredBytes: null } };
function newProjectProof(handle = candidate): NasProjectPreflight {
  return { candidateHandle: handle, name: '项目文件夹', disposition: 'NEW_PROJECT', canInitialize: false,
    projectHandle: null, rootRowVersion: null, reasonCode: 'NAS_PROJECT_CREATION_REQUIRED', candidateRowVersion: 1,
    proofExpiresAt: '2099-11-02T00:00:00Z', canCreateProject: true, currentRun: null };
}
function panelPorts(overrides: Partial<NasInitializationPanelPort> = {}): NasInitializationPanelPort {
  return { discover: async () => ({ scanHandle: 'scan', observedAt: '2026-11-02T00:00:00Z', excludedEntries: 0, projects: [] }),
    preflight: async handle => newProjectProof(handle), initialize: async () => run, getRun: async () => run,
    cancel: async () => run, resume: async () => run,
    rebind: async () => { throw new Error('Unexpected rebind'); },
    key: () => 'nas-view-test-key', now: () => Date.parse('2026-11-02T00:00:00Z'), ...overrides };
}

test('confirmed project creation replaces only the stale creation-required instruction', async () => {
  const panel = createNasInitializationPanel(panelPorts());
  await panel.inspect(candidate);
  assert.equal(nasInitializationPanelReason(panel.state), '项目尚未入账，请选择项目负责人后初始化。');
  await panel.start('INITIALIZE', 4);
  assert.equal(nasInitializationPanelReason(panel.state), '项目已创建并关联平台，文件接入进度见下方。');
  await panel.discover();
  assert.equal(nasInitializationPanelReason(panel.state), '');
  await panel.inspect(otherCandidate);
  assert.equal(nasInitializationPanelReason(panel.state), '项目尚未入账，请选择项目负责人后初始化。');
});

test('a run without matching candidate, current run and project identities cannot replace the creation instruction', () => {
  const state = { selectedHandle: candidate, preflight: { ...newProjectProof(), currentRun: run }, run };
  const pending = '项目尚未入账，请选择项目负责人后初始化。';
  assert.equal(nasInitializationPanelReason({ ...state, selectedHandle: otherCandidate }), pending);
  assert.equal(nasInitializationPanelReason({ ...state, run: null }), pending);
  assert.equal(nasInitializationPanelReason({ ...state, preflight: newProjectProof() }), pending);
  assert.equal(nasInitializationPanelReason({ ...state, run: { ...run,
    runHandle: 'nsr_55555555-5555-4555-8555-555555555555' } }), pending);
  assert.equal(nasInitializationPanelReason({ ...state, run: { ...run,
    projectHandle: 'nsp_55555555-5555-4555-8555-555555555555' } }), pending);
  assert.equal(nasInitializationPanelReason({ ...state, preflight: { ...state.preflight,
    projectHandle: 'nsp_55555555-5555-4555-8555-555555555555' } }), pending);
});

test('an existing project retains its real preflight reason and is never described as newly created', async () => {
  let reasonCode: string | null = null;
  const panel = createNasInitializationPanel(panelPorts({ preflight: async () => ({ ...newProjectProof(),
    disposition: 'EXISTING_PROJECT', canCreateProject: false, canInitialize: true,
    projectHandle: project, rootRowVersion: 1, currentRun: run, reasonCode }) }));
  await panel.inspect(candidate);
  assert.equal(nasInitializationPanelReason(panel.state), '');
  reasonCode = 'NAS_ROOT_SOURCE_REPLACED';
  await panel.inspect(candidate);
  assert.equal(nasInitializationPanelReason(panel.state), '来源身份已经变化，不能复用原目录绑定。');
  reasonCode = 'NEW_UNRECOGNIZED_REASON';
  await panel.inspect(candidate);
  assert.equal(nasInitializationPanelReason(panel.state), '预检未通过，请重新发现项目或联系管理员。');
  reasonCode = 'NAS_PROJECT_CREATION_REQUIRED';
  await panel.inspect(candidate);
  assert.equal(nasInitializationPanelReason(panel.state), '项目已关联平台，文件接入进度见下方。');
});

test('rediscovery ignores a late initialize response', async () => {
  let finish!: (value: NasInitializationRun) => void;
  const panel = createNasInitializationPanel(panelPorts({ initialize: () => new Promise(resolve => { finish = resolve; }) }));
  await panel.inspect(candidate);
  const pending = panel.start('INITIALIZE', 4);
  await panel.discover();
  finish(run);
  await pending;
  assert.equal(panel.state.run, null);
  assert.equal(nasInitializationPanelReason(panel.state), '');
  await panel.inspect(candidate);
  assert.equal(nasInitializationPanelReason(panel.state), '项目尚未入账，请选择项目负责人后初始化。');
});

test('switching candidates cannot inherit a late creation success from the previous candidate', async () => {
  let finish!: (value: NasInitializationRun) => void;
  const panel = createNasInitializationPanel(panelPorts({ initialize: () => new Promise(resolve => { finish = resolve; }) }));
  await panel.inspect(candidate);
  const pending = panel.start('INITIALIZE', 4);
  await panel.inspect(otherCandidate);
  finish(run);
  await pending;
  assert.equal(panel.state.preflight?.candidateHandle, otherCandidate);
  assert.equal(panel.state.run, null);
  assert.equal(nasInitializationPanelReason(panel.state), '项目尚未入账，请选择项目负责人后初始化。');
});

test('NAS management is an opt-in super-admin panel within the existing object-storage page', () => {
  const page = readFileSync(new URL('../pages/ObjectStorageOverviewPage.vue', import.meta.url), 'utf8');
  assert.match(page, /v-if="isSuperAdmin"[^>]+@click="nasPanelVisible = true"/);
  assert.match(page, /NasProjectInitializationPanel v-if="nasPanelVisible && isSuperAdmin"/);
  assert.match(page, /systemRoleCodes[^\n]+SUPER_ADMIN/);
});

test('NAS panel uses shared APIs, real progress, employee identity and hidden-page polling guard', () => {
  const component = readFileSync(new URL('../components/NasProjectInitializationPanel.vue', import.meta.url), 'utf8');
  assert.match(component, /createNasInitializationPanel/);
  assert.match(component, /api\/nasInitialization/);
  assert.match(component, /const preflightReason = computed\(\(\) => nasInitializationPanelReason\(state\)\)/);
  assert.match(component, /v-if="preflightReason"[^>]*>\{\{ preflightReason \}\}/);
  assert.match(component, /option\.userId/);
  assert.match(component, /document\.visibilityState !== 'visible'/);
  assert.match(component, /panel\.dispose\(\)/);
  assert.match(component, /state\.run\.progress\.verified/);
  assert.match(component, /state\.run\.canCancel/);
  assert.match(component, /state\.run\.canResume/);
  assert.doesNotMatch(component, /riskSignalCount|Math\.random|setInterval\([^]*progress\+\+/);
});

test('NAS panel presents observed and verified bytes separately without a fabricated percentage', () => {
  const component = readFileSync(new URL('../components/NasProjectInitializationPanel.vue', import.meta.url), 'utf8');
  assert.match(component, /已观察数据量[^]*nasByteCount\(state\.run\.progress\.observedBytes\)/);
  assert.match(component, /已验证数据量[^]*nasByteCount\(state\.run\.progress\.verifiedBytes\)/);
  assert.doesNotMatch(component, /verifiedBytes\s*\/|observedBytes\s*\/|el-progress|progressPercent/);
});

test('read-only run history has independent loading and never reuses current-run mutation controls', () => {
  const component = readFileSync(new URL('../components/NasProjectInitializationPanel.vue', import.meta.url), 'utf8');
  assert.match(component, /createNasInitializationHistory/);
  assert.match(component, /api\.getNasInitializationHistory/);
  assert.match(component, /aria-label="初始化运行历史"/);
  assert.match(component, /history\.refresh\(\)/);
  assert.match(component, /history\.more\(\)/);
  assert.match(component, /history\.dispose\(\)/);
  assert.doesNotMatch(component, /state\.run\s*=\s*history/);
});

test('history reacts to project/run/status identity rather than every current-run polling object', () => {
  const component = readFileSync(new URL('../components/NasProjectInitializationPanel.vue', import.meta.url), 'utf8');
  assert.match(component, /watch\(\[\(\) => state\.run\?\.projectHandle/);
  assert.doesNotMatch(component, /watch\(\(\) => \[state\.run/);
});

test('legacy ledger coverage is not presented as proof of coverage of every physical NAS file', () => {
  const page = readFileSync(new URL('../pages/ObjectStorageOverviewPage.vue', import.meta.url), 'utf8');
  assert.doesNotMatch(page, /全平台对象化率/);
  assert.match(page, /已收录文件对象化率/);
  assert.match(page, /个已收录项目/);
});

test('project administration uses the actual super-admin role, not a reserved username', () => {
  const page = readFileSync(new URL('../pages/AssetCatalogPage.vue', import.meta.url), 'utf8');
  assert.match(page, /const isSuperAdmin = computed\([^\n]+systemRoleCodes[^\n]+SUPER_ADMIN/);
  assert.doesNotMatch(page, /username\?\.toLowerCase\(\) === 'admin'/);
});

test('project-owner choices request active COMPANY accounts from the authoritative employee query', () => {
  const source = readFileSync(new URL('../components/NasProjectInitializationPanel.vue', import.meta.url), 'utf8');
  assert.match(source, /fetchEmployees\(\{ status: 'ACTIVE', accountType: 'COMPANY' \}\)/);
});

test('reviewed rebind is explicit and never asks the operator to invent an opaque project identity', () => {
  const source = readFileSync(new URL('../components/NasProjectInitializationPanel.vue', import.meta.url), 'utf8');
  assert.match(source, /state\.preflight\.disposition === 'RENAME_REVIEW'/);
  assert.match(source, /panel\.rebind\(\)/);
  assert.match(source, /确认目录重绑/);
  assert.doesNotMatch(source, /v-model="projectHandle"|placeholder=".*nsp_/);
});

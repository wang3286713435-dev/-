import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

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

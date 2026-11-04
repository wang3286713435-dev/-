import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { parse, compileScript } from 'vue/compiler-sfc';
import ts from 'typescript';
import * as vue from 'vue';
import * as membership from './simpleProjectMembership.ts';
import type { EmployeeDetail } from '../api/types';

const require = createRequire(import.meta.url);
const source = readFileSync(new URL('../pages/AdminEmployeesPage.vue', import.meta.url), 'utf8');
const { descriptor } = parse(source);
const compiled = ts.transpileModule(compileScript(descriptor, { id: 'employee-test' }).content, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
}).outputText;

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}
function detail(userId: number): EmployeeDetail {
  return { userId, username: `user${userId}`, displayName: `员工${userId}`, status: 'ACTIVE', phoneNumber: null,
    departmentName: null, lastLoginAt: null, createdAt: '', updatedAt: '', projectRoles: [], systemRoleCodes: [], directSystemRoleCodes: [] };
}
function harness(overrides: Record<string, unknown> = {}) {
  const calls: Array<{ id: number; payload: unknown }> = [];
  const api = {
    fetchEmployees: async () => [], fetchEmployeeDetail: async (id: number) => detail(id),
    fetchAssignableProjects: async () => [{ id: 2, code: 'P2', name: '项目2', status: 'ACTIVE', industryType: '' }],
    fetchEmployeeAuthorizationExceptions: async (id: number) => ({ userId: id, authVersion: 1, projectDenials: [], permissionDenials: [] }),
    updateEmployeeProjectRoles: async (id: number, payload: unknown) => { calls.push({ id, payload }); return detail(id); },
    ...overrides
  };
  const exports: { default?: { setup: (props: object, context: object) => Record<string, any> } } = {};
  const messages: string[] = [];
  const modules: Record<string, unknown> = {
    vue: { ...vue, onMounted: () => undefined, onBeforeUnmount: () => undefined },
    'element-plus': { ElMessage: { success: (message: string) => messages.push(message), error: (message: string) => messages.push(message) }, ElMessageBox: { confirm: overrides.confirm ?? (async () => undefined) } },
    '@element-plus/icons-vue': {}, '@/app/http': { ApiRequestError: class extends Error {} },
    '@/modules/core/api/authorization': api, '@/modules/core/api/employees': api,
    '@/modules/core/utils/simpleProjectMembership': membership,
    '@/stores/auth': { useAuthStore: () => ({ currentUser: { userId: 99, systemRoleCodes: ['SUPER_ADMIN'] } }) }
  };
  new Function('require', 'exports', compiled)((name: string) => modules[name] ?? require(name), exports);
  return { page: exports.default!.setup({}, { expose: () => undefined }), calls, messages };
}

test('actual page discards late detail response after switching or closing drawer', async () => {
  const first = deferred<EmployeeDetail>();
  const { page } = harness({ fetchEmployeeDetail: (id: number) => id === 7 ? first.promise : Promise.resolve(detail(id)) });
  const loading = page.openEmployee(7);
  await page.openEmployee(9);
  first.resolve(detail(7)); await loading;
  assert.equal(page.employeeDetail.value.userId, 9);
  const late = deferred<EmployeeDetail>();
  const second = harness({ fetchEmployeeDetail: () => late.promise }).page;
  const pending = second.openEmployee(7);
  second.employeeDrawerVisible.value = false;
  late.resolve(detail(7)); await pending;
  assert.equal(second.employeeDetail.value, null);
});

test('actual page cancels pending membership confirmation ownership when employee changes', async () => {
  const confirmation = deferred<void>();
  const { page, calls } = harness({ confirm: () => confirmation.promise });
  await page.openEmployee(7); page.selectedProjectIds.value = [2];
  const saving = page.saveProjects();
  await page.openEmployee(9);
  confirmation.resolve(); await saving;
  assert.equal(calls.length, 0);
  assert.equal(page.employeeDetail.value.userId, 9);
  assert.equal(page.savingProjects.value, false);
});

test('actual page does not apply old saved employee or busy state to newly opened employee', async () => {
  const written = deferred<void>(); const saved = deferred<EmployeeDetail>();
  const ids: number[] = [];
  const { page } = harness({ updateEmployeeProjectRoles: (id: number) => { ids.push(id); written.resolve(); return saved.promise; } });
  await page.openEmployee(7); page.selectedProjectIds.value = [2];
  const saving = page.saveProjects(); await written.promise;
  await page.openEmployee(9);
  saved.resolve(detail(7)); await saving;
  assert.deepEqual(ids, [7]);
  assert.equal(page.employeeDetail.value.userId, 9);
  assert.deepEqual(page.selectedProjectIds.value, []);
  assert.equal(page.savingProjects.value, false);
});

test('actual page uses effective identity and displays legacy restrictions without editing them', async () => {
  const { page } = harness({ fetchEmployeeDetail: async (id: number) => ({ ...detail(id), directSystemRoleCodes: ['SUPER_ADMIN', 'COMPANY_MANAGEMENT'] }),
    fetchEmployeeAuthorizationExceptions: async (id: number) => ({ userId: id, authVersion: 1, projectDenials: [{ projectId: 2, projectName: '项目2', projectCode: 'P2', reason: '历史限制' }], permissionDenials: [] }) });
  await page.openEmployee(7);
  assert.equal(page.identityDraft.value, 'employee');
  assert.equal(page.employeeIsAdmin.value, false);
  assert.equal(page.hasHistoricalRestrictions.value, true);
});

test('actual project save sends only DELIVERY_MEMBER, prevents duplicate submits, and retains unsaved identity', async () => {
  const confirmation = deferred<void>();
  const { page, calls } = harness({ confirm: () => confirmation.promise });
  await page.openEmployee(7);
  page.selectedProjectIds.value = [2]; page.identityDraft.value = 'admin';
  const saving = page.saveProjects();
  await page.saveProjects();
  confirmation.resolve(); await saving;
  assert.deepEqual(calls, [{ id: 7, payload: { confirmed: true, assignments: [{ projectId: 2, roleCode: 'DELIVERY_MEMBER' }] } }]);
  assert.equal(page.identityDraft.value, 'admin');
});

test('actual identity preview cannot commit after switching employees', async () => {
  const preview = deferred<{ changeToken: string }>();
  let committed = 0;
  const { page } = harness({ previewAuthorizationChange: () => preview.promise, commitAuthorizationChange: async () => { committed++; return detail(7); } });
  await page.openEmployee(7); page.identityDraft.value = 'admin';
  const saving = page.saveIdentity();
  await page.openEmployee(9);
  preview.resolve({ changeToken: 'fixture-token' }); await saving;
  assert.equal(committed, 0);
  assert.equal(page.employeeDetail.value.userId, 9);
  assert.equal(page.savingIdentity.value, false);
});

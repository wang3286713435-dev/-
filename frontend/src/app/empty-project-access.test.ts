import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import ts from 'typescript';
import * as membership from '../modules/core/utils/simpleProjectMembership.ts';
import * as readRepair from '../modules/data-steward/utils/fileReadRepairWorkflow.ts';

type Route = { name: string; meta: Record<string, boolean>; query: Record<string, string>; params: Record<string, string> };
type User = { systemRoleCodes: string[]; projects: Array<{ id: number }>; permissions: string[] };
const compiled = ts.transpileModule(readFileSync(new URL('../router/index.ts', import.meta.url), 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
}).outputText;

function harness(systemRoleCodes: string[], options: { authenticated?: boolean; projects?: Array<{ id: number }>; bootstrap?: boolean; permissions?: string[] } = {}) {
  let guard!: (route: Route) => Promise<unknown>;
  const adminRoutes: Array<{ name: string; meta: Record<string, boolean> }> = [];
  const user: User = { systemRoleCodes, projects: options.projects ?? [], permissions: options.permissions ?? [] };
  const store = {
    isAuthenticated: options.authenticated ?? true,
    currentUser: options.bootstrap ? null as User | null : user as User | null,
    profileBootstrapPending: false,
    currentProjectId: null,
    hydrate() {}, reset() { this.isAuthenticated = false; this.currentUser = null; },
    async loadCurrentUser() { this.currentUser = user; },
    async changeProject() { throw new Error('Unexpected project change'); }
  };
  const modules: Record<string, unknown> = {
    vue: { ref: (value: unknown) => ({ value }) },
    'vue-router': { createWebHistory: () => ({}), createRouter: (config: { routes: Array<Record<string, any>> }) => {
      const collect = (routes: Array<Record<string, any>>) => {
        for (const route of routes) {
          if (route.meta?.adminOnly) adminRoutes.push({ name: route.name, meta: route.meta });
          if (route.children) collect(route.children);
        }
      };
      collect(config.routes);
      return { beforeEach(callback: typeof guard) { guard = callback; }, afterEach() {}, onError() {} };
    } },
    '@/stores/auth': { useAuthStore: () => store },
    '@/modules/data-steward/utils/fileReadRepairWorkflow': readRepair,
    '@/modules/core/utils/simpleProjectMembership': membership
  };
  new Function('require', 'exports', compiled)((name: string) => {
    assert.ok(name in modules, `Unexpected eager dependency: ${name}`);
    return modules[name];
  }, {});
  return Object.assign(
    (name: string, meta: Record<string, boolean> = { requiresAuth: true }) => guard({ name, meta, query: {}, params: {} }),
    { adminRoutes }
  );
}

test('SUPER_ADMIN with an empty permissions array can enter every actual adminOnly route', async () => {
  const navigate = harness(['SUPER_ADMIN'], { permissions: [] });
  assert.ok(navigate.adminRoutes.length > 0);
  for (const route of navigate.adminRoutes) {
    assert.equal(await navigate(route.name, route.meta), true, route.name);
  }
});

test('actual router lets a zero-project SUPER_ADMIN manage the empty platform and escape access-pending', async () => {
  const navigate = harness(['SUPER_ADMIN']);
  assert.equal(await navigate('data-steward-catalog'), true);
  assert.equal(await navigate('admin-employees', { requiresAuth: true, adminOnly: true }), true);
  assert.deepEqual(await navigate('login', { guestOnly: true }), { name: 'data-steward-catalog' });
  assert.deepEqual(await navigate('access-pending'), { name: 'data-steward-catalog' });
});

for (const roles of [[], ['EMPLOYEE'], ['PROJECT_ADMIN'], ['OWNER'], ['COMPANY_MANAGEMENT'], ['super_admin']]) {
  test(`zero-project ${roles.join(',') || 'unassigned'} identity stays pending even with management permission codes`, async () => {
    const navigate = harness(roles, { permissions: ['CORE_USER_MANAGE'] });
    assert.deepEqual(await navigate('data-steward-catalog'), { name: 'access-pending' });
    assert.deepEqual(await navigate('admin-employees', { requiresAuth: true, adminOnly: true }), { name: 'access-pending' });
    assert.deepEqual(await navigate('login', { guestOnly: true }), { name: 'access-pending' });
    assert.equal(await navigate('access-pending'), true);
    assert.equal(await navigate('user-profile'), true);
  });
}

test('the guard uses the loaded effective SUPER_ADMIN profile on authenticated refresh', async () => {
  const navigate = harness(['SUPER_ADMIN'], { bootstrap: true });
  assert.equal(await navigate('data-steward-catalog'), true);
  assert.deepEqual(await navigate('access-pending'), { name: 'data-steward-catalog' });
});

for (const roles of [[], ['EMPLOYEE'], ['PROJECT_ADMIN'], ['OWNER'], ['COMPANY_MANAGEMENT'], ['super_admin']]) {
  test(`assigned ${roles.join(',') || 'unassigned'} identity without management permissions cannot enter adminOnly routes`, async () => {
    const navigate = harness(roles, { projects: [{ id: 42 }], permissions: [] });
    assert.equal(await navigate('data-steward-catalog'), true);
    for (const route of navigate.adminRoutes) {
      assert.deepEqual(await navigate(route.name, route.meta), { name: 'data-steward-catalog' }, route.name);
    }
  });
}

test('existing explicit management permissions retain their adminOnly access for an assigned employee', async () => {
  for (const permission of ['CORE_USER_MANAGE', 'CORE_PROJECT_ROLE_MANAGE']) {
    const navigate = harness(['EMPLOYEE'], { projects: [{ id: 42 }], permissions: [permission] });
    for (const route of navigate.adminRoutes) assert.equal(await navigate(route.name, route.meta), true, route.name);
  }
});

test('employee with an assigned project keeps the existing catalog and login destination', async () => {
  const navigate = harness(['EMPLOYEE'], { projects: [{ id: 42 }] });
  assert.equal(await navigate('data-steward-catalog'), true);
  assert.deepEqual(await navigate('login', { guestOnly: true }), { name: 'data-steward-catalog' });
  assert.deepEqual(await navigate('access-pending'), { name: 'data-steward-catalog' });
});

test('an unauthenticated session cannot use a cached SUPER_ADMIN identity', async () => {
  const navigate = harness(['SUPER_ADMIN'], { authenticated: false });
  assert.deepEqual(await navigate('data-steward-catalog'), { name: 'login' });
  assert.equal(await navigate('login', { guestOnly: true }), true);
});

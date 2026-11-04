// Browser UI fixture only: all API calls are mocked. Never points at a real account or storage service.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import net from 'node:net';
import { spawn } from 'node:child_process';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { once } from 'node:events';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const frontend = path.join(root, 'frontend');
const evidence = path.resolve(process.argv[2] ?? path.join(process.env.HOME, '.zhuoyu-delivery/acceptance', `simple-employees-browser-${Date.now()}`));
fs.mkdirSync(evidence, { recursive: true, mode: 0o700 });
let ownedDependencyLink = false;
let server;
let browser;
let page;
const checks = [];
const calls = [];
const pageErrors = [];
const blockedExternalRequests = [];
const unexpectedApis = [];
const cleanup = {};
const write = (name, data) => fs.writeFileSync(path.join(evidence, name), JSON.stringify(data, null, 2));
const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
function removeOwnedDependencyLink() {
  const link = path.join(frontend, 'node_modules');
  if (ownedDependencyLink && fs.existsSync(link) && fs.lstatSync(link).isSymbolicLink()) fs.unlinkSync(link);
}
async function freePort() {
  const listener = net.createServer();
  listener.listen(0, '127.0.0.1'); await once(listener, 'listening');
  const port = listener.address().port;
  await new Promise((resolve, reject) => listener.close(error => error ? reject(error) : resolve()));
  return port;
}
async function stopOwnedServer() {
  if (!server || server.exitCode !== null || server.signalCode !== null) { cleanup.serverAlreadyExited = true; return; }
  const exited = once(server, 'exit');
  server.kill('SIGTERM');
  await Promise.race([exited, pause(5000)]);
  if (server.exitCode === null && server.signalCode === null) { server.kill('SIGKILL'); await exited; }
  cleanup.pid = server.pid; cleanup.exitCode = server.exitCode; cleanup.signal = server.signalCode;
}
process.once('SIGTERM', () => { void (async () => { await browser?.close(); await stopOwnedServer(); removeOwnedDependencyLink(); write('cleanup.json', cleanup); process.exit(143); })(); });
process.once('SIGINT', () => { void (async () => { await browser?.close(); await stopOwnedServer(); removeOwnedDependencyLink(); write('cleanup.json', cleanup); process.exit(130); })(); });
const projects = [
  { id: 9101, code: 'UI-001', name: '界面夹具·滨海项目', industryType: 'BUILDING', status: 'ACTIVE' },
  { id: 9102, code: 'UI-002', name: '界面夹具·研发中心', industryType: 'BUILDING', status: 'ACTIVE' },
  { id: 9103, code: 'UI-003', name: '界面夹具·长项目名称用于验证手机显示与换行', industryType: 'BUILDING', status: 'ACTIVE' }
];
const role = project => ({ projectId: project.id, projectCode: project.code, projectName: project.name, roleCode: 'DELIVERY_MEMBER', roleName: '项目成员' });
function employee(id, name, admin = false) { return {
  userId: id, username: `ui-fixture-${id}`, displayName: name, phoneNumber: null, departmentName: '界面验收夹具',
  status: 'ACTIVE', createdAt: '', updatedAt: '', lastLoginAt: null, systemRoleCodes: admin ? ['SUPER_ADMIN'] : [],
  directSystemRoleCodes: admin ? ['SUPER_ADMIN'] : [], projectRoles: admin ? [] : [role(projects[0])]
}; }
const employees = new Map([[7, employee(7, '夹具员工')], [8, employee(8, '夹具管理员', true)]]);
let emptyEmployees = false;
let emptyProjects = false;
const ok = data => ({ code: 'SUCCESS', message: 'MOCKED UI FIXTURE', data, traceId: 'ui-only', timestamp: new Date().toISOString() });
try {
  if (!fs.existsSync(path.join(frontend, 'node_modules'))) {
    assert(path.isAbsolute(process.env.UI_FIXTURE_NODE_MODULES ?? '') && fs.existsSync(process.env.UI_FIXTURE_NODE_MODULES), 'Install frontend dependencies or provide UI_FIXTURE_NODE_MODULES; no package install is performed');
    fs.symlinkSync(process.env.UI_FIXTURE_NODE_MODULES, path.join(frontend, 'node_modules'), 'dir'); ownedDependencyLink = true;
  }
  const port = await freePort();
  const base = `http://127.0.0.1:${port}`;
  const config = path.join(evidence, 'vite.fixture.config.mjs');
  fs.writeFileSync(config, `import base from ${JSON.stringify(path.join(frontend, 'vite.config.ts'))};\nexport default env => { const config = base(env); return { ...config, cacheDir: ${JSON.stringify(path.join(evidence, 'vite-cache'))}, server: { ...config.server, host: '127.0.0.1', port: ${port}, strictPort: true, hmr: false, proxy: { '/api': {target:'http://127.0.0.1:9'}, '/Tools/output/model': {target:'http://127.0.0.1:9'} } } }; };\n`);
  const log = fs.openSync(path.join(evidence, 'vite.log'), 'a');
  server = spawn(process.execPath, [path.join(frontend, 'node_modules/vite/bin/vite.js'), '--config', config], {
    cwd: frontend, env: { ...process.env, VITE_API_PROXY_TARGET: 'http://127.0.0.1:9', VITE_FRONTEND_PORT: String(port), BROWSER: 'none' }, stdio: ['ignore', log, log]
  });
  fs.closeSync(log);
  write('owned-process.json', { pid: server.pid, port, base, worktree: root, proxyTarget: 'http://127.0.0.1:9', mockedApi: true });
  for (let i = 0; i < 100; i++) {
    if (server.exitCode !== null) throw new Error('Owned Vite exited; inspect vite.log');
    try { if ((await fetch(base)).ok) break; } catch { /* bounded local readiness */ }
    if (i === 99) throw new Error('Owned Vite readiness timeout');
    await pause(200);
  }
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE_PATH ?? '/Users/vc/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright/index.mjs').href);
  browser = await chromium.launch({ headless: true });
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, serviceWorkers: 'block', reducedMotion: 'reduce' });
  await context.addInitScript(() => {
    localStorage.setItem('delivery-platform/session', JSON.stringify({ accessToken: 'ui-fixture-no-real-auth', refreshToken: 'ui-fixture-no-real-auth', currentProjectId: 9101, accessTokenExpiresAt: '2099-01-01T00:00:00Z', refreshTokenExpiresAt: '2099-01-01T00:00:00Z' }));
    addEventListener('DOMContentLoaded', () => {
      const banner = document.createElement('div'); banner.textContent = '界面验收夹具 · API 全部模拟 · 非真实员工验收';
      banner.style.cssText = 'position:fixed;bottom:0;left:0;right:0;background:#172338;color:white;text-align:center;font:12px/24px sans-serif;z-index:2147483647;pointer-events:none';
      document.body.appendChild(banner);
    });
  });
  await context.route('**/*', async route => {
    const request = route.request(); const url = new URL(request.url());
    if (url.origin !== base) { blockedExternalRequests.push(url.origin); return route.abort(); }
    if (!url.pathname.startsWith('/api/')) return route.continue();
    const p = url.pathname; const method = request.method();
    const body = request.postData() ? request.postDataJSON() : null;
    calls.push({ path: p, method, body });
    let data;
    if (p === '/api/core/users/me') data = { userId: 99, username: 'ui-fixture-operator', displayName: '模拟管理员', phoneNumber: null, departmentName: null, systemRoleCodes: ['SUPER_ADMIN'], permissions: ['CORE_USER_MANAGE'], menus: [], projects: projects.map(item => ({ ...item, roleCode: 'DELIVERY_MEMBER', roleName: '项目成员' })), currentProject: { ...projects[0], roleCode: 'DELIVERY_MEMBER', roleName: '项目成员' } };
    else if (p === '/api/core/users' && method === 'GET') data = emptyEmployees ? [] : [...employees.values()].map(item => ({ ...item, projectCount: item.projectRoles.length, projectRoleCount: item.projectRoles.length }));
    else if (p === '/api/core/projects/assignable') data = emptyProjects ? [] : projects;
    else if (/^\/api\/core\/users\/\d+\/authorization-exceptions$/.test(p)) data = { userId: Number(p.split('/')[4]), authVersion: 1, projectDenials: Number(p.split('/')[4]) === 7 ? [{ projectId: 9103, projectCode: 'UI-003', projectName: projects[2].name, reason: '夹具历史限制，仅只读展示' }] : [], permissionDenials: [] };
    else if (/^\/api\/core\/users\/\d+\/project-roles$/.test(p) && method === 'PUT') {
      const item = employees.get(Number(p.split('/')[4]));
      assert.equal(body.confirmed, true); assert(body.assignments.every(item => item.roleCode === 'DELIVERY_MEMBER'));
      item.projectRoles = body.assignments.map(item => role(projects.find(project => project.id === item.projectId))); data = item;
    } else if (/^\/api\/core\/users\/\d+$/.test(p)) data = employees.get(Number(p.split('/')[4]));
    else if (p === '/api/core/authorization-changes:preview') { assert.equal(body.changeType, 'EMPLOYEE_SYSTEM_ROLES'); data = { changeToken: 'ui-fixture-confirm', summary: {} }; }
    else if (p === '/api/core/authorization-changes:commit') {
      assert.equal(body.changeToken, 'ui-fixture-confirm'); assert.deepEqual(body.change.systemRoleCodes, []);
      const item = employees.get(body.change.targetUserId); item.systemRoleCodes = []; item.directSystemRoleCodes = []; data = item;
    } else if (p === '/api/data-steward/assets/projects') data = [];
    else if (p.endsWith('/notifications/unread-count')) data = { unreadCount: 0 };
    else if (p.endsWith('/unread-summary')) data = { unreadCount: 0, mentionCount: 0, projects: [] };
    else { unexpectedApis.push({ path: p, method }); return route.fulfill({ status: 503, json: { code: 'UNEXPECTED_FIXTURE_API', message: 'This API is not mocked' } }); }
    return route.fulfill({ status: 200, json: ok(data) });
  });
  page = await context.newPage();
  page.setDefaultTimeout(15000);
  page.on('pageerror', error => pageErrors.push(error.message));
  const screenshot = async name => {
    await page.locator('.el-message').first().waitFor({ state: 'hidden', timeout: 6000 });
    await page.screenshot({ path: path.join(evidence, name + '.png'), fullPage: true, animations: 'disabled' });
  };
  const drawer = page.getByRole('dialog', { name: '员工设置', exact: true });
  const closeDrawer = async () => { await drawer.getByRole('button', { name: 'Close this dialog' }).click(); await drawer.waitFor({ state: 'hidden' }); };
  const openEmployee = async name => {
    const row = page.getByRole('row').filter({ hasText: name });
    await row.getByRole('button', { name: '设置', exact: true }).click();
    await drawer.getByRole('heading', { name, exact: true }).waitFor();
  };
  await page.goto(base + '/admin/employees', { waitUntil: 'domcontentloaded' });
  await page.getByRole('heading', { name: '员工管理', exact: true }).waitFor();
  await page.getByRole('row').filter({ hasText: '夹具员工' }).waitFor();
  assert.equal(await page.getByRole('tab').count(), 0);
  await screenshot('desktop-list'); checks.push('desktop employee list has only identity and project membership, no role-template tabs');
  await openEmployee('夹具员工');
  assert(await drawer.getByRole('radio', { name: '普通员工', exact: true }).isChecked());
  await drawer.locator('summary').click();
  await drawer.getByText('夹具历史限制，仅只读展示', { exact: false }).waitFor();
  assert.equal(await drawer.getByRole('button', { name: /保存禁用|添加限制/ }).count(), 0);
  await drawer.locator('.el-checkbox').filter({ hasText: '研发中心' }).click();
  assert(await drawer.getByRole('checkbox', { name: /研发中心/ }).isChecked());
  await screenshot('desktop-employee-membership');
  await drawer.getByRole('button', { name: '保存所属项目', exact: true }).click();
  const confirm = page.getByRole('dialog', { name: '确认所属项目', exact: true });
  await confirm.getByRole('button', { name: '取消', exact: true }).click();
  assert.equal(calls.filter(item => item.method === 'PUT').length, 0);
  await drawer.getByRole('button', { name: '保存所属项目', exact: true }).click();
  await confirm.getByRole('button', { name: '确认保存', exact: true }).click();
  await page.getByText('所属项目已保存', { exact: true }).waitFor();
  const membershipCalls = calls.filter(item => item.method === 'PUT');
  assert.deepEqual(membershipCalls, [{ path: '/api/core/users/7/project-roles', method: 'PUT', body: { confirmed: true, assignments: [{ projectId: 9101, roleCode: 'DELIVERY_MEMBER' }, { projectId: 9102, roleCode: 'DELIVERY_MEMBER' }] } }]);
  checks.push('multi-project selection: cancel submits nothing; save sends one confirmed DELIVERY_MEMBER assignment per project');
  checks.push('historical personal denial remains read-only and visible');
  await closeDrawer(); await openEmployee('夹具管理员');
  assert(await drawer.getByRole('radio', { name: '管理员', exact: true }).isChecked());
  assert(await drawer.getByRole('checkbox').first().isDisabled());
  await screenshot('desktop-administrator');
  await drawer.locator('.el-radio').filter({ hasText: '普通员工' }).click();
  await drawer.getByRole('button', { name: '保存身份', exact: true }).click();
  await page.getByRole('dialog', { name: '确认账号身份', exact: true }).getByRole('button', { name: '确认保存', exact: true }).click();
  await page.getByText('账号身份已保存', { exact: true }).waitFor();
  assert(await drawer.getByRole('checkbox').first().isEnabled());
  checks.push('administrator identity disables project assignment; controlled downgrade enables employee membership');
  await closeDrawer();
  await page.setViewportSize({ width: 390, height: 844 });
  await screenshot('mobile-list-390');
  assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), 'mobile page overflows');
  await page.locator('.mobile-item').filter({ hasText: '夹具员工' }).getByRole('button', { name: '设置', exact: true }).click();
  await drawer.getByRole('heading', { name: '夹具员工', exact: true }).waitFor();
  await drawer.locator('summary').click();
  await screenshot('mobile-employee-390');
  assert(await drawer.evaluate(element => element.scrollWidth <= element.clientWidth + 1), 'mobile drawer overflows');
  checks.push('390px employee list and drawer have no horizontal overflow');
  await closeDrawer();
  emptyEmployees = true; await page.getByRole('button', { name: '刷新', exact: true }).click();
  await page.getByText('暂无员工账号', { exact: true }).waitFor();
  await screenshot('mobile-empty-employees-390');
  assert(await page.getByRole('button', { name: '新增员工', exact: true }).last().isVisible());
  checks.push('empty employee list has a visible create-account action');
  emptyEmployees = false; emptyProjects = true; employees.get(7).projectRoles = [];
  await page.getByRole('button', { name: '刷新', exact: true }).click();
  await page.locator('.mobile-item').filter({ hasText: '夹具员工' }).getByRole('button', { name: '设置', exact: true }).click();
  await drawer.getByText('暂无可分配项目，请先在项目管理中新增项目', { exact: true }).waitFor();
  assert(await drawer.getByRole('button', { name: '保存所属项目', exact: true }).isDisabled());
  await screenshot('mobile-empty-projects-390');
  checks.push('empty project list gives a useful next action and cannot submit an unchanged assignment');
  assert.deepEqual(unexpectedApis, []); assert.deepEqual(pageErrors, []);
  write('result.json', { status: 'PASS', checks, calls, pageErrors, unexpectedApis, blockedExternalRequests, mockedApi: true, realEmployeeAcceptance: false, formalWrites: 0, base });
  console.log(`PASS ${checks.length} mocked UI browser checks; evidence ${evidence}`);
} catch (error) {
  if (page && !page.isClosed()) await page.screenshot({ path: path.join(evidence, 'failure.png'), fullPage: true }).catch(() => undefined);
  write('failure.json', { error: String(error), checks, calls, pageErrors, unexpectedApis, mockedApi: true });
  throw error;
} finally {
  await browser?.close(); await stopOwnedServer();
  removeOwnedDependencyLink();
  write('cleanup.json', cleanup);
}

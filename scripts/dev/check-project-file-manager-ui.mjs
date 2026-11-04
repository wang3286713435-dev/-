// UI-only contract fixtures. This does not verify a running Worker, NAS, or MinIO.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const base = process.env.DATAHUB_UI_FIXTURE_ORIGIN ?? 'http://127.0.0.1:18185';
assert(/^http:\/\/(127\.0\.0\.1|localhost):[0-9]+$/.test(base), 'UI fixture requires an explicit loopback origin');
const evidence = process.argv[2];
assert(path.isAbsolute(evidence ?? ''), 'Provide an absolute UI evidence directory');
fs.mkdirSync(evidence, { recursive: true, mode: 0o700 });
const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE_PATH
  ?? '/Users/vc/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright/index.mjs').href);
const browser = await chromium.launch({ headless: true });
const candidate = 'nsc_11111111-1111-4111-8111-111111111111';
const project = 'nsp_22222222-2222-4222-8222-222222222222';
const runHandle = 'nsr_33333333-3333-4333-8333-333333333333';
const current = {
  projectHandle: project, runHandle, generation: 1, rowVersion: 1, mode: 'INITIALIZE', status: 'RUNNING', phase: 'INVENTORY',
  updatedAt: new Date().toISOString(), canCancel: true, canResume: false, canPause: true, canRetry: false,
  projectNavigationPath: '/data-steward/assets/9001',
    progress: { observed: 10, eligible: 10, objectified: 0, verified: 0, excluded: 0, waiting: 0, problem: 0,
    observedBytes: 1000, verifiedBytes: 0, inventoryComplete: false, totalFiles: null, totalBytes: null, transferredBytes: null }
};
const profile = { projectId: 9001, projectName: '界面验收项目', rowVersion: 7, projectProgressPercent: 38, contractClientName: '甲方保留值', currencyCode: 'CNY', budgetAmount: 10000, contractAmount: 20000, receivedAmount: 0, editable: true, financialVisible: true, membersSummary: { memberCount: 2, projectAdminCount: 0, deliveryEngineerCount: 0, viewerCount: 0 } };
const calls = [];
const pageErrors = [];
const checks = [];
let created = false;
let administrator = true;
function ok(data) { return { code: 'OK', message: '界面测试夹具', data, traceId: 'ui-fixture', timestamp: new Date().toISOString() }; }
try {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  await context.addInitScript(() => localStorage.setItem('delivery-platform/session', JSON.stringify({
    accessToken: 'local-ui-fixture', refreshToken: 'local-ui-fixture', currentProjectId: 9001,
    accessTokenExpiresAt: '2099-01-01T00:00:00Z', refreshTokenExpiresAt: '2099-01-01T00:00:00Z'
  })));
  await context.route('**/*', async route => {
    const url = new URL(route.request().url());
    if (url.origin !== base) return route.abort();
    if (!url.pathname.startsWith('/api/')) return route.continue();
    const p = url.pathname;
    calls.push({ path: p, method: route.request().method() });
    let data;
    if (p === '/api/core/users/me') data = { userId: 1, username: 'fixture-admin', displayName: '界面验收员',
      permissions: ['CORE_USER_MANAGE'], systemRoleCodes: administrator ? ['SUPER_ADMIN'] : [], menus: [],
      projects: [{ id: 9001, code: 'UI-TEST', name: '界面验收项目', roleCode: 'PROJECT_ADMIN', roleName: '项目管理员' }],
      currentProject: { id: 9001, code: 'UI-TEST', name: '界面验收项目', roleCode: 'PROJECT_ADMIN', roleName: '项目管理员' } };
    else if (p === '/api/data-steward/assets/projects') data = created ? [{ projectId: 9001, code: 'UI-TEST', name: '界面验收项目',
      fileCount: 10, modelCount: 0, assetStatus: 'ACTIVE', assetSource: 'NAS', canEnterCollaboration: true, favorite: false }] : [];
    else if (p === '/api/data-steward/assets/statistics') data = { fileCount: 10, modelFileCount: 0, totalSizeBytes: 1000, byFileKind: [], byDiscipline: [], topProjects: [] };
    else if (p.endsWith('/storage-objectification-inventory')) data = { objectStoredFiles: 6, nasOnlyFiles: 4, objectificationCoverageRate: 60 };
    else if (p.endsWith('/business-profile')) {
      if (route.request().method() === 'PUT') {
        const body = route.request().postDataJSON();
        assert.equal(body.expectedVersion, 7); assert.equal(body.contractClientName, '甲方保留值');
        assert.equal(body.projectProgressPercent, 45); Object.assign(profile, body, { rowVersion: 8 });
      }
      data = profile;
    }
    else if (p === '/api/data-steward/assets/quality/overview') data = { riskSignalCount: 0, metrics: [], topRiskProjects: [], recentEvents: [] };
    else if (p === '/api/data-steward/catalog/files') data = { pageNo: 1, pageSize: 20, total: 0, items: [] };
    else if (p.endsWith('/notifications/unread-count')) data = { unreadCount: 0 };
    else if (p === '/api/data-steward/storage-objectification-coverage') data = {
      summary: { objectStoredFiles: 6, nasOnlyFiles: 4, failedFiles: 0, failedOrGovernanceProjects: 0, overallObjectificationRate: 60 }, projects: [] };
    else if (p === '/api/data-steward/storage-objectification-autopilot/status') data = {
      configuredStatus: 'PAUSED', autopilotStatus: 'PAUSED', failurePoolFiles: 0, governanceItemCount: 0, projects: [] };
    else if (p.endsWith('/unread-summary')) data = { unreadCount: 0, mentionCount: 0, projects: [] };
    else if (p.endsWith('/discoveries')) data = { scanHandle: 'ui-discovery', observedAt: new Date().toISOString(), excludedEntries: 0,
      projects: [{ candidateHandle: candidate, name: '界面验收项目', identityAvailable: true }] };
    else if (p.endsWith(':preflight')) data = { candidateHandle: candidate, name: '界面验收项目', disposition: created ? 'EXISTING_PROJECT' : 'NEW_PROJECT',
      canInitialize: created, projectHandle: created ? project : null, rootRowVersion: created ? 1 : null, reasonCode: null,
      candidateRowVersion: 1, proofExpiresAt: '2099-01-01T00:00:00Z', canCreateProject: !created, currentRun: created ? current : null };
    else if (p === '/api/core/users') data = [{ userId: 2, username: 'fixture-owner', displayName: '测试负责人', status: 'ACTIVE' }];
    else if (p.endsWith(':initialize')) {
      assert.equal(route.request().postDataJSON().createProject, true);
      assert.equal(route.request().postDataJSON().creationKind, 'EXISTING_FOLDER');
      assert.equal(route.request().postDataJSON().projectAttributes.projectName, '界面验收项目');
      assert.equal(route.request().postDataJSON().projectManagerUserId, 2);
      assert(route.request().headers()['idempotency-key']); created = true; data = current;
    } else if (p.endsWith(':pause')) {
      assert.equal(route.request().postDataJSON().expectedRowVersion, current.rowVersion);
      current.rowVersion += 1; current.status = 'PAUSING'; current.canPause = false; data = current;
    } else if (p.endsWith('/execution-records')) data = { projectHandle: project, runHandle, items: [], hasMore: false };
    else if (p.endsWith('/runs')) data = { items: [], nextBeforeGeneration: null };
    else if (p.endsWith('/' + runHandle)) data = current;
    else if (p.endsWith('/projects:current')) data = { items: route.request().postDataJSON().projectIds.map(projectId => ({
      projectId, projectHandle: project, currentRun: current, canInitialize: false })) };
    else if (p.endsWith('/current')) data = { projectHandle: project, currentRun: current, canInitialize: administrator };
    else return route.fulfill({ status: 503, contentType: 'application/json', body: JSON.stringify({ code: 'UI_FIXTURE_UNHANDLED', message: '此接口不属于本次界面夹具' }) });
    return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(ok(data)) });
  });
  const page = await context.newPage();
  page.on('pageerror', error => pageErrors.push(error.message));
  await page.goto(base + '/data-steward/catalog', { waitUntil: 'domcontentloaded' });
  await page.getByRole('button', { name: '新增项目', exact: true }).click();
  await page.getByRole('button', { name: '添加已有项目', exact: true }).click();
  await page.getByRole('button', { name: '界面验收项目', exact: true }).click();
  await page.getByRole('combobox', { name: '项目负责人账号', exact: true }).press('ArrowDown');
  await page.getByRole('option', { name: '测试负责人（fixture-owner）', exact: true }).click();
  await page.getByRole('button', { name: '创建项目并接入文件', exact: true }).click();
  await page.getByRole('region', { name: '项目文件接入进度', exact: true }).waitFor();
  const progress = page.getByRole('region', { name: '项目文件接入进度', exact: true });
  assert.equal(await progress.getByRole('progressbar').first().getAttribute('aria-valuenow'), null);
  checks.push('current catalog creates through selected NAS folder and real employee identity; discovery has no invented percentage');
  Object.assign(current.progress, { inventoryComplete: true, totalFiles: 10, totalBytes: 1000, verified: 6,
    objectified: 6, verifiedBytes: 400, waiting: 0 });
  current.phase = 'OBJECTIFY'; current.rowVersion += 1;
  await page.getByRole('button', { name: '刷新状态', exact: true }).click();
  await progress.getByText('已验证可用 6 / 10 个文件', { exact: true }).waitFor();
  assert.equal(await progress.getByRole('progressbar').first().getAttribute('aria-valuenow'), '60');
  assert.equal(await progress.getByRole('progressbar').nth(1).getAttribute('aria-valuenow'), '40');
  await page.getByRole('heading', { name: '选择已有项目文件夹', exact: true }).scrollIntoViewIfNeeded();
  await page.screenshot({ path: path.join(evidence, 'project-create-progress-desktop.png'), fullPage: true, animations: 'disabled' });
  checks.push('file and byte progress use separate persisted verified counters');
  await page.getByRole('button', { name: '暂停接入', exact: true }).click();
  await progress.getByText('正在暂停', { exact: true }).waitFor();
  assert.equal(await page.getByRole('button', { name: '暂停接入', exact: true }).count(), 0);
  checks.push('pause remains PAUSING until a server-confirmed safe stop');
  await page.setViewportSize({ width: 390, height: 844 });
  await progress.scrollIntoViewIfNeeded();
  await page.screenshot({ path: path.join(evidence, 'project-create-progress-mobile.png'), fullPage: true, animations: 'disabled' });
  assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), '390px page must not overflow horizontally');
  checks.push('390px layout has no horizontal overflow');
  await page.getByRole('button', { name: '返回项目清单', exact: true }).click();
  await page.getByText('界面验收项目', { exact: true }).last().waitFor();
  checks.push('created project is visible immediately after returning to the catalog');
  await page.setViewportSize({ width: 1440, height: 1000 });
  await page.goto(base + '/data-steward/file-service', { waitUntil: 'domcontentloaded' });
  const batch = page.getByRole('region', { name: '各项目文件接入进度', exact: true });
  await batch.getByText('已验证可用 6 / 10 个文件', { exact: true }).waitFor();
  assert.equal(await batch.getByRole('progressbar').getAttribute('aria-valuenow'), '60');
  await batch.getByText('正在暂停', { exact: true }).waitFor();
  await batch.getByText('已验证 400 B / 1,000 B', { exact: true }).waitFor();
  assert.equal(await page.getByRole('dialog').count(), 0, 'progress appears directly in the object storage menu');
  assert.equal(calls.filter(call => call.path.endsWith('/projects:current')).length, 1, 'one batch retrieves this project page');
  await page.screenshot({ path: path.join(evidence, 'object-storage-progress-desktop.png'), fullPage: true, animations: 'disabled' });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: path.join(evidence, 'object-storage-progress-mobile.png'), fullPage: true, animations: 'disabled' });
  assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1));
  checks.push('object storage menu directly shows actual project progress in one batch, including projects absent from legacy coverage');
  await page.setViewportSize({ width: 1440, height: 1000 });
  await page.goto(base + '/data-steward/assets/9001?tab=dashboard', { waitUntil: 'domcontentloaded' });
  const projectNav = page.getByRole('navigation', { name: '项目内一级导航', exact: true });
  for (const label of ['总览与属性', '项目进度', '文件治理', '接入与同步', '成员与设置']) await projectNav.getByRole('button', { name: label, exact: true }).waitFor();
  await page.getByRole('button', { name: '编辑属性', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: '编辑项目属性 / 经营信息', exact: true });
  await dialog.getByRole('spinbutton', { name: '项目进度（%）', exact: true }).fill('45');
  await dialog.getByRole('button', { name: '保存项目属性', exact: true }).click();
  await dialog.waitFor({ state: 'hidden' });
  await page.screenshot({ path: path.join(evidence, 'project-governance-overview-desktop.png'), fullPage: true, animations: 'disabled' });
  await projectNav.getByRole('button', { name: '文件治理', exact: true }).click();
  await page.getByRole('heading', { name: '文件治理', exact: true }).waitFor();
  assert.equal(await page.locator('.file-browser').count(), 0, 'DataHub governance no longer mounts the daily file browser');
  await projectNav.getByRole('button', { name: '接入与同步', exact: true }).click();
  await page.getByRole('heading', { name: '运行记录', exact: true }).waitFor();
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: path.join(evidence, 'project-sync-mobile.png'), fullPage: true, animations: 'disabled' });
  assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), 'project workspace fits 390px');
  checks.push('five project tabs, governance without duplicate file browser, managed history, and profile CAS preserves untouched client');
  administrator = false;
  await page.goto(base + '/data-steward/catalog', { waitUntil: 'domcontentloaded' });
  await page.getByRole('heading', { name: '项目管理', exact: true }).waitFor();
  assert.equal(await page.getByRole('button', { name: '新增项目', exact: true }).count(), 0);
  checks.push('ordinary project member has no project creation control');
  assert.deepEqual(pageErrors, []);
  fs.writeFileSync(path.join(evidence, 'ui-result.json'), JSON.stringify({ status: 'PASS', checks, pageErrors,
    mockedApi: true, realBackend: false, realNas: false, realMinio: false, formalWrites: 0, calls }, null, 2));
  console.log(`PASS ${checks.length} UI-only contract-fixture checks; no real backend or storage acceptance`);
} catch (error) {
  fs.writeFileSync(path.join(evidence, 'ui-failure.json'), JSON.stringify({ message: String(error), checks, pageErrors, calls, mockedApi: true }, null, 2));
  throw error;
} finally { await browser.close(); }

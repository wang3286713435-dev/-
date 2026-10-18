import assert from 'node:assert/strict';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright');

const appUrl = process.env.APP_URL ?? 'http://127.0.0.1:5173';
const username = process.env.ADMIN_USER ?? 'admin';
const password = process.env.ADMIN_PASSWORD ?? '123456';
const result = {};

const browser = await chromium.launch({ channel: 'chrome', headless: true });
const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });

try {
  await page.goto(`${appUrl}/login`, { waitUntil: 'domcontentloaded', timeout: 30_000 });
  await page.getByPlaceholder('请输入手机号或用户名').fill(username);
  await page.getByPlaceholder('请输入密码').fill(password);
  const loginStarted = Date.now();
  await page.getByRole('button', { name: '登录', exact: true }).click();
  await page.waitForURL(/data-steward\/catalog/, { timeout: 30_000 });
  result.loginToRouteMs = Date.now() - loginStarted;
  await page.locator('.app-layout').waitFor({ state: 'visible', timeout: 10_000 });
  result.shellVisibleMs = Date.now() - loginStarted;
  await page.getByRole('heading', { name: '项目管理', exact: true }).first().waitFor({ timeout: 30_000 });
  result.catalogReadyMs = Date.now() - loginStarted;

  const qualityStarted = Date.now();
  await page.goto(`${appUrl}/data-steward/quality`, { waitUntil: 'domcontentloaded', timeout: 30_000 });
  await page.locator('.quality-worklist').waitFor({ state: 'visible', timeout: 10_000 });
  result.qualityShellMs = Date.now() - qualityStarted;
  await page.locator('.quality-worklist__metrics').waitFor({ state: 'visible', timeout: 30_000 });
  result.qualityDataMs = Date.now() - qualityStarted;
  const qualityText = await page.locator('.quality-worklist').innerText();
  assert.ok(!qualityText.includes('真实NAS') && !qualityText.includes('真实 NAS'));
  const qualityMetrics = await page.locator('.quality-worklist__metrics article strong').allTextContents();
  result.qualityMetrics = qualityMetrics;
  assert.ok(
    qualityMetrics.some((value) => Number(value.replaceAll(',', '')) > 0),
    '数据质量仍被展示为全部为零'
  );

  const storageStarted = Date.now();
  await page.goto(`${appUrl}/data-steward/file-service`, { waitUntil: 'domcontentloaded', timeout: 30_000 });
  await page.locator('.object-console').waitFor({ state: 'visible', timeout: 10_000 });
  result.storageShellMs = Date.now() - storageStarted;
  await page.locator('.object-console__status-band').waitFor({ state: 'visible', timeout: 30_000 });
  result.storageDataMs = Date.now() - storageStarted;
  const storageText = await page.locator('.object-console').innerText();
  assert.ok(!storageText.includes('Wave 1') && !storageText.includes('真实 NAS'));
  result.storageRate = await page.locator('.object-console__progress strong').innerText();
  result.projectRows = await page.locator('.object-console__projects .el-table__row').count();
  assert.ok(result.projectRows > 0, '对象存储项目表无数据');

  await page.locator('.sidebar-menu .el-menu-item').filter({ hasText: '数据质量' }).first().click();
  await page.waitForURL(/data-steward\/quality/);
  await page.locator('.quality-worklist').waitFor({ state: 'visible', timeout: 10_000 });
  const storageReturnStarted = Date.now();
  await page.locator('.sidebar-menu .el-menu-item').filter({ hasText: '对象存储' }).first().click();
  await page.waitForURL(/data-steward\/file-service/);
  await page.locator('.object-console__status-band').waitFor({ state: 'visible', timeout: 3_000 });
  result.storageReturnMs = Date.now() - storageReturnStarted;
  assert.ok(result.storageReturnMs < 1_000, `对象存储返回快照耗时 ${result.storageReturnMs}ms`);

  result.desktopOverflow = await page.evaluate(
    () => document.documentElement.scrollWidth - document.documentElement.clientWidth
  );
  assert.ok(result.desktopOverflow <= 1, `桌面横向溢出 ${result.desktopOverflow}px`);

  await page.setViewportSize({ width: 390, height: 844 });
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.locator('.object-console__status-band').waitFor({ state: 'visible', timeout: 30_000 });
  result.mobileOverflow = await page.evaluate(
    () => document.documentElement.scrollWidth - document.documentElement.clientWidth
  );
  assert.ok(result.mobileOverflow <= 1, `手机横向溢出 ${result.mobileOverflow}px`);

  await page.goto(`${appUrl}/data-steward/storage-diagnostics`, {
    waitUntil: 'domcontentloaded',
    timeout: 30_000
  });
  await page.getByText('后台对象化控制台', { exact: true }).first().waitFor({ timeout: 30_000 });
  result.adminDiagnostics = true;

  process.stdout.write(`${JSON.stringify(result, null, 2)}\n`);
} finally {
  await browser.close();
}

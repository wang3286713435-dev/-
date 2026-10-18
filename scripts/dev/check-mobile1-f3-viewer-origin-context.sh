#!/usr/bin/env bash
set -euo pipefail

APP_URL="${APP_URL:-http://127.0.0.1:5173}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
PLAYWRIGHT_NODE_MODULES="${PLAYWRIGHT_NODE_MODULES:-${HOME}/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules}"

if ! NODE_PATH="${PLAYWRIGHT_NODE_MODULES}" node -e "require.resolve('playwright')" >/dev/null 2>&1; then
  printf '[FAIL] 未找到 Playwright，无法验证 Viewer 来源上下文。\n' >&2
  exit 1
fi

APP_URL="${APP_URL}" ADMIN_USER="${ADMIN_USER}" ADMIN_PASSWORD="${ADMIN_PASSWORD}" \
NODE_PATH="${PLAYWRIGHT_NODE_MODULES}" node <<'NODE'
const assert = require('node:assert/strict');
const { chromium } = require('playwright');

const appUrl = process.env.APP_URL;

async function breadcrumbLabels(page) {
  return page.locator('.app-layout__breadcrumbs button, .app-layout__breadcrumbs strong')
    .allTextContents()
    .then((items) => items.map((item) => item.trim()).filter(Boolean));
}

async function openGlobalReadyModel(page) {
  await page.goto(`${appUrl}/bim-collaboration`);
  const firstModel = page.locator('.global-ready-model').first();
  await firstModel.waitFor({ state: 'visible', timeout: 20_000 });
  await firstModel.click();
  await page.waitForURL(/visualization\/glandar-viewer/);
  await page.locator('.glandar-preview-page__head').waitFor({ state: 'visible', timeout: 10_000 });
  return new URL(page.url());
}

(async () => {
  const browser = await chromium.launch({ channel: 'chrome', headless: true });
  const page = await browser.newPage({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
  try {
    await page.goto(`${appUrl}/login`);
    await page.getByPlaceholder('请输入手机号或用户名').fill(process.env.ADMIN_USER);
    await page.getByPlaceholder('请输入密码').fill(process.env.ADMIN_PASSWORD);
    await page.getByRole('button', { name: '登录', exact: true }).click();
    await page.waitForURL(/data-steward|bim-collaboration/);

    const globalViewerUrl = await openGlobalReadyModel(page);
    assert.equal(globalViewerUrl.searchParams.get('origin'), 'ready-model-catalog', '全局模型列表未携带来源标记');
    assert.deepEqual((await breadcrumbLabels(page)).slice(-3), [
      'BIM 协同',
      '已轻量化模型',
      globalViewerUrl.searchParams.get('fileName')
    ], '全局模型 Viewer 面包屑与来源不一致');

    await page.locator('.glandar-preview-page__back').click();
    await page.waitForURL((url) => url.pathname === '/bim-collaboration' && !url.searchParams.has('projectId'));

    const projectViewerUrl = new URL(globalViewerUrl);
    projectViewerUrl.searchParams.delete('origin');
    await page.goto(projectViewerUrl.toString());
    await page.locator('.glandar-preview-page__head').waitFor({ state: 'visible', timeout: 10_000 });
    const projectLabels = await breadcrumbLabels(page);
    assert.equal(projectLabels.at(-2), 'BIM 协同', '项目 Viewer 面包屑丢失 BIM 协同上下文');
    assert.equal(projectLabels.at(-1), projectViewerUrl.searchParams.get('fileName'), '项目 Viewer 面包屑丢失模型名');
    await page.locator('.glandar-preview-page__back').click();
    await page.waitForURL((url) => url.pathname === '/bim-collaboration'
      && url.searchParams.get('projectId') === projectViewerUrl.searchParams.get('projectId'));

    await page.setViewportSize({ width: 1440, height: 900 });
    await page.goto(globalViewerUrl.toString());
    await page.locator('.glandar-preview-page__head').waitFor({ state: 'visible', timeout: 10_000 });
    await page.locator('.app-layout__breadcrumb-back').click();
    await page.waitForURL((url) => url.pathname === '/bim-collaboration' && !url.searchParams.has('projectId'));

    console.log('[PASS] 全局轻量化模型返回全局列表。');
    console.log('[PASS] 项目 BIM 模型返回当前项目 BIM 协同。');
    console.log('[PASS] Viewer 面包屑与返回动作使用同一来源上下文。');
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(`[FAIL] ${error.stack || error.message}`);
  process.exit(1);
});
NODE

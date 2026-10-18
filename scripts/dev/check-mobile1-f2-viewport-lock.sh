#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
APP_URL="${APP_URL:-http://127.0.0.1:5173}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
PLAYWRIGHT_NODE_MODULES="${PLAYWRIGHT_NODE_MODULES:-${HOME}/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules}"

if ! NODE_PATH="${PLAYWRIGHT_NODE_MODULES}" node -e "require.resolve('playwright')" >/dev/null 2>&1; then
  printf '[FAIL] 未找到 Playwright，无法验证移动视口锁定。\n' >&2
  exit 1
fi

APP_URL="${APP_URL}" ADMIN_USER="${ADMIN_USER}" ADMIN_PASSWORD="${ADMIN_PASSWORD}" \
NODE_PATH="${PLAYWRIGHT_NODE_MODULES}" node <<'NODE'
const assert = require('node:assert/strict');
const { chromium } = require('playwright');

const appUrl = process.env.APP_URL;

async function assertViewportLocked(page, label) {
  const state = await page.evaluate(() => {
    window.scrollTo(80, 0);
    const app = document.querySelector('#app');
    const layout = document.querySelector('.app-layout');
    const layoutRect = layout?.getBoundingClientRect();
    let appScrollTop = 0;
    if (app && app.scrollHeight > app.clientHeight + 1) {
      app.scrollTop = 80;
      appScrollTop = app.scrollTop;
      app.scrollTop = 0;
    }
    return {
      viewportWidth: innerWidth,
      viewportHeight: innerHeight,
      documentWidth: document.documentElement.scrollWidth,
      bodyWidth: document.body.scrollWidth,
      scrollX,
      htmlOverflowX: getComputedStyle(document.documentElement).overflowX,
      bodyOverflowX: getComputedStyle(document.body).overflowX,
      bodyOverflowY: getComputedStyle(document.body).overflowY,
      bodyPosition: getComputedStyle(document.body).position,
      appOverflowX: app ? getComputedStyle(app).overflowX : '',
      appOverflowY: app ? getComputedStyle(app).overflowY : '',
      appTouchAction: app ? getComputedStyle(app).touchAction : '',
      appClientHeight: app?.clientHeight ?? 0,
      appScrollHeight: app?.scrollHeight ?? 0,
      appScrollTop,
      layoutLeft: layoutRect?.left ?? 0,
      layoutRight: layoutRect?.right ?? innerWidth
    };
  });
  const evidence = `${label}: ${JSON.stringify(state)}`;
  assert.ok(['hidden', 'clip'].includes(state.htmlOverflowX), `html 未锁定横向滚动 ${evidence}`);
  assert.ok(['hidden', 'clip'].includes(state.bodyOverflowX), `body 未锁定横向滚动 ${evidence}`);
  assert.ok(['hidden', 'clip'].includes(state.appOverflowX), `#app 未锁定横向滚动 ${evidence}`);
  assert.equal(state.bodyPosition, 'fixed', `iOS 页面滚动根节点仍是 body ${evidence}`);
  assert.ok(['hidden', 'clip'].includes(state.bodyOverflowY), `body 仍可滚动 ${evidence}`);
  assert.ok(['auto', 'scroll'].includes(state.appOverflowY), `#app 未成为纵向滚动容器 ${evidence}`);
  assert.equal(state.appTouchAction, 'pan-y', `#app 未限制为纵向触控 ${evidence}`);
  assert.equal(state.appClientHeight, state.viewportHeight, `#app 未锁定动态视口高度 ${evidence}`);
  if (state.appScrollHeight > state.appClientHeight + 1) {
    assert.ok(state.appScrollTop > 0, `#app 无法正常纵向滚动 ${evidence}`);
  }
  assert.equal(state.scrollX, 0, `页面仍可横向移动 ${evidence}`);
  assert.ok(state.documentWidth <= state.viewportWidth, `document 撑出视口 ${evidence}`);
  assert.ok(state.bodyWidth <= state.viewportWidth, `body 撑出视口 ${evidence}`);
  assert.ok(state.layoutLeft >= -0.5 && state.layoutRight <= state.viewportWidth + 0.5,
    `AppLayout 未锁在视口内 ${evidence}`);
}

async function assertCoreContentFits(page, label, selectors) {
  const state = await page.evaluate((targetSelectors) => {
    const viewportWidth = innerWidth;
    return targetSelectors.map((selector) => {
      const root = document.querySelector(selector);
      if (!root) return { selector, missing: true, offenders: [] };
      const rootRect = root.getBoundingClientRect();
      const offenders = Array.from(root.querySelectorAll('*'))
        .filter((element) => {
          const style = getComputedStyle(element);
          const rect = element.getBoundingClientRect();
          return style.display !== 'none'
            && style.visibility !== 'hidden'
            && Number(style.opacity) !== 0
            && rect.width > 1
            && rect.height > 1
            && rect.bottom >= 0
            && rect.top <= innerHeight
            && (rect.left < -0.5 || rect.right > viewportWidth + 0.5);
        })
        .slice(0, 8)
        .map((element) => {
          const rect = element.getBoundingClientRect();
          return {
            tag: element.tagName.toLowerCase(),
            className: String(element.className || '').slice(0, 80),
            text: String(element.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 50),
            left: Number(rect.left.toFixed(1)),
            right: Number(rect.right.toFixed(1))
          };
        });
      return {
        selector,
        viewportWidth,
        missing: false,
        rootLeft: Number(rootRect.left.toFixed(1)),
        rootRight: Number(rootRect.right.toFixed(1)),
        clientWidth: root.clientWidth,
        scrollWidth: root.scrollWidth,
        offenders
      };
    });
  }, selectors);

  for (const item of state) {
    assert.equal(item.missing, false, `${label} 缺少核心区域 ${item.selector}`);
    assert.ok(item.rootLeft >= -0.5 && item.rootRight <= item.viewportWidth + 0.5,
      `${label} 核心区域被裁切 ${JSON.stringify(item)}`);
    assert.equal(item.offenders.length, 0,
      `${label} 仍有右侧信息超出屏幕 ${JSON.stringify(item)}`);
  }
}

(async () => {
  const browser = await chromium.launch({ channel: 'chrome', headless: true });
  const page = await browser.newPage({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
  try {
    await page.goto(`${appUrl}/login`);
    await page.getByPlaceholder('请输入手机号或用户名').fill(process.env.ADMIN_USER);
    await page.getByPlaceholder('请输入密码').fill(process.env.ADMIN_PASSWORD);
    await page.getByRole('button', { name: '登录', exact: true }).click();
    await page.waitForURL(/data-steward/);

    const pages = [
      ['/data-steward/catalog', '项目管理'],
      ['/data-steward/assets/503?tab=dashboard', '项目启动台'],
      ['/data-steward/assets/503?tab=files', '文件管理']
    ];
    for (const width of [375, 390, 430]) {
      await page.setViewportSize({ width, height: 844 });
      for (const [path, label] of pages) {
        await page.goto(`${appUrl}${path}`);
        if (label === '项目启动台' || label === '文件管理') {
          await page.waitForSelector('.project-workbench-identity', { timeout: 20_000 });
        }
        if (label === '文件管理') {
          await page.waitForSelector('.file-browser__entry-surface', { timeout: 20_000 });
        }
        await page.waitForTimeout(250);
        await assertViewportLocked(page, `${width}px ${label}`);
        if (label === '项目启动台') {
          await assertCoreContentFits(page, `${width}px ${label}`, [
            '.project-workbench-identity',
            '.project-primary-tabs'
          ]);
        }
        if (label === '文件管理') {
          await assertCoreContentFits(page, `${width}px ${label}`, [
            '.project-workbench-identity',
            '.project-primary-tabs',
            '.file-browser__actionbar',
            '.file-browser__entry-surface'
          ]);
        }
      }
    }

    await page.setViewportSize({ width: 390, height: 844 });
    await page.goto(`${appUrl}/visualization/glandar-viewer?projectId=503&jobId=32&fileName=mobile-f2&modelFileId=3813`);
    await page.waitForSelector('[data-testid="glandar-viewer"][data-viewer-ready="true"]', { timeout: 30_000 });
    await assertViewportLocked(page, '390px Viewer');
    assert.equal(await page.locator('.glandar-viewer__canvas').evaluate((element) => getComputedStyle(element).touchAction),
      'none', '锁定页面后 Viewer 画布触控接管丢失');

    console.log('[PASS] 375/390/430 项目页面均锁定在设备宽度内。');
    console.log('[PASS] Viewer 页面无法横向拖动，画布触控接管仍保留。');
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(`[FAIL] ${error.stack || error.message}`);
  process.exit(1);
});
NODE

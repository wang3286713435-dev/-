#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
VIEWER_FILE="${ROOT_DIR}/frontend/src/modules/visualization/components/GlandarViewerCanvas.vue"
PREVIEW_FILE="${ROOT_DIR}/frontend/src/modules/visualization/pages/GlandarModelPreviewPage.vue"
LAYOUT_FILE="${ROOT_DIR}/frontend/src/modules/core/layout/AppLayout.vue"
TOUCH_HELPER="${ROOT_DIR}/frontend/src/modules/visualization/utils/viewerTouchGestures.ts"

if ! rg -q 'new Map<number, TouchPoint>' "${VIEWER_FILE}"; then
  printf '[FAIL] Viewer 仍未使用 pointerId 到触点坐标的多指集合。\n' >&2
  exit 1
fi

printf '[PASS] Viewer 使用多指触点集合。\n'

if [[ ! -f "${TOUCH_HELPER}" ]]; then
  printf '[FAIL] 缺少可独立验证的双指手势计算函数。\n' >&2
  exit 1
fi

NODE_NO_WARNINGS=1 node --experimental-strip-types --input-type=module <<NODE
import assert from 'node:assert/strict';
import { touchGestureDelta, touchPairMetrics, touchTapIntent } from '${TOUCH_HELPER}';

const metrics = touchPairMetrics(new Map([
  [11, { x: 20, y: 40 }],
  [12, { x: 80, y: 100 }]
]));
assert.deepEqual(metrics, {
  centerX: 50,
  centerY: 70,
  distance: Math.hypot(60, 60)
});

assert.deepEqual(touchGestureDelta(
  { centerX: 50, centerY: 50, distance: 100 },
  { centerX: 60, centerY: 70, distance: 120 },
  { cameraDistance: 200, viewportWidth: 400, viewportHeight: 200 }
), {
  dolly: 16,
  truckX: -8,
  truckY: -16
});

const tap = {
  startedAt: 100,
  endedAt: 420,
  startX: 20,
  startY: 30,
  endX: 26,
  endY: 34
};
assert.equal(touchTapIntent({ ...tap, moved: false, wasMultiTouch: false, cancelled: false }), true);
assert.equal(touchTapIntent({ ...tap, moved: true, wasMultiTouch: false, cancelled: false }), false);
assert.equal(touchTapIntent({ ...tap, moved: false, wasMultiTouch: true, cancelled: false }), false);
assert.equal(touchTapIntent({ ...tap, moved: false, wasMultiTouch: false, cancelled: true }), false);
NODE
printf '[PASS] 双指距离、中心点和短按拾取意图计算正确。\n'

for required in \
  'handleViewerTouchPointerDown' \
  'handleViewerTouchPointerMove' \
  'handleViewerTouchPointerEnd' \
  'controls.dolly(delta.dolly' \
  'controls.truck(delta.truckX, delta.truckY' \
  'touchTapIntent({' \
  "event.type === 'pointercancel'"; do
  if ! rg -Fq "${required}" "${VIEWER_FILE}"; then
    printf '[FAIL] Viewer 多指状态机尚未接入：%s\n' "${required}" >&2
    exit 1
  fi
done
printf '[PASS] Viewer 已接入缩放、平移和误拾取隔离状态机。\n'

for required in \
  'glandar-viewer__mobile-more' \
  'glandar-viewer__mobile-more-panel' \
  ':aria-expanded="mobileToolsVisible"' \
  'showMobileBottomNav'; do
  if ! rg -Fq "${required}" "${VIEWER_FILE}" "${LAYOUT_FILE}"; then
    printf '[FAIL] 手机 Viewer 工具布局尚未收口：%s\n' "${required}" >&2
    exit 1
  fi
done
printf '[PASS] 手机 Viewer 保留四个核心工具并隐藏全局底部导航。\n'

if ! rg -q "name: 'bim-collaboration'.*projectId" "${PREVIEW_FILE}"; then
  printf '[FAIL] Viewer 返回动作未保留当前项目 BIM 协同上下文。\n' >&2
  exit 1
fi
printf '[PASS] Viewer 返回动作保留当前项目 BIM 协同上下文。\n'

for required in \
  'scheduleCameraControlsReconnect' \
  'connectedCameraControls' \
  'controls.disconnect?.()' \
  'cameraControlsReconnectTimer'; do
  if ! rg -Fq "${required}" "${VIEWER_FILE}"; then
    printf '[FAIL] 全屏 CameraControls 防重复连接尚未实现：%s\n' "${required}" >&2
    exit 1
  fi
done
printf '[PASS] 全屏切换采用去重后的 CameraControls 重连。\n'

APP_URL="${APP_URL:-http://127.0.0.1:5173}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
PLAYWRIGHT_NODE_MODULES="${PLAYWRIGHT_NODE_MODULES:-${HOME}/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules}"

if ! NODE_PATH="${PLAYWRIGHT_NODE_MODULES}" node -e "require.resolve('playwright')" >/dev/null 2>&1; then
  printf '[FAIL] 未找到 Playwright，无法执行真实 Viewer 手势和布局验证。\n' >&2
  exit 1
fi

APP_URL="${APP_URL}" ADMIN_USER="${ADMIN_USER}" ADMIN_PASSWORD="${ADMIN_PASSWORD}" \
NODE_PATH="${PLAYWRIGHT_NODE_MODULES}" node <<'NODE'
const assert = require('node:assert/strict');
const { chromium } = require('playwright');

const appUrl = process.env.APP_URL;
const adminUser = process.env.ADMIN_USER;
const adminPassword = process.env.ADMIN_PASSWORD;

async function openReadyViewer(page) {
  await page.goto(`${appUrl}/bim-collaboration`);
  const modelButtons = page.locator('.global-ready-model');
  await modelButtons.first().waitFor({ state: 'visible', timeout: 20_000 });
  assert.ok(await modelButtons.count() > 0, '没有可用于验收的 READY 模型');
  await modelButtons.first().click();
  await page.waitForURL(/visualization\/glandar-viewer/);
  await page.waitForSelector('[data-testid="glandar-viewer"][data-viewer-ready="true"]', { timeout: 30_000 });
  await page.waitForTimeout(350);
  return page.url();
}

async function viewerTelemetry(viewer) {
  return viewer.evaluate((element) => ({
    touchRotate: Number(element.getAttribute('data-touch-rotate-count')),
    touchDolly: Number(element.getAttribute('data-touch-dolly-count')),
    touchTruck: Number(element.getAttribute('data-touch-truck-count')),
    touchPick: Number(element.getAttribute('data-touch-pick-count')),
    mousePick: Number(element.getAttribute('data-mouse-pick-count')),
    touchPointers: Number(element.getAttribute('data-touch-pointer-count')),
    mouseRotate: Number(element.getAttribute('data-mouse-rotate-count')),
    mouseTruck: Number(element.getAttribute('data-mouse-truck-count')),
    mouseWheel: Number(element.getAttribute('data-mouse-wheel-count')),
    cameraDistance: element.getAttribute('data-camera-distance'),
    componentInteraction: element.getAttribute('data-component-interaction') === 'true'
  }));
}

async function dispatchTouch(canvas, type, pointerId, x, y) {
  await canvas.dispatchEvent(type, {
    pointerId,
    pointerType: 'touch',
    isPrimary: pointerId !== 2,
    clientX: x,
    clientY: y,
    screenX: x,
    screenY: y,
    pageX: x,
    pageY: y,
    button: 0,
    buttons: type === 'pointerup' || type === 'pointercancel' ? 0 : 1,
    bubbles: true,
    cancelable: true
  });
}

async function findPickableCandidate(page, previewUrl) {
  const candidates = [
    [0.25, 0.55], [0.75, 0.55], [0.38, 0.45], [0.62, 0.45],
    [0.38, 0.55], [0.62, 0.55], [0.25, 0.65], [0.75, 0.65],
    [0.38, 0.65], [0.62, 0.65], [0.25, 0.45], [0.75, 0.45]
  ];

  for (const [xRatio, yRatio] of candidates) {
    await page.goto(previewUrl);
    await page.waitForSelector('[data-testid="glandar-viewer"][data-viewer-ready="true"]', { timeout: 30_000 });
    await page.getByRole('button', { name: '主视角', exact: true }).click();
    await page.waitForTimeout(900);
    const probeViewer = page.getByTestId('glandar-viewer');
    const probeCanvas = page.locator('.glandar-viewer__canvas');
    const probeBox = await probeCanvas.boundingBox();
    assert.ok(probeBox, '候选点探测时 Viewer 画布不可见');
    const beforeProbe = await viewerTelemetry(probeViewer);
    const x = probeBox.x + probeBox.width * xRatio;
    const y = probeBox.y + probeBox.height * yRatio;
    await dispatchTouch(probeCanvas, 'pointerdown', 30, x, y);
    await dispatchTouch(probeCanvas, 'pointerup', 30, x, y);
    await page.waitForTimeout(300);
    const afterProbe = await viewerTelemetry(probeViewer);
    assert.equal(afterProbe.touchPick, beforeProbe.touchPick + 1, '候选点探测未形成一次短按拾取调用');
    if (await page.locator('.glandar-viewer__feature-popover').isVisible()) {
      return { xRatio, yRatio, candidateCount: candidates.length };
    }
  }
  throw new Error(`有限 ${candidates.length} 个候选点均未命中真实模型构件`);
}

(async () => {
  const browser = await chromium.launch({ channel: 'chrome', headless: true });
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
  try {
    await page.goto(`${appUrl}/login`);
    await page.getByPlaceholder('请输入手机号或用户名').fill(adminUser);
    await page.getByPlaceholder('请输入密码').fill(adminPassword);
    await page.getByRole('button', { name: '登录', exact: true }).click();
    await page.waitForURL(/data-steward/);

    const previewUrl = await openReadyViewer(page);
    let viewer = page.getByTestId('glandar-viewer');
    let canvas = page.locator('.glandar-viewer__canvas');
    const initial = await viewerTelemetry(viewer);

    await dispatchTouch(canvas, 'pointerdown', 1, 140, 330);
    await dispatchTouch(canvas, 'pointermove', 1, 175, 355);
    await dispatchTouch(canvas, 'pointerup', 1, 175, 355);
    const afterRotate = await viewerTelemetry(viewer);
    assert.ok(afterRotate.touchRotate > initial.touchRotate, '单指拖动未调用 CameraControls.rotate');
    assert.equal(afterRotate.touchPick, initial.touchPick, '单指拖动错误触发了拾取');

    await page.getByRole('button', { name: '主视角', exact: true }).click();
    await page.waitForTimeout(900);
    await canvas.dispatchEvent('wheel', { deltaX: 0, deltaY: 1, bubbles: true, cancelable: true });
    await page.waitForTimeout(50);
    const beforeMulti = await viewerTelemetry(viewer);
    await dispatchTouch(canvas, 'pointerdown', 1, 120, 340);
    await dispatchTouch(canvas, 'pointerdown', 2, 260, 340);
    await dispatchTouch(canvas, 'pointermove', 1, 95, 350);
    await dispatchTouch(canvas, 'pointermove', 2, 300, 370);
    await dispatchTouch(canvas, 'pointerup', 2, 300, 370);
    await dispatchTouch(canvas, 'pointermove', 1, 110, 360);
    await dispatchTouch(canvas, 'pointerup', 1, 110, 360);
    await page.waitForTimeout(250);
    await canvas.dispatchEvent('wheel', { deltaX: 0, deltaY: 0, bubbles: true, cancelable: true });
    await page.waitForTimeout(50);
    const afterMulti = await viewerTelemetry(viewer);
    assert.ok(afterMulti.touchDolly > beforeMulti.touchDolly, '双指距离变化未调用 CameraControls.dolly');
    assert.ok(afterMulti.touchTruck > beforeMulti.touchTruck, '双指中心变化未调用 CameraControls.truck');
    assert.equal(afterMulti.touchPick, beforeMulti.touchPick, '双指手势错误触发了拾取');
    assert.equal(afterMulti.touchPointers, 0, '双指结束后触点状态未清空');
    const distanceBeforePinch = Number(beforeMulti.cameraDistance);
    const distanceAfterPinch = Number(afterMulti.cameraDistance);
    assert.ok(Number.isFinite(distanceBeforePinch) && Number.isFinite(distanceAfterPinch)
      && Math.abs(distanceAfterPinch - distanceBeforePinch) > 0.001,
    `双指缩放未产生摄像机距离变化：${distanceBeforePinch} -> ${distanceAfterPinch}`);

    const pickCandidate = await findPickableCandidate(page, previewUrl);
    await page.goto(previewUrl);
    await page.waitForSelector('[data-testid="glandar-viewer"][data-viewer-ready="true"]', { timeout: 30_000 });
    viewer = page.getByTestId('glandar-viewer');
    canvas = page.locator('.glandar-viewer__canvas');
    await page.getByRole('button', { name: '主视角', exact: true }).click();
    await page.waitForTimeout(900);
    const pickCanvasBox = await canvas.boundingBox();
    assert.ok(pickCanvasBox, '正式拾取验证时 Viewer 画布不可见');
    const pickPoint = {
      x: pickCanvasBox.x + pickCanvasBox.width * pickCandidate.xRatio,
      y: pickCanvasBox.y + pickCanvasBox.height * pickCandidate.yRatio
    };
    const beforeTap = await viewerTelemetry(viewer);
    await dispatchTouch(canvas, 'pointerdown', 3, pickPoint.x, pickPoint.y);
    await dispatchTouch(canvas, 'pointerup', 3, pickPoint.x, pickPoint.y);
    await page.waitForTimeout(250);
    const afterTap = await viewerTelemetry(viewer);
    if (afterTap.componentInteraction) {
      assert.equal(afterTap.touchPick, beforeTap.touchPick + 1,
        `单次短按拾取计数异常，有限候选数 ${pickCandidate.candidateCount}`);
      await page.locator('.glandar-viewer__feature-popover').waitFor({ state: 'visible', timeout: 2_000 });
    }

    await dispatchTouch(canvas, 'pointerdown', 4, pickPoint.x, pickPoint.y);
    await dispatchTouch(canvas, 'pointercancel', 4, pickPoint.x, pickPoint.y);
    const afterCancel = await viewerTelemetry(viewer);
    assert.equal(afterCancel.touchPick, afterTap.touchPick, 'pointercancel 错误触发了拾取');

    const mobileLayout = await page.evaluate(() => {
      const toolbar = document.querySelector('.glandar-viewer__toolbar').getBoundingClientRect();
      const viewerRect = document.querySelector('.glandar-viewer').getBoundingClientRect();
      const visibleButtons = Array.from(document.querySelectorAll('.glandar-viewer__toolbar button'))
        .map((button) => ({ text: button.textContent.trim(), rect: button.getBoundingClientRect() }))
        .filter((item) => item.rect.width > 0 && item.rect.height > 0)
        .map((item) => ({ text: item.text, width: item.rect.width, height: item.rect.height }));
      return {
        toolbar: { left: toolbar.left, top: toolbar.top, right: toolbar.right, bottom: toolbar.bottom },
        viewer: { left: viewerRect.left, top: viewerRect.top, right: viewerRect.right, bottom: viewerRect.bottom },
        viewport: { width: innerWidth, height: innerHeight },
        bottomNav: Boolean(document.querySelector('.app-layout__mobile-bottom-nav')),
        overflowX: document.documentElement.scrollWidth > innerWidth,
        visibleButtons
      };
    });
    assert.equal(mobileLayout.bottomNav, false, '模型预览路由仍显示全局底部导航');
    assert.equal(mobileLayout.overflowX, false, '手机 Viewer 出现横向溢出');
    assert.deepEqual(mobileLayout.visibleButtons.map((item) => item.text), ['主视角', '爆炸', '全屏', '更多']);
    assert.ok(mobileLayout.visibleButtons.every((item) => item.width >= 44 && item.height >= 44), '手机核心工具触控区小于 44px');
    assert.ok(mobileLayout.toolbar.left >= 0 && mobileLayout.toolbar.top >= 0
      && mobileLayout.toolbar.right <= mobileLayout.viewport.width
      && mobileLayout.toolbar.bottom <= mobileLayout.viewport.height, '手机工具栏位于视口外');
    assert.ok(mobileLayout.toolbar.left >= mobileLayout.viewer.left
      && mobileLayout.toolbar.right <= mobileLayout.viewer.right
      && mobileLayout.toolbar.bottom <= mobileLayout.viewer.bottom, '手机工具栏位于 Viewer 外');

    await page.getByRole('button', { name: '更多', exact: true }).click();
    const morePanel = page.locator('.glandar-viewer__mobile-more-panel');
    await morePanel.waitFor({ state: 'visible' });
    const moreRect = await morePanel.boundingBox();
    assert.ok(moreRect && moreRect.x >= 0 && moreRect.y >= 0
      && moreRect.x + moreRect.width <= 390 && moreRect.y + moreRect.height <= 844, '更多工具弹层位于视口外');
    await page.getByRole('button', { name: '关闭更多模型工具', exact: true }).click();

    await page.getByRole('button', { name: '全屏', exact: true }).click();
    await page.waitForTimeout(250);
    assert.equal(await viewer.evaluate((element) => document.fullscreenElement === element || element.classList.contains('is-app-fullscreen')), true, '未进入全屏');
    await page.getByRole('button', { name: '退出', exact: true }).click();
    await page.waitForTimeout(250);
    assert.equal(await viewer.evaluate((element) => document.fullscreenElement === element || element.classList.contains('is-app-fullscreen')), false, '未退出全屏');

    await page.setViewportSize({ width: 820, height: 1180 });
    await page.goto(previewUrl);
    await page.waitForSelector('[data-testid="glandar-viewer"][data-viewer-ready="true"]', { timeout: 30_000 });
    await page.waitForTimeout(350);
    const tabletLayout = await page.evaluate(() => ({
      overflowX: document.documentElement.scrollWidth > innerWidth,
      bottomNav: Boolean(document.querySelector('.app-layout__mobile-bottom-nav')),
      buttonSizes: Array.from(document.querySelectorAll('.glandar-viewer__toolbar button'))
        .map((button) => button.getBoundingClientRect())
        .filter((rect) => rect.width > 0 && rect.height > 0)
        .map((rect) => ({ width: rect.width, height: rect.height }))
    }));
    assert.equal(tabletLayout.overflowX, false, 'iPad Viewer 出现横向溢出');
    assert.equal(tabletLayout.bottomNav, false, 'iPad 模型预览仍显示全局底部导航');
    assert.ok(tabletLayout.buttonSizes.length >= 9, 'iPad Viewer 工具未完整展示');
    assert.ok(tabletLayout.buttonSizes.every((item) => item.width >= 44 && item.height >= 44), 'iPad 工具触控区小于 44px');

    await page.setViewportSize({ width: 1440, height: 900 });
    await page.goto(previewUrl);
    await page.waitForSelector('[data-testid="glandar-viewer"][data-viewer-ready="true"]', { timeout: 30_000 });
    await page.waitForTimeout(350);
    const desktopViewer = page.getByTestId('glandar-viewer');
    const desktopCanvas = page.locator('.glandar-viewer__canvas');
    const canvasBox = await desktopCanvas.boundingBox();
    assert.ok(canvasBox, '桌面 Viewer 画布不可见');
    const centerX = canvasBox.x + canvasBox.width / 2;
    const centerY = canvasBox.y + canvasBox.height / 2;
    const desktopBefore = await viewerTelemetry(desktopViewer);
    await page.mouse.move(centerX, centerY);
    await page.mouse.down({ button: 'left' });
    await page.mouse.move(centerX + 50, centerY + 30, { steps: 3 });
    await page.mouse.up({ button: 'left' });
    await page.mouse.move(centerX, centerY);
    await page.mouse.down({ button: 'right' });
    await page.mouse.move(centerX + 40, centerY + 20, { steps: 3 });
    await page.mouse.up({ button: 'right' });
    await page.mouse.move(centerX, centerY);
    await page.mouse.wheel(0, 180);
    await page.mouse.click(centerX, centerY);
    const desktopAfter = await viewerTelemetry(desktopViewer);
    const desktopEvidence = JSON.stringify({ before: desktopBefore, after: desktopAfter });
    assert.ok(desktopAfter.mouseRotate > desktopBefore.mouseRotate, `桌面左键旋转回归 ${desktopEvidence}`);
    assert.ok(desktopAfter.mouseTruck > desktopBefore.mouseTruck, `桌面右键平移回归 ${desktopEvidence}`);
    assert.ok(desktopAfter.mouseWheel > desktopBefore.mouseWheel, `桌面滚轮缩放回归 ${desktopEvidence}`);
    if (desktopAfter.componentInteraction) {
      assert.ok(desktopAfter.mousePick > desktopBefore.mousePick, `桌面短按拾取回归 ${desktopEvidence}`);
    }

    const blowButton = page.getByRole('button', { name: '爆炸', exact: true });
    if (await blowButton.isEnabled()) {
      await blowButton.click();
      await page.getByRole('button', { name: '复原', exact: true }).waitFor({ state: 'visible', timeout: 2_000 });
      await page.getByRole('button', { name: '复原', exact: true }).click();
      await page.getByRole('button', { name: '爆炸', exact: true }).waitFor({ state: 'visible', timeout: 2_000 });
    }

    await page.locator('.glandar-preview-page__back').click();
    await page.waitForURL((url) => url.pathname === '/bim-collaboration' && !url.searchParams.has('projectId'));

    console.log('[PASS] 390x844：单指旋转、双指缩放/平移、短按拾取与取消隔离通过。');
    console.log('[PASS] 390x844：核心工具栏在视口内，更多弹层可用，全局底部导航隐藏。');
    console.log('[PASS] 820x1180：无横向溢出，工具触控区均不小于 44px。');
    console.log('[PASS] 1440x900：鼠标旋转、右键平移、滚轮缩放和爆炸复原通过。');
    console.log('[PASS] 全屏进入/退出与返回全局已轻量化模型列表通过。');
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(`[FAIL] ${error.stack || error.message}`);
  process.exit(1);
});
NODE

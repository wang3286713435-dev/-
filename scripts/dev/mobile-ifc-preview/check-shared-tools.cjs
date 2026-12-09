#!/usr/bin/env node
// Launches its own browser; never attaches to user Chrome/CDP. Functional QA only.
const { chromium } = require('playwright');
const fs = require('node:fs/promises'), path = require('node:path'), os = require('node:os');
const assert = require('node:assert/strict'), crypto = require('node:crypto');
const base = process.env.PREVIEW_URL || 'http://127.0.0.1:15447/';
const parent = process.env.PREVIEW_QA_DIR || path.join(os.tmpdir(), 'mobile-ifc-preview-qa');
const frame = page => page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
function fixed(before, after, phase) {
  assert.ok(before && after, `${phase}: card must remain rendered`);
  for (const key of ['x', 'y', 'width', 'height']) assert.ok(Math.abs(before[key] - after[key]) < 1,
    `${phase}: ${key} moved: ${JSON.stringify({ before, after })}`);
}
async function check(browser, out, options) {
  const result = { name: options.name, viewport: options.viewport, hasTouch: !!options.hasTouch,
    checks: [], samples: [], pageErrors: [], consoleErrors: [], assets: [] };
  const context = await browser.newContext({ viewport: options.viewport, deviceScaleFactor: 1,
    isMobile: !!options.hasTouch, hasTouch: !!options.hasTouch });
  const page = await context.newPage(), pending = [];
  page.on('pageerror', error => result.pageErrors.push(error.message));
  page.on('console', message => { if (message.type() === 'error') result.consoleErrors.push(message.text()); });
  page.on('response', response => {
    const url = new URL(response.url());
    if (url.origin !== new URL(base).origin || !/\.(?:m?js|css)$/.test(url.pathname)) return;
    pending.push((async () => {
      const bytes = await response.body(); result.assets.push({ path: url.pathname, status: response.status(),
        sizeBytes: bytes.length, sha256: crypto.createHash('sha256').update(bytes).digest('hex') });
    })().catch(error => result.assets.push({ path: url.pathname, error: error.message })));
  });
  const sample = async (card, range, phase, initial) => {
    await frame(page); const box = await card.boundingBox(); fixed(initial, box, phase);
    result.samples.push({ phase, box, value: await range.inputValue(),
      rangeFocused: await range.evaluate(element => document.activeElement === element) });
  };
  try {
    const started = Date.now(); await page.goto(base, { waitUntil: 'domcontentloaded', timeout: 60_000 });
    // Keep the real download/parse budget; missing/error still fails immediately.
    await page.waitForFunction(() => document.documentElement.dataset.viewerReady === 'true'
      || document.querySelector('#loading')?.classList.contains('is-error'), null, { timeout: 240_000 });
    assert.equal(await page.locator('html').getAttribute('data-viewer-ready'), 'true', await page.locator('#progress').innerText());
    result.startupMs = Date.now() - started; result.moduleAsset = await page.locator('script[type=module]').getAttribute('src');
    if (await page.locator('#component-tree-panel').isVisible()) await page.locator('#component-tree-close').click();
    if (!await page.locator('#section-menu').isVisible()) await page.locator('#sections-toggle').click();
    await page.locator('#section-x').click();
    const close = page.getByRole('button', { name: '关闭X截面', exact: true });
    const card = page.locator('.viewer-tool-overlay__tool').filter({ has: close });
    const range = page.getByLabel('移动X截面', { exact: true });
    await card.waitFor({ state: 'visible', timeout: 10_000 }); await range.focus();
    const initial = await card.boundingBox();
    result.initial = { card: initial, range: await range.boundingBox(), value: await range.inputValue() };
    assert.ok(result.initial.range.height >= 44, 'range touch area must be 44px high');
    const x = await close.boundingBox(); assert.ok(x.width >= 44 && x.height >= 44, 'X touch area must be 44px');
    for (let index = 0; index < 20; index++) { await range.press('ArrowRight'); await sample(card, range, `keyboard-${index}`, initial); }
    assert.notEqual(await range.inputValue(), result.initial.value, 'keyboard must really change the range');
    result.checks.push('keyboard edits retain card coordinates and native focus');
    const r = await range.boundingBox(), beforeValue = await range.inputValue();
    if (options.hasTouch) {
      // This protocol session belongs only to the browser launched below. No
      // connectOverCDP, user profile, or external debugging endpoint is used.
      const touch = await context.newCDPSession(page);
      const point = ratio => ({ x: r.x + r.width * ratio, y: r.y + r.height / 2, id: 1, radiusX: 3, radiusY: 3, force: 1 });
      await touch.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [point(.2)] });
      await sample(card, range, 'touch-start', initial);
      for (let index = 1; index <= 12; index++) {
        await touch.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [point(.2 + index * .05)] });
        await sample(card, range, `touch-${index}`, initial);
      }
      await touch.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
      await sample(card, range, 'touch-release-focused', initial); await touch.detach();
      result.checks.push('trusted touch drag and release retain complete card coordinates');
    } else {
      await page.mouse.move(r.x + r.width * .2, r.y + r.height / 2); await page.mouse.down();
      await sample(card, range, 'mouse-start', initial);
      for (let index = 1; index <= 12; index++) {
        await page.mouse.move(r.x + r.width * (.2 + index * .05), r.y + r.height / 2);
        await sample(card, range, `mouse-${index}`, initial);
      }
      await page.mouse.up(); await sample(card, range, 'mouse-release-focused', initial);
      result.checks.push('mouse drag and release retain complete card coordinates');
    }
    assert.notEqual(await range.inputValue(), beforeValue, 'trusted drag must really change the range');
    for (let index = 0; index < 5; index++) { await range.press('ArrowLeft'); await sample(card, range, `keyboard-after-drag-${index}`, initial); }
    result.checks.push('continued keyboard editing after drag remains fixed');
    await page.screenshot({ path: path.join(out, `${options.name}-slider-fixed.png`), fullPage: true });
    const closing = Date.now(); if (options.hasTouch) await close.tap(); else await close.click();
    await card.waitFor({ state: 'detached', timeout: 5000 }); result.closeMs = Date.now() - closing;
    result.checks.push('its own X closes after continuous edits');
    await page.screenshot({ path: path.join(out, `${options.name}-closed.png`), fullPage: true });
    await Promise.all(pending);
    const modulePath = new URL(result.moduleAsset, base).pathname;
    assert.ok(result.assets.some(asset => asset.path === modulePath && asset.status === 200 && asset.sha256), 'actual loaded module byte fingerprint must be captured');
    assert.equal(result.pageErrors.length, 0, result.pageErrors.join('\n'));
    assert.equal(result.consoleErrors.length, 0, result.consoleErrors.join('\n'));
    result.result = 'PASS';
  } catch (error) {
    result.result = 'FAIL'; result.failure = error.stack;
    await page.screenshot({ path: path.join(out, `${options.name}-failure.png`), fullPage: true }).catch(() => {});
    result.failureState = await page.evaluate(() => ({ dataset: { ...document.documentElement.dataset },
      status: document.querySelector('#status')?.textContent, progress: document.querySelector('#progress')?.textContent,
      ranges: [...document.querySelectorAll('.viewer-tool-overlay input[type=range]')].map(element => ({ value: element.value,
        focused: document.activeElement === element, card: element.closest('.viewer-tool-overlay__tool')?.getBoundingClientRect().toJSON() })) })).catch(() => null);
    await Promise.all(pending);
  } finally { await context.close(); }
  return result;
}
(async () => {
  await fs.mkdir(parent, { recursive: true }); const out = await fs.mkdtemp(path.join(parent, 'shared-tools-fixed-'));
  const report = { base, scope: 'SHARED_TOOLS_SLIDER_FIXED_DESKTOP_AND_TOUCH', browserOwnership: 'SELF_LAUNCHED_HEADLESS_NO_EXTERNAL_CDP',
    acceptance: 'FUNCTIONAL_ONLY_NO_PHYSICAL_DEVICE_OR_SMOOTHNESS_CLAIM', launchArguments:['--use-angle=metal'],startedAt: new Date().toISOString(), contexts: [] };
  let browser;
  try {
    browser = await chromium.launch({ headless: true,args:report.launchArguments });
    for (const options of [{ name: 'desktop', viewport: { width: 1280, height: 900 } },
      { name: 'phone', viewport: { width: 390, height: 844 }, hasTouch: true }]) {
      console.log(JSON.stringify({ phase: 'starting', context: options.name, directory: out }));
      report.contexts.push(await check(browser, out, options));
      console.log(JSON.stringify({ phase: 'finished', context: options.name, result: report.contexts.at(-1).result }));
    }
    report.result = report.contexts.every(context => context.result === 'PASS') ? 'PASS' : 'FAIL';
  } catch (error) { report.result = 'FAIL'; report.failure = error.stack; }
  finally {
    report.finishedAt = new Date().toISOString(); await fs.writeFile(path.join(out, 'report.json'), JSON.stringify(report, null, 2), { flag: 'wx' });
    await browser?.close(); if (report.result !== 'PASS') process.exitCode = 1;
    console.log(JSON.stringify({ directory: out, result: report.result,
      contexts: report.contexts.map(({ name, result, moduleAsset, closeMs, failure }) => ({ name, result, moduleAsset, closeMs, failure })) }));
  }
})().catch(error => { console.error(error); process.exitCode = 1; });

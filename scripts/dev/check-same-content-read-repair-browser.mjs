import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {pathToFileURL} from 'node:url';

process.umask(0o077);
const fixturePath = process.argv[2];
assert(path.isAbsolute(fixturePath || ''));
assert.equal(fs.statSync(fixturePath).mode & 0o077, 0);
const fixture = JSON.parse(fs.readFileSync(fixturePath, 'utf8'));
assert.equal(fixture.baseUrl, 'http://127.0.0.1:15175');
const modulePath = process.env.PLAYWRIGHT_MODULE_PATH
  || '/Users/vc/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright/index.mjs';
const {chromium} = await import(pathToFileURL(modulePath).href);
const browser = await chromium.launch({headless: true});
const results = [];
const pageErrors = [];
const pass = name => results.push({name, status: 'PASS'});
async function login(page, username) {
  await page.goto(fixture.baseUrl + '/login');
  await page.getByPlaceholder('请输入手机号或用户名').fill(username);
  await page.getByPlaceholder('请输入密码').fill(fixture.password);
  const loginResponse = page.waitForResponse(response => response.url().endsWith('/api/core/auth/login')
    && response.request().method() === 'POST');
  await page.getByRole('button', {name: '登录', exact: true}).click();
  assert.equal((await loginResponse).status(), 200, 'Normal UI login HTTP status');
  await page.waitForURL(url => url.pathname !== '/login');
}
async function postResponse(page, action, trigger) {
  const pending = page.waitForResponse(response => response.request().method() === 'POST'
    && response.url().endsWith('/file-read-repairs:' + action), {timeout: 120000});
  await trigger();
  const response = await pending;
  const payload = await response.json();
  assert.equal(response.status(), 200, `Maintenance ${action} HTTP status (${payload.code})`);
  return payload.data;
}
async function confirm(page) {
  await page.getByRole('dialog').getByRole('button', {name: '确认', exact: true}).click();
}
try {
  const context = await browser.newContext({viewport: {width: 1366, height: 900}});
  const page = await context.newPage();
  page.on('pageerror', error => pageErrors.push(error.message));
  await login(page, fixture.adminUsername);
  await page.goto(fixture.baseUrl + '/admin/file-read-repairs');
  await page.getByRole('heading', {name: '单文件读取修复', exact: true}).waitFor();
  pass('normal DataHub administrator login reaches the maintenance page');
  for (const [index, file] of fixture.files.entries()) {
    if (index) await page.reload();
    await page.getByLabel('项目编号', {exact: true}).first().fill(String(fixture.projectId));
    await page.getByLabel('文件编号', {exact: true}).fill(String(file.id));
    await page.getByLabel('目标对象版本编号', {exact: true}).fill(String(file.newObject));
    const preview = await postResponse(page, 'preview', () => page.getByRole('button', {name: '预演', exact: true}).click());
    assert.equal(preview.fileId, file.id); assert.equal(preview.targetObjectVersionId, file.newObject);
    await page.getByRole('heading', {name: '预演结果'}).waitFor();
    if (!index) await page.screenshot({path: fixture.evidence + '/repair-desktop-preview.png', fullPage: true});
    let uncertainId;
    if (!index) {
      await page.route('**/file-read-repairs:execute', async route => {
        uncertainId = route.request().postDataJSON().requestId;
        const response = await route.fetch();
        assert.equal(response.status(), 200);
        await route.abort('failed');
      }, {times: 1});
      await page.getByRole('button', {name: '确认单文件修复', exact: true}).click();
      await confirm(page);
      await page.getByText('执行结果尚未确认。请保留请求编号，重试将核对同一请求。', {exact: true}).waitFor();
      assert(await page.locator('#repair-project').isDisabled());
      assert(await page.locator('#repair-file').isDisabled());
      assert(await page.locator('#repair-object').isDisabled());
      assert(await page.getByRole('button', {name: '预演', exact: true}).isDisabled());
      await page.getByRole('button', {name: '更换目标', exact: true}).click();
      assert((await page.getByRole('dialog').innerText()).includes(uncertainId));
      await page.getByRole('dialog').getByRole('button', {name: '取消', exact: true}).click();
      pass('a dropped response after real commit locks the target and retains the original command');
    }
    const execution = await postResponse(page, 'execute', async () => {
      await page.getByRole('button', {name: index ? '确认单文件修复' : '核对并重试原请求', exact: true}).click();
      await confirm(page);
    });
    assert.equal(execution.fileId, file.id); assert.equal(execution.objectVersionId, file.newObject);
    if (!index) { assert.equal(execution.requestId, uncertainId); assert.equal(execution.reused, true); }
    await page.getByText('读取绑定修复已提交', {exact: false}).waitFor();
    pass(`isolated file ${index + 1} preview and confirmed execution use the real backend`);
    if (!index) {
      await page.locator('#recovery-project').fill(String(fixture.projectId));
      await page.getByLabel('原执行请求编号', {exact: true}).fill(fixture.otherRecovery.executionRequestId);
      await postResponse(page, 'rollback', async () => {
        await page.getByRole('button', {name: '核对并回滚', exact: true}).click();
        await confirm(page);
      });
      const currentReceipt = await page.locator('section[aria-labelledby="repair-receipt-heading"]').innerText();
      assert(currentReceipt.includes(execution.requestId));
      assert(!currentReceipt.includes(String(fixture.otherRecovery.fileId)));
      assert(await page.getByRole('button', {name: '回滚本次绑定', exact: true}).isVisible());
      assert((await page.locator('.recovery-result').innerText()).includes(String(fixture.otherRecovery.fileId)));
      pass('recovery of a different execution is displayed separately and cannot relabel the current receipt');
      await page.getByLabel('原执行请求编号', {exact: true}).fill('00000000-0000-4000-8000-000000000001');
      const rejectedRecovery = page.waitForResponse(response => response.request().method() === 'POST'
        && response.url().endsWith('/file-read-repairs:rollback'));
      await page.getByRole('button', {name: '核对并回滚', exact: true}).click();
      await confirm(page);
      assert.equal((await rejectedRecovery).status(), 409);
      assert.equal(await page.locator('.recovery-result').count(), 0);
      assert((await page.locator('section[aria-labelledby="repair-receipt-heading"]').innerText()).includes(execution.requestId));
      pass('failed recovery for another receipt clears stale success without changing the current execution');
    }
    if (index) {
      await page.reload();
      await page.locator('#recovery-project').fill(String(fixture.projectId));
      await page.getByLabel('原执行请求编号', {exact: true}).fill(execution.requestId);
    } else {
      await page.getByLabel('原执行请求编号', {exact: true}).fill(execution.requestId);
    }
    const rollback = await postResponse(page, 'rollback', async () => {
      await page.getByRole('button', {name: '核对并回滚', exact: true}).click();
      await confirm(page);
    });
    assert.equal(rollback.objectVersionId, file.oldObject);
    await page.getByText(index ? '指定回执的旧绑定已恢复；不代表旧对象可读，也不改变上方其他执行回执。'
      : '旧读取绑定已恢复；这不代表旧对象可读，已撤销票据不会恢复。', {exact: true}).waitFor();
    pass(index ? 'receipt recovery after reload uses the normal authenticated UI' : 'matching receipt recovery updates only the current execution state');
  }
  await page.getByRole('dialog').waitFor({state: 'hidden'});
  await page.setViewportSize({width: 390, height: 844});
  const recoveryButton = page.getByRole('button', {name: '核对并回滚', exact: true});
  await recoveryButton.evaluate(element => element.scrollIntoView({block: 'center', behavior: 'instant'}));
  const buttonBounds = await recoveryButton.boundingBox();
  const navBounds = await page.getByRole('navigation', {name: '移动端主导航'}).boundingBox();
  await page.screenshot({path: fixture.evidence + '/repair-mobile-390.png', fullPage: true});
  assert(buttonBounds && navBounds && buttonBounds.y + buttonBounds.height <= navBounds.y,
    'Mobile navigation must not cover the recovery action: ' + JSON.stringify({buttonBounds, navBounds}));
  assert(await recoveryButton.evaluate(element => {
    const bounds = element.getBoundingClientRect();
    return element.contains(document.elementFromPoint(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2));
  }), 'Mobile recovery action must be reachable above overlays');
  assert(await page.locator('.read-repair-page').evaluate(element => element.scrollWidth <= element.clientWidth + 1));
  assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1));
  pass('390px page and application shell have no horizontal overflow');
  assert.deepEqual(pageErrors, []);
  const employeeContext = await browser.newContext({viewport: {width: 1366, height: 900}});
  const employee = await employeeContext.newPage();
  await login(employee, fixture.readerUsername);
  await employee.goto(fixture.baseUrl + '/admin/file-read-repairs');
  await employee.waitForURL(url => url.pathname === '/data-steward/catalog');
  assert.equal(await employee.getByRole('heading', {name: '单文件读取修复', exact: true}).count(), 0);
  pass('project administrator cannot enter the maintenance route');
  fs.writeFileSync(fixture.evidence + '/browser-result.json', JSON.stringify({status: 'PASS', groups: results.length,
    results, pageErrors, realBackend: true, formalContentWrites: 0, released: false}, null, 2) + '\n', {mode: 0o600});
  console.log(`PASS browser normal-login maintenance ${results.length} groups; no formal content writes`);
} finally { await browser.close(); }

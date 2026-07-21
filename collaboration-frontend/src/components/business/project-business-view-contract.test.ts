import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(new URL('../../views/ProjectBusinessView.vue', import.meta.url), 'utf8');

test('business view loads one owner ledger through the fixed project workspace', () => {
  assert.match(source, /<WorkspaceShell/);
  assert.match(source, /useProjectWorkspace\(\)/);
  assert.match(source, /getProjectBusinessProfile\(session\)/);
  assert.match(source, /nextProfile\.projectId !== requestedProjectId/);
  assert.match(source, /hasProjectPermission\([^,]+,\s*'BUSINESS',\s*'VIEW'\)/s);
  assert.match(source, /hasProjectPermission\([^,]+,\s*'BUSINESS',\s*'EDIT'\)/s);
});

test('business save uses rowVersion and treats a 409 latest profile as a visible conflict', () => {
  assert.match(source, /updateProjectBusinessProfile\(session, request\)/);
  assert.match(source, /COLLABORATION_BUSINESS_VERSION_CONFLICT/);
  assert.match(source, /error\.data/);
  assert.match(source, /latestProfile\.value = error\.data/);
  assert.doesNotMatch(source, /profile\.value = error\.data/);
});

test('business request failures remove an actually invalid current tab session', () => {
  assert.match(source, /isWorkspaceSessionInvalid\(error\)/);
  assert.match(source, /activeProjectSessionWasReplaced\(window\.sessionStorage, session\)/);
  assert.match(source, /clearActiveProjectSession\(window\.sessionStorage\)/);
  assert.match(source, /pageState\.value = 'expired'/);
});

test('business page keeps copy concise and has explicit loading error and invalid states', () => {
  assert.match(source, /正在读取项目经营数据/);
  assert.match(source, /经营信息加载失败/);
  assert.match(source, /项目地址无效/);
  assert.doesNotMatch(source, /架构|四道闸门/);
});

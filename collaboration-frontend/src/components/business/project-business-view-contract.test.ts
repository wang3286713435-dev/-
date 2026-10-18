import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(new URL('../../views/ProjectBusinessView.vue', import.meta.url), 'utf8');

test('Gate A business view reads one ledger through the public workspace', () => {
  assert.match(source, /<WorkspaceShell/);
  assert.match(source, /useProjectWorkspace\(\)/);
  assert.match(source, /getProjectBusinessProfile\(workspace\)/);
  assert.match(source, /nextProfile\.projectId !== requestedProjectId/);
  assert.match(source, /hasProjectPermission\([^,]+,\s*'BUSINESS',\s*'VIEW'\)/s);
  assert.doesNotMatch(source, /hasProjectPermission\([^,]+,\s*'BUSINESS',\s*'EDIT'\)/s);
});

test('Gate A business page renders a read-only ledger and never calls write APIs', () => {
  assert.match(source, /class="business-readonly"/);
  assert.match(source, /profile\.contractAmount/);
  assert.match(source, /profile\.receivedAmount/);
  assert.match(source, /首批只读/);
  assert.doesNotMatch(source, /BusinessProfileEditor|updateProjectBusinessProfile/);
  assert.doesNotMatch(source, /@submit=|saveBusinessProfile|COLLABORATION_BUSINESS_VERSION_CONFLICT/);
});

test('business session failure expires only the public workspace cache', () => {
  assert.match(source, /isWorkspaceSessionInvalid\(error\)/);
  assert.match(source, /clearActiveProjectSession\(window\.sessionStorage\)/);
  assert.match(source, /pageState\.value = 'expired'/);
  assert.doesNotMatch(source, /activeProjectSessionWasReplaced|\.token\b|sessionToken|workspaceToken/);
});

test('business page keeps copy concise and has explicit loading error and invalid states', () => {
  assert.match(source, /正在读取项目经营数据/);
  assert.match(source, /经营信息加载失败/);
  assert.match(source, /项目地址无效/);
  assert.doesNotMatch(source, /架构|四道闸门/);
});

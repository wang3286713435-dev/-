import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('WorkspaceShell fixes one project context and exposes the approved collaboration navigation', () => {
  const source = readFileSync(new URL('./WorkspaceShell.vue', import.meta.url), 'utf8');

  assert.match(source, /props\.projectId/);
  assert.match(source, /name:\s*['"]project-overview['"]/);
  assert.match(source, /name:\s*['"]project-team['"]/);
  assert.match(source, /name:\s*['"]project-messages['"]/);
  assert.match(source, /name:\s*['"]project-resources['"]/);
  assert.doesNotMatch(source, /name:\s*['"]project-files['"]/);
  assert.doesNotMatch(source, /name:\s*['"]project-models['"]/);
  assert.doesNotMatch(source, /name:\s*['"]project-business['"]/);
  assert.match(source, /TEAM['"],\s*['"]VIEW/);
  assert.match(source, /CHAT['"],\s*['"]VIEW/);
  assert.match(source, /to=['"]\/projects['"]/);
  assert.match(source, /href=['"]https:\/\/datahub\.zhuoyusmart\.top\/data-steward\/catalog['"]/);
  assert.match(source, />返回项目管理平台<\/a>/);
  assert.doesNotMatch(source, /切换项目/);
  assert.doesNotMatch(source, /任务|现场|公文/);
  assert.doesNotMatch(source, /name:\s*['"]project-bim['"]/);
});

test('WorkspaceShell exposes the team navigation only with project-wide team view permission', () => {
  const source = readFileSync(new URL('./WorkspaceShell.vue', import.meta.url), 'utf8');

  assert.match(source, /hasProjectPermission\(props\.permissions,\s*['"]TEAM['"],\s*['"]VIEW['"]\)/);
});

test('Gate A navigation hides retired file, model and business pages', () => {
  const source = readFileSync(new URL('./WorkspaceShell.vue', import.meta.url), 'utf8');

  assert.match(source, /name:\s*['"]project-messages['"]/);
  assert.match(source, /name:\s*['"]project-resources['"]/);
  assert.doesNotMatch(source, /name:\s*['"]project-files['"]/);
  assert.doesNotMatch(source, /name:\s*['"]project-models['"]/);
  assert.doesNotMatch(source, /name:\s*['"]project-business['"]/);
  assert.match(source, /hasProjectPermission\(props\.permissions,\s*['"]CHAT['"],\s*['"]VIEW['"]\)/);
  assert.match(source, /hasProjectPermission\(props\.permissions,\s*['"]FILE['"],\s*['"]VIEW['"]\)/);
  assert.doesNotMatch(source, /hasProjectPermission\(props\.permissions,\s*['"]BUSINESS['"]/);
});

test('navigation marks only its exact approved route active', () => {
  const source = readFileSync(new URL('./WorkspaceShell.vue', import.meta.url), 'utf8');

  assert.match(source, /useRoute\(\)/);
  assert.match(source, /return route\.name === name/);
  assert.equal(source.match(/:aria-current="isNavigationActive\(item\.name\) \? 'page' : undefined"/g)?.length, 2);
  assert.equal(source.match(/'router-link-active': isNavigationActive\(item\.name\)/g)?.length, 2);
});

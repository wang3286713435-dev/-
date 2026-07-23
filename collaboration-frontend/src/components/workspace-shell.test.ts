import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('WorkspaceShell fixes one project context and exposes the approved BIM V1A navigation', () => {
  const source = readFileSync(new URL('./WorkspaceShell.vue', import.meta.url), 'utf8');

  assert.match(source, /props\.projectId/);
  assert.match(source, /name:\s*['"]project-overview['"]/);
  assert.match(source, /name:\s*['"]project-team['"]/);
  assert.match(source, /name:\s*['"]project-files['"]/);
  assert.match(source, /name:\s*['"]project-models['"]/);
  assert.match(source, /name:\s*['"]project-business['"]/);
  assert.match(source, /TEAM['"],\s*['"]VIEW/);
  assert.match(source, /BIM['"],\s*['"]VIEW/);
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

test('BIM V1A navigation exposes files and models while business stays owner-permission only', () => {
  const source = readFileSync(new URL('./WorkspaceShell.vue', import.meta.url), 'utf8');

  assert.match(source, /name:\s*['"]project-files['"]/);
  assert.match(source, /name:\s*['"]project-models['"]/);
  assert.match(source, /name:\s*['"]project-business['"]/);
  assert.match(source, /hasProjectPermission\(props\.permissions,\s*['"]FILE['"],\s*['"]VIEW['"]\)/);
  assert.match(source, /hasProjectPermission\(props\.permissions,\s*['"]BIM['"],\s*['"]VIEW['"]\)/);
  assert.match(source, /hasProjectPermission\(props\.permissions,\s*['"]BUSINESS['"],\s*['"]VIEW['"]\)/);
  assert.match(source, /hasProjectPermission\(props\.permissions,\s*['"]BUSINESS['"],\s*['"]EDIT['"]\)/);
  assert.doesNotMatch(source, /item\.name === ['"]project-models['"]\s*&&\s*!props\.bimReady/);
});

test('model navigation stays current while a model detail route is open', () => {
  const source = readFileSync(new URL('./WorkspaceShell.vue', import.meta.url), 'utf8');

  assert.match(source, /useRoute\(\)/);
  assert.match(source, /name === 'project-models'[\s\S]*route\.name === 'project-model-detail'/);
  assert.equal(source.match(/:aria-current="isNavigationActive\(item\.name\) \? 'page' : undefined"/g)?.length, 2);
  assert.equal(source.match(/'router-link-active': isNavigationActive\(item\.name\)/g)?.length, 2);
});

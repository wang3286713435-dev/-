import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('WorkspaceShell fixes one project context and exposes only real WEB-G1 navigation', () => {
  const source = readFileSync(new URL('./WorkspaceShell.vue', import.meta.url), 'utf8');

  assert.match(source, /props\.projectId/);
  assert.match(source, /name:\s*['"]project-overview['"]/);
  assert.match(source, /name:\s*['"]project-team['"]/);
  assert.match(source, /name:\s*['"]project-bim['"]/);
  assert.match(source, /TEAM['"],\s*['"]VIEW/);
  assert.match(source, /BIM['"],\s*['"]VIEW/);
  assert.match(source, /to=['"]\/projects['"]/);
  assert.doesNotMatch(source, /切换项目/);
  assert.doesNotMatch(source, /任务|现场|公文/);
});

test('WorkspaceShell exposes the team navigation only with project-wide team view permission', () => {
  const source = readFileSync(new URL('./WorkspaceShell.vue', import.meta.url), 'utf8');

  assert.match(source, /hasProjectPermission\(props\.permissions,\s*['"]TEAM['"],\s*['"]VIEW['"]\)/);
});

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(
  new URL('./ProjectModelsView.vue', import.meta.url),
  'utf8'
);

test('project models route renders the shared live lightweight dashboard', () => {
  assert.match(source, /<BimLwProjectDashboard/);
  assert.match(source, /readProjectBimLwDashboard/);
  assert.match(source, /createBimLwProjectDashboardController/);
  assert.match(source, /轻量化模型/);
  assert.doesNotMatch(source, /<ModelFilters|<ModelList/);
  assert.doesNotMatch(source, /listProjectModels|listProjectEngineeringTree/);
});

test('double click follows the same file preview route for READY and submit actions', () => {
  assert.match(source, /@activate="activateItem"/);
  assert.match(source, /@open="openItem"/);
  assert.match(source, /@submit="submitItem"/);
  assert.match(source, /name:\s*'project-file-model-preview'/);
  assert.match(source, /params:\s*\{\s*projectId:[^,]+,\s*fileId:\s*item\.fileId/s);
});

test('polls only while real queue work exists and pauses in a hidden tab', () => {
  assert.match(source, /item\.state === 'QUEUED' \|\| item\.state === 'RUNNING'/);
  assert.match(source, /document\.visibilityState !== 'hidden'/);
  assert.match(source, /document\.addEventListener\('visibilitychange'/);
  assert.match(source, /window\.setTimeout/);
  assert.doesNotMatch(source, /estimatedProgress|fakeProgress|Math\.random/);
});

test('queue actions pin the displayed file revision and only retry its displayed failed job', () => {
  assert.match(source, /retryFileModelPreview\(workspace, item\.fileId, undefined, item\.sourceRevisionId, item\.jobId\)/);
  assert.match(source, /expectedSourceRevisionId: item\.sourceRevisionId/);
  assert.match(source, /retryingJobs\.has\(key\)/);
});

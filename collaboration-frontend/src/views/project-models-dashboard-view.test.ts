import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(new URL('./ProjectModelsView.vue', import.meta.url), 'utf8');

test('the project model page uses only the backend inventory, not operational dashboard reads or writes', () => {
  assert.match(source, /<ProjectModelFilesInventory/);
  assert.match(source, /readProjectModelFileInventory/);
  assert.match(source, /inventoryController\.openProject\(requestedProjectId\)/);
  assert.match(source, /inventoryController\.setFilters\(query, ''\)/);
  assert.match(source, /inventoryController\.loadMore\(\)/);
  assert.doesNotMatch(source, /BimLwProjectDashboard|readProjectBimLwDashboard|updateProjectBimLwAutomationPolicy|prioritizeFileModelPreview|retryFileModelPreview/);
  assert.doesNotMatch(source, /listProjectModels|listProjectEngineeringTree|estimatedProgress|fakeProgress/);
});

test('overlay section uses unified public COS pipeline for both temporary and formal workspaces', () => {
  assert.match(source, /<ProjectOverlaysSection/);
  assert.match(source, /:project-id="projectId"/);
  assert.match(source, /:workspace="workspaceSession"/);
  assert.match(source, /:is-temporary="isTemporaryWorkspace"/);
  assert.doesNotMatch(source, /ProjectOverlayWorkspace|useProjectOverlayReceiver|VITE_BIM_VIEWER_ORIGIN|VIEWER_BOOTSTRAP_ACK/);
});

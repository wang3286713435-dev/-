import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const apiSource = readFileSync(
  new URL('./collaboration.ts', import.meta.url),
  'utf8'
);
const catalogSource = readFileSync(
  new URL('../../data-steward/pages/AssetCatalogPage.vue', import.meta.url),
  'utf8'
);
const dataStewardSource = readFileSync(
  new URL('../../data-steward/api/dataSteward.ts', import.meta.url),
  'utf8'
);
const projectWorkspaceNavSource = readFileSync(
  new URL('../components/ProjectWorkspaceNav.vue', import.meta.url),
  'utf8'
);
const projectDetailSource = readFileSync(
  new URL('../../data-steward/pages/AssetProjectDetailPage.vue', import.meta.url),
  'utf8'
);

test('opens the collaboration overview without requiring a READY BIM model', () => {
  assert.match(apiSource, /target:\s*'HOME'/);
  assert.doesNotMatch(apiSource, /target:\s*'BIM'/);
});

test('labels the Gate A entry as project collaboration instead of BIM-only collaboration', () => {
  assert.match(catalogSource, />\s*项目协同\s*</);
});

test('requires the backend collaboration-entry capability on every asset project', () => {
  assert.match(
    dataStewardSource,
    /export interface AssetProject \{[\s\S]*?\n  canEnterCollaboration: boolean;/
  );
});

test('renders the Gate A entry only when the backend capability allows it', () => {
  assert.match(
    catalogSource,
    /<div\s+v-if="project\.canEnterCollaboration"[\s\S]*?<el-button[\s\S]*?@click\.stop="openCollaboration\(project\)"[\s\S]*?>\s*项目协同\s*<\/el-button>/
  );
});

test('refuses the page action before issuing a ticket when the capability is false', () => {
  assert.match(
    catalogSource,
    /async function openCollaboration\(project: AssetProject\) \{\s*if \(!project\.canEnterCollaboration\) return;\s*if \(collaborationLaunchingProjectId\.value !== null\) return;[\s\S]*?issueCollaborationLaunchTicket\(project\.projectId\)/
  );
});

test('project workspace BIM collaboration launches the new collaboration workspace instead of the legacy viewer tab', () => {
  assert.match(projectWorkspaceNavSource, /issueCollaborationLaunchTicket/);
  assert.match(projectWorkspaceNavSource, /window\.location\.assign\(ticket\.launchUrl\)/);
  assert.doesNotMatch(
    projectWorkspaceNavSource,
    /name:\s*'data-steward-asset-detail'[\s\S]*query:\s*\{\s*tab:\s*'bim'\s*\}/
  );
  assert.match(projectDetailSource, /issueCollaborationLaunchTicket\(projectId\.value\)/);
  assert.match(projectDetailSource, />\s*进入项目协同\s*</);
  assert.doesNotMatch(projectDetailSource, /<el-button\s+:disabled="!bimReady"/);
});

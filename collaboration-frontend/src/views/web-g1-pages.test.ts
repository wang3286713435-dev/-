import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

function viewSource(name: string): string {
  return readFileSync(new URL(`./${name}.vue`, import.meta.url), 'utf8');
}

test('login uses the real cookie login API with labelled fields and no WeCom entry', () => {
  const source = viewSource('LoginView');

  assert.match(source, /passwordLogin\(/);
  assert.match(source, /<label for="login-name">/);
  assert.match(source, /<label for="login-password">/);
  assert.match(source, /aria-describedby="login-error"/);
  assert.match(source, /clearActiveProjectSession\(window\.sessionStorage\)/);
  assert.match(source, /router\.replace\(['"]\/projects['"]\)/);
  assert.doesNotMatch(source, /WeCom|企业微信|localStorage/);
});

test('activation consumes one fragment secret, clears the URL and submits only labelled identity fields', () => {
  const source = viewSource('ActivateView');

  assert.match(source, /consumeActivationFragment\(/);
  assert.match(source, /history\.replaceState\(/);
  assert.match(source, /previewWebInvitation\(/);
  assert.match(source, /activateWebInvitation\(/);
  assert.match(source, /<label for="activation-phone">/);
  assert.match(source, /<label for="activation-name">/);
  assert.match(source, /<label for="activation-password">/);
  assert.match(source, /<label for="activation-password-confirm">/);
  assert.doesNotMatch(source, /localStorage|sessionStorage|console\./);
});

test('activation consumes a replacement fragment in the same tab and removes its listener on unmount', () => {
  const source = viewSource('ActivateView');

  assert.match(source, /window\.addEventListener\(['"]hashchange['"],\s*consumeActivationFromLocation\)/);
  assert.match(source, /window\.removeEventListener\(['"]hashchange['"],\s*consumeActivationFromLocation\)/);
  assert.match(source, /function consumeActivationFromLocation\(\): void/);
  assert.match(source, /preview\.value = null/);
  assert.match(source, /displayName\.value = ''/);
  assert.match(source, /activatedProjectName\.value = ''/);
});

test('project lobby lists cookie-authorized projects and enters one real fixed workspace', () => {
  const source = viewSource('ProjectLobbyView');

  assert.match(source, /listMyCollaborationProjects\(/);
  assert.match(source, /enterCollaborationProject\(/);
  assert.match(source, /saveProjectSession\(window\.sessionStorage, workspace\)/);
  assert.match(source, /normalizeProjectTargetPath\(/);
  assert.match(source, /catch\s*\(error\)[\s\S]*friendlyCollaborationError\(error\)/);
  assert.match(source, /await logoutCollaboration\(\);[\s\S]*router\.replace\(['"]\/login['"]\);\s*\}\s*catch/);
  assert.match(source, /aria-live="polite"/);
  assert.match(source, /暂无可访问项目/);
  assert.doesNotMatch(source, /const\s+projects\s*=\s*\[[^\]]/s);
});

test('overview loads real context from the one tab-scoped workspace and fails closed on mismatch', () => {
  const source = viewSource('ProjectOverviewView');

  assert.match(source, /<WorkspaceShell/);
  assert.match(source, /readProjectSession\(window\.sessionStorage, projectId\.value\)/);
  assert.match(source, /fetchCollaborationProjectContext\(workspace\)/);
  assert.match(source, /nextContext\.projectId !== projectId\.value/);
  assert.match(source, /暂无可用的 BIM 模型/);
  assert.doesNotMatch(source, /今日待办|47\.2%|任务完成率/);
});

test('overview hides the team entry unless the context grants project-wide team directory access', () => {
  const source = viewSource('ProjectOverviewView');

  assert.match(source, /const canViewTeam = computed\(\(\) => hasProjectPermission\(context\.value\?\.permissions,\s*['"]TEAM['"],\s*['"]VIEW['"]\)\)/);
  assert.match(source, /<RouterLink\s+v-if="canViewTeam"\s+:to="\{ name: 'project-team'/);
});

test('team composes project-scoped panels and trusts only the exact server management permission', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(source, /<TeamTabs/);
  assert.match(source, /<TeamMembersPanel/);
  assert.match(source, /<TeamUnitsPanel/);
  assert.match(source, /<TeamRolesPanel/);
  assert.match(source, /<TeamInvitationsPanel/);
  assert.match(source, /hasProjectPermission\(context\.value\?\.permissions,\s*['"]TEAM['"],\s*['"]MANAGE['"]\)/);
  assert.match(source, /<TeamInvitationsPanel[\s\S]*v-if="canManageTeam"/);
  assert.match(source, /readProjectSession\(window\.sessionStorage, requestedProjectId\)/);
  assert.match(source, /fetchCollaborationProjectContext\(workspace\)/);
  assert.match(source, /isWorkspaceSessionInvalid\(error\)/);
  assert.match(source, /watch\(projectId/);
  assert.match(source, /const requestId = \+\+loadRequestId/);
  assert.match(source, /requestId !== loadRequestId \|\| projectId\.value !== requestedProjectId/);
  assert.doesNotMatch(source, /roleCode\s*===\s*['"]PROJECT_(?:OWNER|ADMIN)['"]|createWebInvitation|localStorage|console\./);
});

test('direct team access checks project-wide directory permission before mounting any team panel', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(source, /if \(!hasProjectPermission\(nextContext\.permissions,\s*['"]TEAM['"],\s*['"]VIEW['"]\)\)\s*\{[\s\S]*pageState\.value = ['"]forbidden['"];[\s\S]*return;/);
  assert.match(source, /v-else-if="pageState === 'forbidden'"[\s\S]*团队功能未开通[\s\S]*name: 'project-overview'/);
  assert.match(source, /v-else-if="pageState === 'ready' && workspaceSession && context"/);
});

test('team refreshes role and unit dependants without remounting the panel that reports success', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(source, /:key="`members-\$\{panelRevision\}-\$\{catalogRevision\}`"/);
  assert.match(source, /<TeamUnitsPanel[\s\S]*:key="`units-\$\{panelRevision\}`"[\s\S]*@catalog-changed="refreshCatalogDependants"/s);
  assert.match(source, /<TeamRolesPanel[\s\S]*:key="`roles-\$\{panelRevision\}`"[\s\S]*@catalog-changed="refreshCatalogDependants"/s);
  assert.match(source, /:key="`invitations-\$\{panelRevision\}-\$\{catalogRevision\}`"/);
  assert.match(source, /function refreshCatalogDependants\(\): void \{\s*catalogRevision\.value \+= 1;\s*\}/s);
});

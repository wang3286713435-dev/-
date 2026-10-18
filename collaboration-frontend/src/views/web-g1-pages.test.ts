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
  assert.match(source, /await passwordLogin\(/);
  assert.match(source, /clearActiveProjectSession\(window\.sessionStorage\)/);
  assert.match(source, /router\.replace\(['"]\/projects['"]\)/);
  assert.doesNotMatch(source, /setCollaborationCsrf|csrfToken|WeCom|企业微信|localStorage/);
  assert.doesNotMatch(source, /外部参建方|邀请账号/);
});

test('launch exchange stores only public workspace metadata while the API owns csrf', () => {
  const source = viewSource('LaunchView');

  assert.match(source, /const session = await exchangeLaunchId\(/);
  assert.match(source, /saveProjectSession\(window\.sessionStorage, session\)/);
  assert.doesNotMatch(source, /setCollaborationCsrf|csrfToken|session\.sessionToken|workspaceToken|X-Collaboration-Session/);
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
  assert.doesNotMatch(source, /clearCollaborationCsrf|csrfToken|workspaceToken|sessionToken/);
  assert.match(source, /aria-live="polite"/);
  assert.match(source, /暂无可访问项目/);
  assert.doesNotMatch(source, /const\s+projects\s*=\s*\[[^\]]/s);
});

test('overview restores real server context through the shared cookie workspace composable', () => {
  const source = viewSource('ProjectOverviewView');

  assert.match(source, /<WorkspaceShell/);
  assert.match(source, /useProjectWorkspace\(\)/);
  assert.doesNotMatch(source, /readProjectSession|fetchCollaborationProjectContext|workspace\.token/);
  assert.match(source, /VITE_ENABLE_BIM_LW_V2_VIEWER/);
  assert.doesNotMatch(source, /今日待办|47\.2%|任务完成率/);
});

test('overview hides the team entry unless the context grants project-wide team directory access', () => {
  const source = viewSource('ProjectOverviewView');

  assert.match(source, /const canViewTeam = computed\(\(\) => hasProjectPermission\(context\.value\?\.permissions,\s*['"]TEAM['"],\s*['"]VIEW['"]\)\)/);
  assert.match(source, /<RouterLink\s+v-if="canViewTeam"\s+:to="\{ name: 'project-team'/);
});

test('overview exposes V2 model navigation only behind the build flag and BIM permission', () => {
  const overview = viewSource('ProjectOverviewView');
  const bim = viewSource('ProjectBimView');

  assert.match(overview, /bimLwV2ViewerEnabled && canViewBim/);
  assert.match(overview, /name: ['"]project-models['"]/);
  assert.doesNotMatch(overview, /name: ['"]project-bim['"]/);
  assert.match(bim, /useProjectWorkspace\(\)/);
  assert.match(bim, /模型预览尚未开放/);
  assert.doesNotMatch(bim, /createViewerSession|GlandarCollaborationViewer|viewerTicket|workspace\.token/);
});

test('team composes the authoritative project contacts directory and direct handoff', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(source, /<TeamTabs/);
  assert.match(source, /<TeamMembersPanel/);
  assert.match(source, /<TeamUnitsPanel/);
  assert.match(source, /<TeamRolesPanel/);
  assert.match(source, /useProjectWorkspace\(\)/);
  assert.match(source, /:show-invitations="false"/);
  assert.match(source, /:can-manage="false"/);
  assert.match(source, /<h1>项目通讯录<\/h1>/);
  assert.match(source, /当前项目内的员工/);
  assert.match(source, /@start-direct="handleStartDirectConversation"/);
  assert.match(source, /createMemberDirectConversationController/);
  assert.match(source, /startDirectConversation\([\s\S]*\{\s*signal\s*\}/s);
  assert.match(source, /directConversationHandoffStore\.write\(/);
  assert.match(source, /name:\s*'project-messages'[\s\S]*query:\s*\{\s*directTarget\s*\}/s);
  assert.match(source, /clearActiveProjectSession\(window\.sessionStorage\)/);
  assert.match(source, /router\.replace\('\/projects'\)/);
  assert.doesNotMatch(source, /readProjectSession|fetchCollaborationProjectContext|workspace\.token/);
  assert.doesNotMatch(source, /TeamInvitationsPanel|TEAM['"],\s*['"]MANAGE|roleCode\s*===\s*['"]PROJECT_(?:OWNER|ADMIN)['"]|createWebInvitation|localStorage|console\./);
});

test('team clears only its matching handoff version when message navigation fails', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(
    source,
    /const handoffVersion = directConversationHandoffStore\.write\([\s\S]*const navigationFailure = await router\.push\(/s
  );
  assert.match(
    source,
    /if \(navigationFailure\) \{\s*clearPreparedHandoff\(handoffVersion\);\s*\}/s
  );
  assert.match(
    source,
    /catch \(error\) \{\s*clearPreparedHandoff\(handoffVersion\);\s*throw error/s
  );
  assert.match(
    source,
    /function clearPreparedHandoff\(\s*version: DirectConversationHandoffVersion\s*\): void \{\s*directConversationHandoffStore\.clear\(version\);\s*if \(pendingHandoffVersion === version\) \{\s*pendingHandoffVersion = null;\s*\}\s*\}/s
  );
});

test('team preserves a prepared target handoff on navigation unmount and clears an ordinary unmount', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(
    source,
    /const handoffVersion = directConversationHandoffStore\.write\([\s\S]*pendingHandoffVersion = handoffVersion;\s*try \{/s
  );
  assert.match(
    source,
    /onUnmounted\(\(\) => \{\s*directController\.invalidate\(\);\s*if \(pendingHandoffVersion === null\) \{\s*directConversationHandoffStore\.clear\(\);\s*\}\s*\}\)/s
  );
});

test('new intent and workspace changes clear only the currently pending handoff version', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(
    source,
    /function clearPendingHandoff\(\): void \{\s*const version = pendingHandoffVersion;\s*if \(version === null\) \{\s*directConversationHandoffStore\.clear\(\);\s*return;\s*\}\s*clearPreparedHandoff\(version\);\s*\}/s
  );
  assert.match(
    source,
    /function handleStartDirectConversation\([\s\S]*clearPendingHandoff\(\);\s*void directController\.start\(/s
  );
  assert.match(
    source,
    /\(nextSession, previousSession\) => \{[\s\S]*if \(nextSession === previousSession\) return;\s*directController\.invalidate\(\);\s*clearPendingHandoff\(\);/s
  );
  assert.match(
    source,
    /onUnauthorized: async \(\) => \{\s*clearActiveProjectSession\(window\.sessionStorage\);\s*clearPendingHandoff\(\);/s
  );
});

test('a direct-message 403 refreshes context and then forces the member directory to reload', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(
    source,
    /onForbidden: async \(\) => \{\s*await loadTeam\(\);\s*if \(workspacePageState\.value === 'ready'\) \{\s*panelRevision\.value \+= 1;\s*\}\s*\}/s
  );
});

test('direct team access checks project-wide directory permission before mounting any team panel', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(source, /workspacePageState\.value === ['"]ready['"][\s\S]*!hasProjectPermission\(context\.value\?\.permissions,\s*['"]TEAM['"],\s*['"]VIEW['"]\)[\s\S]*\? ['"]forbidden['"]/);
  assert.match(source, /v-else-if="pageState === 'forbidden'"[\s\S]*团队功能未开通[\s\S]*name: 'project-overview'/);
  assert.match(source, /v-else-if="pageState === 'ready' && workspaceSession && context"/);
});

test('team passes one public workspace identity to all read-only panels', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(source, /<TeamMembersPanel[\s\S]*:workspace="workspaceSession"[\s\S]*:can-manage="false"/s);
  assert.match(source, /<TeamUnitsPanel[\s\S]*:workspace="workspaceSession"[\s\S]*:can-manage="false"/s);
  assert.match(source, /<TeamRolesPanel[\s\S]*:workspace="workspaceSession"[\s\S]*:can-manage="false"/s);
});

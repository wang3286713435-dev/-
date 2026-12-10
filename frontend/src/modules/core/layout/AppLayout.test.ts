import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(new URL('./AppLayout.vue', import.meta.url), 'utf8');
const globalStyles = readFileSync(new URL('../../../styles/index.css', import.meta.url), 'utf8');
const userProfileSource = readFileSync(
  new URL('../pages/UserProfilePage.vue', import.meta.url),
  'utf8'
);

test('offers an explicit confirmed account-wide sign-out action', () => {
  assert.match(source, /command="logout-all"[^>]*>退出所有终端/);
  assert.match(source, /ElMessageBox\.confirm\(/);
  assert.match(source, /authStore\.revokeEverySession\(\)/);
  assert.match(source, /router\.replace\(\{ name: 'login' \}\)/);
});

test('password change clears the session and returns to login', () => {
  assert.match(userProfileSource, /authStore\.changePassword\(/);
  assert.match(userProfileSource, /await router\.replace\(\{ name: 'login' \}\)/);
  assert.doesNotMatch(userProfileSource, /changeCurrentUserPassword/);
});

test('guards every shell request writeback with the captured session generation', () => {
  const captures = source.match(
    /const requestGeneration = readSessionGeneration\(\);/g
  ) ?? [];
  const checks = source.match(
    /requestGeneration === readSessionGeneration\(\)/g
  ) ?? [];

  assert.ok(captures.length >= 4);
  assert.ok(checks.length >= 8);
  assert.match(source, /function clearSessionBoundUiState\(\)/);
  assert.match(source, /\(\) => authStore\.session\?\.accessToken/);
  assert.match(source, /favoriteProjects\.value = \[\]/);
  assert.match(source, /notifications\.value = \[\]/);
  assert.match(source, /globalSearchResult\.value = null/);
});

test('opens the Collab lobby menu at the validated Collab lobby without Hermes drawer', () => {
  assert.match(source, /@select="handleSidebarMenuSelect"/);
  assert.match(source, /item\.key === 'collab-lobby'/);
  assert.match(source, /validateCollaborationLobbyUrl\(/);
  assert.match(source, /window\.location\.assign\(lobbyUrl\.toString\(\)\)/);
  assert.doesNotMatch(source, /HermesWorkspaceDrawer|DataStewardPanel/);
});

test('notification center separates notifications and collaboration messages in accessible tabs', () => {
  assert.match(source, /role="tablist"/);
  assert.match(source, /role="tab"/);
  assert.match(source, />\s*通知\s*</);
  assert.match(source, />\s*消息\s*</);
  assert.match(source, /notificationActiveTab === 'notifications'/);
  assert.match(source, /notificationActiveTab === 'messages'/);
  assert.match(source, /headerUnreadCount/);
  assert.match(source, /messageUnreadCount/);
  assert.match(source, /messageMentionCount/);
});

test('message summary opens an exact conversation through a one-time collaboration ticket', () => {
  assert.match(source, /fetchCrossProjectMessages/);
  assert.match(source, /fetchCrossProjectMessageUnreadSummary/);
  assert.match(source, /issueCollaborationMessageLaunchTicket/);
  assert.match(source, /openCollaborationMessage\(item\)/);
  assert.match(source, /item\.project\.projectId/);
  assert.match(source, /item\.conversation\.conversationId/);
  assert.match(source, /window\.location\.assign\(ticket\.launchUrl\)/);
});

test('message center is session-bound, paginated, and mobile-width constrained', () => {
  assert.match(source, /messageNextCursor/);
  assert.match(source, /messageHasMore/);
  assert.match(source, /loadMoreMessages/);
  assert.match(source, /messages\.value = \[\]/);
  assert.match(source, /max-width:\s*calc\(100vw - 24px\)/);
  assert.match(source, /min-height:\s*44px/);
});

test('project workspaces expose a focusable left-edge trigger for the off-canvas sidebar', () => {
  assert.match(source, /projectSidebarMode\(shellProjectId\.value\)/);
  assert.match(source, /'is-project-workspace':\s*desktopSidebarMode === 'OFF_CANVAS'/);
  assert.match(source, /class="app-layout__sidebar-edge"/);
  assert.match(source, /aria-label="展开导航菜单"/);
  assert.match(source, /@mouseenter="openDesktopProjectSidebar"/);
  assert.match(source, /@focus="openDesktopProjectSidebar"/);
});

test('desktop project workspaces slide the sidebar over full-width content without width animation', () => {
  assert.match(globalStyles, /@media \(min-width:\s*1181px\)[\s\S]*\.app-layout\.is-project-workspace\s*\{[\s\S]*grid-template-columns:\s*minmax\(0,\s*1fr\)/);
  assert.match(globalStyles, /\.app-layout\.is-project-workspace \.app-layout__sidebar\s*\{[\s\S]*position:\s*fixed[\s\S]*transform:\s*translateX\(-100%\)/);
  assert.match(globalStyles, /\.app-layout\.is-project-sidebar-open \.app-layout__sidebar\s*\{[\s\S]*transform:\s*translateX\(0\)/);
  assert.match(globalStyles, /\.app-layout__sidebar-edge\s*\{[\s\S]*width:\s*14px/);
  assert.match(globalStyles, /transform\s+320ms\s+var\(--zy-ease\)/);
  assert.match(globalStyles, /\.app-layout\.is-project-sidebar-open \.app-layout__sidebar\s*\{[\s\S]*box-shadow:/);
  assert.doesNotMatch(globalStyles, /\.app-layout\.is-project-workspace[\s\S]{0,600}transition:[^;]*width/);
});

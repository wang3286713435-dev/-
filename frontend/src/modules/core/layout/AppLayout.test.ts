import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(new URL('./AppLayout.vue', import.meta.url), 'utf8');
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

test('opens the global BIM collaboration menu at the validated Collab lobby', () => {
  assert.match(source, /@select="handleSidebarMenuSelect"/);
  assert.match(source, /item\.key === 'bim-collaboration'/);
  assert.match(source, /validateCollaborationLobbyUrl\(/);
  assert.match(source, /window\.location\.assign\(lobbyUrl\.toString\(\)\)/);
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

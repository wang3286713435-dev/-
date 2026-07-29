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

  assert.equal(captures.length, 4);
  assert.ok(checks.length >= 8);
  assert.match(source, /function clearSessionBoundUiState\(\)/);
  assert.match(source, /\(\) => authStore\.session\?\.accessToken/);
  assert.match(source, /favoriteProjects\.value = \[\]/);
  assert.match(source, /notifications\.value = \[\]/);
  assert.match(source, /globalSearchResult\.value = null/);
});

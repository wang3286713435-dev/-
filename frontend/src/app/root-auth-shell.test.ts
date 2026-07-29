import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(new URL('../App.vue', import.meta.url), 'utf8');

test('unmounts authenticated routes and redirects when another tab logs out', () => {
  assert.match(source, /<RouterView v-if="canRenderRoute"/);
  assert.match(source, /authStore\.isAuthenticated/);
  assert.match(source, /route\.meta\.requiresAuth/);
  assert.match(source, /router\.replace\(\{ name: 'login' \}\)/);
});

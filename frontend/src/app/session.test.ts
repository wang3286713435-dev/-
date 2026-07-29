import assert from 'node:assert/strict';
import test from 'node:test';

import {
  sessionTokensFromResponse,
  subscribeSession,
  readSession,
  writeSession,
  type SessionTokens
} from './session';

function installWindowStorage() {
  const values = new Map<string, string>();
  const localStorage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key)
  };
  Object.defineProperty(globalThis, 'window', {
    configurable: true,
    value: { localStorage }
  });
  return values;
}

function installWindowWithStorageEvents() {
  const values = new Map<string, string>();
  let storageListener: ((event: { key: string | null; newValue: string | null }) => void) | null = null;
  Object.defineProperty(globalThis, 'window', {
    configurable: true,
    value: {
      localStorage: {
        getItem: (key: string) => values.get(key) ?? null,
        setItem: (key: string, value: string) => values.set(key, value),
        removeItem: (key: string) => values.delete(key)
      },
      addEventListener: (type: string, listener: typeof storageListener) => {
        if (type === 'storage') storageListener = listener;
      }
    }
  });
  return {
    dispatchStorage(newValue: string | null) {
      storageListener?.({ key: 'delivery-platform/session', newValue });
    }
  };
}

test('maps both token expiries into the persisted session shape', () => {
  const session = sessionTokensFromResponse({
    accessToken: 'access-1',
    accessTokenExpiresAt: '2026-07-28T08:15:00Z',
    refreshToken: 'refresh-1',
    refreshTokenExpiresAt: '2026-08-27T08:00:00Z',
    currentProjectId: 503
  });

  assert.deepEqual(session, {
    accessToken: 'access-1',
    accessTokenExpiresAt: '2026-07-28T08:15:00Z',
    refreshToken: 'refresh-1',
    refreshTokenExpiresAt: '2026-08-27T08:00:00Z',
    currentProjectId: 503
  });
});

test('notifies the active store when a background refresh replaces the session', () => {
  installWindowStorage();
  const updates: Array<SessionTokens | null> = [];
  const stop = subscribeSession((session) => updates.push(session));
  const refreshed = sessionTokensFromResponse({
    accessToken: 'access-2',
    accessTokenExpiresAt: '2026-07-28T08:30:00Z',
    refreshToken: 'refresh-2',
    refreshTokenExpiresAt: '2026-08-27T08:00:00Z',
    currentProjectId: 503
  });

  writeSession(refreshed);
  writeSession(null);
  stop();
  writeSession(refreshed);

  assert.deepEqual(updates, [refreshed, null]);
});

test('rejects a legacy session that has no token expiry evidence', () => {
  const values = installWindowStorage();
  values.set('delivery-platform/session', JSON.stringify({
    accessToken: 'legacy-access',
    refreshToken: 'legacy-refresh',
    currentProjectId: 503
  }));

  assert.equal(readSession(), null);
  assert.equal(values.has('delivery-platform/session'), false);
});

test('rejects an incomplete token rotation response before it can be persisted', () => {
  assert.throws(
    () => sessionTokensFromResponse({
      accessToken: 'access-incomplete',
      accessTokenExpiresAt: '',
      refreshToken: 'refresh-incomplete',
      refreshTokenExpiresAt: 'not-a-date',
      currentProjectId: 503
    }),
    /令牌响应缺少有效期/
  );
});

test('notifies the active store when corrupted persisted session data is discarded', () => {
  const values = installWindowStorage();
  const updates: Array<SessionTokens | null> = [];
  const stop = subscribeSession((session) => updates.push(session));
  values.set('delivery-platform/session', '{invalid-json');

  assert.equal(readSession(), null);
  stop();

  assert.deepEqual(updates, [null]);
});

test('publishes a token rotation received from another browser tab', () => {
  const browser = installWindowWithStorageEvents();
  const updates: Array<SessionTokens | null> = [];
  const stop = subscribeSession((session) => updates.push(session));
  const replacement = {
    accessToken: 'access-other-tab',
    accessTokenExpiresAt: '2099-07-28T09:00:00Z',
    refreshToken: 'refresh-other-tab',
    refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
    currentProjectId: 504
  };

  browser.dispatchStorage(JSON.stringify(replacement));
  browser.dispatchStorage(null);
  stop();

  assert.deepEqual(updates, [replacement, null]);
});

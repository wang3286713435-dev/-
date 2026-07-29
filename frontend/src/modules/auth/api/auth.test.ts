import assert from 'node:assert/strict';
import test from 'node:test';

import type { AxiosAdapter, AxiosResponse } from 'axios';

import { http } from '@/app/http';
import { refreshSession, revokeAllSessions, switchProject } from './auth';

function installWindowStorage() {
  Object.defineProperty(globalThis, 'window', {
    configurable: true,
    value: {
      localStorage: {
        getItem: () => null,
        setItem: () => undefined,
        removeItem: () => undefined
      }
    }
  });
}

test('sends the current refresh token when switching projects', async () => {
  installWindowStorage();
  const originalAdapter = http.defaults.adapter;
  let requestBody: unknown;
  const adapter: AxiosAdapter = async (config) => {
    requestBody = typeof config.data === 'string'
      ? JSON.parse(config.data) as unknown
      : config.data;
    return {
      data: {
        code: 'SUCCESS',
        message: 'success',
        data: {
          tokenType: 'Bearer',
          accessToken: 'access-next',
          accessTokenExpiresAt: '2026-07-28T09:00:00Z',
          refreshToken: 'refresh-next',
          refreshTokenExpiresAt: '2026-08-27T09:00:00Z',
          currentProjectId: 504
        },
        traceId: 'trace-1',
        timestamp: '2026-07-28T08:00:00Z'
      },
      status: 200,
      statusText: 'OK',
      headers: {},
      config
    } satisfies AxiosResponse;
  };
  http.defaults.adapter = adapter;

  try {
    await switchProject(504, 'refresh-current');
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.deepEqual(requestBody, { refreshToken: 'refresh-current' });
});

test('exchanges one refresh token for a complete replacement token pair', async () => {
  installWindowStorage();
  const originalAdapter = http.defaults.adapter;
  let requestUrl = '';
  let requestBody: unknown;
  const adapter: AxiosAdapter = async (config) => {
    requestUrl = config.url ?? '';
    requestBody = typeof config.data === 'string'
      ? JSON.parse(config.data) as unknown
      : config.data;
    return {
      data: {
        code: 'SUCCESS',
        message: 'success',
        data: {
          tokenType: 'Bearer',
          accessToken: 'access-next',
          accessTokenExpiresAt: '2026-07-28T09:00:00Z',
          refreshToken: 'refresh-next',
          refreshTokenExpiresAt: '2026-08-27T09:00:00Z',
          currentProjectId: 503
        },
        traceId: 'trace-2',
        timestamp: '2026-07-28T08:00:00Z'
      },
      status: 200,
      statusText: 'OK',
      headers: {},
      config
    } satisfies AxiosResponse;
  };
  http.defaults.adapter = adapter;

  try {
    const response = await refreshSession('refresh-current');
    assert.equal(response.accessTokenExpiresAt, '2026-07-28T09:00:00Z');
    assert.equal(response.refreshTokenExpiresAt, '2026-08-27T09:00:00Z');
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(requestUrl, '/api/core/auth/refresh');
  assert.deepEqual(requestBody, { refreshToken: 'refresh-current' });
});

test('revokes every session through the account-wide endpoint', async () => {
  installWindowStorage();
  const originalAdapter = http.defaults.adapter;
  let requestUrl = '';
  let requestMethod = '';
  const adapter: AxiosAdapter = async (config) => {
    requestUrl = config.url ?? '';
    requestMethod = config.method ?? '';
    return {
      data: {
        code: 'SUCCESS',
        message: 'success',
        data: null,
        traceId: 'trace-revoke-all',
        timestamp: '2026-07-28T08:00:00Z'
      },
      status: 200,
      statusText: 'OK',
      headers: {},
      config
    } satisfies AxiosResponse;
  };
  http.defaults.adapter = adapter;

  try {
    await revokeAllSessions();
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(requestMethod, 'post');
  assert.equal(requestUrl, '/api/core/me/sessions:revoke-all');
});

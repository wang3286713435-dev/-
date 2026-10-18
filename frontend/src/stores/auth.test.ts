import assert from 'node:assert/strict';
import test from 'node:test';

import { createPinia, setActivePinia } from 'pinia';
import type { AxiosAdapter } from 'axios';

import { http } from '@/app/http';
import { readSession, writeSession } from '@/app/session';
import { useAuthStore } from './auth';

type StorageListener = (
  event: { key: string | null; newValue: string | null }
) => void;
let storageListener: StorageListener | null = null;

function installWindowStorage() {
  const values = new Map<string, string>();
  Object.defineProperty(globalThis, 'window', {
    configurable: true,
    value: {
      localStorage: {
        getItem: (key: string) => values.get(key) ?? null,
        setItem: (key: string, value: string) => values.set(key, value),
        removeItem: (key: string) => values.delete(key)
      },
      addEventListener: (type: string, listener: StorageListener) => {
        if (type === 'storage') storageListener = listener;
      },
      dispatchEvent: () => true
    }
  });
  return {
    dispatchStorage(session: Record<string, unknown> | null) {
      const newValue = session === null ? null : JSON.stringify(session);
      if (newValue === null) values.delete('delivery-platform/session');
      else values.set('delivery-platform/session', newValue);
      storageListener?.({
        key: 'delivery-platform/session',
        newValue
      });
    }
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((resolvePromise) => {
    resolve = resolvePromise;
  });
  return { promise, resolve };
}

function accessToken(claims: {
  sid: string;
  sub: string;
  authVersion: number;
  projectId: number | null;
  jti: string;
}) {
  const encode = (value: unknown) => Buffer
    .from(JSON.stringify(value))
    .toString('base64url');
  return [
    encode({ alg: 'HS256', typ: 'JWT' }),
    encode({ ...claims, tokenType: 'ACCESS' }),
    'test-signature'
  ].join('.');
}

test('keeps Pinia session state synchronized with a background token rotation', () => {
  installWindowStorage();
  writeSession({
    accessToken: 'access-old',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-old',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();

  writeSession({
    accessToken: 'access-new',
    accessTokenExpiresAt: '2099-07-28T09:00:00Z',
    refreshToken: 'refresh-new',
    refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
    currentProjectId: 503
  });

  assert.equal(auth.session?.accessToken, 'access-new');
  assert.equal(auth.session?.refreshToken, 'refresh-new');
});

test('discards an old project profile when the persisted session changes project', async () => {
  installWindowStorage();
  writeSession({
    accessToken: 'access-project-503',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-project-503',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  http.defaults.adapter = async (config) => ({
    data: {
      code: 'SUCCESS',
      message: 'success',
      data: {
        userId: 1,
        username: 'admin',
        displayName: '管理员',
        phoneNumber: null,
        departmentName: null,
        lastLoginAt: null,
        currentProject: {
          id: 503,
          code: 'P503',
          name: '项目 503',
          industryType: 'BUILDING',
          status: 'ACTIVE',
          projectManagerName: null,
          roleCode: 'PROJECT_ADMIN',
          roleName: '项目管理员'
        },
        projects: [],
        permissions: [],
        menus: []
      },
      traceId: 'trace-me-project-503',
      timestamp: '2026-07-28T08:00:00Z'
    },
    status: 200,
    statusText: 'OK',
    headers: {},
    config
  });

  try {
    await auth.loadCurrentUser();
  } finally {
    http.defaults.adapter = originalAdapter;
  }
  assert.equal(auth.currentUser?.currentProject?.id, 503);

  writeSession({
    accessToken: 'access-project-504',
    accessTokenExpiresAt: '2099-07-28T09:00:00Z',
    refreshToken: 'refresh-project-504',
    refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
    currentProjectId: 504
  });

  assert.equal(auth.currentUser, null);
  assert.equal(auth.currentProjectId, 504);
  assert.equal(auth.bootstrapped, false);
});

test('discards an old profile when another tab replaces the login in the same project', async () => {
  const browser = installWindowStorage();
  writeSession({
    accessToken: 'access-user-a',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-user-a',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  http.defaults.adapter = async (config) => ({
    data: {
      code: 'SUCCESS',
      message: 'success',
      data: {
        userId: 1,
        username: 'user-a',
        displayName: '员工 A',
        phoneNumber: null,
        departmentName: null,
        lastLoginAt: null,
        currentProject: {
          id: 503,
          code: 'P503',
          name: '项目 503',
          industryType: 'BUILDING',
          status: 'ACTIVE',
          projectManagerName: null,
          roleCode: 'PROJECT_MEMBER',
          roleName: '项目成员'
        },
        projects: [],
        permissions: [],
        menus: []
      },
      traceId: 'trace-user-a',
      timestamp: '2026-07-28T08:00:00Z'
    },
    status: 200,
    statusText: 'OK',
    headers: {},
    config
  });

  try {
    await auth.loadCurrentUser();
  } finally {
    http.defaults.adapter = originalAdapter;
  }
  assert.equal(auth.currentUser?.username, 'user-a');

  browser.dispatchStorage({
    accessToken: 'access-user-b',
    accessTokenExpiresAt: '2099-07-28T09:00:00Z',
    refreshToken: 'refresh-user-b',
    refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
    currentProjectId: 503
  });

  assert.equal(auth.session?.accessToken, 'access-user-b');
  assert.equal(auth.currentUser, null);
  assert.equal(auth.bootstrapped, false);
});

test('clears authenticated store state when another tab logs out', () => {
  const browser = installWindowStorage();
  writeSession({
    accessToken: 'access-current',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-current',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();

  browser.dispatchStorage(null);

  assert.equal(auth.session, null);
  assert.equal(auth.currentUser, null);
  assert.equal(auth.isAuthenticated, false);
  assert.equal(auth.bootstrapped, true);
});

test('logs out the current terminal and clears local and Pinia session state', async () => {
  installWindowStorage();
  writeSession({
    accessToken: 'access-current',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-current',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  let logoutCalls = 0;
  let authorization: unknown;
  const adapter: AxiosAdapter = async (config) => {
    logoutCalls += 1;
    authorization = config.headers?.Authorization;
    return {
      data: {
        code: 'SUCCESS',
        message: 'success',
        data: null,
        traceId: 'trace-logout',
        timestamp: '2026-07-28T08:00:00Z'
      },
      status: 200,
      statusText: 'OK',
      headers: {},
      config
    };
  };
  http.defaults.adapter = adapter;

  try {
    await auth.signOut();
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(logoutCalls, 1);
  assert.equal(authorization, 'Bearer access-current');
  assert.equal(readSession(), null);
  assert.equal(auth.session, null);
  assert.equal(auth.isAuthenticated, false);
});

test('revokes all terminals and clears the current local session', async () => {
  installWindowStorage();
  writeSession({
    accessToken: 'access-current',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-current',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  let requestUrl = '';
  const adapter: AxiosAdapter = async (config) => {
    requestUrl = config.url ?? '';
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
    };
  };
  http.defaults.adapter = adapter;

  try {
    await auth.revokeEverySession();
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(requestUrl, '/api/core/me/sessions:revoke-all');
  assert.equal(readSession(), null);
  assert.equal(auth.session, null);
  assert.equal(auth.currentUser, null);
  assert.equal(auth.isAuthenticated, false);
});

test('replaces the complete token pair atomically after switching projects', async () => {
  installWindowStorage();
  const project503AccessToken = accessToken({
    sid: 'sid-project-switch',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-project-503'
  });
  const project504AccessToken = accessToken({
    sid: 'sid-project-switch',
    sub: '17',
    authVersion: 4,
    projectId: 504,
    jti: 'access-project-504'
  });
  writeSession({
    accessToken: project503AccessToken,
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-project-503',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  const observed: Array<{ url: string; body: unknown; authorization: unknown }> = [];
  const adapter: AxiosAdapter = async (config) => {
    const url = config.url ?? '';
    observed.push({
      url,
      body: typeof config.data === 'string'
        ? JSON.parse(config.data) as unknown
        : config.data,
      authorization: config.headers?.Authorization
    });
    if (url.endsWith(':switch')) {
      return {
        data: {
          code: 'SUCCESS',
          message: 'success',
          data: {
            tokenType: 'Bearer',
            accessToken: project504AccessToken,
            accessTokenExpiresAt: '2099-07-28T09:00:00Z',
            refreshToken: 'refresh-project-504',
            refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
            currentProjectId: 504
          },
          traceId: 'trace-switch',
          timestamp: '2026-07-28T08:00:00Z'
        },
        status: 200,
        statusText: 'OK',
        headers: {},
        config
      };
    }
    return {
      data: {
        code: 'SUCCESS',
        message: 'success',
        data: {
          userId: 1,
          username: 'admin',
          displayName: '管理员',
          phoneNumber: null,
          departmentName: null,
          lastLoginAt: null,
          currentProject: {
            id: 504,
            code: 'P504',
            name: '项目 504',
            industryType: 'BUILDING',
            status: 'ACTIVE',
            projectManagerName: null,
            roleCode: 'PROJECT_ADMIN',
            roleName: '项目管理员'
          },
          projects: [],
          permissions: [],
          menus: []
        },
        traceId: 'trace-me',
        timestamp: '2026-07-28T08:00:01Z'
      },
      status: 200,
      statusText: 'OK',
      headers: {},
      config
    };
  };
  http.defaults.adapter = adapter;

  try {
    await auth.changeProject(504);
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.deepEqual(observed[0], {
    url: '/api/core/projects/504:switch',
    body: { refreshToken: 'refresh-project-503' },
    authorization: `Bearer ${project503AccessToken}`
  });
  assert.equal(observed[1]?.authorization, `Bearer ${project504AccessToken}`);
  assert.deepEqual(readSession(), {
    accessToken: project504AccessToken,
    accessTokenExpiresAt: '2099-07-28T09:00:00Z',
    refreshToken: 'refresh-project-504',
    refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
    currentProjectId: 504
  });
  assert.equal(auth.currentProjectId, 504);
});

test('unsubscribes a disposed Pinia store from later session changes', () => {
  installWindowStorage();
  writeSession({
    accessToken: 'access-before-dispose',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-before-dispose',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  auth.$dispose();

  writeSession({
    accessToken: 'access-after-dispose',
    accessTokenExpiresAt: '2099-07-28T09:00:00Z',
    refreshToken: 'refresh-after-dispose',
    refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
    currentProjectId: 504
  });

  assert.equal(auth.session?.accessToken, 'access-before-dispose');
});

test('does not let a late project-switch response overwrite a newer login', async () => {
  installWindowStorage();
  const project503AccessToken = accessToken({
    sid: 'sid-old-login',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-project-503'
  });
  const newLoginAccessToken = accessToken({
    sid: 'sid-new-login',
    sub: '23',
    authVersion: 9,
    projectId: 700,
    jti: 'access-new-login'
  });
  writeSession({
    accessToken: project503AccessToken,
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-project-503',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  const switchStarted = deferred<void>();
  const releaseSwitch = deferred<void>();
  let currentUserCalls = 0;
  const adapter: AxiosAdapter = async (config) => {
    if ((config.url ?? '').endsWith(':switch')) {
      switchStarted.resolve();
      await releaseSwitch.promise;
      return {
        data: {
          code: 'SUCCESS',
          message: 'success',
          data: {
            tokenType: 'Bearer',
            accessToken: accessToken({
              sid: 'sid-old-login',
              sub: '17',
              authVersion: 4,
              projectId: 504,
              jti: 'access-late-switch'
            }),
            accessTokenExpiresAt: '2099-07-28T09:00:00Z',
            refreshToken: 'refresh-late-switch',
            refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
            currentProjectId: 504
          },
          traceId: 'trace-late-switch',
          timestamp: '2026-07-28T08:00:01Z'
        },
        status: 200,
        statusText: 'OK',
        headers: {},
        config
      };
    }
    currentUserCalls += 1;
    throw new Error('stale switch must not load the user profile');
  };
  http.defaults.adapter = adapter;

  try {
    const switching = auth.changeProject(504);
    await switchStarted.promise;
    writeSession({
      accessToken: newLoginAccessToken,
      accessTokenExpiresAt: '2099-07-28T09:30:00Z',
      refreshToken: 'refresh-new-login',
      refreshTokenExpiresAt: '2099-08-27T09:30:00Z',
      currentProjectId: 700
    });
    releaseSwitch.resolve();
    await assert.rejects(switching, /登录或项目上下文已变更/);
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(currentUserCalls, 0);
  assert.equal(readSession()?.accessToken, newLoginAccessToken);
  assert.equal(auth.session?.currentProjectId, 700);
});

test('serializes concurrent project switches so they never consume one refresh token twice', async () => {
  installWindowStorage();
  writeSession({
    accessToken: accessToken({
      sid: 'sid-concurrent-switches',
      sub: '17',
      authVersion: 4,
      projectId: 503,
      jti: 'access-project-503'
    }),
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-project-503',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  const firstSwitchStarted = deferred<void>();
  const releaseFirstSwitch = deferred<void>();
  const switchBodies: string[] = [];
  let activeSwitches = 0;
  let maximumActiveSwitches = 0;
  const adapter: AxiosAdapter = async (config) => {
    const url = config.url ?? '';
    if (url.endsWith(':switch')) {
      activeSwitches += 1;
      maximumActiveSwitches = Math.max(maximumActiveSwitches, activeSwitches);
      const body = typeof config.data === 'string'
        ? JSON.parse(config.data) as { refreshToken: string }
        : config.data as { refreshToken: string };
      switchBodies.push(body.refreshToken);
      const projectId = url.includes('/504:') ? 504 : 505;
      if (projectId === 504) {
        firstSwitchStarted.resolve();
        await releaseFirstSwitch.promise;
      }
      activeSwitches -= 1;
      return {
        data: {
          code: 'SUCCESS',
          message: 'success',
          data: {
            tokenType: 'Bearer',
            accessToken: accessToken({
              sid: 'sid-concurrent-switches',
              sub: '17',
              authVersion: 4,
              projectId,
              jti: `access-project-${projectId}`
            }),
            accessTokenExpiresAt: '2099-07-28T09:00:00Z',
            refreshToken: `refresh-project-${projectId}`,
            refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
            currentProjectId: projectId
          },
          traceId: `trace-switch-${projectId}`,
          timestamp: '2026-07-28T08:00:01Z'
        },
        status: 200,
        statusText: 'OK',
        headers: {},
        config
      };
    }
    const projectId = readSession()?.currentProjectId ?? 503;
    return {
      data: {
        code: 'SUCCESS',
        message: 'success',
        data: {
          userId: 1,
          username: 'admin',
          displayName: '管理员',
          phoneNumber: null,
          departmentName: null,
          lastLoginAt: null,
          currentProject: {
            id: projectId,
            code: `P${projectId}`,
            name: `项目 ${projectId}`,
            industryType: 'BUILDING',
            status: 'ACTIVE',
            projectManagerName: null,
            roleCode: 'PROJECT_ADMIN',
            roleName: '项目管理员'
          },
          projects: [],
          permissions: [],
          menus: []
        },
        traceId: 'trace-me',
        timestamp: '2026-07-28T08:00:02Z'
      },
      status: 200,
      statusText: 'OK',
      headers: {},
      config
    };
  };
  http.defaults.adapter = adapter;

  try {
    const first = auth.changeProject(504);
    await firstSwitchStarted.promise;
    const second = auth.changeProject(505);
    await new Promise((resolve) => setTimeout(resolve, 5));
    assert.equal(switchBodies.length, 1);
    releaseFirstSwitch.resolve();
    await Promise.all([first, second]);
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(maximumActiveSwitches, 1);
  assert.deepEqual(switchBodies, [
    'refresh-project-503',
    'refresh-project-504'
  ]);
  assert.equal(readSession()?.currentProjectId, 505);
});

test('invalidates older successful requests as soon as current-terminal logout starts', async () => {
  installWindowStorage();
  writeSession({
    accessToken: 'access-current',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-current',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  const oldRequestStarted = deferred<void>();
  const releaseOldRequest = deferred<void>();
  const logoutStarted = deferred<void>();
  const releaseLogout = deferred<void>();
  http.defaults.adapter = async (config) => {
    if (config.url === '/api/core/auth/logout') {
      logoutStarted.resolve();
      await releaseLogout.promise;
      return {
        data: {
          code: 'SUCCESS',
          message: 'success',
          data: null,
          traceId: 'trace-logout',
          timestamp: '2026-07-28T08:00:01Z'
        },
        status: 200,
        statusText: 'OK',
        headers: {},
        config
      };
    }
    oldRequestStarted.resolve();
    await releaseOldRequest.promise;
    return {
      data: {
        code: 'SUCCESS',
        message: 'success',
        data: { projectId: 503 },
        traceId: 'trace-old-success',
        timestamp: '2026-07-28T08:00:00Z'
      },
      status: 200,
      statusText: 'OK',
      headers: {},
      config
    };
  };

  try {
    const oldRequest = http.get('/api/protected/slow-success');
    await oldRequestStarted.promise;
    const signingOut = auth.signOut();
    await logoutStarted.promise;
    releaseOldRequest.resolve();
    await assert.rejects(oldRequest, /登录或项目上下文已变更/);
    releaseLogout.resolve();
    await signingOut;
  } finally {
    http.defaults.adapter = originalAdapter;
  }
});

test('clears the local session even when the revoke-all response is lost', async () => {
  installWindowStorage();
  writeSession({
    accessToken: 'access-current',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-current',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  http.defaults.adapter = async () => {
    throw new Error('response lost');
  };

  try {
    await assert.rejects(auth.revokeEverySession(), /response lost/);
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(readSession(), null);
  assert.equal(auth.session, null);
  assert.equal(auth.currentUser, null);
  assert.equal(auth.isAuthenticated, false);
});

test('a queued project switch never executes under an account that logged in later', async () => {
  installWindowStorage();
  writeSession({
    accessToken: accessToken({
      sid: 'sid-user-a',
      sub: '17',
      authVersion: 4,
      projectId: 503,
      jti: 'access-user-a-project-503'
    }),
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-user-a-project-503',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  const firstSwitchStarted = deferred<void>();
  const releaseFirstSwitch = deferred<void>();
  const switchUrls: string[] = [];
  http.defaults.adapter = async (config) => {
    const url = config.url ?? '';
    switchUrls.push(url);
    if (url.includes('/504:')) {
      firstSwitchStarted.resolve();
      await releaseFirstSwitch.promise;
    }
    const projectId = url.includes('/504:') ? 504 : 505;
    return {
      data: {
        code: 'SUCCESS',
        message: 'success',
        data: {
          tokenType: 'Bearer',
          accessToken: accessToken({
            sid: url.includes('/504:') ? 'sid-user-a' : 'sid-user-b',
            sub: url.includes('/504:') ? '17' : '23',
            authVersion: url.includes('/504:') ? 4 : 9,
            projectId,
            jti: `access-project-${projectId}`
          }),
          accessTokenExpiresAt: '2099-07-28T09:00:00Z',
          refreshToken: `refresh-project-${projectId}`,
          refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
          currentProjectId: projectId
        },
        traceId: `trace-switch-${projectId}`,
        timestamp: '2026-07-28T08:00:01Z'
      },
      status: 200,
      statusText: 'OK',
      headers: {},
      config
    };
  };

  try {
    const first = auth.changeProject(504);
    await firstSwitchStarted.promise;
    const queued = auth.changeProject(505);
    writeSession({
      accessToken: accessToken({
        sid: 'sid-user-b',
        sub: '23',
        authVersion: 9,
        projectId: 700,
        jti: 'access-user-b-project-700'
      }),
      accessTokenExpiresAt: '2099-07-28T09:30:00Z',
      refreshToken: 'refresh-user-b-project-700',
      refreshTokenExpiresAt: '2099-08-27T09:30:00Z',
      currentProjectId: 700
    });
    releaseFirstSwitch.resolve();

    const results = await Promise.allSettled([first, queued]);
    assert.equal(results.every((result) => result.status === 'rejected'), true);
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.deepEqual(switchUrls, ['/api/core/projects/504:switch']);
  assert.equal(readSession()?.currentProjectId, 700);
});

test('invalidates older successful requests as soon as a new login starts', async () => {
  installWindowStorage();
  writeSession({
    accessToken: 'access-old-login',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-old-login',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  const oldRequestStarted = deferred<void>();
  const releaseOldRequest = deferred<void>();
  const loginStarted = deferred<void>();
  const releaseLogin = deferred<void>();
  http.defaults.adapter = async (config) => {
    if (config.url === '/api/core/auth/login') {
      loginStarted.resolve();
      await releaseLogin.promise;
      return {
        data: {
          code: 'SUCCESS',
          message: 'success',
          data: {
            tokenType: 'Bearer',
            accessToken: 'access-new-login',
            accessTokenExpiresAt: '2099-07-28T09:00:00Z',
            refreshToken: 'refresh-new-login',
            refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
            currentProjectId: 700
          },
          traceId: 'trace-login',
          timestamp: '2026-07-28T08:00:01Z'
        },
        status: 200,
        statusText: 'OK',
        headers: {},
        config
      };
    }
    oldRequestStarted.resolve();
    await releaseOldRequest.promise;
    return {
      data: { owner: 'old-login' },
      status: 200,
      statusText: 'OK',
      headers: {},
      config
    };
  };

  try {
    const oldRequest = http.get('/api/protected/slow-success');
    await oldRequestStarted.promise;
    const signingIn = auth.signIn('user-b', 'password');
    await loginStarted.promise;
    releaseOldRequest.resolve();
    await assert.rejects(oldRequest, /登录或项目上下文已变更/);
    releaseLogin.resolve();
    await signingIn;
  } finally {
    http.defaults.adapter = originalAdapter;
  }
});

test('clears the active session after changing the current password', async () => {
  installWindowStorage();
  writeSession({
    accessToken: 'access-current',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-current',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  let requestBody: unknown;
  http.defaults.adapter = async (config) => {
    requestBody = typeof config.data === 'string'
      ? JSON.parse(config.data) as unknown
      : config.data;
    return {
      data: {
        code: 'SUCCESS',
        message: 'success',
        data: null,
        traceId: 'trace-password-change',
        timestamp: '2026-07-28T08:00:01Z'
      },
      status: 200,
      statusText: 'OK',
      headers: {},
      config
    };
  };

  try {
    await auth.changePassword('old-password', 'new-password');
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.deepEqual(requestBody, {
    currentPassword: 'old-password',
    newPassword: 'new-password'
  });
  assert.equal(readSession(), null);
  assert.equal(auth.isAuthenticated, false);
});

test('reset invalidates a pending login even when no session is persisted yet', async () => {
  installWindowStorage();
  setActivePinia(createPinia());
  const auth = useAuthStore();
  const originalAdapter = http.defaults.adapter;
  const loginStarted = deferred<void>();
  const releaseLogin = deferred<void>();
  http.defaults.adapter = async (config) => {
    loginStarted.resolve();
    await releaseLogin.promise;
    return {
      data: {
        code: 'SUCCESS',
        message: 'success',
        data: {
          tokenType: 'Bearer',
          accessToken: 'access-late-login',
          accessTokenExpiresAt: '2099-07-28T09:00:00Z',
          refreshToken: 'refresh-late-login',
          refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
          currentProjectId: 503
        },
        traceId: 'trace-late-login',
        timestamp: '2026-07-28T08:00:01Z'
      },
      status: 200,
      statusText: 'OK',
      headers: {},
      config
    };
  };

  try {
    const signingIn = auth.signIn('user-a', 'password');
    await loginStarted.promise;
    auth.reset();
    releaseLogin.resolve();
    await assert.rejects(signingIn, /登录或项目上下文已变更/);
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(readSession(), null);
  assert.equal(auth.isAuthenticated, false);
});

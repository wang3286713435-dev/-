import assert from 'node:assert/strict';
import test from 'node:test';

import {
  AxiosError,
  type AxiosAdapter,
  type AxiosRequestConfig,
  type AxiosResponse
} from 'axios';

import { ApiRequestError, http } from './http';
import { readSession, writeSession } from './session';
import { switchProject } from '@/modules/auth/api/auth';

function installBrowser() {
  const values = new Map<string, string>();
  const redirects: string[] = [];
  Object.defineProperty(globalThis, 'window', {
    configurable: true,
    value: {
      localStorage: {
        getItem: (key: string) => values.get(key) ?? null,
        setItem: (key: string, value: string) => values.set(key, value),
        removeItem: (key: string) => values.delete(key)
      },
      location: {
        pathname: '/projects/503',
        search: '',
        hash: '',
        assign: (url: string) => redirects.push(url)
      }
    }
  });
  return { redirects };
}

function response(
  config: AxiosRequestConfig,
  status: number,
  data: unknown
): AxiosResponse {
  return {
    config,
    data,
    status,
    statusText: status === 200 ? 'OK' : 'Unauthorized',
    headers: {}
  } as AxiosResponse;
}

function unauthorized(config: AxiosRequestConfig) {
  const rejected = response(config, 401, {
    code: 'CORE_UNAUTHORIZED',
    message: '登录状态已失效',
    data: null,
    traceId: 'trace-401',
    timestamp: '2026-07-28T08:00:00Z'
  });
  return Promise.reject(new AxiosError(
    'Request failed with status code 401',
    AxiosError.ERR_BAD_REQUEST,
    config,
    undefined,
    rejected
  ));
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

test('preserves backend error code and status for authorization conflicts', async () => {
  installBrowser();
  const originalAdapter = http.defaults.adapter;
  http.defaults.adapter = async (config) => {
    const rejected = response(config, 409, {
      code: 'CORE_AUTHORIZATION_VERSION_CONFLICT',
      message: '员工权限已被其他操作更新，请刷新后重试',
      data: null,
      traceId: 'trace-conflict',
      timestamp: '2026-08-01T00:00:00Z'
    });
    return Promise.reject(new AxiosError(
      'Request failed with status code 409',
      AxiosError.ERR_BAD_REQUEST,
      config,
      undefined,
      rejected
    ));
  };

  try {
    await assert.rejects(http.post('/api/core/authorization-changes:commit'), (error) => {
      assert.ok(error instanceof ApiRequestError);
      assert.equal(error.apiCode, 'CORE_AUTHORIZATION_VERSION_CONFLICT');
      assert.equal(error.status, 409);
      assert.equal(error.traceId, 'trace-conflict');
      return true;
    });
  } finally {
    http.defaults.adapter = originalAdapter;
  }
});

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

test('shares one rotating refresh across concurrent 401 responses and replays each request once', async () => {
  installBrowser();
  const oldAccessToken = accessToken({
    sid: 'sid-shared-refresh',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-old'
  });
  const newAccessToken = accessToken({
    sid: 'sid-shared-refresh',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-new'
  });
  writeSession({
    accessToken: oldAccessToken,
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-old',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  let refreshCalls = 0;
  const requestCalls = new Map<string, number>();
  const adapter: AxiosAdapter = async (config) => {
    const url = config.url ?? '';
    if (url === '/api/core/auth/refresh') {
      refreshCalls += 1;
      await new Promise((resolve) => setTimeout(resolve, 5));
      return response(config, 200, {
        code: 'SUCCESS',
        message: 'success',
        data: {
          tokenType: 'Bearer',
          accessToken: newAccessToken,
          accessTokenExpiresAt: '2099-07-28T09:00:00Z',
          refreshToken: 'refresh-new',
          refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
          currentProjectId: 503
        },
        traceId: 'trace-refresh',
        timestamp: '2026-07-28T08:00:01Z'
      });
    }
    requestCalls.set(url, (requestCalls.get(url) ?? 0) + 1);
    if (config.headers?.Authorization !== `Bearer ${newAccessToken}`) {
      return unauthorized(config);
    }
    return response(config, 200, { url });
  };
  http.defaults.adapter = adapter;

  try {
    const results = await Promise.all([
      http.get('/api/protected/a'),
      http.get('/api/protected/b')
    ]);
    assert.deepEqual(results.map((item) => item.data), [
      { url: '/api/protected/a' },
      { url: '/api/protected/b' }
    ]);
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(refreshCalls, 1);
  assert.equal(requestCalls.get('/api/protected/a'), 2);
  assert.equal(requestCalls.get('/api/protected/b'), 2);
  assert.equal(readSession()?.accessToken, newAccessToken);
  assert.equal(readSession()?.refreshToken, 'refresh-new');
});

test('clears the session atomically and redirects once when the shared refresh fails', async () => {
  const { redirects } = installBrowser();
  writeSession({
    accessToken: 'access-old',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-old',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  let refreshCalls = 0;
  const adapter: AxiosAdapter = async (config) => {
    if (config.url === '/api/core/auth/refresh') {
      refreshCalls += 1;
      await new Promise((resolve) => setTimeout(resolve, 5));
    }
    return unauthorized(config);
  };
  http.defaults.adapter = adapter;

  try {
    const results = await Promise.allSettled([
      http.get('/api/protected/a'),
      http.get('/api/protected/b')
    ]);
    assert.equal(results.every((result) => result.status === 'rejected'), true);
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(refreshCalls, 1);
  assert.equal(readSession(), null);
  assert.deepEqual(redirects, [
    '/login?redirect=%2Fprojects%2F503'
  ]);
});

test('never refreshes or replays an original request more than once', async () => {
  const { redirects } = installBrowser();
  const oldAccessToken = accessToken({
    sid: 'sid-replay-once',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-old'
  });
  const newAccessToken = accessToken({
    sid: 'sid-replay-once',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-new'
  });
  writeSession({
    accessToken: oldAccessToken,
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-old',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  let refreshCalls = 0;
  let protectedCalls = 0;
  const adapter: AxiosAdapter = async (config) => {
    if (config.url === '/api/core/auth/refresh') {
      refreshCalls += 1;
      return response(config, 200, {
        code: 'SUCCESS',
        message: 'success',
        data: {
          tokenType: 'Bearer',
          accessToken: newAccessToken,
          accessTokenExpiresAt: '2099-07-28T09:00:00Z',
          refreshToken: 'refresh-new',
          refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
          currentProjectId: 503
        },
        traceId: 'trace-refresh-once',
        timestamp: '2026-07-28T08:00:01Z'
      });
    }
    protectedCalls += 1;
    return unauthorized(config);
  };
  http.defaults.adapter = adapter;

  try {
    await assert.rejects(
      http.get('/api/protected/still-unauthorized'),
      /登录已过期，请重新登录/
    );
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(refreshCalls, 1);
  assert.equal(protectedCalls, 2);
  assert.equal(readSession(), null);
  assert.equal(redirects.length, 1);
});

test('replays project switching with the refresh token that was just rotated', async () => {
  installBrowser();
  const oldAccessToken = accessToken({
    sid: 'sid-switch-refresh',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-old'
  });
  const refreshedAccessToken = accessToken({
    sid: 'sid-switch-refresh',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-refreshed'
  });
  writeSession({
    accessToken: oldAccessToken,
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-old',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  const switchBodies: Array<Record<string, unknown>> = [];
  const adapter: AxiosAdapter = async (config) => {
    if (config.url === '/api/core/auth/refresh') {
      return response(config, 200, {
        code: 'SUCCESS',
        message: 'success',
        data: {
          tokenType: 'Bearer',
          accessToken: refreshedAccessToken,
          accessTokenExpiresAt: '2099-07-28T09:00:00Z',
          refreshToken: 'refresh-refreshed',
          refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
          currentProjectId: 503
        },
        traceId: 'trace-refresh-switch',
        timestamp: '2026-07-28T08:00:01Z'
      });
    }
    const body = typeof config.data === 'string'
      ? JSON.parse(config.data) as Record<string, unknown>
      : config.data as Record<string, unknown>;
    switchBodies.push(body);
    if (switchBodies.length === 1) return unauthorized(config);
    return response(config, 200, {
      code: 'SUCCESS',
      message: 'success',
      data: {
        tokenType: 'Bearer',
        accessToken: 'access-switched',
        accessTokenExpiresAt: '2099-07-28T09:10:00Z',
        refreshToken: 'refresh-switched',
        refreshTokenExpiresAt: '2099-08-27T09:10:00Z',
        currentProjectId: 504
      },
      traceId: 'trace-switch',
      timestamp: '2026-07-28T08:00:02Z'
    });
  };
  http.defaults.adapter = adapter;

  try {
    await switchProject(504, 'refresh-old');
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.deepEqual(switchBodies, [
    { refreshToken: 'refresh-old' },
    { refreshToken: 'refresh-refreshed' }
  ]);
});

test('does not treat a protected URL containing a login path in its query as public', async () => {
  installBrowser();
  writeSession({
    accessToken: 'access-current',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-current',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  let authorization: unknown;
  http.defaults.adapter = async (config) => {
    authorization = config.headers?.Authorization;
    return response(config, 200, { ok: true });
  };

  try {
    await http.get('/api/protected?next=/api/core/auth/login');
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(authorization, 'Bearer access-current');
});

test('does not erase a newer session when a replay with an older access token is rejected', async () => {
  const { redirects } = installBrowser();
  const oldAccessToken = accessToken({
    sid: 'sid-racing-replay',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-old'
  });
  const refreshedAccessToken = accessToken({
    sid: 'sid-racing-replay',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-refreshed'
  });
  const projectSwitchedAccessToken = accessToken({
    sid: 'sid-racing-replay',
    sub: '17',
    authVersion: 4,
    projectId: 504,
    jti: 'access-project-switched'
  });
  writeSession({
    accessToken: oldAccessToken,
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-old',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  let protectedCalls = 0;
  const adapter: AxiosAdapter = async (config) => {
    if (config.url === '/api/core/auth/refresh') {
      return response(config, 200, {
        code: 'SUCCESS',
        message: 'success',
        data: {
          tokenType: 'Bearer',
          accessToken: refreshedAccessToken,
          accessTokenExpiresAt: '2099-07-28T09:00:00Z',
          refreshToken: 'refresh-refreshed',
          refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
          currentProjectId: 503
        },
        traceId: 'trace-refresh-race',
        timestamp: '2026-07-28T08:00:01Z'
      });
    }
    protectedCalls += 1;
    if (protectedCalls === 2) {
      writeSession({
        accessToken: projectSwitchedAccessToken,
        accessTokenExpiresAt: '2099-07-28T09:10:00Z',
        refreshToken: 'refresh-project-switched',
        refreshTokenExpiresAt: '2099-08-27T09:10:00Z',
        currentProjectId: 504
      });
    }
    return unauthorized(config);
  };
  http.defaults.adapter = adapter;

  try {
    await assert.rejects(http.get('/api/protected/racing-request'));
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(readSession()?.accessToken, projectSwitchedAccessToken);
  assert.equal(readSession()?.currentProjectId, 504);
  assert.deepEqual(redirects, []);
});

test('does not erase a newer login when an older refresh completes late', async () => {
  const { redirects } = installBrowser();
  writeSession({
    accessToken: 'access-old',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-old',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  const adapter: AxiosAdapter = async (config) => {
    if (config.url === '/api/core/auth/refresh') {
      writeSession({
        accessToken: 'access-new-login',
        accessTokenExpiresAt: '2099-07-28T09:30:00Z',
        refreshToken: 'refresh-new-login',
        refreshTokenExpiresAt: '2099-08-27T09:30:00Z',
        currentProjectId: 700
      });
      return response(config, 200, {
        code: 'SUCCESS',
        message: 'success',
        data: {
          tokenType: 'Bearer',
          accessToken: 'access-late-refresh',
          accessTokenExpiresAt: '2099-07-28T09:00:00Z',
          refreshToken: 'refresh-late-refresh',
          refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
          currentProjectId: 503
        },
        traceId: 'trace-late-refresh',
        timestamp: '2026-07-28T08:00:01Z'
      });
    }
    return unauthorized(config);
  };
  http.defaults.adapter = adapter;

  try {
    await assert.rejects(http.get('/api/protected/old-session'));
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(readSession()?.accessToken, 'access-new-login');
  assert.equal(readSession()?.currentProjectId, 700);
  assert.deepEqual(redirects, []);
});

test('does not erase a newer login when an older refresh is rejected late', async () => {
  const { redirects } = installBrowser();
  writeSession({
    accessToken: 'access-old',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-old',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  const adapter: AxiosAdapter = async (config) => {
    if (config.url === '/api/core/auth/refresh') {
      writeSession({
        accessToken: 'access-new-login',
        accessTokenExpiresAt: '2099-07-28T09:30:00Z',
        refreshToken: 'refresh-new-login',
        refreshTokenExpiresAt: '2099-08-27T09:30:00Z',
        currentProjectId: 700
      });
    }
    return unauthorized(config);
  };
  http.defaults.adapter = adapter;

  try {
    await assert.rejects(http.get('/api/protected/old-session'));
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(readSession()?.accessToken, 'access-new-login');
  assert.equal(readSession()?.currentProjectId, 700);
  assert.deepEqual(redirects, []);
});

test('replays a late old-token 401 with the current access token without refreshing twice', async () => {
  installBrowser();
  const oldAccessToken = accessToken({
    sid: 'sid-refresh-race',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-old'
  });
  const refreshedAccessToken = accessToken({
    sid: 'sid-refresh-race',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-refresh-1'
  });
  writeSession({
    accessToken: oldAccessToken,
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-old',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  const releaseLateResponse = deferred<void>();
  const lateRequestStarted = deferred<void>();
  let refreshCalls = 0;
  let lateCalls = 0;
  const adapter: AxiosAdapter = async (config) => {
    if (config.url === '/api/core/auth/refresh') {
      refreshCalls += 1;
      return response(config, 200, {
        code: 'SUCCESS',
        message: 'success',
        data: {
          tokenType: 'Bearer',
          accessToken: refreshedAccessToken,
          accessTokenExpiresAt: '2099-07-28T09:00:00Z',
          refreshToken: `refresh-refresh-${refreshCalls}`,
          refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
          currentProjectId: 503
        },
        traceId: 'trace-refresh-late-401',
        timestamp: '2026-07-28T08:00:01Z'
      });
    }
    if (config.url === '/api/protected/late') {
      lateCalls += 1;
      if (lateCalls === 1) {
        lateRequestStarted.resolve();
        await releaseLateResponse.promise;
        return unauthorized(config);
      }
      return response(config, 200, { access: config.headers?.Authorization });
    }
    if (config.headers?.Authorization !== `Bearer ${refreshedAccessToken}`) {
      return unauthorized(config);
    }
    return response(config, 200, { ok: true });
  };
  http.defaults.adapter = adapter;

  try {
    const lateRequest = http.get('/api/protected/late');
    await lateRequestStarted.promise;
    // The trigger completes the first refresh before the delayed 401 arrives.
    const trigger = await http.get('/api/protected/refresh-trigger');
    assert.deepEqual(trigger.data, { ok: true });
    releaseLateResponse.resolve();
    const late = await lateRequest;
    assert.equal(late.data.access, `Bearer ${refreshedAccessToken}`);
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(refreshCalls, 1);
  assert.equal(lateCalls, 2);
});

test('keeps a still-valid refresh token when the refresh request loses the network', async () => {
  const { redirects } = installBrowser();
  writeSession({
    accessToken: 'access-old',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-still-valid',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  const adapter: AxiosAdapter = async (config) => {
    if (config.url === '/api/core/auth/refresh') {
      return Promise.reject(new AxiosError(
        'Network Error',
        AxiosError.ERR_NETWORK,
        config
      ));
    }
    return unauthorized(config);
  };
  http.defaults.adapter = adapter;

  try {
    await assert.rejects(
      http.get('/api/protected/network-interrupted'),
      /Network Error/
    );
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(readSession()?.refreshToken, 'refresh-still-valid');
  assert.deepEqual(redirects, []);
});

test('keeps a still-valid refresh token when the refresh service returns 503', async () => {
  const { redirects } = installBrowser();
  writeSession({
    accessToken: 'access-old',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-still-valid',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  const adapter: AxiosAdapter = async (config) => {
    if (config.url === '/api/core/auth/refresh') {
      const unavailable = response(config, 503, {
        code: 'CORE_TEMPORARILY_UNAVAILABLE',
        message: '认证服务暂时不可用',
        data: null,
        traceId: 'trace-refresh-503',
        timestamp: '2026-07-28T08:00:02Z'
      });
      return Promise.reject(new AxiosError(
        'Request failed with status code 503',
        AxiosError.ERR_BAD_RESPONSE,
        config,
        undefined,
        unavailable
      ));
    }
    return unauthorized(config);
  };
  http.defaults.adapter = adapter;

  try {
    await assert.rejects(
      http.get('/api/protected/refresh-service-down'),
      /认证服务暂时不可用/
    );
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(readSession()?.refreshToken, 'refresh-still-valid');
  assert.deepEqual(redirects, []);
});

test('rejects a successful response from an older login generation', async () => {
  installBrowser();
  writeSession({
    accessToken: 'access-user-a',
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-user-a',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  const requestStarted = deferred<void>();
  const releaseResponse = deferred<void>();
  http.defaults.adapter = async (config) => {
    requestStarted.resolve();
    await releaseResponse.promise;
    return response(config, 200, { owner: 'user-a' });
  };

  try {
    const oldRequest = http.get('/api/protected/slow-success');
    await requestStarted.promise;
    writeSession({
      accessToken: 'access-user-b',
      accessTokenExpiresAt: '2099-07-28T09:15:00Z',
      refreshToken: 'refresh-user-b',
      refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
      currentProjectId: 503
    });
    releaseResponse.resolve();

    await assert.rejects(
      oldRequest,
      /登录或项目上下文已变更/
    );
  } finally {
    http.defaults.adapter = originalAdapter;
  }
});

test('never replays an old-project POST with the newly selected project token', async () => {
  installBrowser();
  writeSession({
    accessToken: accessToken({
      sid: 'sid-shared',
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
  const originalAdapter = http.defaults.adapter;
  const requestStarted = deferred<void>();
  const releaseUnauthorized = deferred<void>();
  let writeCalls = 0;
  http.defaults.adapter = async (config) => {
    writeCalls += 1;
    if (writeCalls === 1) {
      requestStarted.resolve();
      await releaseUnauthorized.promise;
      return unauthorized(config);
    }
    return response(config, 200, { mutatedProjectId: 504 });
  };

  try {
    const oldProjectWrite = http.post('/api/protected/project-write', {
      name: 'old-project mutation'
    });
    await requestStarted.promise;
    writeSession({
      accessToken: accessToken({
        sid: 'sid-shared',
        sub: '17',
        authVersion: 4,
        projectId: 504,
        jti: 'access-project-504'
      }),
      accessTokenExpiresAt: '2099-07-28T09:15:00Z',
      refreshToken: 'refresh-project-504',
      refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
      currentProjectId: 504
    });
    releaseUnauthorized.resolve();

    await assert.rejects(
      oldProjectWrite,
      /登录或项目上下文已变更/
    );
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(writeCalls, 1);
});

test('never replays an old-account POST with a newly logged-in account token', async () => {
  installBrowser();
  writeSession({
    accessToken: accessToken({
      sid: 'sid-user-a',
      sub: '17',
      authVersion: 4,
      projectId: 503,
      jti: 'access-user-a'
    }),
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-user-a',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  const requestStarted = deferred<void>();
  const releaseUnauthorized = deferred<void>();
  let writeCalls = 0;
  http.defaults.adapter = async (config) => {
    writeCalls += 1;
    if (writeCalls === 1) {
      requestStarted.resolve();
      await releaseUnauthorized.promise;
      return unauthorized(config);
    }
    return response(config, 200, { mutatedBy: 'user-b' });
  };

  try {
    const oldAccountWrite = http.post('/api/protected/account-write', {
      name: 'user-a mutation'
    });
    await requestStarted.promise;
    writeSession({
      accessToken: accessToken({
        sid: 'sid-user-b',
        sub: '23',
        authVersion: 9,
        projectId: 503,
        jti: 'access-user-b'
      }),
      accessTokenExpiresAt: '2099-07-28T09:15:00Z',
      refreshToken: 'refresh-user-b',
      refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
      currentProjectId: 503
    });
    releaseUnauthorized.resolve();

    await assert.rejects(
      oldAccountWrite,
      /登录或项目上下文已变更/
    );
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(writeCalls, 1);
});

test('never replays a POST when refresh returns a different auth version', async () => {
  installBrowser();
  const originalAccessToken = accessToken({
    sid: 'sid-auth-version',
    sub: '17',
    authVersion: 4,
    projectId: 503,
    jti: 'access-auth-version-4'
  });
  writeSession({
    accessToken: originalAccessToken,
    accessTokenExpiresAt: '2099-07-28T08:15:00Z',
    refreshToken: 'refresh-auth-version-4',
    refreshTokenExpiresAt: '2099-08-27T08:00:00Z',
    currentProjectId: 503
  });
  const originalAdapter = http.defaults.adapter;
  let protectedCalls = 0;
  http.defaults.adapter = async (config) => {
    if (config.url === '/api/core/auth/refresh') {
      return response(config, 200, {
        code: 'SUCCESS',
        message: 'success',
        data: {
          tokenType: 'Bearer',
          accessToken: accessToken({
            sid: 'sid-auth-version',
            sub: '17',
            authVersion: 5,
            projectId: 503,
            jti: 'access-auth-version-5'
          }),
          accessTokenExpiresAt: '2099-07-28T09:15:00Z',
          refreshToken: 'refresh-auth-version-5',
          refreshTokenExpiresAt: '2099-08-27T09:00:00Z',
          currentProjectId: 503
        },
        traceId: 'trace-auth-version-change',
        timestamp: '2026-07-28T08:00:01Z'
      });
    }
    protectedCalls += 1;
    if (protectedCalls === 1) return unauthorized(config);
    return response(config, 200, { mutated: true });
  };

  try {
    await assert.rejects(
      http.post('/api/protected/auth-version-write', { name: 'mutation' }),
      /登录或项目上下文已变更/
    );
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.equal(protectedCalls, 1);
});

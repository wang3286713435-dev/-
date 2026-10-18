import axios, {
  AxiosHeaders,
  type AxiosRequestConfig,
  type InternalAxiosRequestConfig
} from 'axios';

import {
  readSession,
  readSessionGeneration,
  sameSessionAuthContext,
  sessionAuthContext,
  sessionTokensFromResponse,
  writeSession,
  type SessionAuthContext,
  type SessionTokens
} from './session';
import type {
  ApiResponse,
  SessionTokenResponse
} from '@/modules/core/api/types';

export const REQUEST_TIMEOUT_MESSAGE = '请求处理时间较长，平台已停止等待。请稍后刷新重试；如果是后台任务，可在任务面板查看进度。';

export const http = axios.create({
  baseURL: '/',
  timeout: 25000
});

interface AuthRetryConfig extends InternalAxiosRequestConfig {
  _authRetry?: boolean;
  _skipAuthRefresh?: boolean;
  _projectSwitchRequest?: boolean;
  _sessionAuthContext?: SessionAuthContext | null;
  _sessionGeneration?: number;
}

class SessionSupersededError extends Error {}

export class StaleSessionResponseError extends Error {
  constructor() {
    super('登录或项目上下文已变更，已忽略旧请求结果');
    this.name = 'StaleSessionResponseError';
  }
}

export class ApiRequestError extends Error {
  constructor(
    message: string,
    readonly apiCode: string,
    readonly status: number | undefined,
    readonly traceId: string | undefined
  ) {
    super(message);
    this.name = 'ApiRequestError';
  }
}

export function isStaleSessionResponseError(
  error: unknown
): error is StaleSessionResponseError {
  return error instanceof StaleSessionResponseError;
}

let refreshInFlight: Promise<SessionTokens> | null = null;
let projectSwitchQueue: Promise<void> = Promise.resolve();
let projectSwitchInFlight: Promise<unknown> | null = null;

export function runProjectSwitchSessionMutation<T>(
  operation: () => Promise<T>
): Promise<T> {
  const execution = projectSwitchQueue
    .catch(() => undefined)
    .then(async () => {
      if (refreshInFlight) await refreshInFlight.catch(() => undefined);
      return operation();
    });
  projectSwitchQueue = execution.then(
    () => undefined,
    () => undefined
  );
  projectSwitchInFlight = execution;
  return execution.finally(() => {
    if (projectSwitchInFlight === execution) projectSwitchInFlight = null;
  });
}

function isPublicAuthRequest(url: string) {
  const path = url
    .replace(/^https?:\/\/[^/]+/i, '')
    .split(/[?#]/, 1)[0];
  return path === '/api/core/auth/login'
    || path === '/api/core/auth/register'
    || path === '/api/core/auth/refresh';
}

function refreshTokenIsUsable(session: SessionTokens) {
  const expiry = Date.parse(session.refreshTokenExpiresAt);
  return Number.isFinite(expiry) && expiry > Date.now();
}

async function rotateSession(): Promise<SessionTokens> {
  const current = readSession();
  if (!current?.refreshToken || !refreshTokenIsUsable(current)) {
    throw new Error('登录已过期，请重新登录');
  }
  const refreshToken = current.refreshToken;
  let data: ApiResponse<SessionTokenResponse>;
  try {
    ({ data } = await http.post<ApiResponse<SessionTokenResponse>>(
      '/api/core/auth/refresh',
      { refreshToken },
      { _skipAuthRefresh: true } as AxiosRequestConfig
    ));
  } catch (error) {
    if (readSession()?.refreshToken !== refreshToken) {
      throw new SessionSupersededError(
        '登录状态已在其他操作中变更'
      );
    }
    throw error;
  }
  const latest = readSession();
  if (!latest || latest.refreshToken !== refreshToken) {
    throw new SessionSupersededError(
      '登录状态已在其他操作中变更'
    );
  }
  const replacement = sessionTokensFromResponse(data.data);
  writeSession(replacement);
  return replacement;
}

async function getRefreshedSession(config: AuthRetryConfig) {
  if (projectSwitchInFlight && !config._projectSwitchRequest) {
    await projectSwitchInFlight.catch(() => undefined);
    const current = readSession();
    const rejectedAccessToken = requestAccessToken(config);
    if (
      current
      && rejectedAccessToken
      && current.accessToken !== rejectedAccessToken
    ) return current;
  }
  if (!refreshInFlight) {
    refreshInFlight = rotateSession().finally(() => {
      refreshInFlight = null;
    });
  }
  return refreshInFlight;
}

function returnToLogin() {
  const hadSession = readSession() !== null;
  writeSession(null);
  if (!hadSession) return;
  if (typeof window === 'undefined' || !window.location) return;
  if (window.location.pathname === '/login') return;
  const currentPath = [
    window.location.pathname,
    window.location.search,
    window.location.hash
  ].join('');
  window.location.assign(`/login?redirect=${encodeURIComponent(currentPath)}`);
}

function replaceSwitchRefreshToken(
  config: AuthRetryConfig,
  refreshToken: string
) {
  if (!/\/api\/core\/projects\/\d+:switch(?:\?|$)/.test(config.url ?? '')) {
    return;
  }
  const body = typeof config.data === 'string'
    ? JSON.parse(config.data) as Record<string, unknown>
    : (config.data ?? {}) as Record<string, unknown>;
  config.data = JSON.stringify({ ...body, refreshToken });
}

function requestAccessToken(config: AuthRetryConfig) {
  const authorization = AxiosHeaders.from(config.headers).get('Authorization');
  if (typeof authorization !== 'string') return null;
  return authorization.startsWith('Bearer ')
    ? authorization.slice('Bearer '.length)
    : null;
}

function requestCanReplayWithSession(
  config: AuthRetryConfig,
  session: SessionTokens
) {
  return sameSessionAuthContext(
    config._sessionAuthContext,
    sessionAuthContext(session)
  );
}

function temporaryRefreshFailure(error: unknown) {
  if (!axios.isAxiosError(error)) return false;
  const status = error.response?.status;
  return status === undefined
    || status >= 500
    || status === 408
    || status === 429;
}

function refreshFailureMessage(error: unknown) {
  if (!axios.isAxiosError(error)) {
    return error instanceof Error ? error.message : '刷新登录状态失败';
  }
  const rawMessage = error.message ?? '';
  if (error.code === 'ECONNABORTED' || /timeout|exceeded/i.test(rawMessage)) {
    return REQUEST_TIMEOUT_MESSAGE;
  }
  const data = error.response?.data as ApiResponse<unknown> | undefined;
  return (data?.message ?? rawMessage) || '刷新登录状态失败';
}

http.interceptors.request.use((config) => {
  const requestConfig = config as AuthRetryConfig;
  requestConfig._sessionGeneration = readSessionGeneration();
  const session = readSession();
  const currentAuthContext = session
    ? sessionAuthContext(session)
    : null;
  if (requestConfig._authRetry) {
    if (!sameSessionAuthContext(requestConfig._sessionAuthContext, currentAuthContext)) {
      throw new StaleSessionResponseError();
    }
  } else {
    requestConfig._sessionAuthContext = currentAuthContext;
  }
  const url = config.url ?? '';
  if (session?.accessToken && !isPublicAuthRequest(url)) {
    config.headers.Authorization = `Bearer ${session.accessToken}`;
  }
  return config;
});

http.interceptors.response.use(
  (response) => {
    const requestGeneration = (response.config as AuthRetryConfig)._sessionGeneration;
    if (
      requestGeneration !== undefined
      && requestGeneration !== readSessionGeneration()
    ) {
      return Promise.reject(new StaleSessionResponseError());
    }
    return response;
  },
  async (error) => {
    if (axios.isAxiosError(error)) {
      const config = error.config as AuthRetryConfig | undefined;
      const url = config?.url ?? '';
      if (
        error.response?.status === 401
        && config
        && !config._skipAuthRefresh
        && !isPublicAuthRequest(url)
      ) {
        if (config._authRetry) {
          const current = readSession();
          const rejectedAccessToken = requestAccessToken(config);
          if (
            current
            && rejectedAccessToken
            && current.accessToken !== rejectedAccessToken
          ) {
            return Promise.reject(new Error('登录状态已更新，请重试当前操作'));
          }
          returnToLogin();
          return Promise.reject(new Error('登录已过期，请重新登录'));
        }
        const current = readSession();
        const rejectedAccessToken = requestAccessToken(config);
        if (
          current
          && rejectedAccessToken
          && current.accessToken !== rejectedAccessToken
        ) {
          if (!requestCanReplayWithSession(config, current)) {
            return Promise.reject(new StaleSessionResponseError());
          }
          config._authRetry = true;
          config.headers = AxiosHeaders.from(config.headers);
          config.headers.set('Authorization', `Bearer ${current.accessToken}`);
          replaceSwitchRefreshToken(config, current.refreshToken);
          return http.request(config);
        }
        try {
          const replacement = await getRefreshedSession(config);
          if (!requestCanReplayWithSession(config, replacement)) {
            return Promise.reject(new StaleSessionResponseError());
          }
          config._authRetry = true;
          config.headers = AxiosHeaders.from(config.headers);
          config.headers.set('Authorization', `Bearer ${replacement.accessToken}`);
          replaceSwitchRefreshToken(config, replacement.refreshToken);
          return http.request(config);
        } catch (refreshError) {
          if (refreshError instanceof SessionSupersededError) {
            return Promise.reject(new Error('登录状态已更新，请重试当前操作'));
          }
          if (temporaryRefreshFailure(refreshError)) {
            return Promise.reject(new Error(refreshFailureMessage(refreshError)));
          }
          returnToLogin();
          return Promise.reject(new Error('登录已过期，请重新登录'));
        }
      }
    }

    if (axios.isAxiosError(error)) {
      const config = error.config as AuthRetryConfig | undefined;
      if (config?._skipAuthRefresh) return Promise.reject(error);
      const rawMessage = error.message ?? '';
      if (error.code === 'ECONNABORTED' || /timeout|exceeded/i.test(rawMessage)) {
        return Promise.reject(new Error(REQUEST_TIMEOUT_MESSAGE));
      }
    }

    const data = axios.isAxiosError(error)
      ? error.response?.data as ApiResponse<unknown> | undefined
      : undefined;
    const message = data?.message ?? (error instanceof Error ? error.message : '请求失败');
    if (data?.code) {
      return Promise.reject(new ApiRequestError(
        message,
        data.code,
        axios.isAxiosError(error) ? error.response?.status : undefined,
        data.traceId
      ));
    }
    return Promise.reject(new Error(message));
  }
);

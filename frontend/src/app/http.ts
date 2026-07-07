import axios from 'axios';

import { readSession } from './session';
import type { ApiResponse } from '@/modules/core/api/types';

export const REQUEST_TIMEOUT_MESSAGE = '请求处理时间较长，平台已停止等待。请稍后刷新重试；如果是后台任务，可在任务面板查看进度。';

export const http = axios.create({
  baseURL: '/',
  timeout: 25000
});

http.interceptors.request.use((config) => {
  const session = readSession();
  const url = config.url ?? '';
  const isPublicAuthRequest = url.includes('/api/core/auth/login')
    || url.includes('/api/core/auth/register');
  if (session?.accessToken && !isPublicAuthRequest) {
    config.headers.Authorization = `Bearer ${session.accessToken}`;
  }
  return config;
});

http.interceptors.response.use(
  (response) => response,
  (error) => {
    if (axios.isAxiosError(error)) {
      const rawMessage = error.message ?? '';
      if (error.code === 'ECONNABORTED' || /timeout|exceeded/i.test(rawMessage)) {
        return Promise.reject(new Error(REQUEST_TIMEOUT_MESSAGE));
      }
    }

    const data = axios.isAxiosError(error)
      ? error.response?.data as ApiResponse<unknown> | undefined
      : undefined;
    const message = data?.message ?? (error instanceof Error ? error.message : '请求失败');
    return Promise.reject(new Error(message));
  }
);

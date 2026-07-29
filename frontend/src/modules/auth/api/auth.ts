import { http } from '@/app/http';
import type { AxiosRequestConfig } from 'axios';
import type { ApiResponse, CurrentUser, RegisterResponse, SessionTokenResponse } from '@/modules/core/api/types';

export interface LoginPayload {
  username: string;
  password: string;
}

export interface RegisterPayload {
  username?: string;
  phoneNumber: string;
  displayName: string;
  departmentName?: string;
  password: string;
}

export interface ProjectSwitchResult {
  session: SessionTokenResponse;
  consumedRefreshToken: string;
}

function consumedRefreshToken(data: unknown, fallback: string) {
  try {
    const body = typeof data === 'string'
      ? JSON.parse(data) as { refreshToken?: unknown }
      : data as { refreshToken?: unknown } | undefined;
    return typeof body?.refreshToken === 'string'
      ? body.refreshToken
      : fallback;
  } catch {
    return fallback;
  }
}

export async function login(payload: LoginPayload) {
  const { data } = await http.post<ApiResponse<SessionTokenResponse>>('/api/core/auth/login', payload);
  return data.data;
}

export async function registerEmployee(payload: RegisterPayload) {
  const { data } = await http.post<ApiResponse<RegisterResponse>>('/api/core/auth/register', payload);
  return data.data;
}

export async function refreshSession(refreshToken: string) {
  const { data } = await http.post<ApiResponse<SessionTokenResponse>>(
    '/api/core/auth/refresh',
    { refreshToken }
  );
  return data.data;
}

export async function logout() {
  await http.post<ApiResponse<null>>('/api/core/auth/logout');
}

export async function revokeAllSessions() {
  await http.post<ApiResponse<null>>('/api/core/me/sessions:revoke-all');
}

export async function fetchCurrentUser() {
  const { data } = await http.get<ApiResponse<CurrentUser>>('/api/core/users/me');
  return data.data;
}

export async function switchProject(
  projectId: number,
  refreshToken: string
): Promise<ProjectSwitchResult> {
  const response = await http.post<ApiResponse<SessionTokenResponse>>(
    `/api/core/projects/${projectId}:switch`,
    { refreshToken },
    { _projectSwitchRequest: true } as AxiosRequestConfig
  );
  return {
    session: response.data.data,
    consumedRefreshToken: consumedRefreshToken(
      response.config.data,
      refreshToken
    )
  };
}

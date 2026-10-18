import assert from 'node:assert/strict';
import test from 'node:test';

import type { AxiosAdapter, AxiosRequestConfig, AxiosResponse } from 'axios';

import { http } from '@/app/http';
import {
  commitAuthorizationChange,
  fetchEmployeeAuthorizationExceptions,
  fetchOrganizationAuthorizations,
  fetchProjectPermissions,
  fetchProjectRoleTemplates,
  previewAuthorizationChange
} from './authorization.ts';

function response(config: AxiosRequestConfig, data: unknown): AxiosResponse {
  return { config, data, status: 200, statusText: 'OK', headers: {} } as AxiosResponse;
}

test('uses the frozen unified authorization read and two-stage write routes', async () => {
  const session = new Map<string, string>();
  Object.defineProperty(globalThis, 'window', {
    configurable: true,
    value: {
      localStorage: {
        getItem: (key: string) => session.get(key) ?? null,
        setItem: (key: string, value: string) => session.set(key, value),
        removeItem: (key: string) => session.delete(key)
      },
      location: { pathname: '/', search: '', hash: '', assign: () => undefined }
    }
  });
  const calls: Array<{ method?: string; url?: string; body?: unknown }> = [];
  const originalAdapter = http.defaults.adapter;
  const adapter: AxiosAdapter = async (config) => {
    calls.push({
      method: config.method,
      url: config.url,
      body: typeof config.data === 'string' ? JSON.parse(config.data) : config.data
    });
    const payload = config.url?.endsWith(':preview')
      ? { changeToken: 'token', expiresAt: '2099-01-01T00:00:00Z', targetAuthVersion: 1, summary: {} }
      : [];
    return response(config, {
      code: 'SUCCESS', message: 'success', data: payload,
      traceId: 'trace', timestamp: '2026-08-01T00:00:00Z'
    });
  };
  http.defaults.adapter = adapter;
  const change = {
    changeType: 'EMPLOYEE_PROJECT_ROLES' as const,
    targetUserId: 9,
    assignments: [{ projectId: 503, roleCodes: ['BIM_LEAD', 'DELIVERY_MEMBER'] }],
    projectDenials: [],
    permissionDenials: [],
    targetOrganizationUnitId: null,
    managementEnabled: null,
    systemRoleCodes: [],
    roleTemplate: null
  };

  try {
    await fetchEmployeeAuthorizationExceptions(9);
    await fetchProjectRoleTemplates();
    await fetchProjectPermissions();
    await fetchOrganizationAuthorizations();
    await previewAuthorizationChange(change);
    await commitAuthorizationChange('token', change);
  } finally {
    http.defaults.adapter = originalAdapter;
  }

  assert.deepEqual(calls.map(({ method, url }) => [method, url]), [
    ['get', '/api/core/users/9/authorization-exceptions'],
    ['get', '/api/core/project-role-templates'],
    ['get', '/api/core/project-permissions'],
    ['get', '/api/core/organization-units/authorization'],
    ['post', '/api/core/authorization-changes:preview'],
    ['post', '/api/core/authorization-changes:commit']
  ]);
  assert.deepEqual(calls[4]?.body, change);
  assert.deepEqual(calls[5]?.body, { changeToken: 'token', change });
});

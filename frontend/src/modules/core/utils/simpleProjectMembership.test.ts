import assert from 'node:assert/strict';
import test from 'node:test';
import { simpleEmployeeIdentity } from './simpleProjectMembership.ts';
import { membershipPayload, identityChange } from './simpleProjectMembership.ts';
import { createEmployeeRequestScope, saveForCurrentEmployee } from './simpleProjectMembership.ts';
import { http } from '@/app/http';
import { updateEmployeeProjectRoles } from '../api/employees.ts';
import { previewAuthorizationChange, commitAuthorizationChange } from '../api/authorization.ts';
import type { AxiosAdapter, AxiosResponse } from 'axios';

test('identity uses effective server roles, never legacy management or direct roles', () => {
  assert.equal(simpleEmployeeIdentity(['SUPER_ADMIN']), 'admin');
  assert.equal(simpleEmployeeIdentity(['COMPANY_MANAGEMENT']), 'employee');
  assert.equal(simpleEmployeeIdentity([]), 'employee');
});

test('membership replaces the selected projects with one member role and identity has only two choices', () => {
  assert.deepEqual(membershipPayload([3, 1, 3]), { confirmed: true, assignments: [
    { projectId: 1, roleCode: 'DELIVERY_MEMBER' }, { projectId: 3, roleCode: 'DELIVERY_MEMBER' }
  ] });
  assert.deepEqual(membershipPayload([]), { confirmed: true, assignments: [] });
  assert.throws(() => membershipPayload([NaN]));
  assert.deepEqual(identityChange(7, 'admin').systemRoleCodes, ['SUPER_ADMIN']);
  assert.deepEqual(identityChange(7, 'employee').systemRoleCodes, []);
  assert.equal(identityChange(7, 'admin').targetUserId, 7);
  assert.equal(identityChange(7, 'admin').changeType, 'EMPLOYEE_SYSTEM_ROLES');
});

test('switch, close and reopening the same employee invalidate old response and confirmation ownership', async () => {
  const scope = createEmployeeRequestScope();
  const old = scope.open(7);
  const current = scope.open(9);
  assert.equal(scope.isCurrent(old), false);
  assert.equal(scope.isCurrent(current), true);
  let writes = 0;
  await saveForCurrentEmployee(scope, current, async () => { scope.open(7); }, async () => { writes++; }, () => { writes++; });
  assert.equal(writes, 0, 'confirmation from a previous employee must not send a write');
  assert.equal(scope.isCurrent(old), false, 'reopening same ID is a new editing session');
  const closed = scope.open(9);
  scope.close();
  assert.equal(scope.isCurrent(closed), false);
});

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}
test('in-flight save is bound to its captured employee and cannot apply into another drawer', async () => {
  const scope = createEmployeeRequestScope();
  const token = scope.open(11);
  const request = deferred<string>();
  const sent = deferred<void>();
  let writes = 0;
  let applied = '';
  const operation = saveForCurrentEmployee(scope, token, async () => undefined, async () => {
    writes++; sent.resolve(); return request.promise;
  }, (result) => { applied = result; });
  await sent.promise;
  scope.open(12);
  request.resolve('employee 11 response');
  assert.equal(await operation, false);
  assert.equal(writes, 1);
  assert.equal(applied, '');
});

test('cancelled confirmation performs no write and no view update', async () => {
  const scope = createEmployeeRequestScope(); const token = scope.open(7);
  let calls = 0;
  await assert.rejects(saveForCurrentEmployee(scope, token, async () => { throw new Error('cancel'); }, async () => { calls++; }, () => { calls++; }));
  assert.equal(calls, 0);
});
test('old detail completion is discarded after opening another employee', async () => {
  const scope = createEmployeeRequestScope(); const response = deferred<number>();
  const old = scope.open(7); let renderedUser = 0;
  const loading = response.promise.then((id) => { if (scope.isCurrent(old)) renderedUser = id; });
  scope.open(9); renderedUser = 9;
  response.resolve(7); await loading;
  assert.equal(renderedUser, 9);
});


test('real API bindings send confirmed membership PUT and only two-stage identity writes', async () => {
  const previousWindow = Object.getOwnPropertyDescriptor(globalThis, 'window');
  Object.defineProperty(globalThis, 'window', { configurable: true, value: {
    localStorage: { getItem: () => null, setItem: () => undefined, removeItem: () => undefined },
    location: { pathname: '/', search: '', hash: '', assign: () => undefined }
  } });
  const calls: Array<{ method?: string; url?: string; body: unknown }> = [];
  const previousAdapter = http.defaults.adapter;
  const adapter: AxiosAdapter = async (config) => {
    calls.push({ method: config.method, url: config.url, body: JSON.parse(config.data) });
    return { config, status: 200, statusText: 'OK', headers: {}, data: {
      code: 'SUCCESS', message: 'success', data: config.url?.endsWith(':preview') ? { changeToken: 'fixture-token' } : { userId: 7 }
    } } as AxiosResponse;
  };
  http.defaults.adapter = adapter;
  try {
    await updateEmployeeProjectRoles(7, membershipPayload([3, 1, 3]));
    const change = identityChange(7, 'admin');
    const preview = await previewAuthorizationChange(change);
    await commitAuthorizationChange(preview.changeToken, change);
    assert.deepEqual(calls.map(({ method, url }) => [method, url]), [
      ['put', '/api/core/users/7/project-roles'],
      ['post', '/api/core/authorization-changes:preview'],
      ['post', '/api/core/authorization-changes:commit']
    ]);
    assert.deepEqual(calls[0]?.body, { confirmed: true, assignments: [{ projectId: 1, roleCode: 'DELIVERY_MEMBER' }, { projectId: 3, roleCode: 'DELIVERY_MEMBER' }] });
    assert.deepEqual(calls[1]?.body, change);
    assert.deepEqual(calls[2]?.body, { changeToken: 'fixture-token', change });
  } finally {
    http.defaults.adapter = previousAdapter;
    if (previousWindow) Object.defineProperty(globalThis, 'window', previousWindow);
    else Reflect.deleteProperty(globalThis, 'window');
  }
});

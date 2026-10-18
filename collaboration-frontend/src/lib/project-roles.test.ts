import assert from 'node:assert/strict';
import test from 'node:test';

import { hasProjectPermission, isExternallyAssignableRole } from './project-roles';
import type { CollaborationProjectRole } from '@/types/collaboration';

function role(
  roleCode: string,
  permissions: CollaborationProjectRole['permissions'] = []
): CollaborationProjectRole {
  return {
    roleId: 1,
    roleCode,
    roleName: roleCode,
    description: null,
    roleType: 'CUSTOM',
    status: 'ACTIVE',
    builtIn: false,
    permissions
  };
}

test('external invitation hides owner and any role with non-view team authority', () => {
  assert.equal(isExternallyAssignableRole(role('PROJECT_OWNER')), false);
  assert.equal(isExternallyAssignableRole(role('PROJECT_ADMIN')), false);
  assert.equal(isExternallyAssignableRole(role('CUSTOM_TEAM_MANAGER', [
    { module: 'TEAM', action: 'MANAGE', dataScope: 'PROJECT' }
  ])), false);
});

test('external invitation never offers a disabled role', () => {
  const disabledRole = role('EXTERNAL_PARTICIPANT', [
    { module: 'BIM', action: 'VIEW', dataScope: 'SHARED' }
  ]);
  disabledRole.status = 'DISABLED';

  assert.equal(isExternallyAssignableRole(disabledRole), false);
});

test('external invitation allows ordinary business roles and team view-only roles', () => {
  assert.equal(isExternallyAssignableRole(role('EXTERNAL_PARTICIPANT', [
    { module: 'BIM', action: 'VIEW', dataScope: 'SHARED' }
  ])), true);
  assert.equal(isExternallyAssignableRole(role('OBSERVER', [
    { module: 'TEAM', action: 'VIEW', dataScope: 'SHARED' }
  ])), true);
});

test('external invitation accepts only self or explicitly shared data scopes', () => {
  assert.equal(isExternallyAssignableRole(role('CUSTOM_PROJECT_READER', [
    { module: 'BIM', action: 'VIEW', dataScope: 'PROJECT' }
  ])), false);
  assert.equal(isExternallyAssignableRole(role('CUSTOM_UNIT_READER', [
    { module: 'FILE', action: 'VIEW', dataScope: 'UNIT' }
  ])), false);
  assert.equal(isExternallyAssignableRole(role('CUSTOM_SELF_REPORTER', [
    { module: 'FIELD', action: 'CREATE', dataScope: 'SELF' }
  ])), true);
  assert.equal(isExternallyAssignableRole(role('CUSTOM_SHARED_READER', [
    { module: 'FILE', action: 'VIEW', dataScope: 'SHARED' }
  ])), true);
});

test('team management is granted only by an exact server permission tuple', () => {
  assert.equal(hasProjectPermission(['TEAM:MANAGE:PROJECT'], 'TEAM', 'MANAGE'), true);
  assert.equal(hasProjectPermission(['TEAM:MANAGE:SHARED'], 'TEAM', 'MANAGE'), false);
  assert.equal(hasProjectPermission(['TEAMWORK:MANAGE:PROJECT'], 'TEAM', 'MANAGE'), false);
  assert.equal(hasProjectPermission(['TEAM:MANAGEMENT:PROJECT'], 'TEAM', 'MANAGE'), false);
  assert.equal(hasProjectPermission(['TEAM:MANAGE'], 'TEAM', 'MANAGE'), false);
  assert.equal(hasProjectPermission(undefined, 'TEAM', 'MANAGE'), false);
});

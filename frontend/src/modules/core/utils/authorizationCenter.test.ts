import assert from 'node:assert/strict';
import test from 'node:test';

import {
  applyRoleToProjects,
  formatAuthorizationChangeSummary,
  groupProjectRoleAssignments,
  inheritedSystemRoleCodes
} from './authorizationCenter.ts';

test('groups multiple project role assignments without losing role identity', () => {
  assert.deepEqual(groupProjectRoleAssignments([
    { projectId: 503, roleCode: 'BIM_LEAD' },
    { projectId: 503, roleCode: 'DELIVERY_MEMBER' },
    { projectId: 105, roleCode: 'OBSERVER' },
    { projectId: 503, roleCode: 'BIM_LEAD' }
  ]), [
    { projectId: 105, roleCodes: ['OBSERVER'] },
    { projectId: 503, roleCodes: ['BIM_LEAD', 'DELIVERY_MEMBER'] }
  ]);
});

test('batch role changes add and remove only the selected role', () => {
  const current = [
    { projectId: 105, roleCodes: ['OBSERVER'] },
    { projectId: 503, roleCodes: ['BIM_LEAD', 'DELIVERY_MEMBER'] }
  ];

  assert.deepEqual(applyRoleToProjects(current, [105, 503], 'PARTICIPANT', true), [
    { projectId: 105, roleCodes: ['OBSERVER', 'PARTICIPANT'] },
    { projectId: 503, roleCodes: ['BIM_LEAD', 'DELIVERY_MEMBER', 'PARTICIPANT'] }
  ]);
  assert.deepEqual(applyRoleToProjects(current, [503], 'BIM_LEAD', false), [
    { projectId: 105, roleCodes: ['OBSERVER'] },
    { projectId: 503, roleCodes: ['DELIVERY_MEMBER'] }
  ]);
});

test('separates department inherited management from direct system roles', () => {
  assert.deepEqual(inheritedSystemRoleCodes(
    ['COMPANY_MANAGEMENT', 'SUPER_ADMIN'],
    ['SUPER_ADMIN']
  ), ['COMPANY_MANAGEMENT']);
});

test('turns the server impact summary into a concise confirmation message', () => {
  assert.equal(formatAuthorizationChangeSummary({
    changeType: 'EMPLOYEE_PROJECT_ROLES',
    targetUserId: 9,
    targetDisplayName: '李工',
    projectCount: 2,
    roleAssignmentCount: 4,
    roleCodes: ['BIM_LEAD', 'DELIVERY_MEMBER'],
    targetType: 'USER',
    targetOrganizationUnitId: null,
    affectedUserCount: null,
    managementEnabled: null
  }), '李工：将覆盖 2 个项目中的 4 项角色分配。');
});

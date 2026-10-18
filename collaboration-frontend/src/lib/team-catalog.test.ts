import assert from 'node:assert/strict';
import test from 'node:test';

import {
  CUSTOM_ROLE_PERMISSION_CATALOG,
  CUSTOM_ROLE_SCOPE_OPTIONS,
  createInvitationActivationUrl,
  invitationStatusLabel,
  isWebInvitationRevocable,
  rolePermissionLabel,
  toCustomRolePermissions,
  toCustomRoleSelection
} from './team-catalog';

test('custom role catalog uses Chinese labels and never exposes project-owner permissions', () => {
  assert.ok(CUSTOM_ROLE_PERMISSION_CATALOG.length > 0);
  assert.ok(CUSTOM_ROLE_PERMISSION_CATALOG.every((group) => group.label.length > 0));
  assert.ok(CUSTOM_ROLE_PERMISSION_CATALOG.every((group) =>
    group.actions.every((action) => action.label.length > 0)
  ));
  assert.equal(
    CUSTOM_ROLE_PERMISSION_CATALOG.some((group) =>
      group.module === 'TEAM' && group.actions.some((action) => action.action === 'MANAGE')
    ),
    false
  );
  assert.equal(
    CUSTOM_ROLE_PERMISSION_CATALOG.some((group) => group.module === 'BUSINESS'),
    false
  );
});

test('activation link keeps the one-time id in the URL fragment', () => {
  assert.equal(
    createInvitationActivationUrl('one time/+id', 'https://collab.zhuoyusmart.top'),
    'https://collab.zhuoyusmart.top/activate#activationId=one+time%2F%2Bid'
  );
});

test('invitation status labels distinguish an expired issued invitation', () => {
  const now = Date.parse('2026-07-17T12:00:00Z');
  const base = {
    invitationId: 9,
    inviteeName: '李工',
    phoneMasked: '139****0000',
    unitName: null,
    roleName: '只读观察者',
    status: 'ISSUED' as const,
    expiresAt: '2026-07-17T13:00:00Z',
    activatedAt: null,
    revokedAt: null,
    createdAt: '2026-07-17T11:00:00Z'
  };

  assert.equal(invitationStatusLabel(base, now), '待激活');
  assert.equal(invitationStatusLabel({ ...base, expiresAt: '2026-07-17T12:00:00Z' }, now), '已过期');
  assert.equal(invitationStatusLabel({ ...base, status: 'ACTIVATED' }, now), '已激活');
  assert.equal(invitationStatusLabel({ ...base, status: 'REVOKED' }, now), '已撤销');
});

test('only issued and unexpired invitations can be revoked', () => {
  const now = Date.parse('2026-07-17T12:00:00Z');
  const invitation = {
    invitationId: 8,
    inviteeName: '王工',
    phoneMasked: '138****0000',
    unitName: '设计院',
    roleName: '外部参与人',
    status: 'ISSUED' as const,
    expiresAt: '2026-07-17T13:00:00Z',
    activatedAt: null,
    revokedAt: null,
    createdAt: '2026-07-17T11:00:00Z'
  };

  assert.equal(isWebInvitationRevocable(invitation, now), true);
  assert.equal(isWebInvitationRevocable({ ...invitation, status: 'ACTIVATED' }, now), false);
  assert.equal(isWebInvitationRevocable({ ...invitation, status: 'REVOKED' }, now), false);
  assert.equal(
    isWebInvitationRevocable({ ...invitation, expiresAt: '2026-07-17T12:00:00Z' }, now),
    false
  );
  assert.equal(isWebInvitationRevocable({ ...invitation, expiresAt: 'not-a-date' }, now), false);
});

test('permission summaries translate module action and scope without leaking codes', () => {
  assert.equal(
    rolePermissionLabel({ module: 'BIM', action: 'VIEW', dataScope: 'SHARED' }),
    'BIM 协同 · 查看 · 明确共享'
  );
  assert.equal(
    rolePermissionLabel({ module: 'DESIGN', action: 'EDIT', dataScope: 'DISCIPLINE' }),
    '设计协同 · 编辑 · 本专业'
  );
  assert.equal(
    rolePermissionLabel({ module: 'SERVER_ONLY', action: 'RAW', dataScope: 'PROJECT' }),
    '其他权限 · 其他操作 · 当前项目'
  );
});

test('custom role permission conversion rejects hidden tuples and discipline scope', () => {
  assert.deepEqual(
    toCustomRolePermissions({
      'BIM:VIEW': 'PROJECT',
      'BUSINESS:VIEW': 'PROJECT',
      'TEAM:MANAGE': 'PROJECT',
      'DESIGN:EDIT': 'DISCIPLINE',
      'UNKNOWN:VIEW': 'SELF'
    }),
    [{ module: 'BIM', action: 'VIEW', dataScope: 'PROJECT' }]
  );
});

test('existing role permissions become an editable selection without protected values', () => {
  assert.deepEqual(
    toCustomRoleSelection([
      { module: 'BIM', action: 'VIEW', dataScope: 'SHARED' },
      { module: 'BUSINESS', action: 'VIEW', dataScope: 'PROJECT' },
      { module: 'TEAM', action: 'MANAGE', dataScope: 'PROJECT' },
      { module: 'DESIGN', action: 'EDIT', dataScope: 'DISCIPLINE' }
    ]),
    { 'BIM:VIEW': 'SHARED' }
  );
});

test('custom role scope choices are Chinese and omit discipline until ownership exists', () => {
  assert.deepEqual(
    CUSTOM_ROLE_SCOPE_OPTIONS,
    [
      { value: 'SELF', label: '本人' },
      { value: 'UNIT', label: '本单位' },
      { value: 'SHARED', label: '明确共享' },
      { value: 'PROJECT', label: '当前项目' }
    ]
  );
  assert.equal(CUSTOM_ROLE_SCOPE_OPTIONS.some((scope) => String(scope.value) === 'DISCIPLINE'), false);
});

test('custom role catalog covers the collaboration business modules without server-facing labels', () => {
  assert.deepEqual(
    CUSTOM_ROLE_PERMISSION_CATALOG.map((group) => group.module),
    [
      'HOME',
      'PLAN',
      'DESIGN',
      'DOCUMENT',
      'MEETING',
      'SITE',
      'BIM',
      'FILE',
      'DELIVERY',
      'REPORT',
      'TEAM'
    ]
  );
  assert.deepEqual(
    CUSTOM_ROLE_PERMISSION_CATALOG.map((group) => group.label),
    [
      '项目首页',
      '计划任务',
      '设计协同',
      '公文管理',
      '会议管理',
      '现场管理',
      'BIM 协同',
      '项目文件',
      '交付管理',
      '统计报表',
      '项目团队'
    ]
  );
});

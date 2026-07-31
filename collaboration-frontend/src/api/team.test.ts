import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createProjectRole,
  createProjectUnit,
  createWebInvitation,
  disableProjectMember,
  disableProjectRole,
  disableProjectUnit,
  listProjectMembers,
  listProjectRoles,
  listProjectUnits,
  listWebInvitations,
  replaceProjectMemberRoles,
  revokeWebInvitation,
  updateProjectMemberUnit,
  updateProjectRole,
  updateProjectUnit
} from './team';
import type {
  ActiveCollaborationWorkspace,
  CollaborationProjectMember,
  CollaborationProjectRole
} from '@/types/collaboration';

const workspace: ActiveCollaborationWorkspace = new Proxy({
  projectId: 503,
  projectName: 'C 塔项目',
  roleCode: 'PROJECT_OWNER',
  roleName: '项目负责人',
  targetPath: '/p/503/overview',
  expiresAt: '2026-07-13T00:30:00Z'
}, {
  get(target, property, receiver) {
    assert.notEqual(property, 'token');
    assert.notEqual(property, 'sessionToken');
    return Reflect.get(target, property, receiver);
  }
});

test('project member contract exposes the generated directory and direct-conversation fields', () => {
  const member: CollaborationProjectMember = {
    memberId: 91,
    userId: 11,
    displayName: '内部员工',
    phoneMasked: null,
    memberType: 'INTERNAL',
    unitId: null,
    unitName: null,
    roleIds: [2],
    roleNames: ['参与人'],
    status: 'ACTIVE',
    authVersion: 4,
    directConversationState: 'AVAILABLE',
    directConversationTargetId: 'mbr_0123456789abcdef0123456789abcdef',
    isCurrentUser: false
  };

  assert.deepEqual(
    [member.authVersion, member.directConversationState, member.directConversationTargetId],
    [4, 'AVAILABLE', 'mbr_0123456789abcdef0123456789abcdef']
  );
});

test('project role contract distinguishes its description, type and status', () => {
  const role: CollaborationProjectRole = {
    roleId: 8,
    roleCode: 'CUSTOM_DESIGN_REVIEWER',
    roleName: '设计审核人',
    description: '负责设计文件复核',
    roleType: 'CUSTOM',
    status: 'ACTIVE',
    builtIn: false,
    permissions: []
  };

  assert.deepEqual([role.description, role.roleType, role.status], [
    '负责设计文件复核',
    'CUSTOM',
    'ACTIVE'
  ]);
});

test('team member list derives project scope from public workspace state and uses the Cookie session', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const abortController = new AbortController();
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: [{
        memberId: 91,
        userId: 11,
        displayName: '项目负责人',
        memberType: 'INTERNAL',
        roleIds: [1],
        roleNames: ['项目负责人'],
        status: 'ACTIVE',
        authVersion: 3
      }],
      traceId: 'trace-members',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const members = await listProjectMembers(
    workspace,
    { signal: abortController.signal },
    fetcher
  );

  assert.equal(capturedInput, '/api/collaboration/projects/503/members');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
  assert.equal(new Headers(capturedInit?.headers).get('Authorization'), null);
  assert.equal(capturedInit?.signal, abortController.signal);
  assert.equal(members[0]?.memberId, 91);
});

test('project role catalog stays within the public workspace and uses the Cookie session', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: [{
        roleId: 1,
        roleCode: 'PROJECT_OWNER',
        roleName: '项目负责人',
        description: '由项目管理平台项目负责人自动对齐',
        roleType: 'SYSTEM',
        status: 'ACTIVE',
        builtIn: true,
        permissions: [{ module: 'TEAM', action: 'MANAGE', dataScope: 'PROJECT' }]
      }],
      traceId: 'trace-roles',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const roles = await listProjectRoles(workspace, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/roles');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
  assert.equal(roles[0]?.roleCode, 'PROJECT_OWNER');
});

test('project unit catalog stays within the public workspace and uses the Cookie session', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: [{ unitId: 5, unitName: '设计院', unitType: 'DESIGN', status: 'ACTIVE' }],
      traceId: 'trace-units',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const units = await listProjectUnits(workspace, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/units');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
  assert.equal(units[0]?.unitId, 5);
});

test('web invitation uses the public workspace, Cookie and never repeats projectId in its body', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        invitationId: 701,
        activationId: 'a'.repeat(43),
        expiresAt: '2026-07-15T00:00:00Z'
      },
      traceId: 'trace-invite',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const invitation = await createWebInvitation(workspace, {
    phoneNumber: '13800138000',
    inviteeName: '外部设计师',
    roleId: 7,
    unitId: 5
  }, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/web-invitations');
  assert.equal(capturedInit?.method, 'POST');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    phoneNumber: '13800138000',
    inviteeName: '外部设计师',
    roleId: 7,
    unitId: 5
  });
  assert.equal(invitation.invitationId, 701);
});

test('web invitation list exposes only management metadata through the Cookie session', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: [{
        invitationId: 701,
        inviteeName: '外部设计师',
        phoneMasked: '138****8000',
        unitName: '设计院',
        roleName: '受邀外部方',
        status: 'ISSUED',
        expiresAt: '2026-07-18T00:00:00Z',
        activatedAt: null,
        revokedAt: null,
        createdAt: '2026-07-17T00:00:00Z'
      }],
      traceId: 'trace-invitation-list',
      timestamp: '2026-07-17T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const invitations = await listWebInvitations(workspace, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/web-invitations');
  assert.equal(capturedInit?.method ?? 'GET', 'GET');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
  assert.deepEqual([invitations[0]?.status, invitations[0]?.activatedAt], ['ISSUED', null]);
  assert.equal('activationId' in (invitations[0] ?? {}), false);
});

test('web invitation revocation is scoped to the public workspace and Cookie session', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: null,
      traceId: 'trace-revoke',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await revokeWebInvitation(workspace, 701, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/web-invitations/701:revoke');
  assert.equal(capturedInit?.method, 'POST');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
});

test('member unit update keeps the member id in the resource path and allows a null unit', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        memberId: 91,
        userId: 11,
        displayName: '内部员工',
        memberType: 'INTERNAL',
        roleIds: [1],
        roleNames: ['项目负责人'],
        status: 'ACTIVE',
        authVersion: 5
      },
      traceId: 'trace-member-unit',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const member = await updateProjectMemberUnit(workspace, 91, { unitId: null }, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/members/91');
  assert.equal(capturedInit?.method, 'PATCH');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), { unitId: null });
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
  assert.equal(member.authVersion, 5);
});

test('member role replacement uses PUT on the member role resource with a change reason', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        memberId: 91,
        userId: 11,
        displayName: '内部员工',
        memberType: 'INTERNAL',
        roleIds: [2],
        roleNames: ['参与人'],
        status: 'ACTIVE',
        authVersion: 6
      },
      traceId: 'trace-member-roles',
      timestamp: '2026-07-17T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await replaceProjectMemberRoles(workspace, 91, {
    roleIds: [2],
    changeReason: '调整项目分工'
  }, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/members/91/roles');
  assert.equal(capturedInit?.method, 'PUT');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    roleIds: [2],
    changeReason: '调整项目分工'
  });
});

test('external member disable posts the mandatory change reason to its action resource', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: null,
      traceId: 'trace-disable-member',
      timestamp: '2026-07-17T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await disableProjectMember(workspace, 91, {
    changeReason: '外部协作已结束'
  }, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/members/91:disable');
  assert.equal(capturedInit?.method, 'POST');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    changeReason: '外部协作已结束'
  });
});

test('custom role creation sends its description and project-local permissions', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        roleId: 8,
        roleCode: 'CUSTOM_DESIGN_REVIEWER',
        roleName: '设计审核人',
        description: '负责设计文件复核',
        roleType: 'CUSTOM',
        status: 'ACTIVE',
        builtIn: false,
        permissions: [{ module: 'DESIGN', action: 'REVIEW', dataScope: 'PROJECT' }]
      },
      traceId: 'trace-role-mutation',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const permissions = [{ module: 'DESIGN', action: 'REVIEW', dataScope: 'PROJECT' as const }];
  const role = await createProjectRole(workspace, {
    roleName: '设计审核人',
    description: '负责设计文件复核',
    permissions
  }, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/roles');
  assert.equal(capturedInit?.method, 'POST');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    roleName: '设计审核人',
    description: '负责设计文件复核',
    permissions
  });
  assert.equal(role.roleType, 'CUSTOM');
});

test('custom role update keeps the role id in the resource path and sends a change reason', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        roleId: 8,
        roleCode: 'CUSTOM_DESIGN_REVIEWER',
        roleName: '设计复审人',
        description: '复核设计文件',
        roleType: 'CUSTOM',
        status: 'ACTIVE',
        builtIn: false,
        permissions: [{ module: 'DESIGN', action: 'REVIEW', dataScope: 'PROJECT' }]
      },
      traceId: 'trace-role-update',
      timestamp: '2026-07-17T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };
  const permissions = [{ module: 'DESIGN', action: 'REVIEW', dataScope: 'PROJECT' as const }];

  await updateProjectRole(workspace, 8, {
    roleName: '设计复审人',
    description: '复核设计文件',
    permissions,
    changeReason: '职责调整'
  }, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/roles/8');
  assert.equal(capturedInit?.method, 'PATCH');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    roleName: '设计复审人',
    description: '复核设计文件',
    permissions,
    changeReason: '职责调整'
  });
});

test('custom role disable posts the mandatory change reason to its action resource', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: null,
      traceId: 'trace-disable-role',
      timestamp: '2026-07-17T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await disableProjectRole(workspace, 8, { changeReason: '角色已不再使用' }, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/roles/8:disable');
  assert.equal(capturedInit?.method, 'POST');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    changeReason: '角色已不再使用'
  });
});

test('project unit creation stays within the active workspace', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: { unitId: 5, unitName: '设计院', unitType: 'DESIGN', status: 'ACTIVE' },
      traceId: 'trace-unit-mutation',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await createProjectUnit(workspace, { unitName: '设计院', unitType: 'DESIGN' }, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/units');
  assert.equal(capturedInit?.method, 'POST');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    unitName: '设计院',
    unitType: 'DESIGN'
  });
});

test('project unit update keeps the unit id in the resource path', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: { unitId: 5, unitName: '联合设计院', unitType: 'DESIGN', status: 'ACTIVE' },
      traceId: 'trace-unit-update',
      timestamp: '2026-07-17T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await updateProjectUnit(workspace, 5, {
    unitName: '联合设计院',
    unitType: 'DESIGN'
  }, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/units/5');
  assert.equal(capturedInit?.method, 'PATCH');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    unitName: '联合设计院',
    unitType: 'DESIGN'
  });
});

test('project unit disable posts to its action resource without inventing a request body', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: null,
      traceId: 'trace-disable-unit',
      timestamp: '2026-07-17T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await disableProjectUnit(workspace, 5, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/units/5:disable');
  assert.equal(capturedInit?.method, 'POST');
  assert.equal(capturedInit?.body, undefined);
});

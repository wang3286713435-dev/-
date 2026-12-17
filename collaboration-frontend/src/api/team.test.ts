import assert from 'node:assert/strict';
import test from 'node:test';

import {
  listProjectMembers,
  listProjectRoles,
  listProjectUnits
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
  targetPath: '/p/503/files',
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

  const members = await listProjectMembers(workspace, { signal: abortController.signal }, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/members');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
  assert.equal(new Headers(capturedInit?.headers).get('Authorization'), null);
  assert.equal(capturedInit?.signal, abortController.signal);
  assert.equal(members[0]?.displayName, '项目负责人');
});

test('team role and unit reads stay scoped to the active project via Cookie session', async () => {
  const calls: string[] = [];
  const fetcher: typeof fetch = async (input, init) => {
    calls.push(String(input));
    assert.equal(init?.credentials, 'include');
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: [],
      traceId: 'trace-team-reads',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await listProjectRoles(workspace, fetcher);
  await listProjectUnits(workspace, fetcher);

  assert.deepEqual(calls, [
    '/api/collaboration/projects/503/roles',
    '/api/collaboration/projects/503/units'
  ]);
});

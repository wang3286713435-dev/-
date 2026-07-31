import assert from 'node:assert/strict';
import test from 'node:test';

import {
  filterProjectMembers,
  memberDirectoryAction,
  resolveMemberDirectConversationState
} from './member-directory-state';
import type { CollaborationProjectMember } from '@/types/collaboration';

function member(
  overrides: Partial<CollaborationProjectMember> = {}
): CollaborationProjectMember {
  return {
    memberId: 91,
    userId: 11,
    displayName: '李工',
    phoneMasked: null,
    memberType: 'INTERNAL',
    unitId: 8,
    unitName: '设计单位',
    roleIds: [2],
    roleNames: ['设计审核人'],
    status: 'ACTIVE',
    authVersion: 4,
    directConversationState: 'AVAILABLE',
    directConversationTargetId: 'mbr_0123456789abcdef0123456789abcdef',
    isCurrentUser: false,
    ...overrides
  };
}

test('directory action precedence is SELF then EXTERNAL then disabled then chat permissions then available', () => {
  assert.equal(resolveMemberDirectConversationState(member({
    isCurrentUser: true,
    memberType: 'EXTERNAL',
    status: 'DISABLED',
    directConversationState: 'AVAILABLE'
  })), 'SELF');
  assert.equal(resolveMemberDirectConversationState(member({
    memberType: 'EXTERNAL',
    status: 'DISABLED',
    directConversationState: 'AVAILABLE'
  })), 'EXTERNAL');
  assert.equal(resolveMemberDirectConversationState(member({
    status: 'DISABLED',
    directConversationState: 'REQUESTER_CHAT_FORBIDDEN'
  })), 'MEMBER_DISABLED');
  assert.equal(resolveMemberDirectConversationState(member({
    directConversationState: 'REQUESTER_CHAT_FORBIDDEN'
  })), 'REQUESTER_CHAT_FORBIDDEN');
  assert.equal(resolveMemberDirectConversationState(member({
    directConversationState: 'TARGET_CHAT_UNAVAILABLE'
  })), 'TARGET_CHAT_UNAVAILABLE');
  assert.equal(resolveMemberDirectConversationState(member()), 'AVAILABLE');
});

test('unknown or incomplete direct-conversation data fails closed', () => {
  const unknown = member({
    directConversationState: 'FUTURE_STATE' as CollaborationProjectMember['directConversationState']
  });
  const missingTarget = member({ directConversationTargetId: null });

  assert.equal(resolveMemberDirectConversationState(unknown), 'UNKNOWN');
  assert.equal(memberDirectoryAction(unknown).canStartDirectConversation, false);
  assert.equal(memberDirectoryAction(unknown).label, '查看资料；暂时无法联系');
  assert.equal(resolveMemberDirectConversationState(missingTarget), 'UNKNOWN');
});

test('an unknown member type cannot become AVAILABLE', () => {
  const unknownType = member({
    memberType: 'FUTURE_MEMBER_TYPE' as CollaborationProjectMember['memberType']
  });

  assert.equal(resolveMemberDirectConversationState(unknownType), 'UNKNOWN');
  assert.equal(memberDirectoryAction(unknownType).canStartDirectConversation, false);
});

test('a non-ACTIVE member status cannot become AVAILABLE', () => {
  const unknownStatus = member({
    status: 'FUTURE_STATUS' as CollaborationProjectMember['status']
  });

  assert.equal(resolveMemberDirectConversationState(unknownStatus), 'UNKNOWN');
  assert.equal(memberDirectoryAction(unknownStatus).canStartDirectConversation, false);
});

test('AVAILABLE requires the canonical opaque member target format', () => {
  for (const directConversationTargetId of [
    '91',
    'mbr_short',
    'mbr_0123456789ABCDEF0123456789ABCDEF',
    ' cnv_0123456789abcdef0123456789abcdef '
  ]) {
    const invalidTarget = member({ directConversationTargetId });
    assert.equal(resolveMemberDirectConversationState(invalidTarget), 'UNKNOWN');
    assert.equal(memberDirectoryAction(invalidTarget).canStartDirectConversation, false);
  }
});

test('each frozen state has one truthful member action', () => {
  const cases = [
    ['SELF', '我的项目资料'],
    ['EXTERNAL', '查看资料；外部成员暂不支持项目聊天'],
    ['MEMBER_DISABLED', '查看资料；该成员当前不可联系'],
    ['REQUESTER_CHAT_FORBIDDEN', '查看资料；当前角色无发起对话权限'],
    ['TARGET_CHAT_UNAVAILABLE', '查看资料；该成员当前未开通项目消息'],
    ['AVAILABLE', '发起对话']
  ] as const;

  for (const [directConversationState, label] of cases) {
    const item = member({
      isCurrentUser: directConversationState === 'SELF',
      memberType: directConversationState === 'EXTERNAL' ? 'EXTERNAL' : 'INTERNAL',
      status: directConversationState === 'MEMBER_DISABLED' ? 'DISABLED' : 'ACTIVE',
      directConversationState,
      directConversationTargetId: directConversationState === 'AVAILABLE'
        ? 'mbr_0123456789abcdef0123456789abcdef'
        : null
    });
    assert.equal(memberDirectoryAction(item).label, label);
  }
});

test('every non-chat state still opens the minimal read-only member profile', () => {
  for (const directConversationState of [
    'SELF',
    'EXTERNAL',
    'MEMBER_DISABLED',
    'REQUESTER_CHAT_FORBIDDEN',
    'TARGET_CHAT_UNAVAILABLE'
  ] as const) {
    const item = member({
      isCurrentUser: directConversationState === 'SELF',
      memberType: directConversationState === 'EXTERNAL' ? 'EXTERNAL' : 'INTERNAL',
      status: directConversationState === 'MEMBER_DISABLED' ? 'DISABLED' : 'ACTIVE',
      directConversationState,
      directConversationTargetId: null
    });
    assert.equal(memberDirectoryAction(item).opensProfile, true);
    assert.equal(memberDirectoryAction(item).canStartDirectConversation, false);
  }

  const unknown = member({
    directConversationState: 'FUTURE_STATE' as CollaborationProjectMember['directConversationState'],
    directConversationTargetId: null
  });
  assert.equal(memberDirectoryAction(unknown).opensProfile, true);
  assert.equal(memberDirectoryAction(unknown).canStartDirectConversation, false);
});

test('directory search matches only real name, unit, role and status fields', () => {
  const members = [
    member(),
    member({
      memberId: 92,
      displayName: '王工',
      unitName: '施工单位',
      roleNames: ['项目成员'],
      memberType: 'EXTERNAL',
      status: 'DISABLED',
      directConversationState: 'EXTERNAL',
      directConversationTargetId: null
    })
  ];

  for (const query of ['李工', '设计单位', '审核人', '有效']) {
    assert.deepEqual(filterProjectMembers(members, query).map((item) => item.memberId), [91]);
  }
  for (const query of ['王工', '施工单位', '项目成员', '外部', '已停用']) {
    assert.deepEqual(filterProjectMembers(members, query).map((item) => item.memberId), [92]);
  }
  assert.deepEqual(filterProjectMembers(members, '在线'), []);
});

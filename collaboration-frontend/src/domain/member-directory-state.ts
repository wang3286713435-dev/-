import type {
  CollaborationProjectMember,
  DirectConversationState
} from '@/types/collaboration';

export type MemberDirectConversationState =
  | DirectConversationState
  | 'UNKNOWN';

export type MemberDirectoryAction = {
  state: MemberDirectConversationState;
  label: string;
  canStartDirectConversation: boolean;
  opensProfile: boolean;
};

const MEMBER_DIRECT_TARGET_PATTERN = /^mbr_[0-9a-f]{32}$/;

export function isValidMemberDirectConversationTarget(
  target: string | null | undefined
): target is string {
  return typeof target === 'string'
    && MEMBER_DIRECT_TARGET_PATTERN.test(target);
}

export function resolveMemberDirectConversationState(
  member: CollaborationProjectMember
): MemberDirectConversationState {
  if (member.isCurrentUser || member.directConversationState === 'SELF') {
    return 'SELF';
  }
  if (
    member.memberType === 'EXTERNAL'
    || member.directConversationState === 'EXTERNAL'
  ) {
    return 'EXTERNAL';
  }
  if (
    member.status === 'DISABLED'
    || member.directConversationState === 'MEMBER_DISABLED'
  ) {
    return 'MEMBER_DISABLED';
  }
  if (member.directConversationState === 'REQUESTER_CHAT_FORBIDDEN') {
    return 'REQUESTER_CHAT_FORBIDDEN';
  }
  if (member.directConversationState === 'TARGET_CHAT_UNAVAILABLE') {
    return 'TARGET_CHAT_UNAVAILABLE';
  }
  if (
    member.memberType === 'INTERNAL'
    && member.status === 'ACTIVE'
    && member.directConversationState === 'AVAILABLE'
    && isValidMemberDirectConversationTarget(member.directConversationTargetId)
  ) {
    return 'AVAILABLE';
  }
  return 'UNKNOWN';
}

export function memberDirectoryAction(
  member: CollaborationProjectMember
): MemberDirectoryAction {
  const state = resolveMemberDirectConversationState(member);
  switch (state) {
    case 'SELF':
      return action(state, '我的项目资料', false, true);
    case 'EXTERNAL':
      return action(state, '查看资料；外部成员暂不支持项目聊天', false, true);
    case 'MEMBER_DISABLED':
      return action(state, '查看资料；该成员当前不可联系', false, true);
    case 'REQUESTER_CHAT_FORBIDDEN':
      return action(state, '查看资料；当前角色无发起对话权限', false, true);
    case 'TARGET_CHAT_UNAVAILABLE':
      return action(state, '查看资料；该成员当前未开通项目消息', false, true);
    case 'AVAILABLE':
      return action(state, '发起对话', true);
    default:
      return action('UNKNOWN', '查看资料；暂时无法联系', false, true);
  }
}

export function filterProjectMembers(
  members: readonly CollaborationProjectMember[],
  query: string
): CollaborationProjectMember[] {
  const normalizedQuery = query.trim().toLocaleLowerCase();
  if (!normalizedQuery) return [...members];
  return members.filter((member) => [
    member.displayName,
    member.unitName ?? '',
    ...member.roleNames,
    member.memberType === 'INTERNAL' ? '内部' : '外部',
    member.status === 'ACTIVE' ? '有效' : '已停用'
  ].join(' ').toLocaleLowerCase().includes(normalizedQuery));
}

function action(
  state: MemberDirectConversationState,
  label: string,
  canStartDirectConversation = false,
  opensProfile = false
): MemberDirectoryAction {
  return { state, label, canStartDirectConversation, opensProfile };
}

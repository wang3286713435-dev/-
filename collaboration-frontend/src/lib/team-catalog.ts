import type {
  CollaborationDataScope,
  CollaborationRolePermission,
  CollaborationWebInvitation
} from '@/types/collaboration';

export type RolePermissionActionOption = {
  readonly action: string;
  readonly label: string;
};

export type RolePermissionModuleOption = {
  readonly module: string;
  readonly label: string;
  readonly actions: ReadonlyArray<RolePermissionActionOption>;
};

export const CUSTOM_ROLE_SCOPE_OPTIONS = [
  { value: 'SELF', label: '本人' },
  { value: 'UNIT', label: '本单位' },
  { value: 'SHARED', label: '明确共享' },
  { value: 'PROJECT', label: '当前项目' }
] as const;

const ACTION_LABELS: Readonly<Record<string, string>> = {
  VIEW: '查看',
  CREATE: '新建',
  EDIT: '编辑',
  SUBMIT: '提交',
  APPROVE: '审核',
  RETURN: '退回',
  ASSIGN: '分派',
  CLOSE: '关闭',
  DOWNLOAD: '下载',
  COMMENT: '评论',
  EXPORT: '导出'
};

const BUSINESS_ACTIONS = [
  'VIEW',
  'CREATE',
  'EDIT',
  'SUBMIT',
  'APPROVE',
  'RETURN',
  'ASSIGN',
  'CLOSE',
  'DOWNLOAD',
  'COMMENT'
] as const;

function actions(...values: ReadonlyArray<string>): ReadonlyArray<RolePermissionActionOption> {
  return values.map((action) => ({ action, label: ACTION_LABELS[action] ?? action }));
}

const ROLE_PERMISSION_DISPLAY_CATALOG: ReadonlyArray<RolePermissionModuleOption> = [
  {
    module: 'HOME',
    label: '项目首页',
    actions: actions('VIEW')
  },
  { module: 'PLAN', label: '计划任务', actions: actions(...BUSINESS_ACTIONS) },
  { module: 'DESIGN', label: '设计协同', actions: actions(...BUSINESS_ACTIONS) },
  { module: 'DOCUMENT', label: '公文管理', actions: actions(...BUSINESS_ACTIONS) },
  { module: 'MEETING', label: '会议管理', actions: actions(...BUSINESS_ACTIONS) },
  { module: 'SITE', label: '现场管理', actions: actions(...BUSINESS_ACTIONS) },
  { module: 'BIM', label: 'BIM 协同', actions: actions(...BUSINESS_ACTIONS) },
  { module: 'FILE', label: '项目文件', actions: actions(...BUSINESS_ACTIONS) },
  { module: 'DELIVERY', label: '交付管理', actions: actions(...BUSINESS_ACTIONS) },
  { module: 'REPORT', label: '统计报表', actions: actions('VIEW', 'EXPORT') },
  { module: 'BUSINESS', label: '经营摘要', actions: actions('VIEW') },
  { module: 'TEAM', label: '项目团队', actions: actions('VIEW') }
];

export const CUSTOM_ROLE_PERMISSION_CATALOG: ReadonlyArray<RolePermissionModuleOption> =
  ROLE_PERMISSION_DISPLAY_CATALOG.filter((group) => group.module !== 'BUSINESS');

const CUSTOM_ROLE_SCOPES = new Set<string>(
  CUSTOM_ROLE_SCOPE_OPTIONS.map((scope) => scope.value)
);

export function toCustomRolePermissions(
  selection: Readonly<Record<string, string | undefined>>
): CollaborationRolePermission[] {
  const result: CollaborationRolePermission[] = [];
  for (const group of CUSTOM_ROLE_PERMISSION_CATALOG) {
    for (const action of group.actions) {
      const dataScope = selection[`${group.module}:${action.action}`];
      if (!dataScope || !CUSTOM_ROLE_SCOPES.has(dataScope)) continue;
      result.push({
        module: group.module,
        action: action.action,
        dataScope: dataScope as CollaborationDataScope
      });
    }
  }
  return result;
}

export function toCustomRoleSelection(
  permissions: ReadonlyArray<CollaborationRolePermission>
): Record<string, CollaborationDataScope> {
  const candidate: Record<string, string> = {};
  for (const permission of permissions) {
    candidate[`${permission.module}:${permission.action}`] = permission.dataScope;
  }
  return Object.fromEntries(
    toCustomRolePermissions(candidate).map((permission) => [
      `${permission.module}:${permission.action}`,
      permission.dataScope
    ])
  );
}

const SCOPE_LABELS: Readonly<Record<CollaborationDataScope, string>> = {
  SELF: '本人',
  UNIT: '本单位',
  DISCIPLINE: '本专业',
  SHARED: '明确共享',
  PROJECT: '当前项目'
};

export function rolePermissionLabel(permission: CollaborationRolePermission): string {
  const group = ROLE_PERMISSION_DISPLAY_CATALOG.find((candidate) =>
    candidate.module === permission.module
  );
  const action = group?.actions.find((candidate) => candidate.action === permission.action);
  return [
    group?.label ?? '其他权限',
    action?.label ?? '其他操作',
    SCOPE_LABELS[permission.dataScope]
  ].join(' · ');
}

export function isWebInvitationRevocable(
  invitation: CollaborationWebInvitation,
  now = Date.now()
): boolean {
  if (invitation.status !== 'ISSUED') return false;
  const expiresAt = Date.parse(invitation.expiresAt);
  return Number.isFinite(expiresAt) && expiresAt > now;
}

export function invitationStatusLabel(
  invitation: CollaborationWebInvitation,
  now = Date.now()
): string {
  if (invitation.status === 'ACTIVATED') return '已激活';
  if (invitation.status === 'REVOKED') return '已撤销';
  return isWebInvitationRevocable(invitation, now) ? '待激活' : '已过期';
}

export function createInvitationActivationUrl(activationId: string, origin: string): string {
  const activationUrl = new URL('/activate', origin);
  activationUrl.hash = new URLSearchParams({ activationId }).toString();
  return activationUrl.href;
}

import type { CollaborationIconName } from './CollaborationIcon.vue';

export type WorkspaceNavigationItem = {
  name: 'project-overview' | 'project-team' | 'project-messages' | 'project-files'
    | 'project-models';
  label: string;
  icon: CollaborationIconName;
  permission: 'COLLAB:ENTER:PROJECT' | 'TEAM:VIEW:PROJECT' | 'CHAT:VIEW:PROJECT'
    | 'FILE:VIEW:PROJECT' | 'BIM:VIEW:PROJECT';
};

export type WorkspaceNavigationGroup = {
  id: 'workspace' | 'delivery';
  label: string;
  items: readonly WorkspaceNavigationItem[];
};

export const WORKSPACE_NAVIGATION_GROUPS: readonly WorkspaceNavigationGroup[] = [
  {
    id: 'workspace',
    label: '项目工作台',
    items: [
      {
        name: 'project-overview',
        label: '概览',
        icon: 'layout-dashboard',
        permission: 'COLLAB:ENTER:PROJECT'
      },
      {
        name: 'project-team',
        label: '成员',
        icon: 'users-round',
        permission: 'TEAM:VIEW:PROJECT'
      },
      {
        name: 'project-messages',
        label: '消息',
        icon: 'message-square',
        permission: 'CHAT:VIEW:PROJECT'
      }
    ]
  },
  {
    id: 'delivery',
    label: '交付资料',
    items: [
      {
        name: 'project-files',
        label: '文件管理',
        icon: 'folder-open',
        permission: 'FILE:VIEW:PROJECT'
      }
    ]
  }
] as const;

export function visibleWorkspaceNavigation(
  permissions: readonly string[] | undefined,
  bimLwV2ViewerEnabled = false
): WorkspaceNavigationGroup[] {
  const granted = new Set(permissions ?? []);
  return WORKSPACE_NAVIGATION_GROUPS
    .map((group) => ({
      ...group,
      items: [
        ...group.items,
        ...(group.id === 'delivery' && bimLwV2ViewerEnabled ? [{
          name: 'project-models' as const,
          label: '轻量化模型',
          icon: 'boxes' as const,
          permission: 'BIM:VIEW:PROJECT' as const
        }] : [])
      ].filter((item) => granted.has(item.permission))
    }))
    .filter((group) => group.items.length > 0);
}

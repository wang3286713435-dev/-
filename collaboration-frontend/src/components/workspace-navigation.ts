import type { CollaborationIconName } from './CollaborationIcon.vue';

export type WorkspaceNavigationItem = {
  name: 'project-overview' | 'project-team' | 'project-messages';
  label: string;
  icon: CollaborationIconName;
  permission: 'COLLAB:ENTER:PROJECT' | 'TEAM:VIEW:PROJECT' | 'CHAT:VIEW:PROJECT';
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
    // FE-1 does not advertise file/BIM until both route and capability are real.
    items: []
  }
] as const;

export function visibleWorkspaceNavigation(
  permissions: readonly string[] | undefined
): WorkspaceNavigationGroup[] {
  const granted = new Set(permissions ?? []);
  return WORKSPACE_NAVIGATION_GROUPS
    .map((group) => ({
      ...group,
      items: group.items.filter((item) => granted.has(item.permission))
    }))
    .filter((group) => group.items.length > 0);
}

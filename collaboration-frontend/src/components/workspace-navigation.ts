import type { CollaborationIconName } from './CollaborationIcon.vue';

export type WorkspaceNavigationItem = {
  name: 'project-files' | 'project-models' | 'project-team' | 'project-messages';
  label: string;
  icon: CollaborationIconName;
  permission: 'FILE:VIEW:PROJECT' | 'BIM:VIEW:PROJECT' | 'TEAM:VIEW:PROJECT' | 'CHAT:VIEW:PROJECT';
};

export type WorkspaceNavigationGroup = {
  id: 'workspace';
  label: string;
  items: readonly WorkspaceNavigationItem[];
};

const BASE_NAVIGATION_ITEMS: readonly WorkspaceNavigationItem[] = [
  {
    name: 'project-files',
    label: '文件管理',
    icon: 'folder-open',
    permission: 'FILE:VIEW:PROJECT'
  },
  {
    name: 'project-models',
    label: '轻量化模型',
    icon: 'boxes',
    permission: 'BIM:VIEW:PROJECT'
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
] as const;

export const WORKSPACE_NAVIGATION_GROUPS: readonly WorkspaceNavigationGroup[] = [
  {
    id: 'workspace',
    label: '项目工作区',
    items: BASE_NAVIGATION_ITEMS
  }
] as const;

export function visibleWorkspaceNavigation(
  permissions: readonly string[] | undefined,
  bimLwV2ViewerEnabled = false,
  chatEnabled = false,
  teamEnabled = false
): WorkspaceNavigationGroup[] {
  const granted = new Set(permissions ?? []);
  const items = BASE_NAVIGATION_ITEMS.filter((item) => {
    if (item.name === 'project-models' && !bimLwV2ViewerEnabled) return false;
    if (item.name === 'project-team' && !teamEnabled) return false;
    if (item.name === 'project-messages' && !chatEnabled) return false;
    return granted.has(item.permission);
  });
  return items.length > 0
    ? [{ id: 'workspace', label: '项目工作区', items }]
    : [];
}

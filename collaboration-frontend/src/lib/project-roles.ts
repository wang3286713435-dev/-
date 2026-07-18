import type { CollaborationProjectRole } from '@/types/collaboration';

const FORBIDDEN_EXTERNAL_ROLE_CODES = new Set(['PROJECT_OWNER', 'PROJECT_ADMIN']);

export function hasProjectPermission(
  permissions: string[] | undefined,
  module: string,
  action: string
): boolean {
  const expectedModule = module.toUpperCase();
  const expectedAction = action.toUpperCase();
  return permissions?.some((permission) => {
    const parts = permission.split(':');
    return parts.length === 3
      && parts[0]?.toUpperCase() === expectedModule
      && parts[1]?.toUpperCase() === expectedAction
      && parts[2]?.toUpperCase() === 'PROJECT';
  }) ?? false;
}

export function isExternallyAssignableRole(role: CollaborationProjectRole): boolean {
  if (role.status !== 'ACTIVE' || FORBIDDEN_EXTERNAL_ROLE_CODES.has(role.roleCode.toUpperCase())) {
    return false;
  }
  return role.permissions.every((permission) => {
    const dataScope = permission.dataScope.toUpperCase();
    const hasSafeScope = dataScope === 'SELF' || dataScope === 'SHARED';
    const hasSafeTeamAction = permission.module.toUpperCase() !== 'TEAM'
      || permission.action.toUpperCase() === 'VIEW';
    return hasSafeScope && hasSafeTeamAction;
  });
}

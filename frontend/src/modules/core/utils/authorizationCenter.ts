export interface ProjectRoleAssignment {
  projectId: number;
  roleCode: string;
}

export interface ProjectRoleGroup {
  projectId: number;
  roleCodes: string[];
}

export interface AuthorizationChangeSummaryLike {
  changeType: string;
  targetUserId: number | null;
  targetDisplayName: string | null;
  projectCount: number | null;
  roleAssignmentCount: number | null;
  roleCodes: string[];
  targetType: string;
  targetOrganizationUnitId: number | null;
  affectedUserCount: number | null;
  managementEnabled: boolean | null;
}

export function groupProjectRoleAssignments(
  assignments: ProjectRoleAssignment[]
): ProjectRoleGroup[] {
  const grouped = new Map<number, Set<string>>();
  assignments.forEach(({ projectId, roleCode }) => {
    if (!grouped.has(projectId)) grouped.set(projectId, new Set());
    grouped.get(projectId)?.add(roleCode);
  });
  return [...grouped.entries()]
    .sort(([left], [right]) => left - right)
    .map(([projectId, roleCodes]) => ({
      projectId,
      roleCodes: [...roleCodes].sort()
    }));
}

export function applyRoleToProjects(
  groups: ProjectRoleGroup[],
  selectedProjectIds: number[],
  roleCode: string,
  enabled: boolean
): ProjectRoleGroup[] {
  const selected = new Set(selectedProjectIds);
  const result = new Map(
    groups.map(({ projectId, roleCodes }) => [projectId, new Set(roleCodes)])
  );

  selected.forEach((projectId) => {
    const roles = result.get(projectId) ?? new Set<string>();
    if (enabled) roles.add(roleCode);
    else roles.delete(roleCode);
    if (roles.size > 0) result.set(projectId, roles);
    else result.delete(projectId);
  });

  return [...result.entries()]
    .sort(([left], [right]) => left - right)
    .map(([projectId, roleCodes]) => ({
      projectId,
      roleCodes: [...roleCodes].sort()
    }));
}

export function inheritedSystemRoleCodes(
  effectiveRoleCodes: string[],
  directRoleCodes: string[]
): string[] {
  const direct = new Set(directRoleCodes);
  return [...new Set(effectiveRoleCodes)]
    .filter((roleCode) => !direct.has(roleCode))
    .sort();
}

export function formatAuthorizationChangeSummary(
  summary: AuthorizationChangeSummaryLike
): string {
  const target = summary.targetDisplayName || '当前对象';
  if (summary.changeType === 'EMPLOYEE_PROJECT_ROLES') {
    return `${target}：将覆盖 ${summary.projectCount ?? 0} 个项目中的 ${summary.roleAssignmentCount ?? 0} 项角色分配。`;
  }
  if (summary.changeType === 'EMPLOYEE_DENIALS') {
    return `${target}：将更新个人禁用项，影响 ${summary.projectCount ?? 0} 个项目。`;
  }
  if (summary.changeType === 'EMPLOYEE_SYSTEM_ROLES') {
    return `${target}：将更新直属系统角色。`;
  }
  if (summary.changeType === 'ORGANIZATION_MANAGEMENT') {
    const action = summary.managementEnabled ? '设为' : '取消';
    return `${action}管理部门，预计影响 ${summary.affectedUserCount ?? 0} 名员工。`;
  }
  if (summary.changeType === 'PROJECT_ROLE_TEMPLATE') {
    return `将更新角色模板及其逐项权限。`;
  }
  return '将应用本次权限变更。';
}

import type { AuthorizationChange, EmployeeProjectRoleUpdatePayload } from '../api/types';

export type SimpleEmployeeIdentity = 'admin' | 'employee';

export function simpleEmployeeIdentity(effectiveSystemRoleCodes: readonly string[]): SimpleEmployeeIdentity {
  return effectiveSystemRoleCodes.includes('SUPER_ADMIN') ? 'admin' : 'employee';
}


export function membershipPayload(projectIds: readonly number[]): EmployeeProjectRoleUpdatePayload {
  if (projectIds.some((id) => !Number.isSafeInteger(id) || id <= 0)) throw new Error('项目编号无效，请重新加载');
  return { confirmed: true, assignments: [...new Set(projectIds)].sort((a, b) => a - b)
    .map((projectId) => ({ projectId, roleCode: 'DELIVERY_MEMBER' })) };
}

export function identityChange(userId: number, identity: SimpleEmployeeIdentity): AuthorizationChange {
  return {
    changeType: 'EMPLOYEE_SYSTEM_ROLES', targetUserId: userId,
    systemRoleCodes: identity === 'admin' ? ['SUPER_ADMIN'] : [],
    assignments: [], projectDenials: [], permissionDenials: [],
    targetOrganizationUnitId: null, managementEnabled: null, roleTemplate: null
  };
}

export interface EmployeeRequestToken { readonly userId: number; readonly generation: number }

/** Each open gets a new generation, including reopen of the same employee. */
export function createEmployeeRequestScope() {
  let generation = 0;
  let active: EmployeeRequestToken | null = null;
  return {
    open(userId: number): EmployeeRequestToken { active = { userId, generation: ++generation }; return active; },
    close() { active = null; },
    current() { return active; },
    isCurrent(token: EmployeeRequestToken) { return active === token; }
  };
}

export async function saveForCurrentEmployee<T>(
  scope: ReturnType<typeof createEmployeeRequestScope>, token: EmployeeRequestToken,
  confirm: () => Promise<unknown>, save: () => Promise<T>, apply: (result: T) => void
): Promise<boolean> {
  if (!scope.isCurrent(token)) return false;
  await confirm();
  if (!scope.isCurrent(token)) return false;
  const result = await save();
  if (!scope.isCurrent(token)) return false;
  apply(result);
  return true;
}

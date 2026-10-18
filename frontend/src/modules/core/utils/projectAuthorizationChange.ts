import type { EmployeeProjectRoleUpdatePayload } from '@/modules/core/api/types';

type ProjectRoleAssignment = EmployeeProjectRoleUpdatePayload['assignments'][number];

export interface ProjectAuthorizationChange {
  counts: {
    added: number;
    changed: number;
    removed: number;
  };
  message: string;
  payload: EmployeeProjectRoleUpdatePayload;
}

interface ConfirmProjectAuthorizationChangeOptions<TResult> {
  currentAssignments: ProjectRoleAssignment[];
  nextAssignments: ProjectRoleAssignment[];
  confirm: (message: string) => Promise<unknown>;
  write: (payload: EmployeeProjectRoleUpdatePayload) => Promise<TResult>;
}

export function prepareProjectAuthorizationChange(
  currentAssignments: ProjectRoleAssignment[],
  nextAssignments: ProjectRoleAssignment[]
): ProjectAuthorizationChange {
  const currentByProject = new Map(currentAssignments.map((item) => [item.projectId, item.roleCode]));
  const nextByProject = new Map(nextAssignments.map((item) => [item.projectId, item.roleCode]));
  let added = 0;
  let changed = 0;
  let removed = 0;

  nextByProject.forEach((roleCode, projectId) => {
    const currentRoleCode = currentByProject.get(projectId);
    if (!currentRoleCode) {
      added += 1;
    } else if (currentRoleCode !== roleCode) {
      changed += 1;
    }
  });

  currentByProject.forEach((_roleCode, projectId) => {
    if (!nextByProject.has(projectId)) {
      removed += 1;
    }
  });

  return {
    counts: { added, changed, removed },
    message: `将新增 ${added} 个项目、调整 ${changed} 个项目、移除 ${removed} 个项目的授权。确认保存吗？`,
    payload: {
      assignments: nextAssignments,
      confirmed: true
    }
  };
}

export async function confirmProjectAuthorizationChange<TResult>(
  options: ConfirmProjectAuthorizationChangeOptions<TResult>
): Promise<TResult> {
  const change = prepareProjectAuthorizationChange(
    options.currentAssignments,
    options.nextAssignments
  );
  await options.confirm(change.message);
  return options.write(change.payload);
}

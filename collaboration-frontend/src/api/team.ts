import { collaborationRequest } from './client';
import type {
  ActiveCollaborationWorkspace,
  CollaborationChangeReasonRequest,
  CreatedWebInvitation,
  CollaborationWebInvitation,
  CollaborationProjectMember,
  CollaborationProjectRole,
  CollaborationProjectUnit,
  CreateProjectRoleRequest,
  CreateProjectUnitRequest,
  CreateWebInvitationRequest,
  ReplaceProjectMemberRolesRequest,
  UpdateProjectMemberUnitRequest,
  UpdateProjectRoleRequest,
  UpdateProjectUnitRequest
} from '@/types/collaboration';

function workspacePath(workspace: ActiveCollaborationWorkspace, resource: string): string {
  return `/api/collaboration/projects/${workspace.projectId}/${resource}`;
}

export function listProjectMembers(
  workspace: ActiveCollaborationWorkspace,
  options: { signal?: AbortSignal } = {},
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectMember[]> {
  return collaborationRequest(
    workspacePath(workspace, 'members'),
    { signal: options.signal },
    fetcher
  );
}

export function updateProjectMemberUnit(
  workspace: ActiveCollaborationWorkspace,
  memberId: number,
  request: UpdateProjectMemberUnitRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectMember> {
  return collaborationRequest(
    workspacePath(workspace, `members/${memberId}`),
    {
      method: 'PATCH',
      body: request
    },
    fetcher
  );
}

export function replaceProjectMemberRoles(
  workspace: ActiveCollaborationWorkspace,
  memberId: number,
  request: ReplaceProjectMemberRolesRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectMember> {
  return collaborationRequest(
    workspacePath(workspace, `members/${memberId}/roles`),
    {
      method: 'PUT',
      body: request
    },
    fetcher
  );
}

export async function disableProjectMember(
  workspace: ActiveCollaborationWorkspace,
  memberId: number,
  request: CollaborationChangeReasonRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<void> {
  await collaborationRequest(
    workspacePath(workspace, `members/${memberId}:disable`),
    {
      method: 'POST',
      body: request
    },
    fetcher
  );
}

export function listProjectRoles(
  workspace: ActiveCollaborationWorkspace,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectRole[]> {
  return collaborationRequest(
    workspacePath(workspace, 'roles'),
    {},
    fetcher
  );
}

export function createProjectRole(
  workspace: ActiveCollaborationWorkspace,
  request: CreateProjectRoleRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectRole> {
  return collaborationRequest(
    workspacePath(workspace, 'roles'),
    {
      method: 'POST',
      body: request
    },
    fetcher
  );
}

export function updateProjectRole(
  workspace: ActiveCollaborationWorkspace,
  roleId: number,
  request: UpdateProjectRoleRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectRole> {
  return collaborationRequest(
    workspacePath(workspace, `roles/${roleId}`),
    {
      method: 'PATCH',
      body: request
    },
    fetcher
  );
}

export async function disableProjectRole(
  workspace: ActiveCollaborationWorkspace,
  roleId: number,
  request: CollaborationChangeReasonRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<void> {
  await collaborationRequest(
    workspacePath(workspace, `roles/${roleId}:disable`),
    {
      method: 'POST',
      body: request
    },
    fetcher
  );
}

export function listProjectUnits(
  workspace: ActiveCollaborationWorkspace,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectUnit[]> {
  return collaborationRequest(
    workspacePath(workspace, 'units'),
    {},
    fetcher
  );
}

export function createProjectUnit(
  workspace: ActiveCollaborationWorkspace,
  request: CreateProjectUnitRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectUnit> {
  return collaborationRequest(
    workspacePath(workspace, 'units'),
    {
      method: 'POST',
      body: request
    },
    fetcher
  );
}

export function updateProjectUnit(
  workspace: ActiveCollaborationWorkspace,
  unitId: number,
  request: UpdateProjectUnitRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectUnit> {
  return collaborationRequest(
    workspacePath(workspace, `units/${unitId}`),
    {
      method: 'PATCH',
      body: request
    },
    fetcher
  );
}

export async function disableProjectUnit(
  workspace: ActiveCollaborationWorkspace,
  unitId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<void> {
  await collaborationRequest(
    workspacePath(workspace, `units/${unitId}:disable`),
    {
      method: 'POST'
    },
    fetcher
  );
}

export function createWebInvitation(
  workspace: ActiveCollaborationWorkspace,
  request: CreateWebInvitationRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CreatedWebInvitation> {
  return collaborationRequest(
    workspacePath(workspace, 'web-invitations'),
    {
      method: 'POST',
      body: request
    },
    fetcher
  );
}

export function listWebInvitations(
  workspace: ActiveCollaborationWorkspace,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationWebInvitation[]> {
  return collaborationRequest(
    workspacePath(workspace, 'web-invitations'),
    {},
    fetcher
  );
}

export async function revokeWebInvitation(
  workspace: ActiveCollaborationWorkspace,
  invitationId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<void> {
  await collaborationRequest<null>(
    workspacePath(workspace, `web-invitations/${invitationId}:revoke`),
    {
      method: 'POST'
    },
    fetcher
  );
}

import { collaborationRequest } from './client';
import type {
  ActiveCollaborationWorkspace,
  CollaborationProjectMember,
  CollaborationProjectRole,
  CollaborationProjectUnit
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

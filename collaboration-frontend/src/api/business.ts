import { collaborationRequest } from './client';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  CollaborationProjectBusinessProfile,
  UpdateProjectBusinessProfileRequest
} from '@/types/business';

export function getProjectBusinessProfile(
  workspace: ActiveCollaborationWorkspace,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectBusinessProfile> {
  return collaborationRequest(
    projectBusinessPath(workspace),
    { workspaceToken: workspace.token },
    fetcher
  );
}

export function updateProjectBusinessProfile(
  workspace: ActiveCollaborationWorkspace,
  request: UpdateProjectBusinessProfileRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectBusinessProfile> {
  return collaborationRequest(
    projectBusinessPath(workspace),
    {
      method: 'PUT',
      workspaceToken: workspace.token,
      body: request
    },
    fetcher
  );
}

function projectBusinessPath(workspace: ActiveCollaborationWorkspace): string {
  return `/api/collaboration/projects/${workspace.projectId}/business-profile`;
}

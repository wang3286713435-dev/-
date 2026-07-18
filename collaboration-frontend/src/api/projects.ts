import { collaborationRequest } from './client';
import type {
  ActiveCollaborationWorkspace,
  CollaborationProjectContext,
  CollaborationProjectSummary,
  WorkspaceSessionWire
} from '@/types/collaboration';

export function listMyCollaborationProjects(
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectSummary[]> {
  return collaborationRequest('/api/collaboration/me/projects', {}, fetcher);
}

export async function enterCollaborationProject(
  projectId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<ActiveCollaborationWorkspace> {
  const workspace = await collaborationRequest<WorkspaceSessionWire>(
    `/api/collaboration/projects/${projectId}:enter`,
    { method: 'POST' },
    fetcher
  );
  return {
    ...workspace,
    token: workspace.sessionToken
  };
}

export function fetchCollaborationProjectContext(
  workspace: ActiveCollaborationWorkspace,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectContext> {
  return collaborationRequest(
    `/api/collaboration/projects/${workspace.projectId}/context`,
    { workspaceToken: workspace.token },
    fetcher
  );
}

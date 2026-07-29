import { collaborationRequest } from './client';
import type {
  ActiveCollaborationWorkspace,
  CollaborationProjectContext,
  CollaborationProjectSummary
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
  const response = await collaborationRequest<ActiveCollaborationWorkspace>(
    `/api/collaboration/projects/${projectId}:enter`,
    { method: 'POST' },
    fetcher
  );
  return {
    projectId: response.projectId,
    projectName: response.projectName,
    roleCode: response.roleCode,
    roleName: response.roleName,
    targetPath: response.targetPath,
    expiresAt: response.expiresAt
  };
}

export function fetchCollaborationProjectContext(
  projectId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectContext> {
  return collaborationRequest(
    `/api/collaboration/projects/${projectId}/context`,
    {},
    fetcher
  );
}

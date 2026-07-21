import { collaborationRequest } from './client';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { CollaborationEngineeringNode } from '@/types/engineering';

export function listProjectEngineeringTree(
  workspace: ActiveCollaborationWorkspace,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationEngineeringNode[]> {
  return collaborationRequest(
    `/api/collaboration/projects/${workspace.projectId}/engineering-tree`,
    { workspaceToken: workspace.token },
    fetcher
  );
}

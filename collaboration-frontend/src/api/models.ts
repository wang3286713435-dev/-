import {
  BIM_LW_VIEWER_SESSION_HEADER,
  collaborationBimLwViewerArtifactContentPath,
  collaborationBimLwViewerCatalogPath,
  collaborationBimLwViewerExchangePath,
  collaborationBimLwViewerLaunchPath
} from '@zhuoyu/platform-contracts';
import { collaborationRequest } from './client';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  BimLwV2ViewerArtifactCatalog,
  BimLwV2ViewerLaunch,
  BimLwV2ViewerSession
} from '@/types/assets';

export function createBimLwV2ViewerLaunch(
  workspace: ActiveCollaborationWorkspace,
  modelId: string | number,
  revisionId: string | number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<BimLwV2ViewerLaunch> {
  return collaborationRequest(
    collaborationBimLwViewerLaunchPath(String(workspace.projectId), String(modelId), String(revisionId)),
    { method: 'POST' },
    fetcher
  );
}

export function exchangeBimLwV2ViewerLaunch(
  workspace: ActiveCollaborationWorkspace,
  launchCode: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<BimLwV2ViewerSession> {
  return collaborationRequest(
    collaborationBimLwViewerExchangePath(String(workspace.projectId)),
    { method: 'POST', body: { launchCode } },
    fetcher
  );
}

export function getBimLwV2ViewerCatalog(
  workspace: ActiveCollaborationWorkspace,
  sessionHandle: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<BimLwV2ViewerArtifactCatalog> {
  return collaborationRequest(
    collaborationBimLwViewerCatalogPath(String(workspace.projectId)),
    { headers: { [BIM_LW_VIEWER_SESSION_HEADER]: sessionHandle } },
    fetcher
  );
}

export function bimLwV2ArtifactContentPath(
  workspace: ActiveCollaborationWorkspace,
  artifactHandle: string
): string {
  return collaborationBimLwViewerArtifactContentPath(
    String(workspace.projectId),
    artifactHandle
  );
}

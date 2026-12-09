import {
  BIM_LW_VIEWER_SESSION_HEADER,
  collaborationBimLwViewerArtifactContentPath,
  collaborationBimLwViewerCatalogPath,
  collaborationBimLwViewerExchangePath,
  collaborationBimLwViewerLaunchPath
} from '@zhuoyu/platform-contracts';
import { collaborationRawPut, collaborationRequest } from './client';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  AddModelRevisionNoteRequest,
  BimLwV2ViewerArtifactCatalog,
  BimLwV2ViewerLaunch,
  BimLwV2ViewerSession,
  CollaborationAssetAccessTicket,
  CollaborationModelUpload,
  CollaborationModelRevision,
  CollaborationModelSummary,
  CollaborationViewerAccessTicket,
  FinalizedModelUpload,
  PreparedModelUpload,
  PrepareModelVersionUploadRequest,
  PrepareNewModelUploadRequest,
  UpdateModelEngineeringNodeRequest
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

export function listProjectModels(
  workspace: ActiveCollaborationWorkspace,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationModelSummary[]> {
  return collaborationRequest(
    projectModelsPath(workspace),
    {},
    fetcher
  );
}

export function getProjectModel(
  workspace: ActiveCollaborationWorkspace,
  modelId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationModelSummary> {
  return collaborationRequest(
    `${projectModelsPath(workspace)}/${modelId}`,
    {},
    fetcher
  );
}

export function prepareNewModelUpload(
  workspace: ActiveCollaborationWorkspace,
  request: PrepareNewModelUploadRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<PreparedModelUpload> {
  return collaborationRequest(
    `${projectModelsPath(workspace)}:prepare-upload`,
    {
      method: 'POST',
      body: request
    },
    fetcher
  );
}

export function prepareModelVersionUpload(
  workspace: ActiveCollaborationWorkspace,
  modelId: number,
  request: PrepareModelVersionUploadRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<PreparedModelUpload> {
  return collaborationRequest(
    `${projectModelsPath(workspace)}/${modelId}/versions:prepare-upload`,
    {
      method: 'POST',
      body: request
    },
    fetcher
  );
}

export function getModelUpload(
  workspace: ActiveCollaborationWorkspace,
  uploadSessionId: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationModelUpload> {
  return collaborationRequest(
    modelUploadPath(workspace, uploadSessionId),
    {},
    fetcher
  );
}

export function uploadModelContent(
  workspace: ActiveCollaborationWorkspace,
  uploadSessionId: string,
  content: BodyInit,
  uploadTicket: string,
  contentType: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationModelUpload> {
  return collaborationRawPut(
    `${modelUploadPath(workspace, uploadSessionId)}/content`,
    content,
    {
      uploadTicket,
      contentType
    },
    fetcher
  );
}

export function finalizeModelUpload(
  workspace: ActiveCollaborationWorkspace,
  uploadSessionId: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<FinalizedModelUpload> {
  return collaborationRequest(
    `${modelUploadPath(workspace, uploadSessionId)}:finalize`,
    { method: 'POST' },
    fetcher
  );
}

export async function abortModelUpload(
  workspace: ActiveCollaborationWorkspace,
  uploadSessionId: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<void> {
  await collaborationRequest(
    modelUploadPath(workspace, uploadSessionId),
    { method: 'DELETE' },
    fetcher
  );
}

export function listModelVersions(
  workspace: ActiveCollaborationWorkspace,
  modelId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationModelRevision[]> {
  return collaborationRequest(
    `${projectModelsPath(workspace)}/${modelId}/versions`,
    {},
    fetcher
  );
}

export function retryModelVersionProcessing(
  workspace: ActiveCollaborationWorkspace,
  modelId: number,
  revisionId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationModelRevision> {
  return collaborationRequest(
    `${projectModelsPath(workspace)}/${modelId}/versions/${revisionId}:retry-processing`,
    { method: 'POST' },
    fetcher
  );
}

export async function addModelRevisionNote(
  workspace: ActiveCollaborationWorkspace,
  modelId: number,
  revisionId: number,
  request: AddModelRevisionNoteRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<void> {
  await collaborationRequest(
    `${projectModelsPath(workspace)}/${modelId}/versions/${revisionId}/notes`,
    {
      method: 'POST',
      body: request
    },
    fetcher
  );
}

export function createModelViewerTicket(
  workspace: ActiveCollaborationWorkspace,
  modelId: number,
  revisionId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationViewerAccessTicket> {
  return collaborationRequest(
    `${projectModelsPath(workspace)}/${modelId}/versions/${revisionId}/viewer-tickets`,
    { method: 'POST' },
    fetcher
  );
}

export function createModelDownloadTicket(
  workspace: ActiveCollaborationWorkspace,
  modelId: number,
  revisionId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationAssetAccessTicket> {
  return collaborationRequest(
    `${projectModelsPath(workspace)}/${modelId}/versions/${revisionId}/download-tickets`,
    { method: 'POST' },
    fetcher
  );
}

export function updateModelEngineeringNode(
  workspace: ActiveCollaborationWorkspace,
  modelId: number,
  request: UpdateModelEngineeringNodeRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationModelSummary> {
  return collaborationRequest(
    `${projectModelsPath(workspace)}/${modelId}/engineering-node`,
    {
      method: 'PATCH',
      body: request
    },
    fetcher
  );
}

export function archiveProjectModel(
  workspace: ActiveCollaborationWorkspace,
  modelId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationModelSummary> {
  return collaborationRequest(
    `${projectModelsPath(workspace)}/${modelId}:archive`,
    { method: 'POST' },
    fetcher
  );
}

export function restoreProjectModel(
  workspace: ActiveCollaborationWorkspace,
  modelId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationModelSummary> {
  return collaborationRequest(
    `${projectModelsPath(workspace)}/${modelId}:restore`,
    { method: 'POST' },
    fetcher
  );
}

function projectModelsPath(workspace: ActiveCollaborationWorkspace): string {
  return `/api/collaboration/projects/${workspace.projectId}/models`;
}

function modelUploadPath(
  workspace: ActiveCollaborationWorkspace,
  uploadSessionId: string
): string {
  return `/api/collaboration/projects/${workspace.projectId}/model-uploads/${encodeURIComponent(uploadSessionId)}`;
}

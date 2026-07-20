import { collaborationRawPut, collaborationRequest } from './client';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  AddModelRevisionNoteRequest,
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

export function listProjectModels(
  workspace: ActiveCollaborationWorkspace,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationModelSummary[]> {
  return collaborationRequest(
    projectModelsPath(workspace),
    { workspaceToken: workspace.token },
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
    { workspaceToken: workspace.token },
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
      workspaceToken: workspace.token,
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
      workspaceToken: workspace.token,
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
    { workspaceToken: workspace.token },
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
      workspaceToken: workspace.token,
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
    { method: 'POST', workspaceToken: workspace.token },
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
    { method: 'DELETE', workspaceToken: workspace.token },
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
    { workspaceToken: workspace.token },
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
    { method: 'POST', workspaceToken: workspace.token },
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
      workspaceToken: workspace.token,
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
    { method: 'POST', workspaceToken: workspace.token },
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
    { method: 'POST', workspaceToken: workspace.token },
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
      workspaceToken: workspace.token,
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
    { method: 'POST', workspaceToken: workspace.token },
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
    { method: 'POST', workspaceToken: workspace.token },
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

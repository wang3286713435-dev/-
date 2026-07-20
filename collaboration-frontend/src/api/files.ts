import { collaborationRequest } from './client';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  CollaborationAssetAccessTicket,
  CollaborationFileSummary
} from '@/types/assets';

export function listProjectFiles(
  workspace: ActiveCollaborationWorkspace,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationFileSummary[]> {
  return collaborationRequest(
    projectFilesPath(workspace),
    { workspaceToken: workspace.token },
    fetcher
  );
}

export function createFilePreviewTicket(
  workspace: ActiveCollaborationWorkspace,
  fileId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationAssetAccessTicket> {
  return createFileTicket(workspace, fileId, 'preview-tickets', fetcher);
}

export function createFileDownloadTicket(
  workspace: ActiveCollaborationWorkspace,
  fileId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationAssetAccessTicket> {
  return createFileTicket(workspace, fileId, 'download-tickets', fetcher);
}

export function createFileVersionPreviewTicket(
  workspace: ActiveCollaborationWorkspace,
  fileId: number,
  revisionId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationAssetAccessTicket> {
  return createFileTicket(
    workspace,
    fileId,
    `versions/${revisionId}/preview-tickets`,
    fetcher
  );
}

export function createFileVersionDownloadTicket(
  workspace: ActiveCollaborationWorkspace,
  fileId: number,
  revisionId: number,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationAssetAccessTicket> {
  return createFileTicket(
    workspace,
    fileId,
    `versions/${revisionId}/download-tickets`,
    fetcher
  );
}

function createFileTicket(
  workspace: ActiveCollaborationWorkspace,
  fileId: number,
  ticketResource: string,
  fetcher: typeof fetch
): Promise<CollaborationAssetAccessTicket> {
  return collaborationRequest(
    `${projectFilesPath(workspace)}/${fileId}/${ticketResource}`,
    { method: 'POST', workspaceToken: workspace.token },
    fetcher
  );
}

function projectFilesPath(workspace: ActiveCollaborationWorkspace): string {
  return `/api/collaboration/projects/${workspace.projectId}/files`;
}

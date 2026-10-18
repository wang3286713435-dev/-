import { ApiError } from '@/lib/api';
import type { FileBrowserQuery } from '@/components/files/file-browser-state';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  FileBrowserDirectoryChildren,
  FileBrowserDirectory,
  FileBrowserPage
} from '@/types/file-manager';

export function validateFileBrowserPage(
  workspace: ActiveCollaborationWorkspace,
  query: FileBrowserQuery,
  page: FileBrowserPage
): FileBrowserPage {
  const projectId = String(workspace.projectId);
  const expectedDirectoryId = query.keyword && query.searchScope === 'PROJECT'
    ? null
    : query.directoryId;
  const valid = page.projectId === projectId
    && query.projectId === workspace.projectId
    && page.currentDirectoryAccess.projectId === projectId
    && page.currentDirectoryAccess.resourceType === 'DIRECTORY'
    && currentDirectoryIdentityMatches(
      page.currentDirectoryAccess.identity.directoryId,
      expectedDirectoryId
    )
    && Number.isSafeInteger(page.currentDirectoryAccess.rowVersion)
    && page.location.directoryId === expectedDirectoryId
    && page.page === query.page
    && page.pageSize === query.pageSize
    && validBreadcrumbs(page)
    && page.directories.every((directory) =>
      validResource(directory, projectId, 'DIRECTORY')
      && Boolean(directory.access.identity.directoryId)
      && (
        query.searchScope !== 'CURRENT'
        || directory.access.identity.parentId === query.directoryId
      )
    )
    && page.files.every((file) =>
      validResource(file, projectId, 'FILE')
      && Boolean(file.access.identity.fileId)
      && (
        query.searchScope !== 'CURRENT'
        || file.access.identity.directoryId === query.directoryId
      )
    );
  if (!valid) {
    throw new ApiError(
      'COLLAB_RESOURCE_NOT_FOUND',
      '目标资源不存在或已无权访问'
    );
  }
  return page;
}

function validBreadcrumbs(page: FileBrowserPage): boolean {
  const breadcrumbs = page.location.breadcrumbs;
  if (breadcrumbs.length === 0) return false;
  if (breadcrumbs[0]?.directoryId !== null) return false;
  return breadcrumbs.at(-1)?.directoryId === page.location.directoryId;
}

export function validateFileBrowserDirectoryChildren(
  workspace: ActiveCollaborationWorkspace,
  response: FileBrowserDirectoryChildren,
  parentDirectoryId: string | null
): FileBrowserDirectoryChildren {
  const projectId = String(workspace.projectId);
  const valid = response.projectId === projectId
    && response.parentDirectoryId === parentDirectoryId
    && response.parentDirectoryAccess.projectId === projectId
    && response.parentDirectoryAccess.resourceType === 'DIRECTORY'
    && currentDirectoryIdentityMatches(
      response.parentDirectoryAccess.identity.directoryId,
      parentDirectoryId
    )
    && Number.isSafeInteger(response.parentDirectoryAccess.rowVersion)
    && response.directories.every((directory) =>
      validResource(directory, projectId, 'DIRECTORY')
      && Boolean(directory.access.identity.directoryId)
      && directory.access.identity.parentId === parentDirectoryId
    );
  if (!valid) {
    throw new ApiError(
      'COLLAB_RESOURCE_NOT_FOUND',
      '目标资源不存在或已无权访问'
    );
  }
  return response;
}

function currentDirectoryIdentityMatches(
  actualDirectoryId: string | null,
  expectedDirectoryId: string | null
): boolean {
  return expectedDirectoryId === null
    ? Boolean(actualDirectoryId)
    : actualDirectoryId === expectedDirectoryId;
}

function validResource(
  resource: Pick<FileBrowserDirectory, 'access'>,
  projectId: string,
  resourceType: 'DIRECTORY' | 'FILE'
): boolean {
  return resource.access.projectId === projectId
    && resource.access.resourceType === resourceType;
}

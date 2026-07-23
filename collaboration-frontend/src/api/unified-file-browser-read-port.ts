import type {
  FileAction,
  FileSearchScope as ContractSearchScope,
  UnifiedFileAccessTicket,
  UnifiedFileBrowserEntry,
  UnifiedFileBrowserPage,
  UnifiedFileDetail
} from '@zhuoyu/platform-contracts';

import { collaborationRequest } from './client';
import { ApiError } from '@/lib/api';
import type {
  FileBrowserQuery,
  FileSearchScope
} from '@/components/files/file-browser-state';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  FileBrowserDirectory,
  FileBrowserDirectoryChildren,
  FileBrowserFile,
  FileBrowserPage,
  FileBrowserReadPort
} from '@/types/file-manager';

const ROOT_PAGE_SIZE = 100;
const FM1_READ_ACTIONS = new Set<FileAction>([
  'VIEW',
  'PREVIEW',
  'DOWNLOAD'
]);

export function createUnifiedFileBrowserReadPort(
  fetcher: typeof fetch = globalThis.fetch
): FileBrowserReadPort {
  const rootIds = new Map<number, string>();
  const pageCursors = new Map<string, Map<number, string | null>>();

  return {
    async readPage(workspace, query) {
      if (query.fileKind) {
        throw new ApiError(
          'FILE_ACCESS_CONTEXT_INVALID',
          '当前服务端暂不支持按文件类型筛选'
        );
      }

      const contextKey = queryContextKey(query);
      const cursors = pageCursors.get(contextKey) ?? new Map([[1, null]]);
      pageCursors.set(contextKey, cursors);
      const cursor = cursors.get(query.page);
      if (cursor === undefined) {
        throw new ApiError(
          'FILE_ACCESS_CONTEXT_INVALID',
          '分页位置已失效，请从第一页重新浏览'
        );
      }

      const raw = await readBrowserPage(
        workspace,
        query,
        query.pageSize,
        cursor,
        rootIds,
        fetcher
      );
      const rootId = rememberRootId(rootIds, workspace.projectId, raw);
      if (raw.nextCursor) {
        cursors.set(query.page + 1, raw.nextCursor);
      } else {
        cursors.delete(query.page + 1);
      }
      return mapPage(raw, query, rootId);
    },

    async readDirectoryChildren(workspace, parentDirectoryId) {
      const directories: FileBrowserDirectory[] = [];
      let cursor: string | null = null;
      let rootId = rootIds.get(workspace.projectId) ?? null;

      do {
        const raw = await readDirectoryPage(
          workspace,
          parentDirectoryId,
          cursor,
          fetcher
        );
        rootId = rememberRootId(rootIds, workspace.projectId, raw);
        const mapped = raw.items.map((item) => mapEntry(item, rootId!));
        directories.push(
          ...mapped.filter(isDirectory)
        );
        const reachedFiles = raw.items.some((item) =>
          item.access.resourceType === 'FILE'
        );
        cursor = !reachedFiles && raw.hasMore ? raw.nextCursor : null;
      } while (cursor);

      return {
        projectId: String(workspace.projectId),
        parentDirectoryId,
        directories
      } satisfies FileBrowserDirectoryChildren;
    }
  };
}

export async function readUnifiedFileDetail(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<FileBrowserFile> {
  const normalizedFileId = fileId.trim();
  if (!normalizedFileId) {
    throw new ApiError(
      'FILE_ACCESS_CONTEXT_INVALID',
      '文件身份无效'
    );
  }
  const detail = await collaborationRequest<UnifiedFileDetail>(
    fileDetailPath(workspace.projectId, normalizedFileId),
    { workspaceToken: workspace.token },
    fetcher
  );
  requireFileDetail(detail, workspace.projectId, normalizedFileId);
  return {
    access: {
      ...detail.access,
      allowedActions: detail.access.allowedActions.filter(isFm1ReadAction)
    },
    name: detail.name,
    fileKind: detail.fileKind
      || inferFileKind(detail.extension, detail.mimeType),
    mimeType: detail.mimeType,
    sizeBytes: detail.sizeBytes ?? 0,
    updatedAt: detail.modifiedAt,
    versionLabel: detail.versionLabel,
    disciplineCode: detail.disciplineCode,
    locationLabel: detail.locationLabel,
    createdByName: detail.createdByName,
    modifiedByName: detail.modifiedByName,
    previewState: detail.previewState,
    modelState: detail.modelState
  };
}

export async function issueUnifiedFileAccessTicket(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  action: 'PREVIEW' | 'DOWNLOAD',
  fetcher: typeof fetch = globalThis.fetch
): Promise<UnifiedFileAccessTicket> {
  const normalizedFileId = fileId.trim();
  if (!normalizedFileId) {
    throw new ApiError('FILE_ACCESS_CONTEXT_INVALID', '文件身份无效');
  }
  const ticket = await collaborationRequest<UnifiedFileAccessTicket>(
    fileAccessTicketPath(workspace.projectId, normalizedFileId, action),
    {
      method: 'POST',
      workspaceToken: workspace.token
    },
    fetcher
  );
  if (
    !ticket
    || ticket.projectId !== String(workspace.projectId)
    || ticket.fileId !== normalizedFileId
    || ticket.action !== action
    || !ticket.contentPath.startsWith('/api/collaboration/asset-content/')
    || !ticket.expiresAt
    || !ticket.rangeSupported
  ) {
    throw resourceNotFound();
  }
  return ticket;
}

async function readBrowserPage(
  workspace: ActiveCollaborationWorkspace,
  query: FileBrowserQuery,
  limit: number,
  cursor: string | null,
  rootIds: Map<number, string>,
  fetcher: typeof fetch
): Promise<UnifiedFileBrowserPage> {
  const parameters = new URLSearchParams();
  parameters.set('limit', String(limit));
  if (cursor) parameters.set('cursor', cursor);

  let path: string;
  if (query.keyword) {
    parameters.set('q', query.keyword);
    parameters.set('scope', contractScope(query.searchScope));
    if (query.searchScope !== 'PROJECT') {
      const directoryId = query.directoryId
        ?? await requireRootId(workspace, rootIds, fetcher);
      parameters.set('directoryId', directoryId);
    }
    path = searchPath(workspace.projectId);
  } else if (query.directoryId) {
    path = directoryEntriesPath(workspace.projectId, query.directoryId);
  } else {
    path = rootPath(workspace.projectId);
  }

  const page = await collaborationRequest<UnifiedFileBrowserPage>(
    `${path}?${parameters.toString()}`,
    { workspaceToken: workspace.token },
    fetcher
  );
  requireBrowserPage(page, workspace.projectId);
  return page;
}

async function readDirectoryPage(
  workspace: ActiveCollaborationWorkspace,
  parentDirectoryId: string | null,
  cursor: string | null,
  fetcher: typeof fetch
): Promise<UnifiedFileBrowserPage> {
  const parameters = new URLSearchParams({ limit: String(ROOT_PAGE_SIZE) });
  if (cursor) parameters.set('cursor', cursor);
  const path = parentDirectoryId
    ? directoryEntriesPath(workspace.projectId, parentDirectoryId)
    : rootPath(workspace.projectId);
  const page = await collaborationRequest<UnifiedFileBrowserPage>(
    `${path}?${parameters.toString()}`,
    { workspaceToken: workspace.token },
    fetcher
  );
  requireBrowserPage(page, workspace.projectId);
  if (
    parentDirectoryId
    && page.directoryId !== parentDirectoryId
  ) {
    throw resourceNotFound();
  }
  return page;
}

async function requireRootId(
  workspace: ActiveCollaborationWorkspace,
  rootIds: Map<number, string>,
  fetcher: typeof fetch
): Promise<string> {
  const known = rootIds.get(workspace.projectId);
  if (known) return known;
  const page = await collaborationRequest<UnifiedFileBrowserPage>(
    `${rootPath(workspace.projectId)}?limit=1`,
    { workspaceToken: workspace.token },
    fetcher
  );
  requireBrowserPage(page, workspace.projectId);
  return rememberRootId(rootIds, workspace.projectId, page);
}

function mapPage(
  raw: UnifiedFileBrowserPage,
  query: FileBrowserQuery,
  rootId: string
): FileBrowserPage {
  const entries = raw.items.map((item) => mapEntry(item, rootId));
  return {
    projectId: raw.projectId,
    location: {
      directoryId: normalizeDirectoryId(raw.directoryId, rootId),
      breadcrumbs: raw.breadcrumbs.map((breadcrumb) => ({
        directoryId: normalizeDirectoryId(breadcrumb.directoryId, rootId),
        name: breadcrumb.name
      }))
    },
    directories: entries.filter(isDirectory),
    files: entries.filter(isFile),
    page: query.page,
    pageSize: query.pageSize,
    total: raw.total,
    fileKinds: []
  };
}

function mapEntry(
  entry: UnifiedFileBrowserEntry,
  rootId: string
): FileBrowserDirectory | FileBrowserFile {
  const access = {
    ...entry.access,
    allowedActions: entry.access.allowedActions.filter(isFm1ReadAction),
    identity: {
      ...entry.access.identity,
      directoryId: normalizeDirectoryId(
        entry.access.identity.directoryId,
        rootId
      ),
      parentId: normalizeDirectoryId(
        entry.access.identity.parentId,
        rootId
      )
    }
  };
  if (entry.access.resourceType === 'DIRECTORY') {
    return {
      access,
      name: entry.name,
      hasChildren: entry.hasChildren,
      fileCount: null,
      totalSizeBytes: null
    };
  }
  return {
    access,
    name: entry.name,
    fileKind: inferFileKind(entry.extension, entry.mimeType),
    mimeType: entry.mimeType,
    sizeBytes: entry.sizeBytes ?? 0,
    updatedAt: entry.modifiedAt
  };
}

function rememberRootId(
  rootIds: Map<number, string>,
  projectId: number,
  page: UnifiedFileBrowserPage
): string {
  const rootId = page.breadcrumbs[0]?.directoryId;
  if (!rootId) throw resourceNotFound();
  const known = rootIds.get(projectId);
  if (known && known !== rootId) throw resourceNotFound();
  rootIds.set(projectId, rootId);
  return rootId;
}

function normalizeDirectoryId(
  directoryId: string | null,
  rootId: string
): string | null {
  return directoryId === rootId ? null : directoryId;
}

function contractScope(scope: FileSearchScope): ContractSearchScope {
  if (scope === 'DESCENDANTS') return 'DESCENDANTS';
  if (scope === 'PROJECT') return 'PROJECT';
  return 'CURRENT_DIRECTORY';
}

function queryContextKey(query: FileBrowserQuery): string {
  return JSON.stringify([
    query.projectId,
    query.directoryId,
    query.pageSize,
    query.keyword,
    query.searchScope,
    query.fileKind
  ]);
}

function rootPath(projectId: number): string {
  return `/api/collaboration/projects/${projectId}/files-v2/root`;
}

function directoryEntriesPath(projectId: number, directoryId: string): string {
  return `/api/collaboration/projects/${projectId}/files-v2/directories/${
    encodeURIComponent(directoryId)
  }/entries`;
}

function searchPath(projectId: number): string {
  return `/api/collaboration/projects/${projectId}/files-v2/search`;
}

function fileDetailPath(projectId: number, fileId: string): string {
  return `/api/collaboration/projects/${projectId}/files-v2/files/${
    encodeURIComponent(fileId)
  }`;
}

function fileAccessTicketPath(
  projectId: number,
  fileId: string,
  action: 'PREVIEW' | 'DOWNLOAD'
): string {
  const suffix = action === 'PREVIEW' ? 'preview-tickets' : 'download-tickets';
  return `/api/collaboration/projects/${projectId}/files-v2/files/${
    encodeURIComponent(fileId)
  }/${suffix}`;
}

function isFm1ReadAction(action: FileAction): boolean {
  return FM1_READ_ACTIONS.has(action);
}

function isDirectory(
  entry: FileBrowserDirectory | FileBrowserFile
): entry is FileBrowserDirectory {
  return entry.access.resourceType === 'DIRECTORY';
}

function isFile(
  entry: FileBrowserDirectory | FileBrowserFile
): entry is FileBrowserFile {
  return entry.access.resourceType === 'FILE';
}

function inferFileKind(
  extension: string | null,
  mimeType: string | null
): string {
  const normalized = extension?.replace(/^\./, '').toLowerCase() ?? '';
  if (['rvt', 'ifc', 'glb', 'gltf', 'obj', 'fbx', 'stl', 'nwd', 'nwc'].includes(normalized)) {
    return 'MODEL';
  }
  if (['dwg', 'dxf'].includes(normalized)) return 'DRAWING';
  if (['zip', 'rar', '7z', 'tar', 'gz'].includes(normalized)) return 'ARCHIVE';
  if (mimeType?.startsWith('image/')) return 'IMAGE';
  if (
    mimeType?.startsWith('text/')
    || mimeType?.includes('pdf')
    || mimeType?.includes('word')
    || mimeType?.includes('sheet')
    || mimeType?.includes('presentation')
  ) {
    return 'DOCUMENT';
  }
  return 'OTHER';
}

function requireBrowserPage(
  page: UnifiedFileBrowserPage,
  projectId: number
): void {
  const valid = page
    && page.projectId === String(projectId)
    && typeof page.directoryId === 'string'
    && Array.isArray(page.breadcrumbs)
    && page.breadcrumbs.length > 0
    && Array.isArray(page.items)
    && typeof page.hasMore === 'boolean'
    && Number.isSafeInteger(page.total)
    && page.total >= 0
    && page.items.every((item) =>
      item?.access?.projectId === String(projectId)
      && (
        item.access.resourceType === 'DIRECTORY'
        || item.access.resourceType === 'FILE'
      )
    );
  if (!valid) throw resourceNotFound();
}

function requireFileDetail(
  detail: UnifiedFileDetail,
  projectId: number,
  fileId: string
): void {
  if (
    !detail
    || detail.access?.projectId !== String(projectId)
    || detail.access.resourceType !== 'FILE'
    || detail.access.identity.fileId !== fileId
  ) {
    throw resourceNotFound();
  }
}

function resourceNotFound(): ApiError {
  return new ApiError(
    'COLLAB_RESOURCE_NOT_FOUND',
    '目标资源不存在或已无权访问'
  );
}

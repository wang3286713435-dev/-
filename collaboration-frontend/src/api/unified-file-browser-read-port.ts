import type {
  FileDeliveryAuthenticatedDownloadSession,
  FileSearchScope as ContractSearchScope,
  FileDeliveryUnifiedDownloadDecision,
  UnifiedFileAccessTicket,
  UnifiedFileBrowserEntry,
  UnifiedFileBrowserPage,
  UnifiedFileDetail,
  UnifiedFileStorageState,
  UnifiedFileThumbnailAccessTicket
} from '@zhuoyu/platform-contracts';
import {
  collaborationCurrentFileDownloadDecisionPath,
  collaborationCurrentNasDownloadPath,
  collaborationCurrentNasPreviewPath,
  collaborationFileDeliveryDownloadSessionPath,
  collaborationFileRevisionDownloadDecisionPath,
  collaborationCurrentThumbnailContentPath,
  collaborationCurrentThumbnailTicketPath,
  collaborationRevisionOfficePreviewRetryPath
} from '@zhuoyu/platform-contracts';

import { collaborationRequest } from './client';
import { validateFileBrowserPage } from './file-manager-read';
import { ApiError } from '@/lib/api';
import type {
  FileBrowserBreadcrumb,
  FileBrowserQuery,
  FileSearchScope
} from '@/components/files/file-browser-state';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  FileBrowserDirectory,
  FileBrowserDirectoryChildren,
  FileBrowserFile,
  FileBrowserPage,
  FileBrowserReadPort,
  FileBrowserSearchMatchType,
  FileBrowserSearchMetadata
} from '@/types/file-manager';

const ROOT_PAGE_SIZE = 100;

export function currentNasFilePreviewPath(
  workspace: ActiveCollaborationWorkspace,
  fileId: string
): string {
  const normalizedFileId = fileId.trim();
  if (!Number.isSafeInteger(workspace.projectId) || workspace.projectId <= 0 || !normalizedFileId) {
    throw new ApiError('FILE_ACCESS_CONTEXT_INVALID', '文件身份无效');
  }
  return collaborationCurrentNasPreviewPath(String(workspace.projectId), normalizedFileId);
}

export function currentNasFileDownloadPath(
  workspace: ActiveCollaborationWorkspace,
  fileId: string
): string {
  const normalizedFileId = fileId.trim();
  if (!Number.isSafeInteger(workspace.projectId) || workspace.projectId <= 0 || !normalizedFileId) {
    throw new ApiError('FILE_ACCESS_CONTEXT_INVALID', '文件身份无效');
  }
  return collaborationCurrentNasDownloadPath(String(workspace.projectId), normalizedFileId);
}

export function isNasReadOnlyStorageState(
  storageState: UnifiedFileStorageState
): boolean {
  return storageState === 'NAS_READ_ONLY';
}

export function createUnifiedFileBrowserReadPort(
  fetcher: typeof fetch = globalThis.fetch
): FileBrowserReadPort {
  const rootIds = new Map<number, string>();
  const pageCursors = new Map<string, Map<number, string | null>>();
  const latestPageReads = new Map<string, symbol>();

  return {
    async readPage(workspace, query, signal) {
      requireNotAborted(signal);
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

      const requestKey = `${contextKey}:${query.page}`;
      const request = Symbol();
      latestPageReads.set(requestKey, request);
      try {
        const raw = await readBrowserPage(
          workspace, query, query.pageSize, cursor, rootIds, fetcher, signal
        );
        requireNotAborted(signal);
        const rootId = checkedRootId(rootIds, workspace.projectId, raw);
        const page = validateFileBrowserPage(workspace, query, mapPage(raw, query, rootId));
        if (latestPageReads.get(requestKey) === request) {
          rootIds.set(workspace.projectId, rootId);
          if (raw.nextCursor) cursors.set(query.page + 1, raw.nextCursor);
          else cursors.delete(query.page + 1);
        }
        return page;
      } finally {
        if (latestPageReads.get(requestKey) === request) latestPageReads.delete(requestKey);
      }
    },

    async readDirectoryChildren(workspace, parentDirectoryId) {
      const directories: FileBrowserDirectory[] = [];
      let cursor: string | null = null;
      let rootId = rootIds.get(workspace.projectId) ?? null;
      let parentDirectoryAccess: UnifiedFileBrowserPage['currentDirectoryAccess'] | null = null;

      do {
        const raw = await readDirectoryPage(
          workspace,
          parentDirectoryId,
          cursor,
          fetcher
        );
        rootId = rememberRootId(rootIds, workspace.projectId, raw);
        if (
          parentDirectoryAccess
          && (
            parentDirectoryAccess.identity.directoryId
              !== raw.currentDirectoryAccess.identity.directoryId
            || parentDirectoryAccess.rowVersion !== raw.currentDirectoryAccess.rowVersion
          )
        ) {
          throw resourceNotFound();
        }
        parentDirectoryAccess = raw.currentDirectoryAccess;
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
        parentDirectoryAccess: parentDirectoryAccess!,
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
    {},
    fetcher
  );
  requireFileDetail(detail, workspace.projectId, normalizedFileId);
  return {
    access: detail.access,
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
    modelState: detail.modelState,
    thumbnail: detail.thumbnail
  };
}

export async function issueUnifiedFileThumbnailTicket(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  revisionId: string,
  contentType: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<UnifiedFileThumbnailAccessTicket> {
  const normalizedFileId = fileId.trim();
  const normalizedRevisionId = revisionId.trim();
  if (!normalizedFileId || !normalizedRevisionId || !contentType.startsWith('image/')) {
    throw new ApiError('FILE_ACCESS_CONTEXT_INVALID', '缩略图身份无效');
  }
  const projectId = String(workspace.projectId);
  const ticket = await collaborationRequest<UnifiedFileThumbnailAccessTicket>(
    collaborationCurrentThumbnailTicketPath(projectId, normalizedFileId),
    { method: 'POST' },
    fetcher
  );
  const contentPrefix = collaborationCurrentThumbnailContentPath(
    projectId,
    normalizedFileId,
    ''
  );
  if (
    !ticket
    || ticket.projectId !== projectId
    || ticket.fileId !== normalizedFileId
    || ticket.revisionId !== normalizedRevisionId
    || ticket.contentType !== contentType
    || !ticket.contentPath.startsWith(contentPrefix)
    || !Number.isFinite(Date.parse(ticket.expiresAt))
  ) {
    throw resourceNotFound();
  }
  return ticket;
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
      method: 'POST'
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

export async function retryUnifiedFileOfficePreview(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  revisionId: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<void> {
  const normalizedFileId = fileId.trim();
  const normalizedRevisionId = revisionId.trim();
  if (!Number.isSafeInteger(workspace.projectId) || workspace.projectId <= 0 || !normalizedFileId || !normalizedRevisionId) {
    throw new ApiError('FILE_ACCESS_CONTEXT_INVALID', '文件版本身份无效');
  }
  await collaborationRequest<null>(
    collaborationRevisionOfficePreviewRetryPath(
      String(workspace.projectId),
      normalizedFileId,
      normalizedRevisionId
    ),
    { method: 'POST' }, fetcher
  );
}

export async function issueUnifiedFileRevisionAccessTicket(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  revisionId: string,
  action: 'PREVIEW' | 'DOWNLOAD',
  fetcher: typeof fetch = globalThis.fetch
): Promise<UnifiedFileAccessTicket> {
  const normalizedFileId = fileId.trim();
  const normalizedRevisionId = revisionId.trim();
  if (!normalizedFileId || !normalizedRevisionId) {
    throw new ApiError('FILE_ACCESS_CONTEXT_INVALID', '文件版本身份无效');
  }
  const ticket = await collaborationRequest<UnifiedFileAccessTicket>(
    fileRevisionAccessTicketPath(
      workspace.projectId,
      normalizedFileId,
      normalizedRevisionId,
      action
    ),
    { method: 'POST' },
    fetcher
  );
  if (
    !ticket
    || ticket.projectId !== String(workspace.projectId)
    || ticket.fileId !== normalizedFileId
    || ticket.revisionId !== normalizedRevisionId
    || ticket.action !== action
    || !ticket.contentPath.startsWith('/api/collaboration/asset-content/')
    || !ticket.expiresAt
    || !ticket.rangeSupported
  ) throw resourceNotFound();
  return ticket;
}

export async function issueCollaborationFileDeliveryDownloadSession(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  idempotencyKey: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<FileDeliveryAuthenticatedDownloadSession> {
  const normalizedFileId = fileId.trim();
  const normalizedKey = idempotencyKey.trim();
  if (!normalizedFileId) {
    throw new ApiError('FILE_ACCESS_CONTEXT_INVALID', '文件身份无效');
  }
  if (!normalizedKey) {
    throw new ApiError(
      'FILE_DELIVERY_IDEMPOTENCY_KEY_INVALID',
      '下载请求身份无效，请重新发起下载'
    );
  }
  const session = await collaborationRequest<FileDeliveryAuthenticatedDownloadSession>(
    collaborationFileDeliveryDownloadSessionPath(
      String(workspace.projectId),
      normalizedFileId
    ),
    {
      method: 'POST',
      idempotencyKey: normalizedKey
    },
    fetcher
  );
  requireFileDeliveryDownloadSession(
    session,
    workspace.projectId,
    normalizedFileId
  );
  return session;
}

export async function issueCollaborationFileDownloadDecision(
  workspace: ActiveCollaborationWorkspace,
  fileId: string,
  revisionId: string | null,
  idempotencyKey: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<FileDeliveryUnifiedDownloadDecision> {
  const normalizedFileId = fileId.trim();
  const normalizedRevisionId = revisionId?.trim() || null;
  const normalizedKey = idempotencyKey.trim();
  if (!normalizedFileId || !normalizedKey) {
    throw new ApiError(
      'FILE_DELIVERY_IDEMPOTENCY_KEY_INVALID',
      '下载请求身份无效，请重新发起下载'
    );
  }
  const projectId = String(workspace.projectId);
  const path = normalizedRevisionId
    ? collaborationFileRevisionDownloadDecisionPath(
      projectId,
      normalizedFileId,
      normalizedRevisionId
    )
    : collaborationCurrentFileDownloadDecisionPath(projectId, normalizedFileId);
  const decision = await collaborationRequest<FileDeliveryUnifiedDownloadDecision>(
    path,
    { method: 'POST', idempotencyKey: normalizedKey },
    fetcher
  );
  requireFileDeliveryDownloadDecision(
    decision,
    workspace.projectId,
    normalizedFileId,
    normalizedRevisionId
  );
  return decision;
}

async function readBrowserPage(
  workspace: ActiveCollaborationWorkspace,
  query: FileBrowserQuery,
  limit: number,
  cursor: string | null,
  rootIds: Map<number, string>,
  fetcher: typeof fetch,
  signal?: AbortSignal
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
        ?? await requireRootId(workspace, rootIds, fetcher, signal);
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
    { signal },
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
    {},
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
  fetcher: typeof fetch,
  signal?: AbortSignal
): Promise<string> {
  const known = rootIds.get(workspace.projectId);
  if (known) return known;
  const page = await collaborationRequest<UnifiedFileBrowserPage>(
    `${rootPath(workspace.projectId)}?limit=1`,
    { signal },
    fetcher
  );
  requireNotAborted(signal);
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
    currentDirectoryAccess: raw.currentDirectoryAccess,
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
  const searchMetadata = mapSearchMetadata(entry, rootId);
  const access = {
    ...entry.access,
    allowedActions: entry.access.allowedActions,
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
      totalSizeBytes: null,
      ...searchMetadata
    };
  }
  return {
    access,
    name: entry.name,
    fileKind: inferFileKind(entry.extension, entry.mimeType),
    mimeType: entry.mimeType,
    sizeBytes: entry.sizeBytes ?? 0,
    ...(entry.bimPreviewReady === true && access.identity.revisionId
      ? { bimPreviewReadyRevisionId: access.identity.revisionId } : {}),
    updatedAt: entry.modifiedAt,
    currentRevisionNumber: typeof entry.revisionNumber === 'number' && Number.isSafeInteger(entry.revisionNumber)
      && entry.revisionNumber > 0 ? entry.revisionNumber : null,
    ...searchMetadata
  };
}

const SEARCH_MATCH_TYPES = new Set<FileBrowserSearchMatchType>([
  'NAME',
  'FILE_ID',
  'ASSET_UUID',
  'OPAQUE_FILE_ID',
  'PLATFORM_ASSET_CODE'
]);

function mapSearchMetadata(
  entry: UnifiedFileBrowserEntry,
  rootId: string
): FileBrowserSearchMetadata {
  const locationLabel = optionalDisplayText(entry.locationLabel, 512);
  const platformAssetCode = optionalDisplayText(
    entry.platformAssetCode,
    160
  );
  const matchType = optionalSearchMatchType(entry.matchType);
  const matchedValue = optionalDisplayText(entry.matchedValue, 256);
  if ((matchType === null) !== (matchedValue === null)) {
    throw resourceNotFound();
  }
  if (
    matchType === 'PLATFORM_ASSET_CODE'
    && platformAssetCode !== matchedValue
  ) {
    throw resourceNotFound();
  }
  return {
    locationLabel,
    platformAssetCode,
    searchMatch: matchType && matchedValue
      ? { type: matchType, value: matchedValue }
      : null,
    searchBreadcrumbs: optionalSearchBreadcrumbs(
      entry.breadcrumbs,
      rootId
    )
  };
}

function optionalSearchMatchType(value: unknown): FileBrowserSearchMatchType | null {
  if (value === null || value === undefined) return null;
  if (typeof value !== 'string' || !SEARCH_MATCH_TYPES.has(value as FileBrowserSearchMatchType)) {
    throw resourceNotFound();
  }
  return value as FileBrowserSearchMatchType;
}

function optionalSearchBreadcrumbs(
  value: unknown,
  rootId: string
): FileBrowserBreadcrumb[] | null {
  if (value === null || value === undefined) return null;
  if (!Array.isArray(value) || value.length === 0 || value.length > 64) {
    throw resourceNotFound();
  }
  return value.map((breadcrumb) => {
    if (
      !breadcrumb
      || typeof breadcrumb !== 'object'
      || typeof (breadcrumb as { directoryId?: unknown }).directoryId !== 'string'
    ) {
      throw resourceNotFound();
    }
    const directoryId = (breadcrumb as { directoryId: string }).directoryId.trim();
    const name = optionalDisplayText(
      (breadcrumb as { name?: unknown }).name,
      256
    );
    if (!directoryId || !name) throw resourceNotFound();
    return {
      directoryId: normalizeDirectoryId(directoryId, rootId),
      name
    };
  });
}

function optionalDisplayText(value: unknown, maxLength: number): string | null {
  if (value === null || value === undefined) return null;
  if (typeof value !== 'string') throw resourceNotFound();
  const normalized = value.trim();
  if (
    !normalized
    || normalized.length > maxLength
    || /[\u0000-\u001f\u007f]/u.test(normalized)
  ) {
    throw resourceNotFound();
  }
  return normalized;
}

function rememberRootId(
  rootIds: Map<number, string>,
  projectId: number,
  page: UnifiedFileBrowserPage
): string {
  const rootId = checkedRootId(rootIds, projectId, page);
  rootIds.set(projectId, rootId);
  return rootId;
}

function checkedRootId(
  rootIds: Map<number, string>, projectId: number, page: UnifiedFileBrowserPage
): string {
  const rootId = page.breadcrumbs[0]?.directoryId;
  if (!rootId) throw resourceNotFound();
  const known = rootIds.get(projectId);
  if (known && known !== rootId) throw resourceNotFound();
  return rootId;
}

function requireNotAborted(signal?: AbortSignal): void {
  if (signal?.aborted) throw new DOMException('File-list request was aborted.', 'AbortError');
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

function fileRevisionAccessTicketPath(
  projectId: number,
  fileId: string,
  revisionId: string,
  action: 'PREVIEW' | 'DOWNLOAD'
): string {
  const suffix = action === 'PREVIEW' ? 'preview-tickets' : 'download-tickets';
  return `/api/collaboration/projects/${projectId}/files-v2/files/${
    encodeURIComponent(fileId)
  }/revisions/${encodeURIComponent(revisionId)}/${suffix}`;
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
    && page.currentDirectoryAccess?.projectId === String(projectId)
    && page.currentDirectoryAccess.resourceType === 'DIRECTORY'
    && page.currentDirectoryAccess.identity.directoryId === page.directoryId
    && Number.isSafeInteger(page.currentDirectoryAccess.rowVersion)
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
  const thumbnail = detail?.thumbnail;
  if (
    !detail
    || detail.access?.projectId !== String(projectId)
    || detail.access.resourceType !== 'FILE'
    || detail.access.identity.fileId !== fileId
    || (
      thumbnail !== null
      && (
        !thumbnail
        || thumbnail.revisionId !== detail.access.identity.revisionId
        || !thumbnail.contentType.startsWith('image/')
        || (
          thumbnail.source !== 'BIM_LIGHTWEIGHT'
          && thumbnail.source !== 'FILE_PREVIEW'
        )
      )
    )
  ) {
    throw resourceNotFound();
  }
}

function requireFileDeliveryDownloadSession(
  session: FileDeliveryAuthenticatedDownloadSession,
  projectId: number,
  fileId: string
): void {
  if (
    !session
    || session.projectId !== String(projectId)
    || session.fileId !== fileId
    || !session.downloadSessionId
    || !session.revisionId
    || !session.checksum
    || !session.downloadUrl.startsWith('https://')
    || !Number.isFinite(Date.parse(session.expiresAt))
    || session.rangeSupported !== true
    || session.cacheHit !== true
    || session.sourceClient !== 'COLLAB'
    || typeof session.newlyIssued !== 'boolean'
  ) {
    throw resourceNotFound();
  }
}

function requireFileDeliveryDownloadDecision(
  decision: FileDeliveryUnifiedDownloadDecision,
  projectId: number,
  fileId: string,
  revisionId: string | null
): void {
  const hasControlledUrl = decision?.downloadUrl?.startsWith('/api/')
    || decision?.downloadUrl?.startsWith('https://');
  const cacheMetadataIsValid = decision?.mode === 'DIRECT'
    ? decision.cachePreparationId === null && decision.cacheState === null
    : decision?.mode === 'CACHE_READY'
      ? Boolean(decision.cachePreparationId) && decision.cacheState === 'READY'
      : decision?.mode === 'DIRECT_AND_WARMING'
        && ((decision.cachePreparationId === null) === (decision.cacheState === null));
  if (
    !decision
    || decision.projectId !== String(projectId)
    || decision.fileId !== fileId
    || (revisionId !== null && decision.revisionId !== revisionId)
    || !decision.revisionId
    || !/^[0-9a-f]{64}$/.test(decision.checksum)
    || !['DIRECT', 'DIRECT_AND_WARMING', 'CACHE_READY'].includes(decision.mode)
    || !hasControlledUrl
    || !Number.isFinite(Date.parse(decision.expiresAt))
    || decision.rangeSupported !== true
    || !cacheMetadataIsValid
    || !decision.message?.trim()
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

import {
  collaborationFileManagerBatchPath,
  collaborationFileManagerDirectoryCopyPath,
  collaborationFileManagerDirectoryPath,
  collaborationFileManagerFileCommandPath,
  collaborationFileManagerFileVersionsPath,
  collaborationFileManagerSwitchVersionPath,
  collaborationFileManagerTaskCancelPath,
  collaborationFileManagerTaskPath,
  collaborationFileManagerUploadPartPath,
  collaborationFileManagerVersionUploadPath,
  collaborationFileManagerZipDownloadTicketPath,
  collaborationFileManagerZipTasksPath,
  type UnifiedFileBatchCommandRequest,
  UnifiedFileBatchCommandResult,
  UnifiedFileCancelTaskRequest,
  UnifiedFileCommandResult,
  UnifiedFileCopyFileRequest,
  UnifiedFileCreateDirectoryRequest,
  UnifiedFileDirectoryCopyRequest,
  UnifiedFileFileTask,
  UnifiedFileFileVersionPage,
  UnifiedFileMoveRequest,
  UnifiedFilePrepareVersionUploadRequest,
  UnifiedFilePrepareUploadRequest,
  UnifiedFileProjectChanges,
  UnifiedFileRenameRequest,
  UnifiedFileRestoreRequest,
  UnifiedFileSwitchCurrentVersionRequest,
  UnifiedFileTrashPage,
  UnifiedFileTrashRequest,
  UnifiedFileUploadEntry,
  UnifiedFileUploadPart,
  UnifiedFileUploadSession,
  UnifiedFileZipDownloadTicket,
  UnifiedFileZipPrepareRequest
} from '@zhuoyu/platform-contracts';

import { collaborationRequest } from './client';
import { createOfficeUploadTransport } from './office-upload';
import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

export type UnifiedFileConflictAction = 'OVERWRITE' | 'SKIP';
export type UnifiedFileUploadSessionAction = 'pause' | 'resume' | 'cancel';

/** Keeps a file request outside credential renewal until its transport settles. */
export interface UnifiedFileCommandPortOptions {
  runOperation?: <T>(operation: () => Promise<T>) => Promise<T>;
}

export interface UnifiedFileCommandPort {
  readVersions(
    workspace: ActiveCollaborationWorkspace,
    fileId: string
  ): Promise<UnifiedFileFileVersionPage>;
  prepareVersionUpload(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    request: UnifiedFilePrepareVersionUploadRequest,
    idempotencyKey: string
  ): Promise<UnifiedFileUploadSession>;
  switchCurrentVersion(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    revisionId: string,
    request: UnifiedFileSwitchCurrentVersionRequest
  ): Promise<UnifiedFileCommandResult>;
  copyDirectory(
    workspace: ActiveCollaborationWorkspace,
    directoryId: string,
    request: UnifiedFileDirectoryCopyRequest,
    idempotencyKey: string
  ): Promise<UnifiedFileFileTask>;
  batch(
    workspace: ActiveCollaborationWorkspace,
    request: UnifiedFileBatchCommandRequest,
    idempotencyKey: string
  ): Promise<UnifiedFileBatchCommandResult>;
  prepareZip(
    workspace: ActiveCollaborationWorkspace,
    request: UnifiedFileZipPrepareRequest,
    idempotencyKey: string
  ): Promise<UnifiedFileFileTask>;
  readTask(
    workspace: ActiveCollaborationWorkspace,
    taskId: string
  ): Promise<UnifiedFileFileTask>;
  cancelTask(
    workspace: ActiveCollaborationWorkspace,
    taskId: string,
    request: UnifiedFileCancelTaskRequest
  ): Promise<UnifiedFileFileTask>;
  createZipDownloadTicket(
    workspace: ActiveCollaborationWorkspace,
    taskId: string
  ): Promise<UnifiedFileZipDownloadTicket>;
  createDirectory(
    workspace: ActiveCollaborationWorkspace,
    request: UnifiedFileCreateDirectoryRequest,
    idempotencyKey: string
  ): Promise<UnifiedFileCommandResult>;
  renameDirectory(
    workspace: ActiveCollaborationWorkspace,
    directoryId: string,
    request: UnifiedFileRenameRequest
  ): Promise<UnifiedFileCommandResult>;
  moveDirectory(
    workspace: ActiveCollaborationWorkspace,
    directoryId: string,
    request: UnifiedFileMoveRequest
  ): Promise<UnifiedFileCommandResult>;
  trashDirectory(
    workspace: ActiveCollaborationWorkspace,
    directoryId: string,
    request: UnifiedFileTrashRequest
  ): Promise<UnifiedFileCommandResult>;
  renameFile(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    request: UnifiedFileRenameRequest
  ): Promise<UnifiedFileCommandResult>;
  moveFile(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    request: UnifiedFileMoveRequest
  ): Promise<UnifiedFileCommandResult>;
  copyFile(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    request: UnifiedFileCopyFileRequest,
    idempotencyKey: string
  ): Promise<UnifiedFileCommandResult>;
  trashFile(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    request: UnifiedFileTrashRequest
  ): Promise<UnifiedFileCommandResult>;
  readTrash(
    workspace: ActiveCollaborationWorkspace,
    cursor: string | null,
    limit: number
  ): Promise<UnifiedFileTrashPage>;
  restore(
    workspace: ActiveCollaborationWorkspace,
    trashEntryId: string,
    request: UnifiedFileRestoreRequest
  ): Promise<UnifiedFileCommandResult>;
  prepareUpload(
    workspace: ActiveCollaborationWorkspace,
    request: UnifiedFilePrepareUploadRequest,
    idempotencyKey: string
  ): Promise<UnifiedFileUploadSession>;
  uploadPart(
    workspace: ActiveCollaborationWorkspace,
    sessionId: string,
    entryOrdinal: number,
    partNumber: number,
    body: Blob,
    checksum: string,
    contentType: string | null,
    signal?: AbortSignal,
    onUploadProgress?: (bytesSent: number) => void,
    uploadOptions?: { requireOfficeRoute?: boolean }
  ): Promise<UnifiedFileUploadPart>;
  readUpload(
    workspace: ActiveCollaborationWorkspace,
    sessionId: string
  ): Promise<UnifiedFileUploadSession>;
  finalizeUpload(
    workspace: ActiveCollaborationWorkspace,
    sessionId: string,
    entryOrdinal: number
  ): Promise<UnifiedFileUploadEntry>;
  resolveUploadConflict(
    workspace: ActiveCollaborationWorkspace,
    sessionId: string,
    entryOrdinal: number,
    action: UnifiedFileConflictAction
  ): Promise<UnifiedFileUploadEntry>;
  changeUploadState(
    workspace: ActiveCollaborationWorkspace,
    sessionId: string,
    action: UnifiedFileUploadSessionAction
  ): Promise<UnifiedFileUploadSession>;
  readChanges(
    workspace: ActiveCollaborationWorkspace,
    afterCursor: string | null,
    limit: number
  ): Promise<UnifiedFileProjectChanges>;
}

export function createUnifiedFileCommandPort(
  fetcher: typeof fetch = globalThis.fetch,
  options: UnifiedFileCommandPortOptions = {}
): UnifiedFileCommandPort {
  const officeUpload = createOfficeUploadTransport(fetcher);
  const port: UnifiedFileCommandPort = {
    async readVersions(workspace, fileId) {
      const normalizedFileId = required(fileId, '文件身份无效');
      const result = await collaborationRequest<UnifiedFileFileVersionPage>(
        collaborationFileManagerFileVersionsPath(
          String(workspace.projectId),
          normalizedFileId
        ),
        {},
        fetcher
      );
      if (
        !result
        || result.projectId !== String(workspace.projectId)
        || result.fileId !== normalizedFileId
        || !Array.isArray(result.items)
      ) throw invalidResponse();
      return result;
    },
    async prepareVersionUpload(workspace, fileId, request, idempotencyKey) {
      void officeUpload.probe();
      const result = await collaborationRequest<UnifiedFileUploadSession>(
        collaborationFileManagerVersionUploadPath(
          String(workspace.projectId),
          required(fileId, '资源身份无效')
        ),
        { method: 'POST', body: request, idempotencyKey },
        fetcher
      );
      return requireUploadSession(result, workspace);
    },
    async switchCurrentVersion(workspace, fileId, revisionId, request) {
      return command(
        workspace,
        'SWITCH_CURRENT',
        collaborationFileManagerSwitchVersionPath(
          String(workspace.projectId),
          required(fileId, '资源身份无效'),
          required(revisionId, '资源身份无效')
        ),
        { method: 'POST', body: request },
        fetcher
      );
    },
    async copyDirectory(workspace, directoryId, request, idempotencyKey) {
      const result = await collaborationRequest<UnifiedFileFileTask>(
        collaborationFileManagerDirectoryCopyPath(
          String(workspace.projectId),
          required(directoryId, '资源身份无效')
        ),
        { method: 'POST', body: request, idempotencyKey },
        fetcher
      );
      return requireFileTask(result, workspace, undefined, 'DIRECTORY_COPY');
    },
    async batch(workspace, request, idempotencyKey) {
      const result = await collaborationRequest<UnifiedFileBatchCommandResult>(
        collaborationFileManagerBatchPath(String(workspace.projectId)),
        { method: 'POST', body: request, idempotencyKey },
        fetcher
      );
      if (
        !result
        || result.projectId !== String(workspace.projectId)
        || !result.taskId
        || result.action !== request.action
        || !Array.isArray(result.items)
      ) throw invalidResponse();
      return result;
    },
    async prepareZip(workspace, request, idempotencyKey) {
      const result = await collaborationRequest<UnifiedFileFileTask>(
        collaborationFileManagerZipTasksPath(String(workspace.projectId)),
        { method: 'POST', body: request, idempotencyKey },
        fetcher
      );
      return requireFileTask(result, workspace, undefined, 'ZIP');
    },
    async readTask(workspace, taskId) {
      const normalizedTaskId = required(taskId, '任务身份无效');
      const result = await collaborationRequest<UnifiedFileFileTask>(
        collaborationFileManagerTaskPath(
          String(workspace.projectId),
          normalizedTaskId
        ),
        {},
        fetcher
      );
      return requireFileTask(result, workspace, normalizedTaskId);
    },
    async cancelTask(workspace, taskId, request) {
      const normalizedTaskId = required(taskId, '任务身份无效');
      const result = await collaborationRequest<UnifiedFileFileTask>(
        collaborationFileManagerTaskCancelPath(
          String(workspace.projectId),
          normalizedTaskId
        ),
        { method: 'POST', body: request },
        fetcher
      );
      return requireFileTask(result, workspace, normalizedTaskId);
    },
    async createZipDownloadTicket(workspace, taskId) {
      const normalizedTaskId = required(taskId, '任务身份无效');
      const result = await collaborationRequest<UnifiedFileZipDownloadTicket>(
        collaborationFileManagerZipDownloadTicketPath(
          String(workspace.projectId),
          normalizedTaskId
        ),
        { method: 'POST' },
        fetcher
      );
      const expectedPrefix = `${base(workspace)}/zip-content/`;
      if (
        !result
        || result.projectId !== String(workspace.projectId)
        || result.zipTaskId !== normalizedTaskId
        || !result.contentPath?.startsWith(expectedPrefix)
        || !result.expiresAt
        || typeof result.rangeSupported !== 'boolean'
      ) throw invalidResponse();
      return result;
    },
    async createDirectory(workspace, request, idempotencyKey) {
      return command(
        workspace,
        'CREATE_DIR',
        collaborationFileManagerDirectoryPath(String(workspace.projectId)),
        {
          method: 'POST', body: request, idempotencyKey
        },
        fetcher
      );
    },
    async renameDirectory(workspace, directoryId, request) {
      return command(workspace, 'RENAME', `${directory(workspace, directoryId)}/name`, {
        method: 'PATCH', body: request
      }, fetcher);
    },
    async moveDirectory(workspace, directoryId, request) {
      return command(workspace, 'MOVE', `${directory(workspace, directoryId)}:move`, {
        method: 'POST', body: request
      }, fetcher);
    },
    async trashDirectory(workspace, directoryId, request) {
      return command(workspace, 'TRASH', `${directory(workspace, directoryId)}:trash`, {
        method: 'POST', body: request
      }, fetcher);
    },
    async renameFile(workspace, fileId, request) {
      return command(workspace, 'RENAME', `${file(workspace, fileId)}/name`, {
        method: 'PATCH', body: request
      }, fetcher);
    },
    async moveFile(workspace, fileId, request) {
      return command(
        workspace,
        'MOVE',
        collaborationFileManagerFileCommandPath(
          String(workspace.projectId),
          required(fileId, '资源身份无效'),
          'move'
        ),
        {
          method: 'POST', body: request
        },
        fetcher
      );
    },
    async copyFile(workspace, fileId, request, idempotencyKey) {
      return command(
        workspace,
        'COPY',
        collaborationFileManagerFileCommandPath(
          String(workspace.projectId),
          required(fileId, '资源身份无效'),
          'copy'
        ),
        {
          method: 'POST', body: request, idempotencyKey
        },
        fetcher
      );
    },
    async trashFile(workspace, fileId, request) {
      return command(
        workspace,
        'TRASH',
        collaborationFileManagerFileCommandPath(
          String(workspace.projectId),
          required(fileId, '资源身份无效'),
          'trash'
        ),
        {
          method: 'POST', body: request
        },
        fetcher
      );
    },
    async readTrash(workspace, cursor, limit) {
      const parameters = new URLSearchParams({ limit: String(safeLimit(limit)) });
      if (cursor) parameters.set('cursor', cursor);
      const page = await collaborationRequest<UnifiedFileTrashPage>(
        `${base(workspace)}/trash?${parameters}`,
        {},
        fetcher
      );
      if (!page || !Array.isArray(page.items) || typeof page.hasMore !== 'boolean') {
        throw invalidResponse();
      }
      return page;
    },
    async restore(workspace, trashEntryId, request) {
      return command(workspace, 'RESTORE', `${base(workspace)}/trash/${segment(trashEntryId)}:restore`, {
        method: 'POST', body: request
      }, fetcher);
    },
    async prepareUpload(workspace, request, idempotencyKey) {
      void officeUpload.probe();
      const result = await collaborationRequest<UnifiedFileUploadSession>(
        `${base(workspace)}/uploads`,
        { method: 'POST', body: request, idempotencyKey },
        fetcher
      );
      return requireUploadSession(result, workspace);
    },
    async uploadPart(
      workspace,
      sessionId,
      entryOrdinal,
      partNumber,
      body,
      checksum,
      contentType,
      signal,
      onUploadProgress,
      uploadOptions
    ) {
      if (options.runOperation) {
        // An authorized workspace renewal does not establish upload ownership.
        // Re-read this exact server-owned session before each byte transfer.
        const ledger = requireUploadSession(
          await collaborationRequest<UnifiedFileUploadSession>(
            `${base(workspace)}/uploads/${segment(sessionId)}`, { signal }, fetcher
          ),
          workspace,
          sessionId
        );
        requireWritablePart(ledger, entryOrdinal, partNumber, body.size);
      }
      const result = await officeUpload.put<UnifiedFileUploadPart>(
        collaborationFileManagerUploadPartPath(
          String(workspace.projectId),
          required(sessionId, '资源身份无效'),
          positive(entryOrdinal),
          positive(partNumber)
        ),
        body,
        {
          contentType: 'application/octet-stream',
          headers: {
            'X-Upload-Part-Checksum': required(checksum, '上传分片校验和无效'),
            ...(contentType ? { 'X-Upload-Content-Type': contentType } : {})
          },
          signal,
          onUploadProgress,
          ...(uploadOptions?.requireOfficeRoute ? { requireOfficeRoute: true } : {})
        }
      );
      if (
        !result
        || result.partNumber !== partNumber
        || result.receivedBytes !== body.size
        || typeof result.idempotent !== 'boolean'
      ) throw invalidResponse();
      return result;
    },
    async readUpload(workspace, sessionId) {
      const result = await collaborationRequest<UnifiedFileUploadSession>(
        `${base(workspace)}/uploads/${segment(sessionId)}`,
        {},
        fetcher
      );
      return requireUploadSession(result, workspace, sessionId);
    },
    async finalizeUpload(workspace, sessionId, entryOrdinal) {
      return uploadEntry(workspace, sessionId, entryOrdinal, ':finalize', undefined, fetcher);
    },
    async resolveUploadConflict(workspace, sessionId, entryOrdinal, action) {
      return uploadEntry(
        workspace,
        sessionId,
        entryOrdinal,
        ':conflict',
        { action },
        fetcher
      );
    },
    async changeUploadState(workspace, sessionId, action) {
      const result = await collaborationRequest<UnifiedFileUploadSession>(
        `${base(workspace)}/uploads/${segment(sessionId)}:${action}`,
        { method: 'POST' },
        fetcher
      );
      return requireUploadSession(result, workspace, sessionId);
    },
    async readChanges(workspace, afterCursor, limit) {
      const parameters = new URLSearchParams({ limit: String(safeLimit(limit)) });
      if (afterCursor) parameters.set('afterCursor', afterCursor);
      const result = await collaborationRequest<UnifiedFileProjectChanges>(
        `${base(workspace)}/changes?${parameters}`,
        {},
        fetcher
      );
      if (
        !result
        || !Array.isArray(result.items)
        || typeof result.nextCursor !== 'string'
        || typeof result.requiresFullRefresh !== 'boolean'
      ) throw invalidResponse();
      return result;
    }
  };
  const runOperation = options.runOperation;
  if (!runOperation) return port;
  // Hold the lease gate through body parsing and response validation, not just
  // until HTTP headers arrive. Inner HTTP/CSRF calls use the raw transport.
  const gated = { ...port };
  for (const key of Object.keys(port) as Array<keyof UnifiedFileCommandPort>) {
    Object.defineProperty(gated, key, {
      enumerable: true,
      value: (...args: unknown[]) => runOperation(() => Reflect.apply(port[key], port, args))
    });
  }
  return gated;
}

async function command(
  workspace: ActiveCollaborationWorkspace,
  action: UnifiedFileCommandResult['action'],
  path: string,
  options: Parameters<typeof collaborationRequest>[1],
  fetcher: typeof fetch
): Promise<UnifiedFileCommandResult> {
  const result = await collaborationRequest<UnifiedFileCommandResult>(path, options, fetcher);
  if (
    !result
    || result.projectId !== String(workspace.projectId)
    || result.action !== action
    || result.resource?.projectId !== String(workspace.projectId)
    || !Number.isSafeInteger(result.resource.rowVersion)
  ) throw invalidResponse();
  return result;
}

async function uploadEntry(
  workspace: ActiveCollaborationWorkspace,
  sessionId: string,
  entryOrdinal: number,
  suffix: ':finalize' | ':conflict',
  body: unknown,
  fetcher: typeof fetch
): Promise<UnifiedFileUploadEntry> {
  const result = await collaborationRequest<UnifiedFileUploadEntry>(
    `${base(workspace)}/uploads/${segment(sessionId)}`
      + `/entries/${positive(entryOrdinal)}${suffix}`,
    { method: 'POST', ...(body === undefined ? {} : { body }) },
    fetcher
  );
  if (!result || result.entryOrdinal !== entryOrdinal || !result.originalName) {
    throw invalidResponse();
  }
  return normalizeUploadEntryRootPath(result);
}

function requireUploadSession(
  session: UnifiedFileUploadSession,
  workspace: ActiveCollaborationWorkspace,
  expectedSessionId?: string
): UnifiedFileUploadSession {
  if (
    !session
    || session.projectId !== String(workspace.projectId)
    || !session.sessionId
    || (expectedSessionId && session.sessionId !== expectedSessionId)
    || !Array.isArray(session.entries)
  ) throw invalidResponse();
  return { ...session, entries: session.entries.map(normalizeUploadEntryRootPath) };
}

/** Historical single-file root uploads use null for the relative path.
 * Adapt only that known representation; never invent a target or fingerprint.
 */
function normalizeUploadEntryRootPath(entry: UnifiedFileUploadEntry): UnifiedFileUploadEntry {
  return entry && entry.requestedRelativePath === null
    ? { ...entry, requestedRelativePath: '' }
    : entry;
}

function requireWritablePart(
  session: UnifiedFileUploadSession,
  entryOrdinal: number,
  partNumber: number,
  bodyBytes: number
): void {
  if (!['PREPARED', 'UPLOADING'].includes(session.state)
    || typeof session.expiresAt !== 'string'
    || !Number.isFinite(Date.parse(session.expiresAt))
    || Date.parse(session.expiresAt) <= Date.now()) {
    throw new ApiError('UPLOAD_SESSION_NOT_WRITABLE', '原上传已暂停、结束或过期，请核对后再继续。', '', undefined, 409);
  }
  const entries = session.entries.filter((entry) => entry.entryOrdinal === entryOrdinal);
  const entry = entries[0];
  if (entries.length !== 1 || !entry
    || !['PREPARED', 'UPLOADING', 'RETRYING'].includes(entry.state)
    || !Number.isSafeInteger(entry.sizeBytes) || entry.sizeBytes <= 0
    || !Number.isSafeInteger(entry.chunkSizeBytes) || entry.chunkSizeBytes <= 0
    || entry.partCount !== Math.ceil(entry.sizeBytes / entry.chunkSizeBytes)
    || !Number.isSafeInteger(partNumber) || partNumber < 1 || partNumber > entry.partCount
    || bodyBytes !== Math.min(entry.chunkSizeBytes, entry.sizeBytes - (partNumber - 1) * entry.chunkSizeBytes)) {
    throw invalidResponse();
  }
}

function requireFileTask(
  task: UnifiedFileFileTask,
  workspace: ActiveCollaborationWorkspace,
  expectedTaskId?: string,
  expectedTaskType?: UnifiedFileFileTask['taskType']
): UnifiedFileFileTask {
  if (
    !task
    || task.projectId !== String(workspace.projectId)
    || !task.taskId
    || (expectedTaskId && task.taskId !== expectedTaskId)
    || (expectedTaskType && task.taskType !== expectedTaskType)
    || !Number.isSafeInteger(task.rowVersion)
    || !Array.isArray(task.items)
    || !Array.isArray(task.failures)
  ) throw invalidResponse();
  return task;
}

function base(workspace: ActiveCollaborationWorkspace): string {
  return `/api/collaboration/projects/${workspace.projectId}/files-v2`;
}

function directory(workspace: ActiveCollaborationWorkspace, directoryId: string): string {
  return `${base(workspace)}/directories/${segment(directoryId)}`;
}

function file(workspace: ActiveCollaborationWorkspace, fileId: string): string {
  return `${base(workspace)}/files/${segment(fileId)}`;
}

function segment(value: string): string {
  return encodeURIComponent(required(value, '资源身份无效'));
}

function required(value: string, message: string): string {
  const normalized = value?.trim();
  if (!normalized) throw new ApiError('FILE_ACCESS_CONTEXT_INVALID', message);
  return normalized;
}

function positive(value: number): number {
  if (!Number.isSafeInteger(value) || value <= 0) {
    throw new ApiError('FILE_ACCESS_CONTEXT_INVALID', '上传分片位置无效');
  }
  return value;
}

function safeLimit(value: number): number {
  return Number.isSafeInteger(value) ? Math.max(1, Math.min(value, 100)) : 50;
}

function invalidResponse(): ApiError {
  return new ApiError('COLLAB_RESPONSE_INVALID', '文件服务返回了无法识别的数据');
}

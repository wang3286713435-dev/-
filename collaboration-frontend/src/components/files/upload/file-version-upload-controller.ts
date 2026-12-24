import { uploadChecksum } from '@/lib/upload-checksum';
import { ApiError } from '@/lib/api';
import type { UnifiedFileUploadEntry } from '@zhuoyu/platform-contracts';

import type { UnifiedFileCommandPort } from '@/api/unified-file-command-port';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { TemporaryModelUploadGrant } from './file-upload-controller';

type VersionUploadOptions = {
  hashBlob?: (blob: Blob) => Promise<string>;
  createIdempotencyKey?: () => string;
  wait?: (milliseconds: number) => Promise<void>;
};
type VersionCommitObservation = { requested: boolean; acknowledged: boolean };

export class UnifiedFileVersionUploadController {
  state = 'IDLE';
  progress = 0;
  running = false;
  error: unknown = null;
  checksum: string | null = null;

  private generation = 0;
  private readonly hashBlob: (blob: Blob) => Promise<string>;
  private readonly createIdempotencyKey: () => string;
  private readonly wait: (milliseconds: number) => Promise<void>;

  constructor(
    private readonly port: UnifiedFileCommandPort,
    options: VersionUploadOptions = {}
  ) {
    this.hashBlob = options.hashBlob ?? uploadChecksum;
    this.createIdempotencyKey = options.createIdempotencyKey ?? randomKey;
    this.wait = options.wait ?? ((milliseconds) => new Promise((resolve) => {
      window.setTimeout(resolve, milliseconds);
    }));
  }

  async start(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    expectedFileRowVersion: number,
    file: File,
    expectedDirectoryId?: string,
    modelGrant?: TemporaryModelUploadGrant | null
  ): Promise<void> {
    if (this.running) return;
    const extension = modelExtension(file);
    const allowedTemporaryModel = Boolean(
      modelGrant?.projectId === workspace.projectId
      && ['IFC', 'OBJ'].includes(extension)
      && modelGrant.modelUploadFormats.includes(extension)
    );
    if (isModelSourceFile(file) && !allowedTemporaryModel) {
      throw new Error('BIM 模型版本必须在模型预览中绑定模型身份后上传');
    }
    const requireOfficeRoute = allowedTemporaryModel && extension === 'IFC';
    if (!fileId || !Number.isSafeInteger(expectedFileRowVersion)) {
      throw new Error('文件版本已失效，请刷新后重试');
    }
    const generation = ++this.generation;
    this.running = true;
    this.state = 'HASHING';
    this.progress = 0;
    this.error = null;
    this.checksum = null;
    const commit: VersionCommitObservation = { requested: false, acknowledged: false };
    try {
      const checksum = await this.hashBlob(file);
      if (!this.isCurrent(generation)) return;
      this.checksum = checksum.toLowerCase();
      const session = await this.port.prepareVersionUpload(
        workspace,
        fileId,
        {
          expectedFileRowVersion,
          contentType: file.type || null,
          declaredSizeBytes: file.size,
          declaredChecksum: checksum
        },
        this.createIdempotencyKey()
      );
      if (!this.isCurrent(generation)) return;
      const entry = session.entries[0];
      if (!entry) throw new Error('版本上传会话未返回文件条目');
      if (expectedDirectoryId && (session.projectId !== String(workspace.projectId) || session.entries.length !== 1
        || !session.sessionId || !['PREPARED', 'UPLOADING'].includes(entry.state)
        || entry.sizeBytes !== file.size || !Number.isSafeInteger(entry.chunkSizeBytes) || entry.chunkSizeBytes <= 0
        || entry.partCount !== Math.ceil(file.size / entry.chunkSizeBytes))) {
        throw new Error('版本上传会话与所选文件不一致，请核对。');
      }
      requireVersionDirectory(entry, expectedDirectoryId);
      await this.transfer(workspace, session.sessionId, entry, file, generation, commit, expectedDirectoryId, requireOfficeRoute);
      if (!this.isCurrent(generation)) return;
      await this.pollUntilSettled(workspace, session.sessionId, generation, expectedDirectoryId);
    } catch (error) {
      if (this.isCurrent(generation)) {
        this.error = error;
        const unsettled = !['AVAILABLE', 'FAILED', 'REJECTED', 'CANCELLED', 'EXPIRED'].includes(this.state);
        this.state = expectedDirectoryId && unsettled && commit.requested
          && (commit.acknowledged || isUncertainResponse(error))
          ? 'AWAITING_CONFIRMATION'
          : 'FAILED';
      }
      throw error;
    } finally {
      if (this.isCurrent(generation)) this.running = false;
    }
  }

  reset(): void {
    this.generation += 1;
    this.state = 'IDLE';
    this.progress = 0;
    this.running = false;
    this.error = null;
    this.checksum = null;
  }

  private async transfer(
    workspace: ActiveCollaborationWorkspace,
    sessionId: string,
    entry: UnifiedFileUploadEntry,
    file: File,
    generation: number,
    commit: VersionCommitObservation,
    expectedDirectoryId?: string,
    requireOfficeRoute = false
  ): Promise<void> {
    this.state = 'UPLOADING';
    const received = new Set(entry.receivedPartNumbers);
    let uploadedBytes = 0;
    for (let partNumber = 1; partNumber <= entry.partCount; partNumber += 1) {
      const start = (partNumber - 1) * entry.chunkSizeBytes;
      const body = file.slice(start, Math.min(file.size, start + entry.chunkSizeBytes));
      if (received.has(partNumber)) {
        uploadedBytes += body.size;
        continue;
      }
      const checksum = await this.hashBlob(body);
      if (!this.isCurrent(generation)) return;
      await this.port.uploadPart(
        workspace,
        sessionId,
        entry.entryOrdinal,
        partNumber,
        body,
        checksum,
        file.type || null,
        undefined,
        undefined,
        ...(requireOfficeRoute ? [{ requireOfficeRoute: true }] : [])
      );
      if (!this.isCurrent(generation)) return;
      uploadedBytes += body.size;
      this.progress = percent(uploadedBytes, file.size);
    }
    this.state = 'COMMITTING';
    commit.requested = true;
    const finalized = await this.port.finalizeUpload(
      workspace,
      sessionId,
      entry.entryOrdinal
    );
    if (this.isCurrent(generation)) {
      requireVersionDirectory(finalized, expectedDirectoryId);
      commit.acknowledged = true;
      this.applyEntry(finalized);
    }
  }

  private async pollUntilSettled(
    workspace: ActiveCollaborationWorkspace,
    sessionId: string,
    generation: number,
    expectedDirectoryId?: string
  ): Promise<void> {
    if (this.state === 'AVAILABLE') return;
    for (let attempt = 0; attempt < 120 && this.isCurrent(generation); attempt += 1) {
      const session = await this.port.readUpload(workspace, sessionId);
      if (!this.isCurrent(generation)) return;
      const entry = session.entries[0];
      if (!entry) throw new Error('版本上传会话状态无效');
      if (expectedDirectoryId && (session.projectId !== String(workspace.projectId) || session.sessionId !== sessionId
        || session.entries.length !== 1)) throw new Error('版本上传会话状态无效');
      requireVersionDirectory(entry, expectedDirectoryId);
      this.applyEntry(entry);
      if (this.state === 'AVAILABLE') return;
      if (['FAILED', 'REJECTED', 'CANCELLED', 'EXPIRED'].includes(this.state)) {
        throw new Error('新版本未通过文件安全检查');
      }
      await this.wait(attempt < 10 ? 400 : 1000);
    }
    throw new Error('新版本仍在安全检查中，请稍后查看');
  }

  private applyEntry(entry: UnifiedFileUploadEntry): void {
    this.state = entry.state.toUpperCase();
    if (this.state === 'AVAILABLE') this.progress = 100;
  }

  private isCurrent(generation: number): boolean {
    return generation === this.generation;
  }
}

function requireVersionDirectory(entry: UnifiedFileUploadEntry, expectedDirectoryId?: string): void {
  if (expectedDirectoryId && entry.targetDirectoryId !== expectedDirectoryId) {
    throw new ApiError('COLLAB_RESPONSE_INVALID', '版本上传目标目录已变化，未确认本次上传。');
  }
}

function isUncertainResponse(error: unknown): boolean {
  return error instanceof TypeError || (error instanceof ApiError && (
    error.status === 408 || error.status === 429 || error.status >= 500 || error.code === 'COLLAB_RESPONSE_INVALID'
  ));
}

function randomKey(): string {
  return typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `cfm-version-upload-${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

function percent(uploaded: number, total: number): number {
  return total <= 0 ? 100 : Math.min(100, Math.round((uploaded / total) * 100));
}

function isModelSourceFile(file: File): boolean {
  return ['RVT', 'IFC', 'NWD', 'NWC', 'OBJ', 'GLB', 'GLTF', 'FBX', 'STL'].includes(modelExtension(file));
}

function modelExtension(file: File): string {
  return file.name.trim().split('.').pop()?.toUpperCase() ?? '';
}

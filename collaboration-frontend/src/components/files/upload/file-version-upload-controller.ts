import type { UnifiedFileUploadEntry } from '@zhuoyu/platform-contracts';

import type { UnifiedFileCommandPort } from '@/api/unified-file-command-port';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

type VersionUploadOptions = {
  hashBlob?: (blob: Blob) => Promise<string>;
  createIdempotencyKey?: () => string;
  wait?: (milliseconds: number) => Promise<void>;
};

export class UnifiedFileVersionUploadController {
  state = 'IDLE';
  progress = 0;
  running = false;
  error: unknown = null;

  private generation = 0;
  private readonly hashBlob: (blob: Blob) => Promise<string>;
  private readonly createIdempotencyKey: () => string;
  private readonly wait: (milliseconds: number) => Promise<void>;

  constructor(
    private readonly port: UnifiedFileCommandPort,
    options: VersionUploadOptions = {}
  ) {
    this.hashBlob = options.hashBlob ?? sha256;
    this.createIdempotencyKey = options.createIdempotencyKey ?? randomKey;
    this.wait = options.wait ?? ((milliseconds) => new Promise((resolve) => {
      window.setTimeout(resolve, milliseconds);
    }));
  }

  async start(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    expectedFileRowVersion: number,
    file: File
  ): Promise<void> {
    if (this.running) return;
    if (isModelSourceFile(file)) {
      throw new Error('BIM 模型版本必须在模型预览中绑定模型身份后上传');
    }
    if (!fileId || !Number.isSafeInteger(expectedFileRowVersion)) {
      throw new Error('文件版本已失效，请刷新后重试');
    }
    const generation = ++this.generation;
    this.running = true;
    this.state = 'HASHING';
    this.progress = 0;
    this.error = null;
    try {
      const checksum = await this.hashBlob(file);
      if (!this.isCurrent(generation)) return;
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
      await this.transfer(workspace, session.sessionId, entry, file, generation);
      if (!this.isCurrent(generation)) return;
      await this.pollUntilSettled(workspace, session.sessionId, generation);
    } catch (error) {
      if (this.isCurrent(generation)) {
        this.error = error;
        this.state = 'FAILED';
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
  }

  private async transfer(
    workspace: ActiveCollaborationWorkspace,
    sessionId: string,
    entry: UnifiedFileUploadEntry,
    file: File,
    generation: number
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
      await this.port.uploadPart(
        workspace,
        sessionId,
        entry.entryOrdinal,
        partNumber,
        body,
        await this.hashBlob(body),
        file.type || null
      );
      if (!this.isCurrent(generation)) return;
      uploadedBytes += body.size;
      this.progress = percent(uploadedBytes, file.size);
    }
    this.state = 'COMMITTING';
    const finalized = await this.port.finalizeUpload(
      workspace,
      sessionId,
      entry.entryOrdinal
    );
    if (this.isCurrent(generation)) this.applyEntry(finalized);
  }

  private async pollUntilSettled(
    workspace: ActiveCollaborationWorkspace,
    sessionId: string,
    generation: number
  ): Promise<void> {
    if (this.state === 'AVAILABLE') return;
    for (let attempt = 0; attempt < 120 && this.isCurrent(generation); attempt += 1) {
      const session = await this.port.readUpload(workspace, sessionId);
      if (!this.isCurrent(generation)) return;
      const entry = session.entries[0];
      if (!entry) throw new Error('版本上传会话状态无效');
      this.applyEntry(entry);
      if (this.state === 'AVAILABLE') return;
      if (['FAILED', 'REJECTED', 'CANCELLED', 'EXPIRED'].includes(this.state)) {
        throw new Error('新版本未通过文件安全检查');
      }
      await this.wait(1000);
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

async function sha256(blob: Blob): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer());
  return [...new Uint8Array(digest)]
    .map((byte) => byte.toString(16).padStart(2, '0'))
    .join('');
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
  const extension = file.name.trim().toLowerCase().split('.').pop() ?? '';
  return ['rvt', 'ifc', 'nwd', 'nwc'].includes(extension);
}

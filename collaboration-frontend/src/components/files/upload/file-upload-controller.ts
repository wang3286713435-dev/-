import type {
  UnifiedFilePrepareUploadEntry,
  UnifiedFileUploadEntry,
  UnifiedFileUploadSession
} from '@zhuoyu/platform-contracts';

import type {
  UnifiedFileCommandPort,
  UnifiedFileConflictAction
} from '@/api/unified-file-command-port';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

export type FileUploadTaskState =
  | 'QUEUED'
  | 'HASHING'
  | 'UPLOADING'
  | 'VERIFYING'
  | 'SCANNING'
  | 'COMMITTING'
  | 'WAITING_FOR_CONFLICT'
  | 'AVAILABLE'
  | 'SKIPPED'
  | 'FAILED'
  | 'PAUSED'
  | 'CANCELLED';

export type FileUploadTask = {
  key: string;
  file: File;
  entryOrdinal: number | null;
  name: string;
  relativePath: string;
  state: FileUploadTaskState;
  progress: number;
  errorMessage: string | null;
};

type UploadControllerOptions = {
  hashBlob?: (blob: Blob) => Promise<string>;
  createIdempotencyKey?: () => string;
  wait?: (milliseconds: number) => Promise<void>;
  concurrency?: number;
};

const TERMINAL_STATES = new Set(['AVAILABLE', 'SKIPPED', 'FAILED', 'CANCELLED']);

export class UnifiedFileUploadController {
  tasks: FileUploadTask[] = [];
  sessionId: string | null = null;
  running = false;
  paused = false;
  error: unknown = null;

  private workspace: ActiveCollaborationWorkspace | null = null;
  private targetDirectoryId: string | null = null;
  private expectedTargetRowVersion: number | null = null;
  private prepareIdempotencyKey: string | null = null;
  private generation = 0;
  private abortController: AbortController | null = null;
  private readonly hashBlob: (blob: Blob) => Promise<string>;
  private readonly createIdempotencyKey: () => string;
  private readonly wait: (milliseconds: number) => Promise<void>;
  private readonly concurrency: number;

  constructor(
    private readonly port: UnifiedFileCommandPort,
    options: UploadControllerOptions = {}
  ) {
    this.hashBlob = options.hashBlob ?? sha256;
    this.createIdempotencyKey = options.createIdempotencyKey ?? randomKey;
    this.wait = options.wait ?? ((milliseconds) => new Promise((resolve) => {
      window.setTimeout(resolve, milliseconds);
    }));
    this.concurrency = Math.max(1, Math.min(options.concurrency ?? 3, 3));
  }

  async start(
    workspace: ActiveCollaborationWorkspace,
    targetDirectoryId: string,
    expectedTargetRowVersion: number,
    files: File[]
  ): Promise<void> {
    if (this.running || files.length === 0) return;
    const modelFile = files.find(isModelSourceFile);
    if (modelFile) {
      throw new Error(
        `“${modelFile.name}”是 BIM 模型文件，请在“模型预览”中选择模型身份后上传新模型或新版本`
      );
    }
    const generation = ++this.generation;
    this.workspace = workspace;
    this.targetDirectoryId = targetDirectoryId;
    this.expectedTargetRowVersion = expectedTargetRowVersion;
    this.prepareIdempotencyKey = this.createIdempotencyKey();
    this.running = true;
    this.paused = false;
    this.error = null;
    this.sessionId = null;
    this.abortController = new AbortController();
    this.tasks = files.map((file, index) => ({
      key: `${index}:${file.name}:${file.size}:${file.lastModified}`,
      file,
      entryOrdinal: null,
      name: file.name,
      relativePath: normalizedRelativePath(file),
      state: 'QUEUED',
      progress: 0,
      errorMessage: null
    }));
    try {
      await this.prepareAndTransfer(generation);
    } catch (error) {
      if (this.isCurrent(generation) && !this.isCancelled()) {
        this.error = error;
        this.tasks = this.tasks.map((task) => TERMINAL_STATES.has(task.state)
          ? task
          : { ...task, state: 'FAILED', errorMessage: message(error) });
      }
    } finally {
      if (this.isCurrent(generation)) {
        this.running = false;
        this.abortController = null;
      }
    }
  }

  async pause(): Promise<void> {
    if (!this.workspace || !this.sessionId || !this.running) return;
    const generation = ++this.generation;
    this.paused = true;
    this.running = false;
    this.abortController?.abort();
    const session = await this.port.changeUploadState(
      this.workspace,
      this.sessionId,
      'pause'
    );
    if (this.isCurrent(generation)) this.applySession(session, 'PAUSED');
  }

  async resume(): Promise<void> {
    if (!this.workspace || !this.sessionId || this.running) return;
    const generation = ++this.generation;
    this.running = true;
    this.paused = false;
    this.abortController = new AbortController();
    try {
      const session = await this.port.changeUploadState(
        this.workspace,
        this.sessionId,
        'resume'
      );
      this.applySession(session);
      await this.transferEntries(session, generation);
    } finally {
      if (this.isCurrent(generation)) this.running = false;
    }
  }

  async retry(): Promise<void> {
    if (
      this.running
      || !this.workspace
      || !this.targetDirectoryId
      || !Number.isSafeInteger(this.expectedTargetRowVersion)
      || this.tasks.length === 0
      || this.tasks.every((task) => TERMINAL_STATES.has(task.state) && task.state !== 'FAILED')
    ) return;
    const generation = ++this.generation;
    this.running = true;
    this.paused = false;
    this.error = null;
    this.abortController = new AbortController();
    this.tasks = this.tasks.map((task) => task.state === 'FAILED'
      ? { ...task, state: 'QUEUED', errorMessage: null }
      : task);
    try {
      if (this.sessionId) {
        const session = await this.port.readUpload(this.workspace, this.sessionId);
        if (!this.isCurrent(generation)) return;
        if (['CANCELLED', 'FAILED', 'EXPIRED'].includes(session.state)) {
          throw new Error('原上传会话已结束，请重新选择文件上传');
        }
        const resumable = session.state === 'PAUSED'
          ? await this.port.changeUploadState(this.workspace, this.sessionId, 'resume')
          : session;
        if (!this.isCurrent(generation)) return;
        this.applySession(resumable);
        await this.transferEntries(resumable, generation);
      } else {
        await this.prepareAndTransfer(generation);
      }
    } catch (error) {
      if (this.isCurrent(generation)) {
        this.error = error;
        this.tasks = this.tasks.map((task) => TERMINAL_STATES.has(task.state)
          ? task
          : { ...task, state: 'FAILED', errorMessage: message(error) });
      }
    } finally {
      if (this.isCurrent(generation)) {
        this.running = false;
        this.abortController = null;
      }
    }
  }

  async cancel(): Promise<void> {
    const workspace = this.workspace;
    const sessionId = this.sessionId;
    ++this.generation;
    this.abortController?.abort();
    this.running = false;
    this.paused = false;
    if (workspace && sessionId) {
      await this.port.changeUploadState(workspace, sessionId, 'cancel');
    }
    this.tasks = this.tasks.map((task) => TERMINAL_STATES.has(task.state)
      ? task
      : { ...task, state: 'CANCELLED', errorMessage: null });
  }

  async resolveConflict(
    entryOrdinal: number,
    action: UnifiedFileConflictAction
  ): Promise<void> {
    if (!this.workspace || !this.sessionId) return;
    const entry = await this.port.resolveUploadConflict(
      this.workspace,
      this.sessionId,
      entryOrdinal,
      action
    );
    this.applyEntry(entry);
    if (!TERMINAL_STATES.has(entry.state) && entry.state !== 'WAITING_FOR_CONFLICT') {
      await this.pollUntilSettled(++this.generation);
    }
  }

  reset(): void {
    ++this.generation;
    this.abortController?.abort();
    this.tasks = [];
    this.sessionId = null;
    this.workspace = null;
    this.targetDirectoryId = null;
    this.expectedTargetRowVersion = null;
    this.prepareIdempotencyKey = null;
    this.running = false;
    this.paused = false;
    this.error = null;
  }

  private async prepareAndTransfer(generation: number): Promise<void> {
    if (
      !this.workspace
      || !this.targetDirectoryId
      || !Number.isSafeInteger(this.expectedTargetRowVersion)
      || !this.prepareIdempotencyKey
    ) throw new Error('上传目标已失效，请重新选择文件');
    const entries: UnifiedFilePrepareUploadEntry[] = [];
    for (const task of this.tasks) {
      if (!this.isCurrent(generation)) return;
      this.patchTask(task.key, { state: 'HASHING' });
      entries.push({
        targetDirectoryId: this.targetDirectoryId,
        expectedTargetRowVersion: this.expectedTargetRowVersion!,
        requestedRelativePath: task.relativePath,
        originalName: task.name,
        contentType: task.file.type || null,
        declaredSizeBytes: task.file.size,
        declaredChecksum: await this.hashBlob(task.file)
      });
    }
    const session = await this.port.prepareUpload(
      this.workspace,
      { entries },
      this.prepareIdempotencyKey
    );
    if (!this.isCurrent(generation)) return;
    this.sessionId = session.sessionId;
    this.applySession(session);
    await this.transferEntries(session, generation);
  }

  private async transferEntries(
    session: UnifiedFileUploadSession,
    generation: number
  ): Promise<void> {
    const entries = session.entries.filter((entry) =>
      !TERMINAL_STATES.has(entry.state)
      && entry.state !== 'WAITING_FOR_CONFLICT'
    );
    let next = 0;
    await Promise.all(Array.from({ length: Math.min(this.concurrency, entries.length) }, async () => {
      while (this.isCurrent(generation)) {
        const entry = entries[next++];
        if (!entry) return;
        await this.transferEntry(entry, generation);
      }
    }));
    if (
      this.isCurrent(generation)
      && this.tasks.some((task) =>
        !TERMINAL_STATES.has(task.state)
        && task.state !== 'WAITING_FOR_CONFLICT'
      )
    ) {
      await this.pollUntilSettled(generation);
    }
  }

  private async transferEntry(
    entry: UnifiedFileUploadEntry,
    generation: number
  ): Promise<void> {
    if (!this.workspace || !this.sessionId) return;
    const task = this.taskForEntry(entry.entryOrdinal);
    if (!task) throw new Error('上传会话与本地文件不一致');
    const received = new Set(entry.receivedPartNumbers);
    let uploadedBytes = [...received].reduce((sum, partNumber) => {
      const start = (partNumber - 1) * entry.chunkSizeBytes;
      return sum + Math.max(0, Math.min(entry.chunkSizeBytes, task.file.size - start));
    }, 0);
    this.patchTask(task.key, {
      state: 'UPLOADING',
      progress: percent(uploadedBytes, task.file.size)
    });
    for (let partNumber = 1; partNumber <= entry.partCount; partNumber += 1) {
      if (!this.isCurrent(generation)) return;
      if (received.has(partNumber)) continue;
      const start = (partNumber - 1) * entry.chunkSizeBytes;
      const body = task.file.slice(start, Math.min(task.file.size, start + entry.chunkSizeBytes));
      await this.port.uploadPart(
        this.workspace,
        this.sessionId,
        entry.entryOrdinal,
        partNumber,
        body,
        await this.hashBlob(body),
        task.file.type || null,
        this.abortController?.signal
      );
      if (!this.isCurrent(generation)) return;
      uploadedBytes += body.size;
      this.patchTask(task.key, { progress: percent(uploadedBytes, task.file.size) });
    }
    const finalized = await this.port.finalizeUpload(
      this.workspace,
      this.sessionId,
      entry.entryOrdinal
    );
    if (this.isCurrent(generation)) this.applyEntry(finalized);
  }

  private async pollUntilSettled(generation: number): Promise<void> {
    if (!this.workspace || !this.sessionId) return;
    for (let attempt = 0; attempt < 120 && this.isCurrent(generation); attempt += 1) {
      const session = await this.port.readUpload(this.workspace, this.sessionId);
      if (!this.isCurrent(generation)) return;
      this.applySession(session);
      if (session.entries.every((entry) =>
        TERMINAL_STATES.has(entry.state) || entry.state === 'WAITING_FOR_CONFLICT'
      )) return;
      await this.wait(1000);
    }
    if (this.isCurrent(generation)) throw new Error('文件仍在安全检查中，请稍后重试');
  }

  private applySession(session: UnifiedFileUploadSession, forcedState?: FileUploadTaskState): void {
    session.entries.forEach((entry) => this.applyEntry(entry, forcedState));
  }

  private applyEntry(entry: UnifiedFileUploadEntry, forcedState?: FileUploadTaskState): void {
    const byOrdinal = this.taskForEntry(entry.entryOrdinal);
    const task = byOrdinal ?? this.tasks.find((candidate) =>
      candidate.entryOrdinal === null
      && candidate.name === entry.originalName
      && candidate.relativePath === entry.requestedRelativePath
    );
    if (!task) return;
    this.patchTask(task.key, {
      entryOrdinal: entry.entryOrdinal,
      state: forcedState ?? normalizeState(entry.state),
      progress: entry.state === 'AVAILABLE' ? 100 : task.progress,
      errorMessage: entry.state === 'FAILED' ? '文件安全检查未通过' : null
    });
  }

  private taskForEntry(entryOrdinal: number): FileUploadTask | undefined {
    return this.tasks.find((task) => task.entryOrdinal === entryOrdinal)
      ?? this.tasks[entryOrdinal - 1];
  }

  private patchTask(key: string, patch: Partial<FileUploadTask>): void {
    this.tasks = this.tasks.map((task) => task.key === key ? { ...task, ...patch } : task);
  }

  private isCurrent(generation: number): boolean {
    return generation === this.generation;
  }

  private isCancelled(): boolean {
    return this.tasks.some((task) => task.state === 'CANCELLED');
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
    : `cfm-upload-${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

function normalizedRelativePath(file: File): string {
  return file.webkitRelativePath?.trim().replaceAll('\\', '/') || '';
}

function normalizeState(state: string): FileUploadTaskState {
  const normalized = state.toUpperCase();
  if (normalized === 'CANCELED' || normalized === 'ABORTED') return 'CANCELLED';
  if (
    normalized === 'QUEUED'
    || normalized === 'HASHING'
    || normalized === 'UPLOADING'
    || normalized === 'VERIFYING'
    || normalized === 'SCANNING'
    || normalized === 'COMMITTING'
    || normalized === 'WAITING_FOR_CONFLICT'
    || normalized === 'AVAILABLE'
    || normalized === 'SKIPPED'
    || normalized === 'FAILED'
    || normalized === 'PAUSED'
    || normalized === 'CANCELLED'
  ) return normalized;
  return 'UPLOADING';
}

function percent(uploaded: number, total: number): number {
  return total <= 0 ? 100 : Math.min(100, Math.round((uploaded / total) * 100));
}

function message(error: unknown): string {
  return error instanceof Error ? error.message : '上传失败，请重试';
}

function isModelSourceFile(file: File): boolean {
  const extension = file.name.trim().toLowerCase().split('.').pop() ?? '';
  return ['rvt', 'ifc', 'nwd', 'nwc'].includes(extension);
}

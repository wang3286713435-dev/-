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
import { ApiError } from '@/lib/api';
import { isWorkspaceSessionInvalid } from '@/lib/session';
import { uploadChecksum } from '@/lib/upload-checksum';
import {
  recoveryFailure,
  verifyUploadRecovery,
  type UploadRecoveryResult,
  type UploadRecoverySelection
} from './file-upload-recovery';

export type FileUploadTaskState =
  | 'QUEUED'
  | 'HASHING'
  | 'UPLOADING'
  | 'VERIFYING'
  | 'SCANNING'
  | 'COMMITTING'
  | 'AWAITING_CONFIRMATION'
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
  sentBytes?: number;
  confirmedBytes?: number;
  errorMessage: string | null;
  retryable?: boolean;
};

type UploadControllerOptions = {
  hashBlob?: (blob: Blob) => Promise<string>;
  createIdempotencyKey?: () => string;
  wait?: (milliseconds: number) => Promise<void>;
  concurrency?: number;
  partConcurrency?: number;
  now?: () => number;
  isScopeCurrent?: () => boolean;
  requireExactPreparedBinding?: boolean;
};

/** UI grant only; the files-v2 service still checks membership, format and content. */
export type TemporaryModelUploadGrant = {
  projectId: number;
  modelUploadFormats: readonly string[];
};

const TERMINAL_STATES = new Set(['AVAILABLE', 'SKIPPED', 'FAILED', 'CANCELLED']);
const OBSERVATION_STATES = new Set(['VERIFYING', 'SCANNING', 'COMMITTING']);
const TRANSFER_STATES = new Set(['PREPARED', 'UPLOADING', 'PAUSED', 'RETRYING']);
type RecoveryBinding = Pick<UnifiedFileUploadEntry,
  'entryOrdinal' | 'requestedRelativePath' | 'originalName' | 'sizeBytes' | 'chunkSizeBytes' | 'partCount' | 'targetDirectoryId'
> & { declaredChecksum?: string | null };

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
  private recoveredSession = false;
  private recoveryBindings: Map<number, RecoveryBinding> | null = null;
  private preparedBindings: Map<number, RecoveryBinding> | null = null;
  private modelGrant: TemporaryModelUploadGrant | null = null;
  private readonly hashBlob: (blob: Blob) => Promise<string>;
  private readonly createIdempotencyKey: () => string;
  private readonly wait: (milliseconds: number) => Promise<void>;
  private readonly concurrency: number;
  private readonly partConcurrency: number | undefined;
  private readonly now: () => number;
  private readonly isScopeCurrent: () => boolean;
  private readonly requireExactPreparedBinding: boolean;

  constructor(
    private readonly port: UnifiedFileCommandPort,
    options: UploadControllerOptions = {}
  ) {
    this.hashBlob = options.hashBlob ?? uploadChecksum;
    this.createIdempotencyKey = options.createIdempotencyKey ?? randomKey;
    this.wait = options.wait ?? ((milliseconds) => new Promise((resolve) => {
      window.setTimeout(resolve, milliseconds);
    }));
    this.concurrency = Math.max(1, Math.min(options.concurrency ?? 3, 3));
    this.partConcurrency = options.partConcurrency === undefined
      ? undefined
      : Math.max(1, Math.min(options.partConcurrency, 4));
    this.now = options.now ?? Date.now;
    this.isScopeCurrent = options.isScopeCurrent ?? (() => true);
    this.requireExactPreparedBinding = options.requireExactPreparedBinding ?? false;
  }

  /**
   * Retains local upload state after the owner has revalidated the same login
   * epoch/project/permissions. This is not an authorization or login operation.
   */
  replaceRevalidatedWorkspace(next: ActiveCollaborationWorkspace): boolean {
    const current = this.workspace;
    if (!current || next.projectId !== current.projectId || next.roleCode !== current.roleCode
      || !Number.isFinite(Date.parse(next.expiresAt)) || Date.parse(next.expiresAt) <= this.now()) return false;
    this.workspace = next;
    return true;
  }

  async recoverExisting(
    workspace: ActiveCollaborationWorkspace,
    sessionId: string,
    selections: UploadRecoverySelection[]
  ): Promise<UploadRecoveryResult> {
    if (this.running || this.sessionId || this.tasks.length > 0) return recoveryFailure('UPLOAD_RECOVERY_BUSY');
    const generation = ++this.generation;
    this.running = true;
    this.error = null;
    try {
      const session = await this.port.readUpload(workspace, sessionId);
      if (!this.isCurrent(generation)) return recoveryFailure('UPLOAD_RECOVERY_CANCELLED');
      const verified = await verifyUploadRecovery({
        session, projectId: workspace.projectId, sessionId, selections,
        hashBlob: this.hashBlob, isCurrent: () => this.isCurrent(generation), now: this.now
      });
      if (!verified.ok) {
        if (this.isCurrent(generation)) this.error = new Error(verified.error.message);
        return verified;
      }
      if (!this.isCurrent(generation)) return recoveryFailure('UPLOAD_RECOVERY_CANCELLED');
      this.workspace = workspace;
      this.sessionId = sessionId;
      this.recoveredSession = true;
      const declared = new Map(verified.plan.entries.map(({ entry }) => [entry.entryOrdinal, entry.declaredChecksum]));
      this.recoveryBindings = new Map(verified.plan.session.entries.map((entry) => [entry.entryOrdinal, {
        entryOrdinal: entry.entryOrdinal,
        requestedRelativePath: entry.requestedRelativePath,
        originalName: entry.originalName,
        sizeBytes: entry.sizeBytes,
        chunkSizeBytes: entry.chunkSizeBytes,
        partCount: entry.partCount,
        targetDirectoryId: entry.targetDirectoryId,
        ...(declared.has(entry.entryOrdinal) ? { declaredChecksum: declared.get(entry.entryOrdinal) } : {})
      }]));
      this.paused = verified.plan.session.state === 'PAUSED';
      this.tasks = verified.plan.entries.map(({ entry, file }) => ({
        key: `recovered:${entry.entryOrdinal}:${file.name}:${file.size}:${file.lastModified}`,
        file,
        entryOrdinal: entry.entryOrdinal,
        name: entry.originalName,
        relativePath: entry.requestedRelativePath,
        state: normalizeState(entry.state),
        progress: percent(entry.receivedParts.reduce((sum, part) => sum + part.sizeBytes, 0), entry.sizeBytes),
        errorMessage: null
      }));
      return { ok: true, state: this.tasks.length === 0 ? 'AVAILABLE' : 'ATTACHED' };
    } catch (error) {
      if (!this.isCurrent(generation)) return recoveryFailure('UPLOAD_RECOVERY_CANCELLED');
      this.error = error;
      return recoveryFailure('UPLOAD_RECOVERY_READ_FAILED');
    } finally {
      if (this.isCurrent(generation)) this.running = false;
    }
  }

  async start(
    workspace: ActiveCollaborationWorkspace,
    targetDirectoryId: string,
    expectedTargetRowVersion: number,
    files: File[],
    modelGrant?: TemporaryModelUploadGrant | null
  ): Promise<void> {
    if (this.running || files.length === 0) return;
    const modelFile = files.find((file) => isModelSourceFile(file) && !(
      modelGrant?.projectId === workspace.projectId
      && ['IFC', 'OBJ'].includes(modelExtension(file))
      && modelGrant.modelUploadFormats.includes(modelExtension(file))
    ));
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
    this.recoveredSession = false;
    this.recoveryBindings = null;
    this.preparedBindings = null;
    this.modelGrant = modelGrant ?? null;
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
      let session: UnifiedFileUploadSession;
      if (this.recoveredSession) {
        const current = await this.port.readUpload(this.workspace, this.sessionId);
        if (!this.isCurrent(generation)) return;
        await this.requireRecoveryRead(current, generation);
        if (!this.isCurrent(generation)) return;
        session = current.state === 'PAUSED'
          ? await this.port.changeUploadState(this.workspace, this.sessionId, 'resume')
          : current;
        await this.requireRecoveryRead(session, generation);
      } else {
        session = await this.port.changeUploadState(this.workspace, this.sessionId, 'resume');
      }
      if (!this.isCurrent(generation)) return;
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
      || (!this.sessionId && (!this.targetDirectoryId || !Number.isSafeInteger(this.expectedTargetRowVersion)))
      || this.tasks.length === 0
      || this.tasks.every((task) => TERMINAL_STATES.has(task.state)
        && (task.state !== 'FAILED' || task.retryable === false))
    ) return;
    const eligible = new Set(this.tasks.filter((task) => task.entryOrdinal !== null
      && task.state !== 'AVAILABLE' && task.state !== 'SKIPPED' && task.state !== 'CANCELLED'
      && task.state !== 'WAITING_FOR_CONFLICT' && (task.state !== 'FAILED' || task.retryable !== false))
      .map((task) => task.entryOrdinal!));
    const generation = ++this.generation;
    this.running = true;
    this.paused = false;
    this.error = null;
    this.abortController = new AbortController();
    this.tasks = this.tasks.map((task) => task.state === 'FAILED' && task.retryable !== false
      ? { ...task, state: 'QUEUED', errorMessage: null }
      : task);
    try {
      if (this.sessionId) {
        const session = await this.readBoundSession();
        if (!this.isCurrent(generation)) return;
        if (this.recoveredSession) await this.requireRecoveryRead(session, generation);
        if (!this.isCurrent(generation)) return;
        if (['CANCELLED', 'FAILED', 'EXPIRED'].includes(session.state)) {
          throw new ApiError('UPLOAD_SESSION_TERMINAL', '原上传会话已结束，请核对状态后重新选择文件');
        }
        if (session.state !== 'AVAILABLE' && (!session.expiresAt || !(Date.parse(session.expiresAt) > this.now()))) {
          throw new ApiError('UPLOAD_SESSION_TERMINAL', '原上传已过期，请核对状态后重新选择文件');
        }
        const resumable = session.state === 'PAUSED'
          ? await this.port.changeUploadState(this.workspace, this.sessionId, 'resume')
          : session;
        if (this.recoveredSession && resumable !== session) await this.requireRecoveryRead(resumable, generation);
        if (!this.isCurrent(generation)) return;
        this.requireBoundSession(resumable);
        for (const entry of resumable.entries) {
          if (eligible.has(entry.entryOrdinal) || entry.state === 'AVAILABLE') this.applyEntry(entry);
        }
        await this.transferEntries(resumable, generation, eligible);
      } else {
        await this.prepareAndTransfer(generation);
      }
    } catch (error) {
      if (this.isCurrent(generation)) {
        this.error = error;
        this.tasks = this.tasks.map((task) => !TERMINAL_STATES.has(task.state)
          ? { ...task, state: isUncertainResponse(error) && this.sessionId ? 'AWAITING_CONFIRMATION' : 'FAILED',
            errorMessage: message(error), retryable: isUncertainResponse(error) }
          : task);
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
    const generation = ++this.generation;
    this.abortController?.abort();
    this.running = false;
    this.paused = false;
    if (workspace && sessionId) {
      await this.port.changeUploadState(workspace, sessionId, 'cancel');
    }
    if (!this.isCurrent(generation)) return;
    this.tasks = this.tasks.map((task) => TERMINAL_STATES.has(task.state)
      ? task
      : { ...task, state: 'CANCELLED', errorMessage: null });
  }

  async resolveConflict(
    entryOrdinal: number,
    action: UnifiedFileConflictAction
  ): Promise<void> {
    if (!this.workspace || !this.sessionId) return;
    const generation = this.generation;
    const entry = await this.port.resolveUploadConflict(
      this.workspace,
      this.sessionId,
      entryOrdinal,
      action
    );
    if (!this.isCurrent(generation)) return;
    this.applyEntry(entry);
    if (!TERMINAL_STATES.has(entry.state) && entry.state !== 'WAITING_FOR_CONFLICT') {
      await this.pollUntilSettled(++this.generation);
    }
  }

  reset(): void {
    ++this.generation;
    this.abortController?.abort();
    this.abortController = null;
    this.tasks = [];
    this.sessionId = null;
    this.recoveredSession = false;
    this.recoveryBindings = null;
    this.preparedBindings = null;
    this.modelGrant = null;
    this.workspace = null;
    this.targetDirectoryId = null;
    this.expectedTargetRowVersion = null;
    this.prepareIdempotencyKey = null;
    this.running = false;
    this.paused = false;
    this.error = null;
  }

  /** Abandon only this tab's authority; never cancel or delete the server session. */
  detach(): void {
    this.reset();
  }

  /** Caller has copied the terminal view rows; only retain File objects that can retry. */
  releaseTerminalFiles(): void {
    if (!this.running) {
      this.tasks = this.tasks.filter((task) => !TERMINAL_STATES.has(task.state) || task.retryable === true);
    }
  }

  private async prepareAndTransfer(generation: number): Promise<void> {
    if (
      !this.workspace
      || !this.targetDirectoryId
      || !Number.isSafeInteger(this.expectedTargetRowVersion)
      || !this.prepareIdempotencyKey
    ) throw new Error('上传目标已失效，请重新选择文件');
    const targetDirectoryId = this.targetDirectoryId;
    const expectedTargetRowVersion = this.expectedTargetRowVersion!;
    const prepareIdempotencyKey = this.prepareIdempotencyKey;
    const entries: UnifiedFilePrepareUploadEntry[] = [];
    for (const task of this.tasks) {
      if (!this.isCurrent(generation)) return;
      this.patchTask(task.key, { state: 'HASHING' });
      entries.push({
        targetDirectoryId,
        expectedTargetRowVersion,
        requestedRelativePath: task.relativePath,
        originalName: task.name,
        contentType: task.file.type || null,
        declaredSizeBytes: task.file.size,
        declaredChecksum: await this.hashBlob(task.file)
      });
    }
    if (!this.isCurrent(generation)) return;
    const session = await this.port.prepareUpload(
      this.workspace!,
      { entries },
      prepareIdempotencyKey
    );
    if (!this.isCurrent(generation)) return;
    if (this.requireExactPreparedBinding) this.validatePreparedSession(session, entries);
    this.sessionId = session.sessionId;
    this.preparedBindings = new Map(session.entries.map((entry) => [entry.entryOrdinal, entryBinding(entry)]));
    this.applySession(session);
    await this.transferEntries(session, generation);
  }

  private async transferEntries(
    session: UnifiedFileUploadSession,
    generation: number,
    eligible?: ReadonlySet<number>
  ): Promise<void> {
    const entries = session.entries.filter((entry) =>
      TRANSFER_STATES.has(entry.state) && (!eligible || eligible.has(entry.entryOrdinal))
      && this.taskForEntry(entry.entryOrdinal)?.state !== 'AVAILABLE');
    let next = 0;
    let authorityFailure: unknown;
    const signal = this.abortController?.signal;
    await Promise.all(Array.from({ length: Math.min(this.concurrency, entries.length) }, async () => {
      while (this.isCurrent(generation) && !signal?.aborted) {
        const entry = entries[next++];
        if (!entry) return;
        try {
          await this.transferEntry(entry, generation);
        } catch (error) {
          if (!this.isCurrent(generation)) return;
          if (isUploadAuthorityLost(error)) {
            authorityFailure = error;
            this.abortController?.abort();
            return;
          }
          if (signal?.aborted) return;
          const task = this.taskForEntry(entry.entryOrdinal);
          if (!task) return;
          if (isUncertainResponse(error)) {
            await this.reconcileEntry(entry, task, generation);
          } else {
            this.patchTask(task.key, { state: 'FAILED', errorMessage: message(error), retryable: false });
          }
        }
      }
    }));
    if (authorityFailure) throw authorityFailure;
    if (isUploadAuthorityLost(this.error)) throw this.error;
    if (
      this.isCurrent(generation)
      && this.tasks.some((task) =>
        !TERMINAL_STATES.has(task.state)
        && task.state !== 'WAITING_FOR_CONFLICT'
        && task.state !== 'AWAITING_CONFIRMATION'
      )
    ) {
      await this.pollUntilSettled(generation);
    }
  }

  private async transferEntry(
    entry: UnifiedFileUploadEntry,
    generation: number
  ): Promise<void> {
    if (!this.workspace || !this.sessionId || !this.isCurrent(generation)) return;
    const sessionId = this.sessionId;
    const signal = this.abortController?.signal;
    const task = this.taskForEntry(entry.entryOrdinal);
    if (!task) throw new Error('上传会话与本地文件不一致');
    const received = new Set(entry.receivedPartNumbers);
    const partSize = (partNumber: number) => {
      const start = (partNumber - 1) * entry.chunkSizeBytes;
      return Math.max(0, Math.min(entry.chunkSizeBytes, task.file.size - start));
    };
    let uploadedBytes = [...received].reduce((sum, partNumber) => sum + partSize(partNumber), 0);
    let maxSentBytes = uploadedBytes;
    const inFlightSent = new Map<number, number>();
    const updateTransferProgress = () => {
      const currentSent = uploadedBytes + [...inFlightSent.values()].reduce((sum, bytes) => sum + bytes, 0);
      maxSentBytes = Math.max(maxSentBytes, Math.min(task.file.size, currentSent));
      this.patchTask(task.key, {
        progress: percent(maxSentBytes, task.file.size),
        sentBytes: maxSentBytes,
        confirmedBytes: Math.min(task.file.size, uploadedBytes)
      });
    };
    this.patchTask(task.key, {
      state: 'UPLOADING',
      progress: percent(uploadedBytes, task.file.size),
      sentBytes: uploadedBytes,
      confirmedBytes: uploadedBytes
    });
    const missingParts: number[] = [];
    for (let partNumber = 1; partNumber <= entry.partCount; partNumber += 1) {
      if (!received.has(partNumber)) missingParts.push(partNumber);
    }
    const effectivePartConcurrency = this.partConcurrency !== undefined
      ? Math.min(this.partConcurrency, missingParts.length)
      : (entry.chunkSizeBytes >= 1024 * 1024 ? Math.min(3, missingParts.length) : 1);
    const requireOfficeRoute = Boolean(
      this.modelGrant
      && this.modelGrant.projectId === this.workspace?.projectId
      && modelExtension(task.file) === 'IFC'
    );
    if (effectivePartConcurrency > 1) {
      const entryAbort = new AbortController();
      const onParentAbort = () => entryAbort.abort(signal?.reason);
      signal?.addEventListener('abort', onParentAbort, { once: true });
      let nextPart = 0;
      let firstError: unknown;
      let failed = false;
      try {
        await Promise.all(Array.from({ length: effectivePartConcurrency }, async () => {
          while (!failed && this.isCurrent(generation) && !entryAbort.signal.aborted) {
            const partNumber = missingParts[nextPart++];
            if (partNumber === undefined) return;
            const start = (partNumber - 1) * entry.chunkSizeBytes;
            const body = task.file.slice(start, Math.min(task.file.size, start + entry.chunkSizeBytes));
            let checksum: string;
            try {
              checksum = await this.hashBlob(body);
            } catch (error) {
              if (!failed) { failed = true; firstError = error; entryAbort.abort(error); }
              return;
            }
            if (failed || !this.isCurrent(generation) || entryAbort.signal.aborted) return;
            let receivingProgress = true;
            inFlightSent.set(partNumber, 0);
            try {
              await this.port.uploadPart(
                this.workspace!, sessionId, entry.entryOrdinal, partNumber, body, checksum, task.file.type || null,
                entryAbort.signal,
                (bytesSentForAttempt) => {
                  if (!receivingProgress || failed || !this.isCurrent(generation) || entryAbort.signal.aborted
                    || !Number.isFinite(bytesSentForAttempt)) return;
                  inFlightSent.set(partNumber, Math.max(0, Math.min(body.size, bytesSentForAttempt)));
                  updateTransferProgress();
                },
                ...(requireOfficeRoute ? [{ requireOfficeRoute: true }] : [])
              );
              inFlightSent.delete(partNumber);
              if (!failed && this.isCurrent(generation) && !entryAbort.signal.aborted) {
                uploadedBytes += body.size;
                updateTransferProgress();
              }
            } catch (error) {
              inFlightSent.delete(partNumber);
              if (!failed && !signal?.aborted) {
                failed = true;
                firstError = error;
                entryAbort.abort(error);
              }
              return;
            } finally {
              receivingProgress = false;
            }
          }
        }));
      } finally {
        signal?.removeEventListener('abort', onParentAbort);
      }
      if (failed) throw firstError;
    } else {
      for (const partNumber of missingParts) {
        if (!this.isCurrent(generation) || signal?.aborted) return;
        const start = (partNumber - 1) * entry.chunkSizeBytes;
        const body = task.file.slice(start, Math.min(task.file.size, start + entry.chunkSizeBytes));
        const checksum = await this.hashBlob(body);
        if (!this.isCurrent(generation) || signal?.aborted) return;
        const acknowledgedBeforePart = uploadedBytes;
        let receivingProgress = true;
        try {
          await this.port.uploadPart(
            this.workspace!, sessionId, entry.entryOrdinal, partNumber, body, checksum, task.file.type || null, signal,
            (bytesSentForAttempt) => {
              if (!receivingProgress || !this.isCurrent(generation) || signal?.aborted || !Number.isFinite(bytesSentForAttempt)) return;
              const sentBytes = acknowledgedBeforePart + Math.max(0, Math.min(body.size, bytesSentForAttempt));
              this.patchTask(task.key, { sentBytes, progress: percent(sentBytes, task.file.size) });
            },
            ...(requireOfficeRoute ? [{ requireOfficeRoute: true }] : [])
          );
        } finally {
          receivingProgress = false;
        }
        if (!this.isCurrent(generation) || signal?.aborted) return;
        uploadedBytes += body.size;
        this.patchTask(task.key, { progress: percent(uploadedBytes, task.file.size), sentBytes: uploadedBytes, confirmedBytes: uploadedBytes });
      }
    }
    if (!this.isCurrent(generation) || signal?.aborted) return;
    this.patchTask(task.key, { state: 'COMMITTING' });
    const finalized = await this.port.finalizeUpload(
      this.workspace!,
      sessionId,
      entry.entryOrdinal
    );
    if (!this.isCurrent(generation) || signal?.aborted) return;
    if (this.requireExactPreparedBinding && !matchesBinding(finalized, entryBinding(entry))) {
      throw new ApiError('COLLAB_RESPONSE_INVALID', '上传结束回执与原文件不匹配，正在核对原上传');
    }
    this.applyEntry(finalized);
  }

  private validatePreparedSession(session: UnifiedFileUploadSession, drafts: UnifiedFilePrepareUploadEntry[]): void {
    if (!session.sessionId || session.projectId !== String(this.workspace?.projectId)
      || session.entries.length !== drafts.length
      || new Set(session.entries.map((entry) => entry.entryOrdinal)).size !== drafts.length) throw uploadBindingChanged();
    for (const entry of session.entries) {
      const draft = drafts[entry.entryOrdinal - 1];
      if (!draft || !Number.isSafeInteger(entry.entryOrdinal) || entry.entryOrdinal < 1
        || entry.targetDirectoryId !== draft.targetDirectoryId
        || entry.requestedRelativePath !== draft.requestedRelativePath || !sameUploadName(entry.originalName, draft.originalName)
        || entry.sizeBytes !== draft.declaredSizeBytes || !Number.isSafeInteger(entry.chunkSizeBytes) || entry.chunkSizeBytes < 1
        || entry.partCount !== Math.ceil(entry.sizeBytes / entry.chunkSizeBytes)
        || (entry.declaredChecksum != null && entry.declaredChecksum !== draft.declaredChecksum)) throw uploadBindingChanged();
    }
  }

  private async reconcileEntry(
    original: UnifiedFileUploadEntry,
    task: FileUploadTask,
    generation: number
  ): Promise<void> {
    this.patchTask(task.key, { state: 'AWAITING_CONFIRMATION', errorMessage: '未收到上传回执，正在核对原上传', retryable: true });
    try {
      const session = await this.readBoundSession();
      if (!this.isCurrent(generation) || this.abortController?.signal.aborted) return;
      const entry = session.entries.find((item) => item.entryOrdinal === original.entryOrdinal);
      if (!entry) throw uploadBindingChanged();
      if (TRANSFER_STATES.has(entry.state)) {
        this.patchTask(task.key, {
          state: 'FAILED', errorMessage: '服务端尚未完成此文件，可核对原会话后重试', retryable: true
        });
      } else {
        this.applyEntry(entry);
      }
    } catch (error) {
      if (!this.isCurrent(generation)) return;
      if (isUploadAuthorityLost(error)) {
        // Do not reject a concurrent runner early; its caller drains siblings.
        this.error = error;
        this.abortController?.abort();
      } else if (!isUncertainResponse(error)) {
        this.patchTask(task.key, { state: 'FAILED', errorMessage: message(error), retryable: false });
      }
    }
  }

  private async readBoundSession(): Promise<UnifiedFileUploadSession> {
    const workspace = this.workspace;
    const sessionId = this.sessionId;
    if (!workspace || !sessionId) throw uploadBindingChanged();
    const session = await this.port.readUpload(workspace, sessionId);
    this.requireBoundSession(session);
    return session;
  }

  private requireBoundSession(session: UnifiedFileUploadSession): void {
    const bindings = this.recoveryBindings ?? this.preparedBindings;
    if (!this.workspace || !this.sessionId || !bindings || session.sessionId !== this.sessionId
      || session.projectId !== String(this.workspace.projectId)
      || session.entries.length !== bindings.size
      || new Set(session.entries.map((entry) => entry.entryOrdinal)).size !== bindings.size) throw uploadBindingChanged();
    for (const entry of session.entries) {
      const expected = bindings.get(entry.entryOrdinal);
      if (!expected || !matchesBinding(entry, expected)) throw uploadBindingChanged();
    }
  }

  private async pollUntilSettled(generation: number): Promise<void> {
    if (!this.workspace || !this.sessionId) return;
    for (let attempt = 0; attempt < 120 && this.isCurrent(generation); attempt += 1) {
      let session: UnifiedFileUploadSession;
      try {
        session = await this.readBoundSession();
      } catch (error) {
        if (!this.isCurrent(generation)) return;
        if (!isUncertainResponse(error)) throw error;
        this.markObservationPending();
        return;
      }
      if (!this.isCurrent(generation)) return;
      for (const entry of session.entries) {
        const state = this.taskForEntry(entry.entryOrdinal)?.state;
        if (state !== 'FAILED' && !(state === 'AWAITING_CONFIRMATION' && TRANSFER_STATES.has(entry.state))) {
          this.applyEntry(entry);
        }
      }
      if (this.tasks.every((task) =>
        TERMINAL_STATES.has(task.state) || task.state === 'WAITING_FOR_CONFLICT' || task.state === 'AWAITING_CONFIRMATION'
      )) return;
      await this.wait(attempt < 10 ? 400 : 1000);
    }
    if (this.isCurrent(generation)) this.markObservationPending();
  }

  private markObservationPending(): void {
    this.tasks = this.tasks.map((task) => !TERMINAL_STATES.has(task.state) && task.state !== 'WAITING_FOR_CONFLICT'
      ? { ...task, state: 'AWAITING_CONFIRMATION', errorMessage: '暂未核实服务端处理结果，可检查原上传状态', retryable: true }
      : task);
  }

  private applySession(session: UnifiedFileUploadSession, forcedState?: FileUploadTaskState): void {
    session.entries.forEach((entry) => this.applyEntry(entry, forcedState));
  }

  private async requireRecoveryRead(session: UnifiedFileUploadSession, generation: number): Promise<void> {
    if (!this.isCurrent(generation)) return;
    const bindings = this.recoveryBindings;
    if (!bindings || !this.workspace || session.sessionId !== this.sessionId
      || session.projectId !== String(this.workspace.projectId)
      || !session.expiresAt || Date.parse(session.expiresAt) <= this.now()
      || !Number.isFinite(Date.parse(session.expiresAt))
      || !Array.isArray(session.entries) || session.entries.length !== bindings.size
      || new Set(session.entries.map((entry) => entry.entryOrdinal)).size !== bindings.size
      || (!['PREPARED', 'UPLOADING', 'PAUSED', 'AVAILABLE'].includes(session.state))) {
      throw new Error('原上传会话或来源绑定已变化，未继续上传');
    }
    for (const entry of session.entries) {
      const expected = bindings.get(entry.entryOrdinal);
      const declared = (entry as UnifiedFileUploadEntry & { declaredChecksum?: unknown }).declaredChecksum;
      if (!expected || Object.entries(expected).some(([key, value]) =>
        (key === 'declaredChecksum' ? declared : entry[key as keyof UnifiedFileUploadEntry]) !== value
      ) || (!TRANSFER_STATES.has(entry.state) && !OBSERVATION_STATES.has(entry.state)
        && entry.state !== 'AVAILABLE' && entry.state !== 'SKIPPED' && entry.state !== 'WAITING_FOR_CONFLICT')) {
        throw new Error('原上传条目或文件指纹已变化，未继续上传');
      }
    }
    const entries = session.entries.filter((entry) => TRANSFER_STATES.has(entry.state));
    if (entries.length === 0) return;
    const ordinals = new Set(entries.map((entry) => entry.entryOrdinal));
    const verified = await verifyUploadRecovery({
      session: { ...session, entries },
      projectId: this.workspace.projectId,
      sessionId: this.sessionId!,
      selections: this.tasks.filter((task) => task.entryOrdinal !== null && ordinals.has(task.entryOrdinal))
        .map((task) => ({ entryOrdinal: task.entryOrdinal!, file: task.file })),
      hashBlob: this.hashBlob,
      isCurrent: () => this.isCurrent(generation),
      now: this.now
    });
    if (!verified.ok) throw new Error(verified.error.message);
  }

  private applyEntry(entry: UnifiedFileUploadEntry, forcedState?: FileUploadTaskState): void {
    const byOrdinal = this.taskForEntry(entry.entryOrdinal);
    const task = byOrdinal ?? this.tasks.find((candidate) =>
      candidate.entryOrdinal === null
      && candidate.name === entry.originalName
      && candidate.relativePath === entry.requestedRelativePath
    );
    if (!task) return;
    if (task.state === 'AVAILABLE' && entry.state !== 'AVAILABLE') return;
    this.patchTask(task.key, {
      entryOrdinal: entry.entryOrdinal,
      state: forcedState ?? normalizeState(entry.state),
      progress: entry.state === 'AVAILABLE' ? 100 : task.progress,
      ...(entry.state === 'AVAILABLE' ? { sentBytes: task.file.size, confirmedBytes: task.file.size } : {}),
      errorMessage: entry.state === 'FAILED' ? '文件安全检查未通过' : null,
      retryable: false
    });
  }

  private taskForEntry(entryOrdinal: number): FileUploadTask | undefined {
    return this.tasks.find((task) => task.entryOrdinal === entryOrdinal)
      ?? (this.recoveredSession || this.tasks[entryOrdinal - 1]?.entryOrdinal !== null
        ? undefined : this.tasks[entryOrdinal - 1]);
  }

  private patchTask(key: string, patch: Partial<FileUploadTask>): void {
    this.tasks = this.tasks.map((task) => task.key === key ? { ...task, ...patch } : task);
  }

  private isCurrent(generation: number): boolean {
    return generation === this.generation && this.isScopeCurrent();
  }

  private isCancelled(): boolean {
    return this.tasks.some((task) => task.state === 'CANCELLED');
  }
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
  if (normalized === 'RETRYING') return 'UPLOADING';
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
  return total <= 0 ? 100 : Math.min(100, Math.floor((uploaded / total) * 100));
}

function message(error: unknown): string {
  return error instanceof Error ? error.message : '上传失败，请重试';
}

function entryBinding(entry: UnifiedFileUploadEntry): RecoveryBinding {
  return {
    entryOrdinal: entry.entryOrdinal, requestedRelativePath: entry.requestedRelativePath,
    originalName: entry.originalName, sizeBytes: entry.sizeBytes, chunkSizeBytes: entry.chunkSizeBytes,
    partCount: entry.partCount, targetDirectoryId: entry.targetDirectoryId,
    ...(typeof entry.declaredChecksum === 'string' ? { declaredChecksum: entry.declaredChecksum } : {})
  };
}

function matchesBinding(entry: UnifiedFileUploadEntry, expected: RecoveryBinding): boolean {
  return Object.entries(expected).every(([field, value]) => field === 'originalName'
    ? sameUploadName(entry.originalName, expected.originalName)
    : entry[field as keyof UnifiedFileUploadEntry] === value);
}

function sameUploadName(left: string, right: string): boolean {
  // Prepare echoes the draft while the Java ledger uses String.trim() on names.
  // Mirror only that known representation; the UI still shows File.name verbatim.
  const trim = (name: string) => name.replace(/^[\x00-\x20]+|[\x00-\x20]+$/g, '');
  return typeof left === 'string' && typeof right === 'string' && trim(left) === trim(right);
}

function uploadBindingChanged(): ApiError {
  return new ApiError('UPLOAD_BINDING_CHANGED', '原上传会话或文件绑定不匹配，未继续上传');
}

function isUncertainResponse(error: unknown): boolean {
  return error instanceof TypeError || (error instanceof ApiError && (
    error.status === 408 || error.status === 429 || error.status >= 500 || error.code === 'COLLAB_RESPONSE_INVALID'
  ));
}

export function isUploadAuthorityLost(error: unknown): boolean {
  return isWorkspaceSessionInvalid(error) || (error instanceof ApiError && (error.status === 401 || error.status === 403));
}

function isModelSourceFile(file: File): boolean {
  return ['RVT', 'IFC', 'NWD', 'NWC', 'OBJ', 'GLB', 'GLTF', 'FBX', 'STL'].includes(modelExtension(file));
}

function modelExtension(file: File): string {
  return file.name.trim().split('.').pop()?.toUpperCase() ?? '';
}

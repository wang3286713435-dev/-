import { shallowReactive } from 'vue';
import { z } from 'zod';

import type { UnifiedFileCommandPort, UnifiedFileConflictAction } from '@/api/unified-file-command-port';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { FileBrowserFile, FileBrowserPage } from '@/types/file-manager';
import { isReadableFileVersion } from '../file-version-status';
import {
  UnifiedFileUploadController, isUploadAuthorityLost,
  type FileUploadTaskState, type TemporaryModelUploadGrant
} from './file-upload-controller';
import { UnifiedFileVersionUploadController } from './file-version-upload-controller';

const MAX_PENDING_BATCHES = 8;
const MAX_FILES_PER_BATCH = 5_000;
const MAX_FILES_PER_DROP = 100;
const MAX_RECENT_BATCHES = 12;
const END_STATES = new Set<FileUploadTaskState>(['AVAILABLE', 'FAILED', 'SKIPPED', 'CANCELLED']);

export type ProjectUploadDraft = {
  workspace: ActiveCollaborationWorkspace;
  targetDirectoryId: string;
  browserDirectoryId?: string | null;
  targetDirectoryName: string;
  expectedTargetRowVersion: number;
  files: readonly File[];
  modelGrant?: TemporaryModelUploadGrant | null;
  automaticDrop?: boolean;
  canAppendVersions?: boolean;
  clearExistingRecovery?: boolean;
};

const UploadDraftSchema = z.object({
  targetDirectoryId: z.string().trim().min(1),
  browserDirectoryId: z.string().trim().min(1).nullable().optional(),
  targetDirectoryName: z.string().trim().min(1),
  expectedTargetRowVersion: z.number().int().safe().nonnegative(),
  files: z.array(z.custom<File>((value) => typeof File !== 'undefined' && value instanceof File))
    .min(1).max(MAX_FILES_PER_BATCH)
});

export class DuplicateFileConflictError extends Error {
  constructor(
    message: string,
    readonly conflictFileId: string,
    readonly conflictFileName: string
  ) {
    super(message);
    this.name = 'DuplicateFileConflictError';
  }
}

export type ProjectUploadItem = {
  id: string;
  batchId: string;
  name: string;
  sizeBytes: number;
  relativePath: string;
  state: FileUploadTaskState | 'TARGET_REQUIRES_CONFIRMATION' | 'VERIFY_PENDING';
  progress: number;
  errorMessage: string | null;
  fileId: null;
  entryOrdinal: number | null;
  canRetry: boolean;
  skipOnly?: boolean;
  targetDirectoryId: string;
  conflictFileId?: string | null;
  conflictFileName?: string | null;
};

export type ProjectUploadNotice = {
  id: string;
  unread: boolean;
  targetDirectoryId: string;
  targetDirectoryName: string;
  available: number;
  failed: number;
  skipped: number;
  cancelled: number;
  verificationPending?: number;
  outcomePending?: number;
};

type DropVersionTarget = Readonly<{ fileId: string; revisionId: string; rowVersion: number }>;

type UploadQueueOptions = {
  port: UnifiedFileCommandPort;
  validateTarget: (draft: Readonly<ProjectUploadDraft>) => Promise<ActiveCollaborationWorkspace | null>;
  isCurrent?: () => boolean;
  onSessionInvalid?: (error: unknown) => void;
  onBatchReleased?: (result: ProjectUploadNotice & { sessionId: string | null }) => void;
  onDropSessionReleased?: (sessionId: string, state: ProjectUploadItem['state']) => Promise<void> | void;
  findDropVersion?: (workspace: ActiveCollaborationWorkspace, draft: Readonly<ProjectUploadDraft>, file: File) => Promise<DropVersionTarget | null>;
  findDirectoryDuplicate?: (workspace: ActiveCollaborationWorkspace, draft: Readonly<ProjectUploadDraft>, file: File) => Promise<{ fileId: string; name: string } | null>;
  readDropVersionDetail?: (workspace: ActiveCollaborationWorkspace, fileId: string) => Promise<FileBrowserFile>;
  canAppendDropVersions?: (workspace: ActiveCollaborationWorkspace) => boolean;
};
type EnqueueResult = { ok: true; batchId: string } | { ok: false; message: string };

type Batch = {
  id: string;
  draft: ProjectUploadDraft;
  phase: 'QUEUED' | 'CHECKING' | 'TARGET_REQUIRES_CONFIRMATION' | 'ACTIVE';
  controller: UnifiedFileUploadController | null;
  errorMessage: string | null;
  retainedRows: ProjectUploadItem[];
  dropIndex: number;
  dropVersion: UnifiedFileVersionUploadController | null;
};

export function selectDropVersionTarget(page: FileBrowserPage, draft: Readonly<ProjectUploadDraft>, file: File, canAppend: boolean): DropVersionTarget | null {
  const directory = page.currentDirectoryAccess;
  const browserDirectoryId = draft.browserDirectoryId === undefined ? draft.targetDirectoryId : draft.browserDirectoryId;
  if (page.projectId !== String(draft.workspace.projectId) || page.location.directoryId !== browserDirectoryId
    || directory.projectId !== page.projectId || directory.resourceType !== 'DIRECTORY' || directory.lifecycleState !== 'ACTIVE'
    || directory.identity.directoryId !== draft.targetDirectoryId || directory.rowVersion !== draft.expectedTargetRowVersion
    || !directory.allowedActions.includes('UPLOAD')) throw new Error('原目录已变化，请在原目录再次核对。');
  const matches = page.files.filter(item => item.name === file.name);
  if (matches.length > 1 || page.directories.some(item => item.name === file.name)) {
    throw new Error('检测到同名文件或目录，请核对。原文件未更改。');
  }
  const candidate = matches[0];
  if (!candidate) return null;
  if (/\.(?:ifc|obj|rvt|nwd|nwc)$/i.test(file.name.trim()) || candidate.fileKind === 'MODEL') {
    const fileId = candidate.access.identity.fileId;
    const message = '已有同名模型。请在当前目录点击「高亮重名文件」，再通过「更多」中的「更新文件版本」迭代该模型；原文件未更改。';
    if (fileId) throw new DuplicateFileConflictError(message, fileId, candidate.name);
    throw new Error(message);
  }
  const { access } = candidate;
  const { fileId, revisionId, directoryId } = access.identity;
  const rowVersion = access.rowVersion;
  if (page.total > page.files.length + page.directories.length || !canAppend || access.projectId !== page.projectId
    || access.resourceType !== 'FILE' || access.lifecycleState !== 'ACTIVE' || directoryId !== browserDirectoryId
    || !access.allowedActions.includes('VIEW') || !fileId || !revisionId || typeof rowVersion !== 'number'
    || !Number.isSafeInteger(rowVersion) || rowVersion < 0) {
    const message = '同名文件的归属、当前版本或追加权限未确认，原文件未更改。';
    if (fileId) throw new DuplicateFileConflictError(message, fileId, candidate.name);
    throw new Error(message);
  }
  return { fileId, revisionId, rowVersion };
}

/** One live batch per authorized project; browser File objects never leave this memory scope. */
export class ProjectUploadQueue {
  private noticeLog: readonly ProjectUploadNotice[] = [];
  private heldProjectId: number | null = null;
  private pending: Batch[] = [];
  private active: Batch | null = null;
  private history: ProjectUploadItem[][] = [];
  private retryableFiles = new Map<string, { draft: ProjectUploadDraft; file: File }>();
  private pumping: Promise<void> | null = null;
  private disposed = false;
  private nextId = 0;

  constructor(private readonly options: UploadQueueOptions) {}

  get notices(): readonly ProjectUploadNotice[] {
    return this.isCurrent() ? this.noticeLog : [];
  }

  get items(): readonly ProjectUploadItem[] {
    if (!this.isCurrent()) return [];
    return [...this.history.flat(), ...(this.active ? this.batchItems(this.active) : []),
      ...this.pending.flatMap((batch) => this.batchItems(batch))];
  }

  get hasActiveWork(): boolean {
    return this.isCurrent() && !!(this.active || this.pending.length);
  }

  get isExecuting(): boolean {
    return this.isCurrent() && !!(this.pumping || this.active?.controller);
  }

  get activeSessionId(): string | null {
    return this.isCurrent() ? this.active?.controller?.sessionId ?? null : null;
  }

  get activeDirectoryId(): string | null {
    return this.isCurrent() ? this.active?.draft.targetDirectoryId ?? null : null;
  }

  get activeBatchId(): string | null {
    return this.isCurrent() ? this.active?.id ?? null : null;
  }

  enqueue(draft: ProjectUploadDraft): EnqueueResult {
    if (!this.isCurrent() || (this.heldProjectId !== null && draft.workspace.projectId !== this.heldProjectId)) {
      return { ok: false, message: '项目会话已失效，请重新进入后上传' };
    }
    if (this.pending.length >= MAX_PENDING_BATCHES) {
      return { ok: false, message: '上传队列已满，请等待在途批次结束' };
    }
    const parsed = UploadDraftSchema.safeParse(draft);
    if (!parsed.success) return { ok: false, message: '无可上传的文件或目标目录未确认' };
    if (new Set(parsed.data.files).size !== parsed.data.files.length) {
      return { ok: false, message: '上传清单包含重复选择的文件，请检查后再确认' };
    }
    if (draft.automaticDrop && (parsed.data.files.length > MAX_FILES_PER_DROP || parsed.data.files.some(file => file.webkitRelativePath))) {
      return { ok: false, message: `每次最多拖入 ${MAX_FILES_PER_DROP} 个文件。上传文件夹请使用「上传文件」按钮。` };
    }
    const id = `upload-batch-${++this.nextId}`;
    const batch: Batch = shallowReactive({
      id,
      draft: { ...draft, ...parsed.data, modelGrant: draft.modelGrant ? {
        ...draft.modelGrant, modelUploadFormats: [...draft.modelGrant.modelUploadFormats]
      } : null },
      phase: 'QUEUED',
      controller: null,
      errorMessage: null,
      retainedRows: [],
      dropIndex: 0,
      dropVersion: null
    });
    this.heldProjectId = draft.workspace.projectId;
    this.pending = [...this.pending, batch];
    this.kick();
    return { ok: true, batchId: id };
  }

  markNoticesRead(): void {
    if (this.isCurrent()) {
      this.noticeLog = this.noticeLog.map((notice) => notice.unread ? { ...notice, unread: false } : notice);
    }
  }

  replaceRevalidatedWorkspace(workspace: ActiveCollaborationWorkspace): void {
    if (this.isCurrent() && workspace.projectId === this.heldProjectId) {
      this.active?.controller?.replaceRevalidatedWorkspace(workspace);
    }
  }

  dispose(): void {
    this.disposed = true;
    this.active?.controller?.detach();
    this.active?.dropVersion?.reset();
    this.active = null;
    this.pending = [];
    this.history = [];
    this.retryableFiles.clear();
    this.noticeLog = [];
  }

  /** A draft can be removed locally without ever asking the server to cancel anything. */
  discard(batchId: string): boolean {
    if (!this.isCurrent()) return false;
    if (this.pending.some((batch) => batch.id === batchId)) {
      this.pending = this.pending.filter((batch) => batch.id !== batchId);
      return true;
    }
    if (!this.pumping && this.active?.id === batchId && this.active.phase === 'TARGET_REQUIRES_CONFIRMATION') {
      this.active = null;
      this.kick();
      return true;
    }
    return false;
  }

  async cancel(batchId: string): Promise<boolean> {
    if (!this.isCurrent()) return false;
    if (this.pending.some((batch) => batch.id === batchId)) {
      this.pending = this.pending.filter((batch) => batch.id !== batchId);
      return true;
    }
    const batch = this.active;
    if (!batch || batch.id !== batchId) return false;
    if (batch.phase === 'TARGET_REQUIRES_CONFIRMATION' && !this.pumping) {
      this.active = null;
      this.kick();
      return true;
    }
    if (batch.controller) {
      await batch.controller.cancel();
      return true;
    }
    if (batch.dropVersion) {
      batch.dropVersion.reset();
      return true;
    }
    return false;
  }

  /** Reconfirm the same destination from a current directory read; never retarget a draft. */
  reconfirm(batchId: string, workspace: ActiveCollaborationWorkspace, directoryId: string, rowVersion: number): boolean {
    const batch = this.active;
    if (!this.isCurrent() || this.pumping || !batch || batch.id !== batchId
      || batch.phase !== 'TARGET_REQUIRES_CONFIRMATION' || batch.draft.targetDirectoryId !== directoryId
      || batch.draft.workspace.projectId !== workspace.projectId || batch.draft.workspace.roleCode !== workspace.roleCode
      || !Number.isSafeInteger(rowVersion) || rowVersion < 0) return false;
    batch.draft = {
      ...batch.draft,
      workspace,
      expectedTargetRowVersion: rowVersion,
      clearExistingRecovery: true
    };
    batch.phase = 'CHECKING';
    batch.errorMessage = null;
    this.run(() => this.begin(batch));
    return true;
  }

  retryItem(itemId: string): boolean {
    if (!this.isCurrent()) return false;
    const saved = this.retryableFiles.get(itemId);
    if (!saved) return false;
    this.retryableFiles.delete(itemId);
    this.history = this.history
      .map((group) => group.filter((row) => row.id !== itemId))
      .filter((group) => group.length > 0);
    if (this.active) {
      this.active.retainedRows = this.active.retainedRows.filter((row) => row.id !== itemId);
    }
    const outcome = this.enqueue({
      ...saved.draft,
      files: [saved.file]
    });
    return outcome.ok;
  }

  dismiss(itemId: string): boolean {
    if (!this.isCurrent()) return false;
    let removed = false;
    if (this.retryableFiles.delete(itemId)) removed = true;
    const nextHistory = this.history
      .map((group) => {
        const filtered = group.filter((row) => row.id !== itemId);
        if (filtered.length !== group.length) removed = true;
        return filtered;
      })
      .filter((group) => group.length > 0);
    this.history = nextHistory;
    if (this.active) {
      const nextRetained = this.active.retainedRows.filter((row) => row.id !== itemId);
      if (nextRetained.length !== this.active.retainedRows.length) {
        this.active.retainedRows = nextRetained;
        removed = true;
      }
    }
    return removed;
  }

  async retry(batchId: string): Promise<void> {
    const batch = this.active;
    if (this.isCurrent() && batch && batch.id === batchId && !this.pumping
      && batch.controller && this.batchItems(batch).some((item) => item.canRetry)) {
      await this.runAction(batch, (controller) => controller.retry());
      return;
    }
    if (!this.isCurrent()) return;
    const itemIds = [...this.retryableFiles.entries()]
      .filter(([, entry]) => this.history.some((group) => group.some((row) => row.id === entry.file.name || (row.batchId === batchId && row.state === 'FAILED'))))
      .map(([id]) => id);
    const matching = [...this.retryableFiles.keys()].filter((id) => id.startsWith(`${batchId}:`));
    const targets = matching.length > 0 ? matching : itemIds;
    for (const id of targets) this.retryItem(id);
  }

  async resolveConflict(batchId: string, ordinal: number, action: UnifiedFileConflictAction): Promise<void> {
    const batch = this.active;
    if (!this.isCurrent() || !batch || batch.id !== batchId || this.pumping
      || (batch.draft.automaticDrop && action !== 'SKIP')
      || !batch.controller?.tasks.some((task) => task.entryOrdinal === ordinal && task.state === 'WAITING_FOR_CONFLICT')) return;
    await this.runAction(batch, (controller) => controller.resolveConflict(ordinal, action));
  }

  async whenIdle(): Promise<void> {
    while (this.pumping) await this.pumping;
  }

  private isCurrent(): boolean {
    return !this.disposed && (this.options.isCurrent?.() ?? true);
  }

  private kick(): void {
    if (!this.isCurrent() || this.pumping || this.active || !this.pending.length) return;
    const [batch, ...rest] = this.pending;
    if (!batch) return;
    this.active = batch;
    this.pending = rest;
    batch.phase = 'CHECKING';
    this.run(() => this.begin(batch));
  }

  private run(operation: () => Promise<void>): Promise<void> {
    const task = Promise.resolve().then(operation).finally(() => {
      if (this.pumping === task) this.pumping = null;
      this.kick();
    });
    this.pumping = task;
    return task;
  }

  private async begin(batch: Batch): Promise<void> {
    if (!this.isCurrent() || this.active !== batch) return;
    try {
      const workspace = await this.options.validateTarget(batch.draft);
      if (!this.isCurrent() || this.active !== batch) return;
      if (!workspace || workspace.projectId !== batch.draft.workspace.projectId
        || workspace.roleCode !== batch.draft.workspace.roleCode
        || !(Date.parse(workspace.expiresAt) > Date.now())) {
        batch.phase = 'TARGET_REQUIRES_CONFIRMATION';
        batch.errorMessage = '目标目录或权限已变化，请返回原目录核对后重新确认';
        return;
      }
      batch.phase = 'ACTIVE';
      if (batch.draft.automaticDrop) {
        await this.transferDropped(batch, workspace);
        return;
      }
      let filesToUpload = [...batch.draft.files];
      if (this.options.findDirectoryDuplicate) {
        const uploadable: File[] = [];
        for (let index = 0; index < filesToUpload.length; index += 1) {
          const file = filesToUpload[index]!;
          const isTopLevelInCurrentDir = !file.webkitRelativePath || !file.webkitRelativePath.includes('/');
          const duplicate = isTopLevelInCurrentDir
            ? await this.options.findDirectoryDuplicate(workspace, batch.draft, file)
            : null;
          if (!this.isCurrent() || this.active !== batch) return;
          if (duplicate) {
            const itemId = `${batch.id}:dup:${index}`;
            this.retryableFiles.set(itemId, { draft: { ...batch.draft, workspace }, file });
            batch.retainedRows = [...batch.retainedRows, {
              id: itemId,
              batchId: batch.id,
              name: file.name,
              sizeBytes: file.size,
              relativePath: file.webkitRelativePath || '',
              state: 'FAILED',
              progress: 0,
              errorMessage: `当前目录已存在同名文件「${duplicate.name}」，请点击「高亮重名文件」后，在「更多」中选择「更新文件版本」。`,
              fileId: null,
              entryOrdinal: null,
              canRetry: true,
              targetDirectoryId: batch.draft.targetDirectoryId,
              conflictFileId: duplicate.fileId,
              conflictFileName: duplicate.name
            }];
          } else {
            uploadable.push(file);
          }
        }
        filesToUpload = uploadable;
      }
      if (!filesToUpload.length) {
        this.settle(batch);
        return;
      }
      const controller = shallowReactive(new UnifiedFileUploadController(this.options.port, {
        concurrency: 2,
        requireExactPreparedBinding: true,
        isScopeCurrent: () => this.isCurrent() && this.active === batch
      }));
      batch.controller = controller;
      await controller.start(workspace, batch.draft.targetDirectoryId, batch.draft.expectedTargetRowVersion,
        filesToUpload, batch.draft.modelGrant);
      if (this.isCurrent() && this.active === batch) this.settle(batch);
    } catch (error) {
      if (!this.isCurrent() || this.active !== batch || this.handleAuthorityError(error)) return;
      batch.errorMessage = error instanceof Error ? error.message : '上传暂时无法继续';
      if (!batch.controller) batch.phase = 'TARGET_REQUIRES_CONFIRMATION';
      else this.settle(batch);
    }
  }

  private runAction(batch: Batch, invoke: (controller: UnifiedFileUploadController) => Promise<void>): Promise<void> {
    return this.run(async () => {
      if (!this.isCurrent() || this.active !== batch || !batch.controller) return;
      batch.errorMessage = null;
      try {
        await invoke(batch.controller);
      } catch (error) {
        if (!this.isCurrent() || this.active !== batch || this.handleAuthorityError(error)) return;
        batch.errorMessage = error instanceof Error ? error.message : '上传暂时无法继续';
      }
      if (this.isCurrent() && this.active === batch) {
        if (!batch.draft.automaticDrop) this.settle(batch);
        else if (await this.consumeDropSession(batch)) await this.transferDropped(batch, batch.draft.workspace);
      }
    });
  }

  private async transferDropped(batch: Batch, workspace: ActiveCollaborationWorkspace): Promise<void> {
    while (this.isCurrent() && this.active === batch && batch.dropIndex < batch.draft.files.length) {
      const file = batch.draft.files[batch.dropIndex]!;
      try {
        if (!(Date.parse(workspace.expiresAt) > Date.now())) throw new Error('项目访问已过期，文件未继续发送。');
        const version = await this.options.findDropVersion?.(workspace, batch.draft, file);
        if (!this.isCurrent() || this.active !== batch) return;
        if (version) {
          await this.appendDroppedVersion(batch, workspace, file, version);
          if (!this.isCurrent() || this.active !== batch) return;
          batch.dropIndex++;
          continue;
        }
        const controller = shallowReactive(new UnifiedFileUploadController(this.options.port, {
          concurrency: 1, requireExactPreparedBinding: true, isScopeCurrent: () => this.isCurrent() && this.active === batch
        }));
        batch.controller = controller;
        await controller.start(workspace, batch.draft.targetDirectoryId, batch.draft.expectedTargetRowVersion, [file], batch.draft.modelGrant);
        if (!this.isCurrent() || this.active !== batch || !(await this.consumeDropSession(batch))) return;
      } catch (error) {
        if (!this.isCurrent() || this.active !== batch || this.handleAuthorityError(error)) return;
        const wasStored = batch.dropVersion?.state === 'AVAILABLE';
        const uncertain = batch.dropVersion?.state === 'AWAITING_CONFIRMATION';
        const conflict = error instanceof DuplicateFileConflictError ? error : null;
        const nextState = wasStored ? 'VERIFY_PENDING' : uncertain ? 'AWAITING_CONFIRMATION' : 'FAILED';
        const rowId = `${batch.id}:${batch.dropIndex}`;
        if (nextState === 'FAILED') {
          this.retryableFiles.set(rowId, { draft: { ...batch.draft, workspace }, file });
        }
        this.keepDropRow(batch, nextState, wasStored
          ? '已入库，待核对版本。请刷新列表，勿重复上传。' : uncertain
            ? '原版本结果待核对。请刷新版本列表，勿重复上传。' : errorText(error), wasStored ? 100 : 0, {
          canRetry: nextState === 'FAILED',
          conflictFileId: conflict?.conflictFileId ?? null,
          conflictFileName: conflict?.conflictFileName ?? null
        });
        batch.controller?.detach();
        batch.controller = null;
        batch.dropVersion?.reset();
        batch.dropVersion = null;
        batch.dropIndex++;
      }
    }
    if (this.isCurrent() && this.active === batch) this.settle(batch);
  }

  private async appendDroppedVersion(batch: Batch, workspace: ActiveCollaborationWorkspace, file: File, target: DropVersionTarget): Promise<void> {
    if (!batch.draft.canAppendVersions || !this.options.canAppendDropVersions?.(workspace) || !this.options.readDropVersionDetail) {
      throw new Error('追加版本的权限已变化；原文件未更改。');
    }
    const versions = await this.options.port.readVersions(workspace, target.fileId);
    if (!this.isCurrent() || this.active !== batch) return;
    if (!this.options.canAppendDropVersions(workspace) || versions.projectId !== String(workspace.projectId)
      || versions.fileId !== target.fileId || versions.currentRevisionId !== target.revisionId || versions.fileRowVersion !== target.rowVersion
      || !versions.items.some(item => item.current && item.revisionId === target.revisionId && isReadableFileVersion(item.status))) {
      throw new Error('原版本或追加权限已变化；原文件未更改。');
    }
    const controller = shallowReactive(new UnifiedFileVersionUploadController(this.options.port));
    batch.dropVersion = controller;
    await controller.start(workspace, target.fileId, target.rowVersion, file, batch.draft.targetDirectoryId);
    if (!this.isCurrent() || this.active !== batch) return;
    if (controller.state !== 'AVAILABLE') throw new Error('请核对新版本状态，勿重复上传。');
    const [detail, result] = await Promise.all([
      this.options.readDropVersionDetail(workspace, target.fileId), this.options.port.readVersions(workspace, target.fileId)
    ]);
    if (!this.isCurrent() || this.active !== batch) return;
    const { access } = detail;
    if (access.projectId !== String(workspace.projectId) || access.identity.fileId !== target.fileId
      || (access.identity.directoryId !== batch.draft.targetDirectoryId
        && !(batch.draft.browserDirectoryId === null && access.identity.directoryId === null))
      || !result.currentRevisionId || result.currentRevisionId === target.revisionId || result.projectId !== access.projectId
      || result.fileId !== target.fileId || result.currentRevisionId !== access.identity.revisionId
      || typeof result.fileRowVersion !== 'number' || result.fileRowVersion <= target.rowVersion
      || !result.items.some(item => item.current && item.revisionId === result.currentRevisionId
        && item.checksum?.toLowerCase() === controller.checksum && isReadableFileVersion(item.status))) {
      throw new Error('新版本已提交，但回读尚未核对。');
    }
    this.keepDropRow(batch, 'AVAILABLE', null, 100);
    batch.dropVersion = null;
  }

  private async consumeDropSession(batch: Batch): Promise<boolean> {
    const controller = batch.controller;
    if (!controller || this.handleAuthorityError(controller.error)) return false;
    const item = this.dropItem(batch, batch.dropIndex);
    if (!END_STATES.has(item.state as FileUploadTaskState) || item.canRetry) return false;
    if (controller.sessionId) await this.options.onDropSessionReleased?.(controller.sessionId, item.state);
    if (!this.isCurrent() || this.active !== batch) return false;
    batch.retainedRows = [...batch.retainedRows, item];
    controller.detach();
    batch.controller = null;
    batch.dropIndex++;
    return true;
  }

  private keepDropRow(
    batch: Batch,
    state: ProjectUploadItem['state'],
    errorMessage: string | null,
    progress: number,
    extra: Partial<Pick<ProjectUploadItem, 'canRetry' | 'conflictFileId' | 'conflictFileName'>> = {}
  ): void {
    batch.retainedRows = [...batch.retainedRows, {
      ...this.dropItem(batch, batch.dropIndex),
      state,
      errorMessage,
      progress,
      ...extra
    }];
  }

  private dropItem(batch: Batch, index: number): ProjectUploadItem {
    const file = batch.draft.files[index]!;
    const isCurrentFile = batch.phase === 'ACTIVE' && index === batch.dropIndex;
    const controller = isCurrentFile ? batch.controller : null;
    const task = controller?.tasks[0];
    const version = isCurrentFile ? batch.dropVersion : null;
    const versionState = version?.state === 'AVAILABLE' ? 'COMMITTING' : version?.state;
    return { id: `${batch.id}:${index}`, batchId: batch.id, name: file.name, sizeBytes: file.size,
      relativePath: '', state: task?.state ?? (versionState as FileUploadTaskState | undefined)
        ?? (batch.phase === 'TARGET_REQUIRES_CONFIRMATION' ? batch.phase
          : isCurrentFile || (index === batch.dropIndex && batch.phase === 'CHECKING') ? 'HASHING' : 'QUEUED'),
      progress: task?.progress ?? version?.progress ?? 0,
      errorMessage: task?.state === 'WAITING_FOR_CONFLICT'
        ? '发现同名文件，未自动覆盖；可跳过此项。' : task?.errorMessage ?? batch.errorMessage,
      fileId: null, entryOrdinal: task?.entryOrdinal ?? null, skipOnly: true,
      canRetry: !!task?.retryable && !!controller && !controller.running
        && (task.state === 'FAILED' || task.state === 'AWAITING_CONFIRMATION'),
      targetDirectoryId: batch.draft.targetDirectoryId };
  }

  private handleAuthorityError(error: unknown): boolean {
    if (!isUploadAuthorityLost(error)) return false;
    this.dispose();
    this.options.onSessionInvalid?.(error);
    return true;
  }

  private settle(batch: Batch): void {
    if (this.handleAuthorityError(batch.controller?.error)) return;
    const items = this.batchItems(batch);
    if (!items.length || !items.every((item) => item.state === 'VERIFY_PENDING'
      || (batch.draft.automaticDrop && item.state === 'AWAITING_CONFIRMATION' && !item.canRetry)
      || END_STATES.has(item.state as FileUploadTaskState))) return;
    const counts = {
      available: items.filter((item) => item.state === 'AVAILABLE').length,
      failed: items.filter((item) => item.state === 'FAILED').length,
      skipped: items.filter((item) => item.state === 'SKIPPED').length,
      cancelled: items.filter((item) => item.state === 'CANCELLED').length,
      ...(batch.draft.automaticDrop ? { verificationPending: items.filter(item => item.state === 'VERIFY_PENDING').length,
        outcomePending: items.filter(item => item.state === 'AWAITING_CONFIRMATION').length } : {})
    };
    const previous = this.notices.find((notice) => notice.id === batch.id);
    if (!previous || Object.entries(counts).some(([key, count]) => previous[key as keyof typeof counts] !== count)) {
      this.noticeLog = [...this.notices.filter((notice) => notice.id !== batch.id), {
        id: batch.id, unread: true, ...counts,
        targetDirectoryId: batch.draft.targetDirectoryId,
        targetDirectoryName: batch.draft.targetDirectoryName
      }].slice(-MAX_RECENT_BATCHES);
    }
    // Keep a retryable server session as the one active batch. Pre-check/drop
    // failures without a live controller are stored in history with retryableFiles
    // so they never block uploading subsequent non-conflicting files.
    const hasLiveRetryableController = Boolean(batch.controller?.sessionId)
      && items.some((item) => item.canRetry && !this.retryableFiles.has(item.id));
    if (hasLiveRetryableController) {
      batch.retainedRows = items.filter((item) => !item.canRetry || this.retryableFiles.has(item.id));
      batch.controller?.releaseTerminalFiles();
      batch.draft = { ...batch.draft, files: [] };
      return;
    }
    this.history = [...this.history, items].slice(-MAX_RECENT_BATCHES);
    const sessionId = batch.controller?.sessionId ?? null;
    const notice = this.notices.find((item) => item.id === batch.id);
    batch.controller?.detach();
    this.active = null;
    if (notice) this.options.onBatchReleased?.({ ...notice, sessionId });
  }

  private batchItems(batch: Batch): ProjectUploadItem[] {
    if (batch.draft.automaticDrop) return [...batch.retainedRows,
      ...batch.draft.files.slice(batch.dropIndex).map((_, offset) => this.dropItem(batch, batch.dropIndex + offset))];
    const controller = batch.controller;
    if (controller?.tasks.length || batch.retainedRows.length) return [...batch.retainedRows, ...(controller?.tasks ?? []).map((task) => ({
      id: `${batch.id}:${task.key}`, batchId: batch.id, name: task.name, sizeBytes: task.file.size,
      relativePath: task.relativePath, state: task.state, progress: task.progress,
      errorMessage: task.errorMessage ?? batch.errorMessage, entryOrdinal: task.entryOrdinal,
      fileId: null,
      targetDirectoryId: batch.draft.targetDirectoryId,
      canRetry: (task.state === 'FAILED' || task.state === 'AWAITING_CONFIRMATION')
        && task.retryable === true && !!controller?.sessionId && !controller.running
    }))];
    return batch.draft.files.map((file, index) => ({
      id: `${batch.id}:${index}`, batchId: batch.id, name: file.name, sizeBytes: file.size,
      relativePath: file.webkitRelativePath || '', state: batch.phase === 'CHECKING' ? 'HASHING'
        : batch.phase === 'ACTIVE' ? (batch.errorMessage ? 'FAILED' : 'QUEUED') : batch.phase,
      progress: 0, errorMessage: batch.errorMessage, entryOrdinal: null, fileId: null, canRetry: false,
      targetDirectoryId: batch.draft.targetDirectoryId
    }));
  }
}

function errorText(error: unknown): string {
  return error instanceof Error ? error.message : '上传暂时无法继续';
}

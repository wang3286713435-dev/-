import {
  changeResumableUploadSessionState,
  finalizeResumableUploadEntry,
  prepareResumableUploadSession,
  resolveResumableUploadConflict,
  resolveResumableUploadTarget,
  uploadResumableUploadPart,
  type ResumableUploadPreparedEntry,
  type ResumableUploadSession
} from '@/modules/data-steward/api/dataSteward';
import { ApiRequestError } from '@/app/http';

const MAX_ACTIVE_PARTS = 4;
const MAX_ACTIVE_PARTS_PER_FILE = 3;
const MAX_PART_UPLOAD_ATTEMPTS = 3;
const PERSISTED_UPLOADS_KEY = 'zhuoyu.datahub.resumable-uploads.v1';

export type UploadTaskState =
  | 'PREPARED'
  | 'UPLOADING'
  | 'RETRYING'
  | 'PAUSED'
  | 'VERIFYING'
  | 'SCANNING'
  | 'WAITING_FOR_CONFLICT'
  | 'AVAILABLE'
  | 'SKIPPED'
  | 'FAILED'
  | 'EXPIRED'
  | 'CANCELLED';

export type UploadTask = {
  key: string;
  sessionId: string;
  entryOrdinal: number;
  targetDirectoryId: string;
  relativePath: string;
  originalName: string;
  sizeBytes: number;
  lastModified: number;
  startedAtEpochMs: number;
  updatedAtEpochMs: number;
  chunkSizeBytes: number;
  partCount: number;
  receivedPartNumbers: number[];
  state: UploadTaskState;
  error?: string;
};

export type LocalUploadEntry = {
  file: File;
  relativePath: string;
};

export type ResumableUploadCallbacks = {
  onTasksChanged: (tasks: UploadTask[]) => void;
  decideConflict: (task: UploadTask) => Promise<'OVERWRITE' | 'SKIP'>;
};

export function selectedFilesFromInput(files: FileList | File[]): LocalUploadEntry[] {
  return Array.from(files).map((file) => ({
    file,
    relativePath: normalizedRelativePath(file)
  }));
}

export async function selectedFilesFromDataTransfer(dataTransfer: DataTransfer): Promise<LocalUploadEntry[]> {
  const items = Array.from(dataTransfer.items || []);
  const entries = items
    .map((item): DroppedFileSystemEntry | null | undefined => item.webkitGetAsEntry?.())
    .filter((entry): entry is DroppedFileSystemEntry => entry != null);
  if (!entries.length) return selectedFilesFromInput(dataTransfer.files);
  const files = await Promise.all(entries.map((entry) => walkEntry(entry, '')));
  return files.flat();
}

export function missingPartNumbers(partCount: number, receivedPartNumbers: number[]) {
  const received = new Set(receivedPartNumbers);
  return Array.from({ length: partCount }, (_, index) => index + 1)
    .filter((partNumber) => !received.has(partNumber));
}

export function uploadedBytesForTask(task: Pick<UploadTask, 'sizeBytes' | 'chunkSizeBytes' | 'receivedPartNumbers'>) {
  return uniquePartNumbers(task.receivedPartNumbers).reduce((total, partNumber) => {
    const start = (partNumber - 1) * task.chunkSizeBytes;
    return total + Math.max(0, Math.min(task.sizeBytes, start + task.chunkSizeBytes) - start);
  }, 0);
}

export function isTransientUploadFailure(error: unknown) {
  if (error instanceof ApiRequestError) {
    return error.status === 408 || error.status === 429 || (error.status !== undefined && error.status >= 500);
  }
  if (!(error instanceof Error)) return false;
  return /network error|timeout|temporarily unavailable|网络中断|请求处理时间较长/i.test(error.message);
}

export class BrowserResumableUploadCoordinator {
  private tasks: UploadTask[] = [];
  private localEntries = new Map<string, LocalUploadEntry>();
  private pausedSessions = new Set<string>();

  constructor(
    private readonly projectId: number,
    private readonly callbacks: ResumableUploadCallbacks
  ) {
    this.tasks = loadPersistedTasks(projectId);
  }

  restoredTasks() {
    return [...this.tasks];
  }

  async start(directoryPath: string, entries: LocalUploadEntry[]) {
    if (!entries.length) return;
    const target = await resolveResumableUploadTarget(this.projectId, directoryPath);
    const session = await prepareResumableUploadSession(this.projectId, {
      idempotencyKey: crypto.randomUUID(),
      entries: entries.map((entry) => ({
        targetDirectoryId: target.targetDirectoryId,
        requestedRelativePath: entry.relativePath,
        originalName: entry.file.name,
        contentType: entry.file.type || null,
        declaredSizeBytes: entry.file.size,
        declaredChecksum: null
      }))
    });
    this.registerSession(session, entries);
    void this.transferSession(session.sessionId);
  }

  async resumeWithFiles(files: LocalUploadEntry[]) {
    for (const entry of files) {
      const task = this.tasks.find((candidate) => candidate.state !== 'AVAILABLE'
        && candidate.state !== 'SKIPPED'
        && candidate.originalName === entry.file.name
        && candidate.relativePath === entry.relativePath
        && candidate.sizeBytes === entry.file.size
        && candidate.lastModified === entry.file.lastModified);
      if (task) this.localEntries.set(task.key, entry);
    }
    for (const sessionId of new Set(this.tasks.map((task) => task.sessionId))) {
      if (this.tasks.some((task) => task.sessionId === sessionId && this.localEntries.has(task.key))) {
        void this.transferSession(sessionId);
      }
    }
  }

  async changeSessionState(sessionId: string, action: 'PAUSE' | 'RESUME' | 'CANCEL') {
    const response = await changeResumableUploadSessionState(this.projectId, sessionId, action);
    if (action === 'PAUSE') this.pausedSessions.add(sessionId);
    if (action === 'RESUME') this.pausedSessions.delete(sessionId);
    this.applySession(response);
    if (action === 'RESUME') void this.transferSession(sessionId);
  }

  private registerSession(session: ResumableUploadSession, entries: LocalUploadEntry[]) {
    for (const entry of session.entries) {
      const local = entries[entry.entryOrdinal - 1];
      if (!local) throw new Error('上传会话条目与本地文件不一致');
      const task = toTask(session.sessionId, entry, local.file.lastModified);
      this.upsertTask(task);
      this.localEntries.set(task.key, local);
    }
    this.publish();
  }

  private async transferSession(sessionId: string) {
    const tasks = this.tasks.filter((task) => task.sessionId === sessionId && this.localEntries.has(task.key));
    if (!tasks.length || this.pausedSessions.has(sessionId)) return;
    this.updateTasks(tasks.map((task) => ({ ...task, state: 'UPLOADING', error: undefined })));

    const activeByTask = new Map<string, number>();
    const pending = tasks.flatMap((task) => missingPartNumbers(task.partCount, task.receivedPartNumbers)
      .map((partNumber) => ({ task, partNumber })));
    const active = new Set<Promise<void>>();
    while (pending.length || active.size) {
      while (!this.pausedSessions.has(sessionId) && active.size < MAX_ACTIVE_PARTS) {
        const nextIndex = pending.findIndex(({ task }) => (activeByTask.get(task.key) || 0) < MAX_ACTIVE_PARTS_PER_FILE);
        if (nextIndex < 0) break;
        const next = pending.splice(nextIndex, 1)[0];
        activeByTask.set(next.task.key, (activeByTask.get(next.task.key) || 0) + 1);
        const running = this.uploadPart(next.task, next.partNumber)
          .finally(() => {
            active.delete(running);
            activeByTask.set(next.task.key, Math.max(0, (activeByTask.get(next.task.key) || 1) - 1));
          });
        active.add(running);
      }
      if (!active.size) break;
      await Promise.race(active);
    }
    if (this.pausedSessions.has(sessionId)) return;
    for (const task of tasks) {
      const current = this.requireTask(task.key);
      if (current.state === 'FAILED' || missingPartNumbers(current.partCount, current.receivedPartNumbers).length) continue;
      await this.finalize(current);
    }
  }

  private async uploadPart(task: UploadTask, partNumber: number) {
    const local = this.localEntries.get(task.key);
    if (!local) return;
    const start = (partNumber - 1) * this.chunkSizeFor(task);
    const content = local.file.slice(start, Math.min(local.file.size, start + this.chunkSizeFor(task)));
    let checksum: string;
    try {
      checksum = await hashBlob(content);
    } catch (error) {
      this.updateTask(task.key, (current) => ({
        ...current,
        state: 'FAILED',
        error: uploadErrorMessage(error)
      }));
      return;
    }
    for (let attempt = 1; attempt <= MAX_PART_UPLOAD_ATTEMPTS; attempt += 1) {
      if (this.pausedSessions.has(task.sessionId)) return;
      try {
        const receipt = await uploadResumableUploadPart(
          this.projectId, task.sessionId, task.entryOrdinal, partNumber, content, checksum, local.file.type
        );
        this.updateTask(task.key, (current) => ({
          ...current,
          state: 'UPLOADING',
          error: undefined,
          receivedPartNumbers: uniquePartNumbers([...current.receivedPartNumbers, receipt.partNumber])
        }));
        return;
      } catch (error) {
        if (!isTransientUploadFailure(error) || attempt === MAX_PART_UPLOAD_ATTEMPTS) {
          this.updateTask(task.key, (current) => ({
            ...current,
            state: 'FAILED',
            error: uploadErrorMessage(error)
          }));
          return;
        }
        this.updateTask(task.key, (current) => ({
          ...current,
          state: 'RETRYING',
          error: `网络波动，正在进行第 ${attempt} 次重试。`
        }));
        await delay(150 * attempt);
      }
    }
  }

  private async finalize(task: UploadTask) {
    this.updateTask(task.key, (current) => ({ ...current, state: 'VERIFYING' }));
    try {
      let entry = await finalizeResumableUploadEntry(this.projectId, task.sessionId, task.entryOrdinal);
      let next = this.applyEntry(task.key, entry);
      if (next.state === 'WAITING_FOR_CONFLICT') {
        const action = await this.callbacks.decideConflict(next);
        entry = await resolveResumableUploadConflict(this.projectId, task.sessionId, task.entryOrdinal, action);
        next = this.applyEntry(task.key, entry);
      }
    } catch (error) {
      this.updateTask(task.key, (current) => ({ ...current, state: 'FAILED', error: uploadErrorMessage(error) }));
    }
  }

  private applySession(session: ResumableUploadSession) {
    for (const entry of session.entries) {
      const task = this.tasks.find((candidate) => candidate.sessionId === session.sessionId && candidate.entryOrdinal === entry.entryOrdinal);
      if (task) this.applyEntry(task.key, entry);
    }
  }

  private applyEntry(key: string, entry: ResumableUploadPreparedEntry) {
    this.updateTask(key, (current) => ({
      ...current,
      targetDirectoryId: entry.targetDirectoryId,
      state: entry.state as UploadTaskState,
      partCount: entry.partCount,
      receivedPartNumbers: uniquePartNumbers(entry.receivedPartNumbers)
    }));
    return this.requireTask(key);
  }

  private chunkSizeFor(task: UploadTask) {
    return task.chunkSizeBytes;
  }

  private updateTasks(nextTasks: UploadTask[]) {
    const byKey = new Map(nextTasks.map((task) => [task.key, task]));
    const now = Date.now();
    this.tasks = this.tasks.map((task) => withTaskTiming(byKey.get(task.key) || task, task.startedAtEpochMs, now));
    this.publish();
  }

  private updateTask(key: string, update: (task: UploadTask) => UploadTask) {
    const now = Date.now();
    this.tasks = this.tasks.map((task) => task.key === key ? withTaskTiming(update(task), task.startedAtEpochMs, now) : task);
    this.publish();
  }

  private upsertTask(next: UploadTask) {
    const index = this.tasks.findIndex((task) => task.key === next.key);
    if (index >= 0) this.tasks.splice(index, 1, withTaskTiming(next, this.tasks[index].startedAtEpochMs, Date.now()));
    else this.tasks.push(withTaskTiming(next, next.startedAtEpochMs, Date.now()));
  }

  private requireTask(key: string) {
    const task = this.tasks.find((candidate) => candidate.key === key);
    if (!task) throw new Error('上传任务不存在');
    return task;
  }

  private publish() {
    persistTasks(this.projectId, this.tasks);
    this.callbacks.onTasksChanged([...this.tasks]);
  }
}

function toTask(sessionId: string, entry: ResumableUploadPreparedEntry, lastModified: number): UploadTask {
  const now = Date.now();
  return {
    key: `${sessionId}:${entry.entryOrdinal}`,
    sessionId,
    entryOrdinal: entry.entryOrdinal,
    targetDirectoryId: entry.targetDirectoryId,
    relativePath: entry.requestedRelativePath || entry.originalName,
    originalName: entry.originalName,
    sizeBytes: entry.sizeBytes,
    lastModified,
    startedAtEpochMs: now,
    updatedAtEpochMs: now,
    chunkSizeBytes: entry.chunkSizeBytes,
    partCount: entry.partCount,
    receivedPartNumbers: uniquePartNumbers(entry.receivedPartNumbers),
    state: entry.state as UploadTaskState
  };
}

function normalizedRelativePath(file: File) {
  const candidate = (file as File & { webkitRelativePath?: string }).webkitRelativePath || file.name;
  return candidate.replaceAll('\\', '/').replace(/^\/+/, '');
}

// The traversal needs only these entry capabilities, not the entire DOM entry API.
type DroppedFileSystemEntry = {
  isFile: boolean;
  isDirectory: boolean;
  name: string;
  file?: (success: (file: File) => void, error?: (error: DOMException) => void) => void;
  createReader?: () => { readEntries: (success: (entries: DroppedFileSystemEntry[]) => void, error?: (error: DOMException) => void) => void };
};

async function walkEntry(entry: DroppedFileSystemEntry, parentPath: string): Promise<LocalUploadEntry[]> {
  const relativePath = parentPath ? `${parentPath}/${entry.name}` : entry.name;
  if (entry.isFile && entry.file) {
    const file = await new Promise<File>((resolve, reject) => entry.file!(resolve, reject));
    return [{ file, relativePath }];
  }
  if (!entry.isDirectory || !entry.createReader) return [];
  const reader = entry.createReader();
  const children: DroppedFileSystemEntry[] = [];
  while (true) {
    const batch = await new Promise<DroppedFileSystemEntry[]>((resolve, reject) => reader.readEntries(resolve, reject));
    if (!batch.length) break;
    children.push(...batch);
  }
  const results = await Promise.all(children.map((child) => walkEntry(child, relativePath)));
  return results.flat();
}

async function hashBlob(blob: Blob) {
  const worker = new Worker(new URL('./uploadHashWorker.ts', import.meta.url), { type: 'module' });
  try {
    const bytes = await blob.arrayBuffer();
    return await new Promise<string>((resolve, reject) => {
      const id = crypto.randomUUID();
      worker.onmessage = (event: MessageEvent<{ id: string; checksum?: string; error?: string }>) => {
        if (event.data.id !== id) return;
        if (event.data.checksum) resolve(event.data.checksum);
        else reject(new Error(event.data.error || '文件分片校验失败'));
      };
      worker.onerror = () => reject(new Error('文件分片校验失败'));
      worker.postMessage({ id, bytes }, [bytes]);
    });
  } finally {
    worker.terminate();
  }
}

function uniquePartNumbers(values: number[]) {
  return [...new Set(values)].filter((value) => Number.isInteger(value) && value > 0).sort((a, b) => a - b);
}

function withTaskTiming(task: UploadTask, fallbackStartedAt: number, updatedAtEpochMs: number): UploadTask {
  const startedAtEpochMs = Number.isFinite(task.startedAtEpochMs) && task.startedAtEpochMs > 0
    ? task.startedAtEpochMs
    : fallbackStartedAt;
  return {
    ...task,
    startedAtEpochMs,
    updatedAtEpochMs
  };
}

function delay(milliseconds: number) {
  return new Promise<void>((resolve) => window.setTimeout(resolve, milliseconds));
}

function persistTasks(projectId: number, tasks: UploadTask[]) {
  try {
    const all = JSON.parse(localStorage.getItem(PERSISTED_UPLOADS_KEY) || '{}') as Record<string, UploadTask[]>;
    all[String(projectId)] = tasks.filter((task) => !['AVAILABLE', 'SKIPPED', 'CANCELLED'].includes(task.state));
    localStorage.setItem(PERSISTED_UPLOADS_KEY, JSON.stringify(all));
  } catch {
    // Browser storage is a convenience only. The server ledger remains authoritative.
  }
}

function loadPersistedTasks(projectId: number) {
  try {
    const all = JSON.parse(localStorage.getItem(PERSISTED_UPLOADS_KEY) || '{}') as Record<string, UploadTask[]>;
    const now = Date.now();
    return Array.isArray(all[String(projectId)])
      ? all[String(projectId)].map((task) => withTaskTiming(task, now, now))
      : [];
  } catch {
    return [];
  }
}

function uploadErrorMessage(error: unknown) {
  if (error instanceof Error && error.message) return error.message;
  return '上传中断，可重新选择同一文件继续。';
}

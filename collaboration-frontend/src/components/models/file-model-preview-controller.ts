import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { ValidFileModelPreviewResult } from '@/api/file-model-preview';

export interface FileModelPreviewPort {
  open(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    expectedSourceRevisionId?: string
  ): Promise<ValidFileModelPreviewResult>;
  status(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    expectedSourceRevisionId?: string
  ): Promise<ValidFileModelPreviewResult>;
  retry(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    expectedSourceRevisionId?: string,
    expectedJobId?: string
  ): Promise<ValidFileModelPreviewResult>;
}

export interface FileModelPreviewScheduler {
  schedule(callback: () => void, delay: number): unknown;
  cancel(handle: unknown): void;
}

const defaultScheduler: FileModelPreviewScheduler = {
  schedule: (callback, delay) => window.setTimeout(callback, delay),
  cancel: (handle) => window.clearTimeout(handle as number)
};

export class FileModelPreviewController {
  result: ValidFileModelPreviewResult | null = null;
  workspace: ActiveCollaborationWorkspace | null = null;
  fileId: string | null = null;
  sourceRevisionId: string | undefined;
  busy = false;
  error: unknown = null;

  private generation = 0;
  private pollingGeneration: number | null = null;
  private visible = true;
  private timer: unknown = null;

  constructor(
    private readonly port: FileModelPreviewPort,
    private readonly scheduler: FileModelPreviewScheduler = defaultScheduler
  ) {}

  async open(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    expectedSourceRevisionId?: string
  ): Promise<void> {
    if (this.busy && this.workspace?.projectId === workspace.projectId && this.fileId === fileId
      && this.sourceRevisionId === expectedSourceRevisionId) return;
    this.sourceRevisionId = expectedSourceRevisionId;
    const generation = this.replaceContext(workspace, fileId);
    this.busy = true;
    this.error = null;
    try {
      const result = await this.port.open(workspace, fileId, this.sourceRevisionId);
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      this.apply(result);
    } catch (error) {
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      this.error = error;
    } finally {
      if (this.isCurrent(generation, workspace.projectId, fileId)) {
        this.busy = false;
      }
    }
  }

  async retry(): Promise<void> {
    const workspace = this.workspace;
    const fileId = this.fileId;
    if (
      !workspace
      || !fileId
      || this.busy
      || !this.result?.jobId
      || !this.result.sourceRevisionId
      || !this.result.allowedActions.includes('RETRY_LIGHTWEIGHT')
    ) return;
    const generation = this.generation;
    this.cancelPoll();
    this.busy = true;
    this.error = null;
    try {
      const result = await this.port.retry(workspace, fileId, this.result.sourceRevisionId, this.result.jobId);
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      this.apply(result);
    } catch (error) {
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      this.error = error;
    } finally {
      if (this.isCurrent(generation, workspace.projectId, fileId)) {
        this.busy = false;
      }
    }
  }

  setVisible(visible: boolean): void {
    if (this.visible === visible) return;
    this.visible = visible;
    if (!visible) {
      this.cancelPoll();
      return;
    }
    if (this.shouldPoll()) void this.poll();
  }

  dispose(): void {
    this.generation += 1;
    this.cancelPoll();
    this.workspace = null;
    this.fileId = null;
    this.result = null;
    this.sourceRevisionId = undefined;
    this.busy = false;
  }

  private replaceContext(
    workspace: ActiveCollaborationWorkspace,
    fileId: string
  ): number {
    this.cancelPoll();
    this.generation += 1;
    this.workspace = workspace;
    this.fileId = fileId;
    this.result = null;
    return this.generation;
  }

  private apply(result: ValidFileModelPreviewResult): void {
    this.sourceRevisionId ??= result.sourceRevisionId;
    this.result = result;
    this.error = null;
    this.schedulePoll();
  }

  private shouldPoll(): boolean {
    return this.result?.state === 'QUEUED' || this.result?.state === 'RUNNING'
      || this.result?.state === 'WORKER_UNAVAILABLE';
  }

  private schedulePoll(): void {
    this.cancelPoll();
    if (!this.visible || !this.shouldPoll()) return;
    const delay = Math.max(2000, this.result?.pollAfterMs ?? (this.result?.state === 'WORKER_UNAVAILABLE' ? 15000 : 5000));
    this.timer = this.scheduler.schedule(() => {
      this.timer = null;
      void this.poll();
    }, delay);
  }

  private async poll(): Promise<void> {
    const workspace = this.workspace;
    const fileId = this.fileId;
    const generation = this.generation;
    if (!workspace || !fileId || !this.visible || !this.shouldPoll() || this.pollingGeneration === generation) return;
    this.pollingGeneration = generation;
    try {
      const status = await this.port.status(workspace, fileId, this.sourceRevisionId);
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      if (status.state !== 'READY') {
        this.apply(status);
        return;
      }
      // A status read never issues a Viewer ticket. Authorize the selected version again.
      this.result = status;
      const ready = await this.port.open(workspace, fileId, this.sourceRevisionId ?? status.sourceRevisionId);
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      if (ready.state === 'READY' && (ready.modelId !== status.modelId || ready.revisionId !== status.revisionId)) {
        throw new ApiError('BIM_LW_SOURCE_CHANGED', '模型版本已变化，请返回目录刷新并重新选择。', '', undefined, 409);
      }
      this.apply(ready);
    } catch (error) {
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      this.error = error;
      if (error instanceof ApiError && (error.status >= 400 && error.status < 500
        || error.code === 'COLLAB_RESPONSE_INVALID' || error.code === 'BIM_LW_SOURCE_NOT_FOUND')) {
        this.result = null;
      } else {
        this.schedulePoll();
      }
    } finally {
      if (this.pollingGeneration === generation) this.pollingGeneration = null;
    }
  }

  private cancelPoll(): void {
    if (this.timer === null) return;
    this.scheduler.cancel(this.timer);
    this.timer = null;
  }

  private isCurrent(
    generation: number,
    projectId: number,
    fileId: string
  ): boolean {
    return generation === this.generation
      && this.workspace?.projectId === projectId
      && this.fileId === fileId;
  }
}

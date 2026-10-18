import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { ValidFileModelPreviewResult } from '@/api/file-model-preview';

export interface FileModelPreviewPort {
  open(
    workspace: ActiveCollaborationWorkspace,
    fileId: string
  ): Promise<ValidFileModelPreviewResult>;
  status(
    workspace: ActiveCollaborationWorkspace,
    fileId: string
  ): Promise<ValidFileModelPreviewResult>;
  retry(
    workspace: ActiveCollaborationWorkspace,
    fileId: string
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
  busy = false;
  error: unknown = null;

  private generation = 0;
  private visible = true;
  private timer: unknown = null;

  constructor(
    private readonly port: FileModelPreviewPort,
    private readonly scheduler: FileModelPreviewScheduler = defaultScheduler
  ) {}

  async open(
    workspace: ActiveCollaborationWorkspace,
    fileId: string
  ): Promise<void> {
    const generation = this.replaceContext(workspace, fileId);
    this.busy = true;
    this.error = null;
    try {
      const result = await this.port.open(workspace, fileId);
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
      || !this.result?.allowedActions.includes('RETRY_LIGHTWEIGHT')
    ) return;
    const generation = this.generation;
    this.cancelPoll();
    this.busy = true;
    this.error = null;
    try {
      const result = await this.port.retry(workspace, fileId);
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
    this.result = result;
    this.error = null;
    this.schedulePoll();
  }

  private shouldPoll(): boolean {
    return this.result?.state === 'QUEUED' || this.result?.state === 'RUNNING';
  }

  private schedulePoll(): void {
    this.cancelPoll();
    if (!this.visible || !this.shouldPoll()) return;
    const delay = Math.max(2000, this.result?.pollAfterMs ?? 5000);
    this.timer = this.scheduler.schedule(() => {
      this.timer = null;
      void this.poll();
    }, delay);
  }

  private async poll(): Promise<void> {
    const workspace = this.workspace;
    const fileId = this.fileId;
    const generation = this.generation;
    if (!workspace || !fileId || !this.visible || !this.shouldPoll()) return;
    try {
      const result = await this.port.status(workspace, fileId);
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      this.apply(result);
    } catch (error) {
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      this.error = error;
      this.schedulePoll();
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

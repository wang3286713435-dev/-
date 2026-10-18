import type {
  UnifiedFileFileTask,
  UnifiedFileZipDownloadTicket
} from '@zhuoyu/platform-contracts';

import type { UnifiedFileCommandPort } from '@/api/unified-file-command-port';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const TERMINAL_STATES = new Set(['SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED']);

export class FileLongTaskController {
  private workspace: ActiveCollaborationWorkspace;
  private readonly port: UnifiedFileCommandPort;
  private generation = 0;
  private readonly snapshots = new Map<string, UnifiedFileFileTask>();

  constructor(
    workspace: ActiveCollaborationWorkspace,
    port: UnifiedFileCommandPort
  ) {
    this.workspace = workspace;
    this.port = port;
  }

  get tasks(): UnifiedFileFileTask[] {
    return [...this.snapshots.values()].sort((left, right) =>
      right.rowVersion - left.rowVersion
    );
  }

  replaceWorkspace(workspace: ActiveCollaborationWorkspace): void {
    if (workspace.projectId === this.workspace.projectId) {
      this.workspace = workspace;
      return;
    }
    this.workspace = workspace;
    this.generation += 1;
    this.snapshots.clear();
  }

  clear(): void {
    this.generation += 1;
    this.snapshots.clear();
  }

  add(task: UnifiedFileFileTask): boolean {
    if (!this.isTaskForWorkspace(task)) return false;
    const current = this.snapshots.get(task.taskId);
    if (current && current.rowVersion >= task.rowVersion) return false;
    this.snapshots.set(task.taskId, task);
    return true;
  }

  shouldPoll(taskId: string): boolean {
    const task = this.snapshots.get(taskId);
    return Boolean(task && !TERMINAL_STATES.has(task.state));
  }

  async refresh(taskId: string): Promise<boolean> {
    const generation = this.generation;
    const projectId = this.workspace.projectId;
    const task = await this.port.readTask(this.workspace, taskId);
    if (!this.isCurrent(generation, projectId)) return false;
    return this.add(task);
  }

  async cancel(taskId: string): Promise<boolean> {
    const current = this.requireTask(taskId);
    if (!current.cancellable || TERMINAL_STATES.has(current.state)) return false;
    const generation = this.generation;
    const projectId = this.workspace.projectId;
    const task = await this.port.cancelTask(this.workspace, taskId, {
      expectedRowVersion: current.rowVersion
    });
    if (!this.isCurrent(generation, projectId)) return false;
    return this.add(task);
  }

  async createZipDownloadTicket(taskId: string): Promise<UnifiedFileZipDownloadTicket> {
    const current = this.requireTask(taskId);
    if (current.taskType !== 'ZIP' || current.state !== 'SUCCEEDED') {
      throw new Error('压缩任务尚未完成，暂时不能下载');
    }
    const generation = this.generation;
    const projectId = this.workspace.projectId;
    const ticket = await this.port.createZipDownloadTicket(this.workspace, taskId);
    if (!this.isCurrent(generation, projectId)) {
      throw new Error('项目已切换，请重新申请下载');
    }
    return ticket;
  }

  private requireTask(taskId: string): UnifiedFileFileTask {
    const task = this.snapshots.get(taskId);
    if (!task) throw new Error('任务不存在或已不属于当前项目');
    return task;
  }

  private isTaskForWorkspace(task: UnifiedFileFileTask): boolean {
    return task.projectId === String(this.workspace.projectId)
      && Boolean(task.taskId)
      && Number.isSafeInteger(task.rowVersion);
  }

  private isCurrent(generation: number, projectId: number): boolean {
    return generation === this.generation
      && projectId === this.workspace.projectId;
  }
}

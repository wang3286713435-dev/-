import type {
  ReadRepairExecuteCommand, ReadRepairExecution, ReadRepairPreview, ReadRepairPreviewCommand,
  ReadRepairRollbackCommand, ReadRepairTarget, fileReadRepairApi
} from '../api/fileReadRepair';

export function canUseReadRepair(systemRoles: readonly string[] | undefined) {
  return systemRoles?.includes('SUPER_ADMIN') ?? false;
}

export class ReadRepairWorkflow {
  target: ReadRepairTarget | null = null;
  preview: ReadRepairPreview | null = null;
  execution: ReadRepairExecution | null = null;
  rollbackResult: ReadRepairExecution | null = null;
  pending: 'preview' | 'execute' | 'rollback' | null = null;
  private previewCommand: ReadRepairPreviewCommand | null = null;
  private executeCommand: ReadRepairExecuteCommand | null = null;
  private rollbackCommand: ReadRepairRollbackCommand | null = null;
  private rollbackScope = '';
  private generation = 0;

  constructor(private readonly api: typeof fileReadRepairApi,
    private readonly uuid = () => crypto.randomUUID()) {}

  reset(confirmed = false) {
    if (this.pending === 'execute' || this.pending === 'rollback') throw new Error('执行尚未完成，请先核对回执');
    if (this.executeCommand && !confirmed) throw new Error('请先确认保留原执行回执，再更换目标');
    this.generation++;
    this.target = null;
    this.preview = null;
    this.execution = null;
    this.rollbackResult = null;
    this.pending = null;
    this.previewCommand = null;
    this.executeCommand = null;
    this.rollbackCommand = null;
    this.rollbackScope = '';
  }

  async prepare(target: ReadRepairTarget) {
    if (this.pending) throw new Error('操作尚未完成');
    if (this.executeCommand) throw new Error('请先确认保留原执行回执，再更换目标');
    if (JSON.stringify(this.target) !== JSON.stringify(target) || this.preview) this.reset();
    this.target = {...target};
    this.previewCommand ??= {requestId: this.uuid(), fileId: target.fileId,
      targetObjectVersionId: target.targetObjectVersionId};
    this.pending = 'preview';
    const generation = this.generation;
    try {
      const result = await this.api.preview(target.projectId, this.previewCommand);
      if (generation === this.generation) this.preview = result;
    } finally { if (generation === this.generation) this.pending = null; }
  }

  async execute(confirmed: boolean) {
    if (!confirmed) throw new Error('请先确认本次单文件修复');
    if (this.rollbackResult) throw new Error('该操作已回滚，不能重新执行');
    if (this.pending || !this.preview || !this.target) throw new Error('请先完成预演');
    if (!this.executeCommand && !(Date.parse(this.preview.expiresAt) > Date.now())) {
      throw new Error('预演已过期，请重新预演');
    }
    this.executeCommand ??= {requestId: this.uuid(), previewRequestId: this.preview.requestId,
      previewHash: this.preview.previewHash, confirmed: true};
    this.pending = 'execute';
    try { this.execution = await this.api.execute(this.target.projectId, this.executeCommand); }
    finally { this.pending = null; }
  }

  get executionRequestId() { return this.executeCommand?.requestId ?? null; }
  get rollbackReference() {
    return this.rollbackCommand ? {projectId: Number(this.rollbackScope.split(':')[0]),
      executionRequestId: this.rollbackCommand.executionRequestId} : null;
  }

  async rollbackRecorded(projectId: number, executionRequestId: string, confirmed: boolean) {
    if (!confirmed) throw new Error('请先确认回滚');
    if (this.pending) throw new Error('操作尚未完成');
    if (this.executionRequestId && (this.target?.projectId !== projectId || this.executionRequestId !== executionRequestId)) {
      throw new Error('回滚回执不属于当前修复目标');
    }
    if (!Number.isSafeInteger(projectId) || projectId <= 0
      || !/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(executionRequestId)) {
      throw new Error('项目或执行回执编号无效');
    }
    const scope = `${projectId}:${executionRequestId}`;
    if (scope !== this.rollbackScope) {
      this.rollbackResult = null;
      this.rollbackScope = scope;
      this.rollbackCommand = {requestId: this.uuid(), executionRequestId, confirmed: true};
    }
    this.pending = 'rollback';
    try { this.rollbackResult = await this.api.rollback(projectId, this.rollbackCommand!); }
    finally { this.pending = null; }
  }
}

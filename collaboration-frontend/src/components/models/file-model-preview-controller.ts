import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { FileModelPreviewRetrySelection, FileModelPreviewSelection, ValidFileModelPreviewResult } from '@/api/file-model-preview';
import type { ViewerLaunch } from '@zhuoyu/platform-contracts';
import { ApiError } from '@/lib/api';
import { isWorkspaceSessionInvalid } from '@/lib/session';

export interface FileModelPreviewPort {
  open(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    selection?: FileModelPreviewSelection
  ): Promise<ValidFileModelPreviewResult>;
  status(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    selection?: FileModelPreviewSelection
  ): Promise<ValidFileModelPreviewResult>;
  retry(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    selection?: FileModelPreviewRetrySelection
  ): Promise<ValidFileModelPreviewResult>;
  issueReadyLaunch?(
    workspace: ActiveCollaborationWorkspace,
    target: ValidFileModelPreviewResult
  ): Promise<ViewerLaunch>;
}

export interface FileModelPreviewScheduler {
  schedule(callback: () => void, delay: number): unknown;
  cancel(handle: unknown): void;
}

interface StatusFlight {
  generation: number;
  pending: Promise<void>;
}

const defaultScheduler: FileModelPreviewScheduler = {
  schedule: (callback, delay) => window.setTimeout(callback, delay),
  cancel: (handle) => window.clearTimeout(handle as number)
};

const REGISTERED_JOB_WAIT_MS = 15_000;
const MAX_BROWSER_TIMER_MS = 2_147_483_647;

export class FileModelPreviewController {
  result: ValidFileModelPreviewResult | null = null;
  workspace: ActiveCollaborationWorkspace | null = null;
  fileId: string | null = null;
  busy = false;
  error: unknown = null;

  private generation = 0;
  private visible = true;
  private timer: unknown = null;
  private timerVersion = 0;
  private unavailableChecks = 0;
  private statusFlight: StatusFlight | null = null;
  private automaticChecksBlocked = false;
  private readyOnlyRevision: string | null = null;
  private requestedSourceRevision: string | null = null;

  constructor(
    private readonly port: FileModelPreviewPort,
    private readonly scheduler: FileModelPreviewScheduler = defaultScheduler
  ) {}

  get checking(): boolean {
    return this.statusFlight?.generation === this.generation;
  }

  checkStatus(): Promise<void> {
    if (!this.workspace || !this.fileId || this.busy || this.readyOnlyRevision === '' || this.requestedSourceRevision === '') return Promise.resolve();
    if (this.checking) return this.statusFlight!.pending;
    this.cancelPoll();
    this.unavailableChecks = 0;
    return this.startStatusRead(this.workspace, this.fileId, this.generation);
  }

  async issueReadyViewerLaunch(): Promise<ViewerLaunch> {
    const { workspace, fileId, result, generation } = this;
    if (
      !workspace || !fileId || result?.state !== 'READY'
      || result.projectId !== String(workspace.projectId) || result.fileId !== fileId
      || !result.allowedActions.includes('VIEW_MODEL') || !this.port.issueReadyLaunch
    ) throw new ApiError('BIM_LW_VIEWER_NOT_READY', '当前模型尚未具备可用的 Viewer 会话');

    const launch = await this.port.issueReadyLaunch(workspace, result);
    if (!this.isCurrent(generation, workspace.projectId, fileId) || this.result !== result) {
      throw sourceChanged();
    }
    return launch;
  }

  async open(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    selection?: FileModelPreviewSelection
  ): Promise<void> {
    const generation = this.replaceContext(workspace, fileId);
    this.requestedSourceRevision = selection?.expectedSourceRevisionId ?? null;
    if (selection && !selection.expectedSourceRevisionId.trim()) {
      this.requestedSourceRevision = '';
      this.error = sourceChanged();
      return;
    }
    this.busy = true;
    this.error = null;
    try {
      const result = await this.port.open(workspace, fileId, selection);
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      if (selection && result.sourceRevisionId !== selection.expectedSourceRevisionId) throw sourceChanged();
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

  openReadyVersion(workspace: ActiveCollaborationWorkspace, fileId: string, sourceRevisionId: string): Promise<void> {
    this.replaceContext(workspace, fileId);
    this.readyOnlyRevision = sourceRevisionId;
    this.error = null;
    if (!sourceRevisionId) {
      this.error = sourceChanged();
      return Promise.resolve();
    }
    // A READY row is a read intent, not an instruction to submit a conversion.
    return this.checkStatus();
  }

  async retry(): Promise<void> {
    const workspace = this.workspace;
    const fileId = this.fileId;
    if (
      !workspace
      || !fileId
      || this.readyOnlyRevision !== null
      || this.busy
      || this.checking
      || !this.result?.allowedActions.includes('RETRY_LIGHTWEIGHT')
    ) return;
    const generation = this.generation;
    this.cancelPoll();
    this.busy = true;
    this.error = null;
    try {
      const source = this.sourceSelection();
      const expectedJobId = this.result?.jobId;
      if (source && (typeof expectedJobId !== 'string' || !expectedJobId.trim())) {
        throw new ApiError('BIM_LW_RETRY_NOT_AVAILABLE', '无法确认原任务，请刷新文件后重新选择', '', undefined, 409);
      }
      const selection = source && expectedJobId ? { ...source, expectedJobId } : undefined;
      const result = await this.port.retry(workspace, fileId, selection);
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      await this.applyObserved(result);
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
    if (this.result?.state === 'WORKER_UNAVAILABLE') this.unavailableChecks = 0;
    if (this.result?.state === 'READY' && !this.result.viewerLaunch && !this.error) {
      void this.checkStatus();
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
    this.statusFlight = null;
  }

  private replaceContext(
    workspace: ActiveCollaborationWorkspace,
    fileId: string
  ): number {
    this.cancelPoll();
    this.generation += 1;
    this.workspace = workspace;
    this.fileId = fileId;
    this.busy = false;
    this.result = null;
    this.readyOnlyRevision = null;
    this.requestedSourceRevision = null;
    this.unavailableChecks = 0;
    this.statusFlight = null;
    this.automaticChecksBlocked = false;
    return this.generation;
  }

  private apply(result: ValidFileModelPreviewResult): void {
    this.result = result;
    this.error = null;
    this.automaticChecksBlocked = false;
    if (result.state !== 'WORKER_UNAVAILABLE' || this.awaitingRegisteredJob()) this.unavailableChecks = 0;
    this.schedulePoll();
  }

  private async applyObserved(observed: ValidFileModelPreviewResult): Promise<void> {
    const readyOnly = this.readyOnlyRevision !== null;
    const boundRevision = this.sourceSelection()?.expectedSourceRevisionId;
    if (boundRevision && observed.sourceRevisionId !== boundRevision) {
      if (readyOnly || this.requestedSourceRevision !== null) this.result = null;
      throw sourceChanged();
    }
    if (readyOnly && (observed.state !== 'READY' || !observed.allowedActions.includes('VIEW_MODEL'))) {
      this.result = null;
      throw new ApiError('BIM_LW_VIEWER_NOT_READY', '所选版本暂不可预览，请返回列表后重新选择。');
    }
    // Always use the explicitly fixed launch endpoint on this read-only route.
    const result = readyOnly ? { ...observed, viewerLaunch: null } : observed;
    this.apply(result);
    if (result.state !== 'READY' || result.viewerLaunch || !this.visible) return;
    // Status and retry can observe READY without a launch. Use the separate
    // fixed-revision Viewer endpoint, never open/submit the conversion again.
    const launch = await this.issueReadyViewerLaunch();
    if (this.result === result && this.workspace && this.fileId) {
      this.apply({ ...result, viewerLaunch: launch });
    }
  }

  private sourceSelection(): FileModelPreviewSelection | undefined {
    const expectedSourceRevisionId = this.readyOnlyRevision ?? this.requestedSourceRevision ?? this.result?.sourceRevisionId;
    return typeof expectedSourceRevisionId === 'string' && expectedSourceRevisionId.trim()
      ? { expectedSourceRevisionId } : undefined;
  }

  private shouldPoll(): boolean {
    if (this.automaticChecksBlocked) return false;
    return this.result?.state === 'QUEUED'
      || this.result?.state === 'RUNNING'
      || (this.result?.state === 'WORKER_UNAVAILABLE'
        && (this.awaitingRegisteredJob() || this.unavailableChecks < 12));
  }

  private awaitingRegisteredJob(): boolean {
    const jobId = this.result?.jobId;
    return this.result?.state === 'WORKER_UNAVAILABLE' && typeof jobId === 'string' && jobId.trim().length > 0;
  }

  private schedulePoll(): void {
    this.cancelPoll();
    if (!this.visible || !this.shouldPoll()) return;
    // A real job is already in the platform queue. Keep observing it gently;
    // a short recovery limit is only for the case with no job to wait for.
    const minimumDelay = this.awaitingRegisteredJob() ? REGISTERED_JOB_WAIT_MS
      : this.result?.state === 'WORKER_UNAVAILABLE' ? 5000 : 2000;
    const suggestedDelay = this.result?.pollAfterMs;
    const delay = Math.max(minimumDelay, typeof suggestedDelay === 'number'
      && Number.isSafeInteger(suggestedDelay) && suggestedDelay >= 0 && suggestedDelay <= MAX_BROWSER_TIMER_MS
      ? suggestedDelay : 5000);
    const timerVersion = this.timerVersion;
    this.timer = this.scheduler.schedule(() => {
      if (timerVersion !== this.timerVersion) return;
      this.timer = null;
      void this.poll();
    }, delay);
  }

  private poll(): Promise<void> {
    const workspace = this.workspace;
    const fileId = this.fileId;
    const generation = this.generation;
    if (!workspace || !fileId || !this.visible || !this.shouldPoll()) return Promise.resolve();
    if (this.statusFlight?.generation === generation) return this.statusFlight.pending;
    return this.startStatusRead(workspace, fileId, generation);
  }

  private startStatusRead(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    generation: number
  ): Promise<void> {
    const flight: StatusFlight = { generation, pending: Promise.resolve() };
    this.statusFlight = flight;
    if (this.result?.state === 'WORKER_UNAVAILABLE' && !this.awaitingRegisteredJob()) this.unavailableChecks += 1;
    flight.pending = this.readStatus(workspace, fileId, generation, flight);
    return flight.pending;
  }

  private async readStatus(
    workspace: ActiveCollaborationWorkspace,
    fileId: string,
    generation: number,
    flight: StatusFlight
  ): Promise<void> {
    try {
      const result = await this.port.status(workspace, fileId, this.sourceSelection());
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      await this.applyObserved(result);
    } catch (error) {
      if (!this.isCurrent(generation, workspace.projectId, fileId)) return;
      this.error = error;
      if (
        isWorkspaceSessionInvalid(error)
        || (error instanceof ApiError && (
          error.status === 401 || error.status === 403
          || error.code === 'HTTP_401' || error.code === 'HTTP_403'
          || error.code === 'BIM_LW_SOURCE_CHANGED'
        ))
      ) this.automaticChecksBlocked = true;
      this.schedulePoll();
    } finally {
      if (this.statusFlight === flight) this.statusFlight = null;
    }
  }

  private cancelPoll(): void {
    this.timerVersion += 1;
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

function sourceChanged(): ApiError {
  return new ApiError('BIM_LW_SOURCE_CHANGED', '文件版本已变化，请返回列表后重新打开模型');
}

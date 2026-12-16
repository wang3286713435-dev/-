import { ApiError } from './api';
import type {
  WorkspaceRenewalCoordinatorOptions,
  WorkspaceRenewalResult
} from './project-workspace-renewal.spec';

const DEFAULT_DRAIN_TIMEOUT_MS = 15_000;

/** Drains operations before revalidation; it never retries an application write. */
export class ProjectWorkspaceRenewalCoordinator {
  private activeOperations = 0;
  private drainWaiters: Array<(outcome: 'drained' | 'timeout') => void> = [];
  private pending: Promise<WorkspaceRenewalResult> | null = null;
  private closed = false;
  private failure: WorkspaceRenewalResult | null = null;

  constructor(private readonly options: WorkspaceRenewalCoordinatorOptions) {}

  renew(): Promise<WorkspaceRenewalResult> {
    if (this.pending) return this.pending;
    if (!this.current()) return Promise.resolve({ ok: false, code: 'SCOPE_CHANGED' });
    let pending!: Promise<WorkspaceRenewalResult>;
    pending = (async () => {
      this.options.onPending(true);
      try {
        return await this.performRenewal();
      } finally {
        if (this.pending === pending) this.pending = null;
        this.options.onPending(false);
      }
    })();
    this.pending = pending;
    return pending;
  }

  async run<T>(operation: () => Promise<T>): Promise<T> {
    if (!this.current()) throw scopeChanged();
    if (this.pending || this.options.isRenewalDue() || this.hasTransientFailure()) {
      const result = await (this.pending ?? this.renew());
      if (!result.ok) throw failureError(result);
    } else if (this.failure && !this.failure.ok) {
      throw failureError(this.failure);
    }
    if (!this.current()) throw scopeChanged();
    this.activeOperations += 1;
    try {
      const result = await operation();
      if (!this.current()) throw scopeChanged();
      return result;
    } finally {
      this.activeOperations -= 1;
      if (this.activeOperations === 0) this.releaseDrain();
    }
  }

  invalidate(): void {
    this.closed = true;
    this.releaseDrain();
  }

  private async performRenewal(): Promise<WorkspaceRenewalResult> {
    try {
      if (this.activeOperations > 0) {
        const drained = await this.waitForDrain();
        if (drained === 'timeout') {
          if (!this.current()) return { ok: false, code: 'SCOPE_CHANGED' };
          const result: WorkspaceRenewalResult = {
            ok: false,
            code: 'TIMEOUT',
            cause: new ApiError(
              'COLLAB_WORKSPACE_RENEWAL_TIMEOUT',
              '项目访问凭据更新超时，已保留当前文件，请重新检查后继续。'
            )
          };
          this.failure = result;
          return result;
        }
      }
      if (!this.current()) return { ok: false, code: 'SCOPE_CHANGED' };
      const result = await this.options.renew();
      if (!this.current()) return { ok: false, code: 'SCOPE_CHANGED' };
      this.failure = result.ok ? null : result;
      return result;
    } catch (cause) {
      const result = { ok: false, code: 'REQUEST_FAILED', cause } as const;
      this.failure = result;
      return result;
    }
  }

  private waitForDrain(): Promise<'drained' | 'timeout'> {
    const timeoutMs = this.options.drainTimeoutMs ?? DEFAULT_DRAIN_TIMEOUT_MS;
    const schedule = this.options.schedule ?? defaultSchedule;
    const cancel = this.options.cancel ?? defaultCancel;
    return new Promise((resolve) => {
      let settled = false;
      let timer: unknown;
      const finish = (outcome: 'drained' | 'timeout') => {
        if (settled) return;
        settled = true;
        if (timer !== undefined) cancel(timer);
        const index = this.drainWaiters.indexOf(finish);
        if (index >= 0) this.drainWaiters.splice(index, 1);
        resolve(outcome);
      };
      this.drainWaiters.push(finish);
      if (Number.isFinite(timeoutMs) && timeoutMs >= 0) {
        timer = schedule(() => finish('timeout'), timeoutMs);
      }
    });
  }

  private hasTransientFailure(): boolean {
    return this.failure !== null
      && !this.failure.ok
      && (this.failure.code === 'REQUEST_FAILED' || this.failure.code === 'TIMEOUT');
  }

  private current(): boolean { return !this.closed && this.options.isCurrent(); }

  private releaseDrain(): void {
    const waiters = this.drainWaiters;
    this.drainWaiters = [];
    waiters.forEach((resolve) => resolve('drained'));
  }
}

function defaultSchedule(callback: () => void, delay: number): unknown {
  return globalThis.setTimeout(callback, delay);
}

function defaultCancel(handle: unknown): void {
  globalThis.clearTimeout(handle as ReturnType<typeof setTimeout>);
}

function scopeChanged(): ApiError {
  return new ApiError('COLLAB_SESSION_STALE', '项目或登录状态已变化，已停止旧操作。');
}

function failureError(result: Extract<WorkspaceRenewalResult, { ok: false }>): Error {
  return result.cause instanceof Error ? result.cause
    : new ApiError('COLLAB_WORKSPACE_RENEWAL_FAILED', '项目访问凭据更新失败，请重新检查后继续。');
}

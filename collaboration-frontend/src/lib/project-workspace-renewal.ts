import { ApiError } from './api';
import type {
  WorkspaceRenewalCoordinatorOptions,
  WorkspaceRenewalResult
} from './project-workspace-renewal.spec';

/** Drains operations before revalidation; it never retries an application write. */
export class ProjectWorkspaceRenewalCoordinator {
  private activeOperations = 0;
  private drainWaiters: Array<() => void> = [];
  private pending: Promise<WorkspaceRenewalResult> | null = null;
  private closed = false;
  private failure: WorkspaceRenewalResult | null = null;

  constructor(private readonly options: WorkspaceRenewalCoordinatorOptions) {}

  renew(): Promise<WorkspaceRenewalResult> {
    if (this.pending) return this.pending;
    if (!this.current()) return Promise.resolve({ ok: false, code: 'SCOPE_CHANGED' });
    this.options.onPending(true);
    const pending = this.performRenewal().finally(() => {
      if (this.pending === pending) this.pending = null;
      this.options.onPending(false);
    });
    this.pending = pending;
    return pending;
  }

  async run<T>(operation: () => Promise<T>): Promise<T> {
    if (!this.current()) throw scopeChanged();
    if (this.pending || this.options.isRenewalDue()) {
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
        await new Promise<void>((resolve) => this.drainWaiters.push(resolve));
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

  private current(): boolean { return !this.closed && this.options.isCurrent(); }

  private releaseDrain(): void {
    const waiters = this.drainWaiters;
    this.drainWaiters = [];
    waiters.forEach((resolve) => resolve());
  }
}

function scopeChanged(): ApiError {
  return new ApiError('COLLAB_SESSION_STALE', '项目或登录状态已变化，已停止旧操作。');
}

function failureError(result: Extract<WorkspaceRenewalResult, { ok: false }>): Error {
  return result.cause instanceof Error ? result.cause
    : new ApiError('COLLAB_WORKSPACE_RENEWAL_FAILED', '项目访问凭据更新失败，请重新检查后继续。');
}

import { validateFileBrowserPage } from '@/api/file-manager-read';
import { ApiError } from '@/lib/api';
import { isWorkspaceSessionInvalid } from '@/lib/session';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { FileBrowserPage, FileBrowserReadPort } from '@/types/file-manager';
import { fileBrowserQueryKey, updateFileBrowserQuery, type FileBrowserQuery } from './file-browser-state';

const PREFETCH_LIMIT = 3;
const PREFETCH_TTL_MS = 15_000;

export type FileFolderPrefetchOptions = {
  scheduleIdle?: (callback: () => void) => () => void;
  canPrefetch?: () => boolean;
  now?: () => number;
};

/** One page-local idle lane. Only a real directory navigation can consume a snapshot. */
export class FileFolderPrefetch {
  private readonly snapshots = new Map<string, {
    page: FileBrowserPage;
    expiresAt: number;
  }>();
  private active: {
    key: string;
    abort: AbortController;
    promise: Promise<FileBrowserPage | undefined>;
  } | undefined;
  private cancelIdle: (() => void) | undefined;
  private epoch = 0;
  private readonly scheduleIdle: NonNullable<FileFolderPrefetchOptions['scheduleIdle']>;
  private readonly canPrefetch: NonNullable<FileFolderPrefetchOptions['canPrefetch']>;
  private readonly now: () => number;

  constructor(
    private readonly port: FileBrowserReadPort,
    options: FileFolderPrefetchOptions = {}
  ) {
    this.scheduleIdle = options.scheduleIdle ?? scheduleBrowserIdle;
    this.canPrefetch = options.canPrefetch ?? browserCanPrefetch;
    this.now = options.now ?? Date.now;
  }

  schedule(
    workspace: ActiveCollaborationWorkspace,
    query: FileBrowserQuery,
    page: FileBrowserPage
  ): void {
    if (query.page !== 1 || query.keyword || query.fileKind
        || page.location.directoryId !== query.directoryId || !this.canPrefetch()) return;
    const each = new Set<string>();
    for (const { access } of page.directories) {
      const { identity } = access;
      if (identity.directoryId && identity.directoryId !== query.directoryId
          && identity.parentId === query.directoryId && access.allowedActions.includes('VIEW')) {
        each.add(identity.directoryId);
        if (each.size === PREFETCH_LIMIT) break;
      }
    }
    const pending = [...each];
    const epoch = this.epoch;
    const scheduleNext = () => {
      if (!pending.length || !this.canPrefetch() || epoch !== this.epoch) return;
      this.cancelIdle = this.scheduleIdle(() => {
        if (epoch !== this.epoch) return;
        this.cancelIdle = undefined;
        if (!this.canPrefetch() || !this.workspaceIsLive(workspace)) return;

        const target = updateFileBrowserQuery(query, { directoryId: pending.shift()! });
        const key = fileBrowserQueryKey(target);
        const abort = new AbortController();
        const promise = this.read(workspace, target, abort.signal);
        this.active = { key, abort, promise };
        void promise.then((result) => {
          if (this.active?.promise === promise) this.active = undefined;
          if (epoch !== this.epoch || abort.signal.aborted) return;
          if (result) {
            this.snapshots.set(key, { page: result, expiresAt: this.now() + PREFETCH_TTL_MS });
          }
          scheduleNext();
        });
      });
    };
    scheduleNext();
  }

  take(workspace: ActiveCollaborationWorkspace, query: FileBrowserQuery | undefined): {
    page?: FileBrowserPage;
    pending?: Promise<FileBrowserPage | undefined>;
  } {
    const key = query && this.workspaceIsLive(workspace) ? fileBrowserQueryKey(query) : undefined;
    const snapshot = key ? this.snapshots.get(key) : undefined;
    const active = key && key === this.active?.key ? this.active : undefined;
    this.epoch += 1;
    this.cancelIdle?.();
    this.cancelIdle = undefined;
    this.snapshots.clear();
    if (!active) {
      this.active?.abort.abort();
      this.active = undefined;
    }
    return {
      page: snapshot && snapshot.expiresAt > this.now() ? snapshot.page : undefined,
      pending: active?.promise
    };
  }

  invalidate(): void {
    this.epoch += 1;
    this.cancelIdle?.();
    this.cancelIdle = undefined;
    this.active?.abort.abort();
    this.active = undefined;
    this.snapshots.clear();
  }

  private async read(
    workspace: ActiveCollaborationWorkspace,
    query: FileBrowserQuery,
    signal: AbortSignal
  ): Promise<FileBrowserPage | undefined> {
    try {
      const page = await this.port.readPage(workspace, query, signal);
      if (!signal.aborted && this.workspaceIsLive(workspace)) {
        return validateFileBrowserPage(workspace, query, page);
      }
    } catch (error) {
      if (!signal.aborted && (isWorkspaceSessionInvalid(error)
          || (error instanceof ApiError && [401, 403].includes(error.status)))) {
        this.invalidate();
      }
      // Prefetch is an optimization. The next foreground request owns failures and auth feedback.
    }
  }

  private workspaceIsLive(workspace: ActiveCollaborationWorkspace): boolean {
    return Date.parse(workspace.expiresAt) > this.now();
  }
}

function browserCanPrefetch(): boolean {
  return typeof window !== 'undefined' && typeof window.setTimeout === 'function'
    && typeof document !== 'undefined' && !document.hidden
    && !(window.navigator as (Navigator & { connection?: { saveData?: boolean } }) | undefined)
      ?.connection?.saveData;
}

function scheduleBrowserIdle(callback: () => void): () => void {
  if (typeof window.requestIdleCallback === 'function') {
    const id = window.requestIdleCallback(callback);
    return () => window.cancelIdleCallback?.(id);
  }
  const id = window.setTimeout(callback, 180);
  return () => window.clearTimeout(id);
}

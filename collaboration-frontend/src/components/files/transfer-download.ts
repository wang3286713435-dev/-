export type ProjectDownloadTarget = {
  fileId: string;
  name: string;
  revisionId?: string | null;
  requestRevisionId?: string | null;
};

export type ProjectDownloadRow = {
  id: string;
  name: string;
  status: 'PREPARING' | 'HANDED_OFF' | 'FAILED';
  detail?: string;
};

type DownloadPort = {
  issue: (target: ProjectDownloadTarget, idempotencyKey: string) => Promise<string | { url: string; detail: string }>;
  handoff: (url: string) => void;
  isCurrent: () => boolean;
  errorText?: (error: unknown) => string;
};

export class ProjectDownloadQueue {
  rows: ProjectDownloadRow[] = [];
  private generation = 0;
  private keys = new Map<string, string>();

  constructor(private readonly port: DownloadPort) {}

  isPreparing(target: Pick<ProjectDownloadTarget, 'fileId' | 'revisionId'>): boolean {
    return this.rows.some(row => row.id === downloadKey(target) && row.status === 'PREPARING');
  }

  async request(target: ProjectDownloadTarget): Promise<boolean> {
    if (!target.fileId || !this.port.isCurrent() || this.isPreparing(target)) return false;
    const id = downloadKey(target);
    const generation = this.generation;
    const isCurrent = () => generation === this.generation && this.port.isCurrent();
    const key = this.keys.get(id) ?? (typeof globalThis.crypto?.randomUUID === 'function'
      ? globalThis.crypto.randomUUID() : `collab-download-${Date.now()}-${Math.random().toString(36).slice(2)}`);
    this.keys.set(id, key);
    this.rows = [{ id, name: target.name, status: 'PREPARING' }, ...this.rows.filter(row => row.id !== id)];
    this.trimHistory();
    try {
      const decision = await this.port.issue(target, key);
      if (!isCurrent()) return false;
      this.port.handoff(typeof decision === 'string' ? decision : decision.url);
      this.setOutcome(id, 'HANDED_OFF', typeof decision === 'string' ? undefined : decision.detail);
      this.keys.delete(id);
      return true;
    } catch (error) {
      if (isCurrent()) this.setOutcome(id, 'FAILED', this.port.errorText?.(error) ?? '未能准备下载，请重试。');
      return false;
    }
  }

  reset(): void {
    this.generation++;
    this.keys.clear();
    this.rows = [];
  }

  private setOutcome(id: string, status: 'HANDED_OFF' | 'FAILED', detail?: string): void {
    this.rows = this.rows.map(row => row.id === id ? { ...row, status, detail } : row);
    this.trimHistory();
  }

  private trimHistory(): void {
    let settled = 0;
    this.rows = this.rows.filter((row) => {
      if (row.status === 'PREPARING' || settled++ < 24) return true;
      this.keys.delete(row.id);
      return false;
    });
  }
}

function downloadKey(target: Pick<ProjectDownloadTarget, 'fileId' | 'revisionId'>): string {
  return JSON.stringify([target.fileId, target.revisionId ?? null]);
}

/** Decision URLs are verified before being handed to the native downloader. */
export function handoffFileDownload(url: string): void {
  const link = document.createElement('a');
  link.href = url;
  link.download = '';
  if (!url.startsWith('/')) {
    link.target = '_blank';
    link.rel = 'noopener noreferrer';
  }
  link.hidden = true;
  document.body.append(link);
  try { link.click(); } finally { link.remove(); }
}

export function browserDownloadDecision(decision: {
  downloadUrl: string;
  mode: 'DIRECT' | 'DIRECT_AND_WARMING' | 'CACHE_READY';
}): { url: string; detail: string } {
  return {
    url: decision.downloadUrl,
    detail: decision.mode === 'CACHE_READY' ? '下载通道：高速缓存'
      : decision.mode === 'DIRECT_AND_WARMING' ? '下载通道：公司受控源，平台正在准备后续缓存'
      : '下载通道：公司受控源'
  };
}

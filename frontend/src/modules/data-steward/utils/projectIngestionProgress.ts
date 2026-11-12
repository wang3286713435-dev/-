/** Presentation input only. HTTP contracts are adapted by the owning page. */
export interface ProjectIngestionDeferred {
  available: boolean;
  deferredFiles: number | null;
  reasons: { reasonCode: string; files: number; nextRetryAt: string | null }[];
  nextRetryAt: string | null;
}

export interface ProjectIngestionSnapshot {
  runId: string;
  projectId: string | number;
  generation: string | number;
  state: string;
  phase: string;
  discoveryComplete: boolean;
  discoveredFiles: number;
  totalFiles: number | null;
  verifiedFiles: number;
  discoveredBytes: number;
  totalBytes: number | null;
  verifiedBytes: number;
  waitingFiles: number;
  failedFiles: number;
  excludedFiles: number;
  updatedAt: string | null;
  lastError?: string | null;
  deferred?: ProjectIngestionDeferred | null;
}

export interface ProjectIngestionDisplayOptions {
  stale?: boolean;
  loadError?: string | null;
}

export function buildProjectIngestionProgress(
  snapshot: ProjectIngestionSnapshot,
  options: ProjectIngestionDisplayOptions = {}
) {
  const valid = validCounters(snapshot);
  const known = valid && snapshot.discoveryComplete;
  const deferred = deferredView(snapshot.deferred);
  const completed = known && snapshot.state === 'COMPLETED'
    && snapshot.totalFiles !== null && snapshot.totalBytes !== null
    && snapshot.verifiedFiles === snapshot.totalFiles && snapshot.verifiedBytes === snapshot.totalBytes
    && snapshot.waitingFiles === 0 && snapshot.failedFiles === 0
    && (snapshot.deferred == null || deferred.files === 0);
  const empty = known && snapshot.totalFiles === 0 && snapshot.totalBytes === 0
    && snapshot.discoveredFiles === 0 && snapshot.excludedFiles === 0;
  const stale = options.stale === true || Boolean(options.loadError);
  const filePercentage = known ? percentage(snapshot.verifiedFiles, snapshot.totalFiles) : null;
  return {
    valid,
    completed,
    empty,
    stale,
    deferred,
    stateLabel: snapshot.state === 'QUEUED' && valid && (snapshot.discoveredFiles > 0 || known)
      ? '等待继续处理'
      : snapshot.state === 'COMPLETED' && !completed ? '等待结果确认'
      : STATE_LABELS[snapshot.state] ?? '状态待确认',
    inventoryNotice: valid && !known && ['DISCOVER', 'INVENTORY', 'DISCOVERING'].includes(snapshot.phase)
      ? '先清点并校验目录，再上传到对象存储；扫描期间可用数为 0 属于正常阶段。' : '',
    notice: !valid ? '进度数据暂不一致，等待重新核对。'
      : stale ? `状态尚未更新，以下为最近一次已确认的进度。${options.loadError || ''}` : '',
    tone: (!valid ? 'danger' : stale || snapshot.failedFiles > 0 ? 'warning'
      : completed ? 'success' : 'info') as 'danger' | 'warning' | 'success' | 'info',
    files: {
      percentage: filePercentage,
      percentageLabel: !valid ? '进度待核对' : known && snapshot.totalFiles === 0 ? '本轮无文件'
        : filePercentage === null ? '总量待确认'
          : `${filePercentage.toLocaleString('zh-CN', { maximumFractionDigits: 1 })}%`,
      description: !valid ? '文件进度待核对' : known
        ? `已验证可用 ${formatCount(snapshot.verifiedFiles)} / ${formatCount(snapshot.totalFiles!)} 个文件`
        : `已验证可用 ${formatCount(snapshot.verifiedFiles)} 个文件，总量待确认`
    },
    bytes: {
      percentage: known ? percentage(snapshot.verifiedBytes, snapshot.totalBytes) : null,
      description: !valid ? '数据量待核对'
        : known && snapshot.totalBytes === 0 && snapshot.totalFiles !== 0
          ? '本轮文件均为 0 B，以文件数核对进度'
          : known ? `已验证 ${formatBytes(snapshot.verifiedBytes)} / ${formatBytes(snapshot.totalBytes!)}`
            : `已验证 ${formatBytes(snapshot.verifiedBytes)}，总量待确认`
    },
    discoveryText: !valid ? '等待服务器重新核对文件清单' : empty ? '扫描完成，目录为空' : known && snapshot.totalFiles === 0
      ? `扫描完成，本轮没有待接入文件；已按规则排除 ${snapshot.excludedFiles.toLocaleString('zh-CN')} 个`
      : known ? '文件清单已确定'
      : snapshot.state === 'RUNNING' && !stale
        ? `正在清点目录，已发现 ${snapshot.discoveredFiles.toLocaleString('zh-CN')} 个条目`
        : `已发现 ${snapshot.discoveredFiles.toLocaleString('zh-CN')} 个目录条目，文件清单尚未确定`
  };
}

const DEFERRED_LABELS: Record<string, string> = {
  CAPACITY_LIMIT: '超过当前处理上限', LARGE_FILE_BUSY: '等待大文件处理资源',
  SOURCE_NOT_STABLE: '等待源文件稳定', RETRY_PENDING: '等待处理重试'
};

function deferredView(summary: ProjectIngestionDeferred | null | undefined) {
  const valid = summary?.available === true && typeof summary.deferredFiles === 'number'
    && isCount(summary.deferredFiles) && Array.isArray(summary.reasons) && summary.reasons.length <= 4
    && new Set(summary.reasons.map(reason => reason.reasonCode)).size === summary.reasons.length
    && summary.reasons.every(reason => Object.prototype.hasOwnProperty.call(DEFERRED_LABELS, reason.reasonCode)
      && isCount(reason.files) && reason.files > 0 && validRetryTime(reason.nextRetryAt))
    && summary.reasons.reduce((total, reason) => total + reason.files, 0) === summary.deferredFiles
    && validRetryTime(summary.nextRetryAt);
  return {
    files: valid ? summary.deferredFiles : null,
    notice: valid ? '' : '暂缓处理数量待确认',
    reasons: valid ? summary.reasons.map(reason => ({
      label: DEFERRED_LABELS[reason.reasonCode], files: reason.files, nextRetryLabel: retryLabel(reason.nextRetryAt)
    })) : [],
    nextRetryLabel: valid ? retryLabel(summary.nextRetryAt) : ''
  };
}

function validRetryTime(value: string | null): boolean {
  return value === null || typeof value === 'string' && Number.isFinite(Date.parse(value));
}

function retryLabel(value: string | null): string {
  return value === null ? '' : `下次重试：${new Date(value).toLocaleString('zh-CN', { hour12: false })}`;
}

const STATE_LABELS: Record<string, string> = {
  QUEUED: '等待接入', RUNNING: '正在接入', PAUSING: '正在暂停', PAUSED: '已暂停',
  RESUMING: '正在恢复', BLOCKED: '等待恢复', COMPLETED: '本轮已完成',
  COMPLETED_WITH_ERRORS: '部分完成', FAILED: '接入失败', CANCELLING: '正在取消', CANCELLED: '已取消',
  DISCOVERING: '正在发现文件', WAITING_SOURCE_STABILITY: '等待文件稳定',
  OBJECTIFYING: '正在存入对象存储', VERIFYING: '正在核对入库结果'
};

function validCounters(snapshot: ProjectIngestionSnapshot): boolean {
  const counters = [snapshot.discoveredFiles, snapshot.verifiedFiles, snapshot.discoveredBytes,
    snapshot.verifiedBytes, snapshot.waitingFiles, snapshot.failedFiles, snapshot.excludedFiles];
  if (!counters.every(isCount)
    || (snapshot.totalFiles !== null && !isCount(snapshot.totalFiles))
    || (snapshot.totalBytes !== null && !isCount(snapshot.totalBytes))) return false;
  if (snapshot.discoveryComplete && (snapshot.totalFiles === null || snapshot.totalBytes === null)) return false;
  if (snapshot.totalFiles === 0 && snapshot.totalBytes !== null && snapshot.totalBytes > 0) return false;
  if (snapshot.verifiedFiles > snapshot.discoveredFiles || snapshot.verifiedBytes > snapshot.discoveredBytes) return false;
  if (snapshot.totalFiles !== null && snapshot.verifiedFiles + snapshot.waitingFiles
    + snapshot.failedFiles > snapshot.totalFiles) return false;
  if (snapshot.totalBytes !== null && snapshot.verifiedBytes > snapshot.totalBytes) return false;
  return true;
}

function isCount(value: number): boolean {
  return Number.isSafeInteger(value) && value >= 0;
}

function percentage(current: number, total: number | null): number | null {
  return total === null || total === 0 ? null : Math.floor(current / total * 1000) / 10;
}

function formatCount(value: number): string {
  return value.toLocaleString('zh-CN');
}

function formatBytes(value: number): string {
  if (value < 1024) return `${formatCount(value)} B`;
  const units = ['KiB', 'MiB', 'GiB', 'TiB', 'PiB'];
  let scaled = value / 1024;
  let index = 0;
  while (scaled >= 1024 && index < units.length - 1) {
    scaled /= 1024;
    index += 1;
  }
  return `${scaled.toLocaleString('zh-CN', { maximumFractionDigits: 2 })} ${units[index]}`;
}

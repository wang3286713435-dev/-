import type { TransferDownloadRow, TransferUploadRow, TransferUploadStatus } from './transfer-center-types';

const uploadLabels: Record<TransferUploadStatus, string> = {
  QUEUED: '排队中',
  PREPARING: '正在准备',
  UPLOADING: '正在上传',
  VERIFYING: '正在确认',
  AWAITING_CONFIRMATION: '等待核对',
  VERIFY_PENDING: '已入库，待核对版本',
  TARGET_REQUIRES_CONFIRMATION: '需重新确认目录',
  AVAILABLE: '已可用',
  FAILED: '失败',
  SKIPPED: '已跳过',
  CANCELLED: '已取消',
  PAUSED: '已暂停',
  WAITING_FOR_CONFLICT: '待处理同名文件'
};

export function uploadStateLabel(status: TransferUploadStatus): string {
  return uploadLabels[status];
}

export function isUploadPending({ status, canRetry }: TransferUploadRow): boolean {
  if (status === 'AWAITING_CONFIRMATION') return canRetry !== false;
  return !['AVAILABLE', 'FAILED', 'SKIPPED', 'CANCELLED', 'VERIFY_PENDING'].includes(status);
}

export function downloadStateLabel(status: TransferDownloadRow['status']): string {
  return ({ PREPARING: '准备下载', HANDED_OFF: '已交给浏览器', FAILED: '准备失败' })[status];
}

/** A checked server confirmation is a distinct phase, even when all bytes were sent. */
export function uploadPercent(item: TransferUploadRow): number | null {
  const value = item.progress;
  return item.status === 'UPLOADING'
    && typeof value === 'number' && Number.isFinite(value) && value >= 0 && value <= 100
    ? Math.floor(value)
    : null;
}

export type UploadRing =
  | { kind: 'idle'; label: string }
  | { kind: 'pending'; label: string }
  | { kind: 'progress'; value: number; label: string };

export function describeUploadRing(items: readonly TransferUploadRow[]): UploadRing {
  const active = items.find(({ status }) => status === 'UPLOADING');
  if (active) {
    const value = uploadPercent(active);
    if (value !== null) return { kind: 'progress', value, label: `${active.name} 上传 ${value}%` };
    return { kind: 'pending', label: `${active.name} 正在上传` };
  }
  const working = items.find(({ status }) => status === 'PREPARING' || status === 'VERIFYING');
  if (working) return { kind: 'pending', label: `${working.name} ${uploadStateLabel(working.status)}` };
  return { kind: 'idle', label: '上传队列' };
}

export type BimProgressFreshness = 'FRESH' | 'PROCESSING' | 'STALE';

export interface BimConversionProgressSource {
  state?: unknown;
  phase?: unknown;
  progressBasisPoints?: unknown;
  completedUnits?: unknown;
  totalUnits?: unknown;
  loadedBytes?: unknown;
  totalBytes?: unknown;
  progressUpdatedAt?: unknown;
  progressStaleAfterMs?: unknown;
}

export interface BimProgressPresentation {
  phase: string;
  label: string;
  determinate: boolean;
  percent: number | null;
  detail: string;
  freshness: BimProgressFreshness;
  updatedAt: string | null;
}

const PHASE_LABELS: Readonly<Record<string, string>> = {
  QUEUED: '等待轻量化 Worker 领取',
  RUNNING: '正在转换模型',
  DOWNLOADING_SOURCE: '正在下载模型源文件',
  CONVERTING: '正在生成轻量化几何包',
  VALIDATING: '正在校验转换结果',
  UPLOADING_ARTIFACTS: '正在上传轻量化产物',
  PUBLISHING_READY: '正在发布可预览版本',
  READY: '模型已就绪',
  FAILED: '模型轻量化失败'
};

const numberFormatter = new Intl.NumberFormat('zh-CN');

export function presentBimConversionProgress(
  source: BimConversionProgressSource,
  now = Date.now()
): BimProgressPresentation {
  const phase = knownPhase(source.phase)
    ?? knownPhase(source.state)
    ?? 'QUEUED';
  const progress = readProgress(source);
  const updatedAt = validTimestamp(source.progressUpdatedAt);
  const freshness = readFreshness(source, updatedAt, now);
  let detail = progress.detail;
  if (freshness === 'STALE') {
    detail = '进度暂未更新，任务状态仍由服务器确认';
  } else if (freshness === 'PROCESSING' && !progress.determinate) {
    detail = '仍在处理';
  }

  return {
    phase,
    label: PHASE_LABELS[phase] ?? '正在处理模型',
    determinate: progress.determinate,
    percent: progress.percent,
    detail,
    freshness,
    updatedAt
  };
}

function readProgress(source: BimConversionProgressSource): {
  determinate: boolean;
  percent: number | null;
  detail: string;
} {
  const units = validPair(source.completedUnits, source.totalUnits);
  const bytes = validPair(source.loadedBytes, source.totalBytes);
  const basisPoints = validInteger(source.progressBasisPoints, 0, 10_000);
  const percent = basisPoints !== null
    ? basisPoints / 100
    : units !== null
      ? roundPercent(units.completed, units.total)
      : bytes !== null
        ? roundPercent(bytes.completed, bytes.total)
        : null;
  if (percent === null) {
    return {
      determinate: false,
      percent: null,
      detail: '正在读取最新进度'
    };
  }
  return {
    determinate: true,
    percent,
    detail: units !== null
      ? `${numberFormatter.format(units.completed)} / ${numberFormatter.format(units.total)}`
      : bytes !== null
        ? `${formatBytes(bytes.completed)} / ${formatBytes(bytes.total)}`
        : `${formatPercent(percent)}%`
  };
}

function readFreshness(
  source: BimConversionProgressSource,
  updatedAt: string | null,
  now: number
): BimProgressFreshness {
  if (updatedAt === null) return 'FRESH';
  const age = Math.max(0, now - Date.parse(updatedAt));
  const staleAfterMs = validInteger(
    source.progressStaleAfterMs,
    8_001,
    24 * 60 * 60 * 1000
  );
  if (staleAfterMs !== null && age > staleAfterMs) return 'STALE';
  if (age > 8_000) return 'PROCESSING';
  return 'FRESH';
}

function knownPhase(value: unknown): string | null {
  if (typeof value !== 'string') return null;
  return Object.hasOwn(PHASE_LABELS, value) ? value : null;
}

function validPair(
  completedValue: unknown,
  totalValue: unknown
): { completed: number; total: number } | null {
  const completed = validInteger(completedValue, 0, Number.MAX_SAFE_INTEGER);
  const total = validInteger(totalValue, 1, Number.MAX_SAFE_INTEGER);
  if (completed === null || total === null || completed > total) return null;
  return { completed, total };
}

function validInteger(value: unknown, min: number, max: number): number | null {
  return Number.isSafeInteger(value) && Number(value) >= min && Number(value) <= max
    ? Number(value)
    : null;
}

function validTimestamp(value: unknown): string | null {
  return typeof value === 'string' && Number.isFinite(Date.parse(value))
    ? value
    : null;
}

function roundPercent(completed: number, total: number): number {
  return Math.round((completed / total) * 10_000) / 100;
}

function formatPercent(value: number): string {
  return Number.isInteger(value) ? String(value) : value.toFixed(2).replace(/0+$/, '');
}

function formatBytes(value: number): string {
  if (value < 1024) return `${value} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let amount = value / 1024;
  let index = 0;
  while (amount >= 1024 && index < units.length - 1) {
    amount /= 1024;
    index += 1;
  }
  const digits = amount >= 100 ? 0 : amount >= 10 ? 1 : 2;
  return `${amount.toFixed(digits)} ${units[index]}`;
}

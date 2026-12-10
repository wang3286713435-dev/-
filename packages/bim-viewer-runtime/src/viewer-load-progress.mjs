const PHASE_ORDER = Object.freeze([
  'CREATING_SESSION',
  'DOWNLOADING_GEOMETRY',
  'PARSING_COMPONENTS',
  'BUILDING_INDEXES',
  'RENDERING',
  'READY',
  'FAILED',
]);

const PHASE_INDEX = new Map(PHASE_ORDER.map((phase, index) => [phase, index]));

export function createViewerLoadProgressState(generation) {
  return Object.freeze({
    generation: requireGeneration(generation),
    phase: 'CREATING_SESSION',
    progressBasisPoints: null,
    loadedBytes: null,
    totalBytes: null,
    completedUnits: null,
    totalUnits: null,
    progressUpdatedAt: null,
    terminal: false,
  });
}

export function applyViewerLoadProgress(state, event) {
  if (!state || typeof state !== 'object' || !event || typeof event !== 'object') {
    return state;
  }
  if (event.generation !== state.generation || state.terminal) return state;
  const nextIndex = PHASE_INDEX.get(event.phase);
  const currentIndex = PHASE_INDEX.get(state.phase);
  if (nextIndex === undefined || nextIndex < currentIndex) return state;

  const totalBytes = optionalPositiveInteger(event.totalBytes);
  const loadedBytes = optionalNonNegativeInteger(event.loadedBytes);
  const completedUnits = optionalNonNegativeInteger(event.completedUnits);
  const totalUnits = optionalPositiveInteger(event.totalUnits);
  const memberProgress = normalizeMemberProgress(event.memberProgress);
  const progressBasisPoints = resolveProgressBasisPoints({
    phase: event.phase,
    progressBasisPoints: event.progressBasisPoints,
    loadedBytes,
    totalBytes,
    completedUnits,
    totalUnits,
    memberProgress,
  });
  if (
    nextIndex === currentIndex
    && state.progressBasisPoints !== null
    && (progressBasisPoints === null || progressBasisPoints < state.progressBasisPoints)
  ) return state;

  return Object.freeze({
    generation: state.generation,
    phase: event.phase,
    progressBasisPoints,
    loadedBytes,
    totalBytes,
    completedUnits,
    totalUnits,
    ...(memberProgress ? { memberProgress } : {}),
    progressUpdatedAt:
      typeof event.progressUpdatedAt === 'string' ? event.progressUpdatedAt : null,
    terminal: event.phase === 'READY' || event.phase === 'FAILED',
  });
}

export function presentViewerLoadProgress(state) {
  const labels = {
    CREATING_SESSION: '正在建立安全会话',
    DOWNLOADING_GEOMETRY: '正在下载几何包',
    PARSING_COMPONENTS: '正在解析模型构件',
    BUILDING_INDEXES: '正在建立构件索引',
    RENDERING: '正在完成首帧渲染',
    READY: '模型已可交互',
    FAILED: '模型加载失败',
  };
  return Object.freeze({
    label: state.memberProgress && state.phase === 'PARSING_COMPONENTS'
      ? state.memberProgress.activity === 'parsing' ? `正在解析${state.memberProgress.activeName}` : '正在校验专业数据'
      : state.memberProgress && state.phase === 'DOWNLOADING_GEOMETRY' ? '正在下载专业模型' : labels[state.phase] || '正在准备模型',
    detail: progressDetail(state),
    progressBasisPoints: Number.isSafeInteger(state.progressBasisPoints)
      ? state.progressBasisPoints
      : null,
    terminal: Boolean(state.terminal),
  });
}

function progressDetail(state) {
  if(state.memberProgress && state.phase === 'PARSING_COMPONENTS') {
    return `已载入 ${state.completedUnits ?? 0}/${state.totalUnits ?? '—'} 个专业`;
  }
  if (
    state.phase === 'DOWNLOADING_GEOMETRY'
    && Number.isSafeInteger(state.loadedBytes)
  ) {
    const loaded = formatMegabytes(state.loadedBytes);
    if (Number.isSafeInteger(state.totalBytes) && state.totalBytes > 0) {
      const percent = Math.round((state.progressBasisPoints || 0) / 100);
      const units=state.memberProgress ? ` · 已载入 ${state.completedUnits ?? 0}/${state.totalUnits ?? '—'} 个专业`
        +(state.memberProgress.activity==='parsing'?` · 解析${state.memberProgress.activeName}`:'') : '';
      return `${loaded} / ${formatMegabytes(state.totalBytes)} · ${percent}%${units}`;
    }
    return `已读取 ${loaded}`;
  }
  if (
    Number.isSafeInteger(state.completedUnits)
    && Number.isSafeInteger(state.totalUnits)
    && state.totalUnits > 0
  ) {
    return `${state.completedUnits.toLocaleString('zh-CN')} / ${state.totalUnits.toLocaleString('zh-CN')}`;
  }
  if (state.phase === 'READY') return '几何、构件与颜色索引已完成';
  if (state.phase === 'FAILED') return '请检查网络后重试';
  return '正在读取真实解析进度';
}

function formatMegabytes(bytes) {
  return `${(bytes / 1024 / 1024).toFixed(2)} MB`;
}

function resolveProgressBasisPoints({
  phase,
  progressBasisPoints,
  loadedBytes,
  totalBytes,
  completedUnits,
  totalUnits,
  memberProgress,
}) {
  if (phase === 'READY') return 10_000;
  if (Number.isFinite(progressBasisPoints)) {
    return Math.round(Math.min(10_000, Math.max(0, progressBasisPoints)));
  }
  if (memberProgress && phase === 'PARSING_COMPONENTS') {
    return completedUnits !== null && totalUnits !== null ? Math.round(Math.min(1,completedUnits / totalUnits)*10_000) : null;
  }
  if (loadedBytes !== null && totalBytes !== null) {
    return Math.round(Math.min(1, loadedBytes / totalBytes) * 10_000);
  }
  if (completedUnits !== null && totalUnits !== null) {
    return Math.round(Math.min(1, completedUnits / totalUnits) * 10_000);
  }
  return null;
}

function normalizeMemberProgress(value) {
  if(!value || !['preparing','parsing'].includes(value.activity))return null;
  const activeName=typeof value.activeName==='string'?value.activeName.trim():'';
  if(activeName.length>128||/[\u0000-\u001f\u007f]/.test(activeName)||(value.activity==='parsing'&&!activeName))return null;
  return Object.freeze({activeName,activity:value.activity});
}

function requireGeneration(value) {
  if (!Number.isSafeInteger(value) || value < 0) {
    throw new Error('Viewer 加载代次无效');
  }
  return value;
}

function optionalNonNegativeInteger(value) {
  return Number.isSafeInteger(value) && value >= 0 ? value : null;
}

function optionalPositiveInteger(value) {
  return Number.isSafeInteger(value) && value > 0 ? value : null;
}

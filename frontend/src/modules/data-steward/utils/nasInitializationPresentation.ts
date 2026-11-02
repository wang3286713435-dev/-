const reasons: Readonly<Record<string, string>> = {
  NAS_ROOT_IDENTITY_UNAVAILABLE: '来源身份暂不可核验，当前不能初始化。',
  NAS_ROOT_MAPPING_NOT_CANONICAL: '目录映射不符合规范，请先核查现有绑定。',
  NAS_ROOT_MAPPING_AMBIGUOUS: '存在多份可能的目录绑定，当前不能初始化。',
  NAS_PROJECT_CREATION_REQUIRED: '项目尚未入账，请选择项目负责人后初始化。',
  NAS_ROOT_REBIND_REQUIRED: '检测到目录位置变化，需要确认原项目绑定。',
  NAS_ROOT_PROJECT_OR_MAPPING_INACTIVE: '项目或目录映射已停用，当前不能初始化。',
  NAS_ROOT_PROJECT_CONFLICT: '现有项目绑定发生冲突，请先核查项目归属。',
  NAS_ROOT_SOURCE_REPLACED: '来源身份已经变化，不能复用原目录绑定。'
};

export function nasPreflightReason(code: string): string {
  return reasons[code] ?? '预检未通过，请重新发现项目或联系管理员。';
}

export function nasByteCount(bytes: number | null | undefined): string {
  if (typeof bytes !== 'number' || !Number.isSafeInteger(bytes) || bytes < 0) return '暂无数据';
  const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB', 'PiB'];
  let value = bytes;
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) { value /= 1024; unit++; }
  return `${new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2 }).format(value)} ${units[unit]}`;
}

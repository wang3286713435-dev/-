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

export function nasInitializationFailureMessage(error: unknown): string | null {
  if (!error || typeof error !== 'object' || !('code' in error) || typeof error.code !== 'string') return null;
  const messages: Readonly<Record<string, string>> = {
    NAS_METADATA_DIRECTORY_NOT_EMPTY: '所选文件夹已有文件，请选择空文件夹，或返回选择“添加已有项目”。',
    NAS_METADATA_EXISTING_CONTENT_CONFLICT: '文件夹中已有不同的项目属性文件。平台不会覆盖它，请核对文件后重新检查。',
    NAS_METADATA_SOURCE_CHANGED: '项目文件夹或属性文件已发生变化，请重新检查。',
    NAS_METADATA_SOURCE_UNAVAILABLE: '暂时无法访问 NAS，请恢复连接后重试。',
    NAS_METADATA_HELPER_UNTRUSTED: '项目属性写入服务尚未就绪，请联系管理员。',
    NAS_METADATA_UNSAFE_EXISTING_FILE: '项目属性文件不符合安全要求，请联系管理员核查。',
    NAS_METADATA_INVALID_DOCUMENT: '项目属性格式不正确，请检查名称、进度、预算和计划日期。'
  };
  return messages[error.code] ?? null;
}

export function nasByteCount(bytes: number | null | undefined): string {
  if (typeof bytes !== 'number' || !Number.isSafeInteger(bytes) || bytes < 0) return '暂无数据';
  const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB', 'PiB'];
  let value = bytes;
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) { value /= 1024; unit++; }
  return `${new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2 }).format(value)} ${units[unit]}`;
}

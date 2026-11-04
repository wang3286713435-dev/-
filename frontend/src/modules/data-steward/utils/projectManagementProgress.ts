export function projectProgressValue(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0 && value <= 100 ? value : null;
}

export function projectProgressLabel(value: unknown): string {
  const progress = projectProgressValue(value);
  return progress === null ? '未设置' : `${progress.toLocaleString('zh-CN', { maximumFractionDigits: 2 })}%`;
}

export function averageProjectProgress(values: unknown[]): number | null {
  const known = values.map(projectProgressValue).filter((value): value is number => value !== null);
  return known.length ? Math.round(known.reduce((total, value) => total + value, 0) / known.length * 10) / 10 : null;
}

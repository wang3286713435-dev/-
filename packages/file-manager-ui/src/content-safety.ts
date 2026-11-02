function record(value: unknown): Record<string, unknown> | null {
  return value !== null && typeof value === 'object'
    ? value as Record<string, unknown>
    : null;
}

/** Read-only presentation adapter while the two API projections roll out.
 * Missing evidence is unknown, never an inferred scan result or permission.
 */
export function hasUnfinishedContentScan(file: unknown): boolean {
  const source = record(file);
  if (!source) return false;
  const access = record(source.access);
  if (access?.resourceType === 'DIRECTORY') return false;
  const safety = record(access ? access.contentSafety : source.contentSafety);
  return safety?.scanState === 'NOT_SCANNED';
}

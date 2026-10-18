const READABLE_VERSION_STATES = new Set(['READY', 'AVAILABLE']);

export function isReadableFileVersion(status: string): boolean {
  return READABLE_VERSION_STATES.has(status.trim().toUpperCase());
}

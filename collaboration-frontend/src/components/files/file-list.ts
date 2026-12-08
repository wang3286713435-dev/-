import type { CollaborationFileSummary } from '@/types/assets';
import { COLLABORATION_ASSET_CONTENT_PATH } from '@/types/protocol';

const SAFE_INLINE_TYPES = new Set([
  'application/pdf',
  'image/avif',
  'image/bmp',
  'image/gif',
  'image/jpeg',
  'image/png',
  'image/webp',
  'text/plain'
]);

export type FileFilter = {
  keyword: string;
  fileKind: string;
};

export function filterProjectFiles(
  files: CollaborationFileSummary[],
  filter: FileFilter
): CollaborationFileSummary[] {
  const keyword = filter.keyword.trim().toLocaleLowerCase('zh-CN');
  const fileKind = filter.fileKind.trim().toUpperCase();
  return files.filter((file) => {
    const matchesKeyword = !keyword
      || file.originalName.toLocaleLowerCase('zh-CN').includes(keyword);
    const matchesKind = !fileKind || file.fileKind.toUpperCase() === fileKind;
    return matchesKeyword && matchesKind;
  });
}

export function formatFileSize(sizeBytes: number): string {
  const bytes = Number.isFinite(sizeBytes) ? Math.max(0, sizeBytes) : 0;
  if (bytes < 1024) return `${Math.round(bytes)} B`;

  const units = ['KB', 'MB', 'GB', 'TB'];
  let value = bytes / 1024;
  let unitIndex = 0;
  while (value >= 1024 && unitIndex < units.length - 1) {
    value /= 1024;
    unitIndex += 1;
  }
  return `${new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 1 }).format(value)} ${units[unitIndex]}`;
}

export function isInlinePreviewSupported(mimeType: string | null): boolean {
  const normalized = mimeType?.split(';', 1)[0]?.trim().toLowerCase() ?? '';
  return SAFE_INLINE_TYPES.has(normalized)
    || normalized.startsWith('audio/')
    || normalized.startsWith('video/');
}

export function collaborationAssetContentUrl(handle: string): string {
  return COLLABORATION_ASSET_CONTENT_PATH.replace('{handle}', encodeURIComponent(handle));
}

const OFFICE_SOURCE_TYPES = new Set([
  'application/msword',
  'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  'application/vnd.ms-excel',
  'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  'application/vnd.ms-powerpoint',
  'application/vnd.openxmlformats-officedocument.presentationml.presentation'
]);
const OFFICE_SOURCE_EXTENSIONS = new Set(['doc', 'docx', 'xls', 'xlsx', 'ppt', 'pptx']);

/** Eligibility for a server-authorized converted preview, not inline Office source bytes. */
export function isControlledPreviewSupported(mimeType: string | null, filename: string): boolean {
  const normalized = mimeType?.split(';', 1)[0]?.trim().toLowerCase() ?? '';
  return isInlinePreviewSupported(mimeType)
    || OFFICE_SOURCE_TYPES.has(normalized)
    || (filename.includes('.') && OFFICE_SOURCE_EXTENSIONS.has(filename.split('.').at(-1)?.toLowerCase() ?? ''));
}

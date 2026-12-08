import type { FileAction } from '@zhuoyu/platform-contracts';

import type { FileBrowserFile } from '@/types/file-manager';
import { isControlledPreviewSupported, isInlinePreviewSupported } from './file-list';

export type FileBrowserAvailability = 'AVAILABLE' | 'UNAVAILABLE';
const FM1_FILE_ACTIONS = new Set<FileAction>([
  'PREVIEW',
  'DOWNLOAD',
  'RENAME',
  'MOVE',
  'COPY',
  'TRASH'
]);

export function fileBrowserAvailability(
  file: FileBrowserFile
): FileBrowserAvailability {
  return file.access.lifecycleState === 'ACTIVE'
    && file.access.storageState === 'OBJECT_STORED'
    ? 'AVAILABLE'
    : 'UNAVAILABLE';
}

export function fileBrowserActions(file: FileBrowserFile): FileAction[] {
  if (fileBrowserAvailability(file) !== 'AVAILABLE') return [];
  return file.access.allowedActions.filter((action) =>
    FM1_FILE_ACTIONS.has(action)
  );
}

export function canInlinePreview(file: FileBrowserFile): boolean {
  return fileBrowserActions(file).includes('PREVIEW')
    && isInlinePreviewSupported(file.mimeType);
}

/** Converted Office previews require the same server permission and storage guards. */
export function fileBrowserCanPreview(file: FileBrowserFile): boolean {
  return fileBrowserActions(file).includes('PREVIEW')
    && isControlledPreviewSupported(file.mimeType, file.name);
}

export function fileBrowserContextActions(
  file: FileBrowserFile
): FileAction[] {
  return fileBrowserActions(file).filter((action) =>
    action !== 'PREVIEW' || fileBrowserCanPreview(file)
  );
}

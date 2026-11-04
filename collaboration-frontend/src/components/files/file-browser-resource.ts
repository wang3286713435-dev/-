import type { FileAction } from '@zhuoyu/platform-contracts';

import { isControlledPreviewSupported } from './file-list';
import type { FileBrowserFile } from '@/types/file-manager';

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

/** Server permission and storage/lifecycle guards also apply to converted Office previews. */
export function fileBrowserCanPreview(file: FileBrowserFile): boolean {
  return fileBrowserActions(file).includes('PREVIEW')
    && isControlledPreviewSupported(file.mimeType, file.name);
}

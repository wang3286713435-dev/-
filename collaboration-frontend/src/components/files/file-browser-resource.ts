import type { FileAction, UnifiedFileStorageState } from '@zhuoyu/platform-contracts';

import type { FileBrowserFile } from '@/types/file-manager';
import { isControlledPreviewSupported, isInlinePreviewSupported } from './file-list';

export type FileBrowserAvailability = 'AVAILABLE' | 'NAS_READ_ONLY' | 'UNAVAILABLE';
const FM1_FILE_ACTIONS = new Set<FileAction>([
  'PREVIEW',
  'DOWNLOAD',
  'RENAME',
  'MOVE',
  'COPY',
  'TRASH'
]);
const READ_ONLY_NAS_ACTIONS = new Set<FileAction>([
  'PREVIEW',
  'DOWNLOAD'
]);

export function fileBrowserAvailability(
  file: FileBrowserFile
): FileBrowserAvailability {
  if (file.access.lifecycleState !== 'ACTIVE') return 'UNAVAILABLE';
  const storageState: UnifiedFileStorageState = file.access.storageState;
  if (storageState === 'OBJECT_STORED') return 'AVAILABLE';
  if (storageState === 'NAS_READ_ONLY') return 'NAS_READ_ONLY';
  return 'UNAVAILABLE';
}

export function fileBrowserActions(file: FileBrowserFile): FileAction[] {
  if (fileBrowserAvailability(file) !== 'AVAILABLE') return [];
  return file.access.allowedActions.filter((action) =>
    FM1_FILE_ACTIONS.has(action)
  );
}

export function fileBrowserReadOnlyNasActions(file: FileBrowserFile): FileAction[] {
  if (fileBrowserAvailability(file) !== 'NAS_READ_ONLY') return [];
  return file.access.allowedActions.filter((action) =>
    READ_ONLY_NAS_ACTIONS.has(action)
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
  if (fileBrowserAvailability(file) === 'NAS_READ_ONLY') {
    return fileBrowserReadOnlyNasActions(file);
  }
  return fileBrowserActions(file).filter((action) =>
    action !== 'PREVIEW' || fileBrowserCanPreview(file)
  );
}

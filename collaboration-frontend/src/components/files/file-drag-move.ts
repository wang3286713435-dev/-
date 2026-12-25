import type { FileBrowserFile } from '@/types/file-manager';
import { fileBrowserAvailability } from './file-browser-resource';

export const INTERNAL_FILE_MOVE_MIME = 'application/x-zhuoyu-file-move';

export function canDragFileForMove(file: FileBrowserFile): boolean {
  return Boolean(file.access.identity.fileId)
    && fileBrowserAvailability(file) !== 'UNAVAILABLE'
    && file.access.allowedActions.includes('MOVE');
}

export function resolveDraggedFiles(
  primaryFile: FileBrowserFile,
  allFiles: readonly FileBrowserFile[],
  selectionMode: boolean,
  selectedKeys: readonly string[]
): FileBrowserFile[] {
  if (!canDragFileForMove(primaryFile)) return [];
  const primaryId = primaryFile.access.identity.fileId;
  if (!primaryId) return [];
  const primaryKey = `file:${primaryId}`;
  if (selectionMode && selectedKeys.includes(primaryKey)) {
    const selectedSet = new Set(selectedKeys);
    const batch = allFiles.filter((candidate) => {
      const id = candidate.access.identity.fileId;
      return Boolean(id) && selectedSet.has(`file:${id}`) && canDragFileForMove(candidate);
    });
    if (batch.length > 0) return batch;
  }
  return [primaryFile];
}

export function isInternalFileMoveDrag(
  dataTransfer: DataTransfer | null | undefined,
  activeDragCount = 0
): boolean {
  const types = Array.from(dataTransfer?.types ?? []);
  if (types.includes('Files')) return false;
  if (types.includes(INTERNAL_FILE_MOVE_MIME)) return true;
  return activeDragCount > 0;
}

export function canDropFilesIntoDirectory(
  draggedCount: number,
  targetDirectoryId: string | null,
  activeDirectoryId: string | null,
  isSearching: boolean
): boolean {
  if (draggedCount <= 0) return false;
  if (!isSearching && targetDirectoryId === activeDirectoryId) return false;
  return true;
}

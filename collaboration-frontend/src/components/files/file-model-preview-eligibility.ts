import type { FileBrowserFile } from '@/types/file-manager';

const IFC_MIME_TYPES = new Set([
  'application/ifc',
  'application/x-step',
  'model/ifc'
]);

export function isIfcModelPreviewCandidate(file: FileBrowserFile): boolean {
  if (
    file.fileKind.toUpperCase() !== 'MODEL'
    || file.access.lifecycleState !== 'ACTIVE'
    || file.access.storageState !== 'OBJECT_STORED'
  ) {
    return false;
  }
  const mimeType = file.mimeType?.trim().toLowerCase() ?? '';
  return IFC_MIME_TYPES.has(mimeType)
    || file.name.trim().toLowerCase().endsWith('.ifc');
}

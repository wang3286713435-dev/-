import type { FileBrowserFile } from '@/types/file-manager';

const IFC_MIME_TYPES = new Set([
  'application/ifc',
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
  const name = file.name.trim().toLowerCase();
  return name.endsWith('.ifc') || (!name.includes('.') && IFC_MIME_TYPES.has(mimeType));
}

export function canOpenIfcFile(file: FileBrowserFile): boolean {
  return isIfcModelPreviewCandidate(file)
    && Boolean(file.access.identity.fileId && file.access.identity.revisionId)
    && file.access.allowedActions.includes('VIEW')
    && file.access.contentSafety?.scanState !== 'REJECTED';
}

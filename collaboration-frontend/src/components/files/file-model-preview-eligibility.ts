import type { FileBrowserFile } from '@/types/file-manager';

const IFC_MIME_TYPES = new Set([
  'application/ifc',
  'model/ifc'
]);

export function isIfcModelPreviewCandidate(file: FileBrowserFile): boolean {
  if (
    file.access.lifecycleState !== 'ACTIVE'
    || file.access.storageState !== 'OBJECT_STORED'
    || !['AVAILABLE', 'UNSUPPORTED_PREVIEW'].includes(file.access.availabilityReason)
    || file.access.contentSafety?.scanState === 'REJECTED'
  ) {
    return false;
  }
  const mimeType = file.mimeType?.trim().toLowerCase() ?? '';
  const name = file.name.trim().toLowerCase();
  // This only selects the read-only status check; the server decides admission.
  return name.endsWith('.ifc') || (!name.includes('.') && IFC_MIME_TYPES.has(mimeType));
}

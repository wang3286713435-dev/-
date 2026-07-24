export const MOBILE_FILE_CONTENT_PATH_PREFIX = '/api/mobile/v1/file-content/' as const;

export const MOBILE_UNIFIED_FILE_ACCESS_OPERATIONS = {
  currentPreview: 'createMobileCurrentFilePreviewTicket',
  currentDownload: 'createMobileCurrentFileDownloadTicket',
  revisionPreview: 'createMobileRevisionFilePreviewTicket',
  revisionDownload: 'createMobileRevisionFileDownloadTicket',
  content: 'readMobileFileAccessTicketContent'
} as const;

function segment(value: string): string {
  return encodeURIComponent(value);
}

function mobileFilePath(projectId: string, fileId: string): string {
  return `/api/mobile/v1/projects/${segment(projectId)}/files-v2/files/${segment(fileId)}`;
}

export function mobileCurrentPreviewTicketPath(projectId: string, fileId: string): string {
  return `${mobileFilePath(projectId, fileId)}/preview-tickets`;
}

export function mobileCurrentDownloadTicketPath(projectId: string, fileId: string): string {
  return `${mobileFilePath(projectId, fileId)}/download-tickets`;
}

export function mobileRevisionPreviewTicketPath(
  projectId: string,
  fileId: string,
  revisionId: string
): string {
  return `${mobileFilePath(projectId, fileId)}/revisions/${segment(revisionId)}/preview-tickets`;
}

export function mobileRevisionDownloadTicketPath(
  projectId: string,
  fileId: string,
  revisionId: string
): string {
  return `${mobileFilePath(projectId, fileId)}/revisions/${segment(revisionId)}/download-tickets`;
}

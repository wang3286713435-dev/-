export const MOBILE_FILE_CONTENT_PATH_PREFIX = '/api/mobile/v1/file-content/' as const;

export const MOBILE_UNIFIED_FILE_ACCESS_OPERATIONS = {
  currentPreview: 'createMobileCurrentFilePreviewTicket',
  currentDownload: 'createMobileCurrentFileDownloadTicket',
  revisionPreview: 'createMobileRevisionFilePreviewTicket',
  revisionDownload: 'createMobileRevisionFileDownloadTicket',
  content: 'readMobileFileAccessTicketContent'
} as const;

export const MOBILE_MESSAGING_PATHS = {
  inbox: '/api/mobile/v1/messaging/inbox',
  unreadSummary: '/api/mobile/v1/messaging/unread-summary',
  mentions: '/api/mobile/v1/messaging/mentions/me',
  notificationPreference: '/api/mobile/v1/messaging/notification-preference'
} as const;

export const MOBILE_MESSAGING_OPERATIONS = {
  inbox: 'listMobileMessagingInbox',
  unreadSummary: 'getMobileMessagingUnreadSummary',
  mentions: 'listMobileMessagingMentions',
  getNotificationPreference: 'getMobileMessagingNotificationPreference',
  updateNotificationPreference: 'updateMobileMessagingNotificationPreference',
  conversations: 'listMobileProjectConversations',
  directConversation: 'openMobileDirectConversation',
  messages: 'listMobileConversationMessages',
  sendMessage: 'sendMobileConversationMessage',
  readPosition: 'updateMobileConversationReadPosition',
  mentionCandidates: 'listMobileMentionCandidates'
} as const;

export const PROJECT_CONTRACT_QUERY_OPERATIONS = {
  dataHub: 'getDataHubProjectContractProfile',
  collaboration: 'getCollaborationProjectContractProfile',
  mobile: 'getMobileProjectContractProfile'
} as const;

function segment(value: string): string {
  return encodeURIComponent(value);
}

export function dataHubProjectContractProfilePath(projectId: string): string {
  return `/api/data-steward/projects/${segment(projectId)}/contract-profile`;
}

export function collaborationProjectContractProfilePath(projectId: string): string {
  return `/api/collaboration/projects/${segment(projectId)}/contract-profile`;
}

export function mobileProjectContractProfilePath(projectId: string): string {
  return `/api/mobile/v1/projects/${segment(projectId)}/contract-profile`;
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

function mobileMessagingProjectPath(projectId: string): string {
  return `/api/mobile/v1/projects/${segment(projectId)}`;
}

export function mobileMessagingConversationsPath(projectId: string): string {
  return `${mobileMessagingProjectPath(projectId)}/conversations`;
}

export function mobileMessagingDirectConversationsPath(projectId: string): string {
  return `${mobileMessagingProjectPath(projectId)}/direct-conversations`;
}

export function mobileMessagingConversationMessagesPath(
  projectId: string,
  conversationId: string
): string {
  return `${mobileMessagingConversationsPath(projectId)}/${segment(conversationId)}/messages`;
}

export function mobileMessagingReadPositionPath(
  projectId: string,
  conversationId: string
): string {
  return `${mobileMessagingConversationsPath(projectId)}/${segment(conversationId)}/read-position`;
}

export function mobileMessagingMentionCandidatesPath(projectId: string): string {
  return `${mobileMessagingProjectPath(projectId)}/mention-candidates`;
}

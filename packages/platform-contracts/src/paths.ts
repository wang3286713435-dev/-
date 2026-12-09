export const MOBILE_FILE_CONTENT_PATH_PREFIX = '/api/mobile/v1/file-content/' as const;

export const NAS_INITIALIZATION_DISCOVERIES_PATH = '/api/data-steward/nas-initialization/discoveries' as const;
export const NAS_INITIALIZATION_CURRENT_BATCH_PATH = '/api/data-steward/nas-initialization/projects:current' as const;
export const NAS_INITIALIZATION_OPERATIONS = {
  discover: 'discoverNasProjectRoots',
  preflight: 'preflightNasProject',
  initialize: 'initializeNasProject',
  rebind: 'rebindNasProjectRoot',
  read: 'readNasProjectInitialization',
  current: 'readCurrentNasProjectInitialization',
  currentBatch: 'readCurrentNasProjectInitializationBatch',
  history: 'listNasProjectInitializations',
  pause: 'pauseNasProjectInitialization',
  retryFailed: 'retryFailedNasProjectInitialization',
  cancel: 'cancelNasProjectInitialization',
  resume: 'resumeNasProjectInitialization'
} as const;

export function nasInitializationCandidatePath(candidateHandle: string, action: 'preflight' | 'initialize' | 'rebind'): string {
  return `/api/data-steward/nas-initialization/candidates/${segment(candidateHandle)}:${action}`;
}

export function nasInitializationRunPath(projectHandle: string, runHandle: string, action?: 'cancel' | 'resume' | 'pause' | 'retry-failed'): string {
  return `/api/data-steward/nas-initialization/projects/${segment(projectHandle)}/runs/${segment(runHandle)}${action ? `:${action}` : ''}`;
}

export function nasInitializationCurrentPath(projectId: number): string {
  if (!Number.isSafeInteger(projectId) || projectId <= 0) throw new Error('Invalid project identity');
  return `/api/data-steward/nas-initialization/projects/by-id/${projectId}/current`;
}

export function nasInitializationHistoryPath(projectHandle: string): string {
  return `/api/data-steward/nas-initialization/projects/${segment(projectHandle)}/runs`;
}

export const COLLABORATION_TEMPORARY_WORKSPACES_PATH = '/api/collaboration/temporary-workspaces' as const;
export const COLLABORATION_WORKSPACE_CAPABILITIES_PATH = '/api/collaboration/me/workspace-capabilities' as const;
export const COLLABORATION_TEMPORARY_EMPLOYEES_PATH = `${COLLABORATION_TEMPORARY_WORKSPACES_PATH}/employee-candidates` as const;

export function collaborationTemporaryWorkspacePath(projectId: string): string {
  return `${COLLABORATION_TEMPORARY_WORKSPACES_PATH}/${segment(projectId)}`;
}

export function collaborationTemporaryWorkspaceMembersPath(projectId: string): string {
  return `${collaborationTemporaryWorkspacePath(projectId)}/members`;
}

export function collaborationTemporaryWorkspaceMemberPath(projectId: string, userId: string): string {
  return `${collaborationTemporaryWorkspaceMembersPath(projectId)}/${segment(userId)}`;
}

export function collaborationModelFileInventoryPath(projectId: string): string {
  return `/api/collaboration/projects/${segment(projectId)}/model-files`;
}

export const MOBILE_UNIFIED_FILE_ACCESS_OPERATIONS = {
  currentPreview: 'createMobileCurrentFilePreviewTicket',
  currentDownload: 'createMobileCurrentFileDownloadTicket',
  revisionPreview: 'createMobileRevisionFilePreviewTicket',
  revisionDownload: 'createMobileRevisionFileDownloadTicket',
  content: 'readMobileFileAccessTicketContent'
} as const;

export const UNIFIED_FILE_THUMBNAIL_OPERATIONS = {
  mobileTicket: 'createMobileCurrentFileThumbnailTicket',
  mobileContent: 'readMobileCurrentFileThumbnailContent',
  collaborationTicket: 'createCollaborationCurrentFileThumbnailTicket',
  collaborationContent: 'readCollaborationCurrentFileThumbnailContent'
} as const;

export const COLLABORATION_FILE_SUPPLEMENTAL_OPERATIONS = {
  listNotifications: 'listCollaborationFileNotifications',
  countUnreadNotifications: 'countCollaborationUnreadFileNotifications',
  markNotificationRead: 'markCollaborationFileNotificationRead',
  issueOfficeUploadGrant: 'issueCollaborationOfficeUploadGrant',
  storeOfficeUploadPart: 'storeOfficeUploadPart',
  previewCurrentNasFile: 'previewCollaborationCurrentNasFile',
  downloadCurrentNasFile: 'downloadCollaborationCurrentNasFile',
  retryRevisionOfficePreview: 'retryCollaborationRevisionOfficePreview',
  listRelatedFiles: 'listCollaborationRelatedFiles',
  addRelatedFile: 'addCollaborationRelatedFile',
  removeRelatedFile: 'removeCollaborationRelatedFile'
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

export const DATAHUB_RESUMABLE_UPLOAD_OPERATIONS = {
  createSession: 'createResumableUploadSession',
  readSession: 'readResumableUploadSession',
  resolveTarget: 'resolveResumableUploadTarget',
  uploadPart: 'uploadResumableUploadPart',
  finalizeEntry: 'finalizeResumableUploadEntry',
  resolveConflict: 'resolveResumableUploadConflict',
  pause: 'pauseResumableUploadSession',
  resume: 'resumeResumableUploadSession',
  cancel: 'cancelResumableUploadSession'
} as const;

export const FILE_DELIVERY_OPERATIONS = {
  dataHubCurrentDownloadDecision: 'decideDataHubFileDownload',
  dataHubRevisionDownloadDecision: 'decideDataHubFileRevisionDownload',
  dataHubPrepare: 'createDataHubFileDeliveryPreparation',
  dataHubPreparation: 'readDataHubFileDeliveryPreparation',
  dataHubDownloadSession: 'createDataHubFileDeliveryDownloadSession',
  dataHubCreateShare: 'createDataHubFileShare',
  dataHubListShares: 'listDataHubFileShares',
  dataHubShare: 'readDataHubFileShare',
  dataHubRevokeShare: 'revokeDataHubFileShare',
  dataHubRenewShare: 'renewDataHubFileShare',
  dataHubUsage: 'readDataHubFileDeliveryCacheUsage',
  mobilePrepare: 'createMobileFileDeliveryPreparation',
  mobilePreparation: 'readMobileFileDeliveryPreparation',
  mobileDownloadSession: 'createMobileFileDeliveryDownloadSession',
  mobileCurrentDownloadDecision: 'decideMobileFileDownload',
  mobileRevisionDownloadDecision: 'decideMobileFileRevisionDownload',
  collaborationDownloadSession: 'createCollaborationFileDeliveryDownloadSession',
  collaborationCurrentDownloadDecision: 'decideCollaborationFileDownload',
  collaborationRevisionDownloadDecision: 'decideCollaborationFileRevisionDownload',
  mobileCreateShare: 'createMobileFileShare',
  mobileResolveShare: 'resolveMobileFileShare',
  mobileListShares: 'listMobileFileShares',
  mobileShare: 'readMobileFileShare',
  mobileRevokeShare: 'revokeMobileFileShare',
  mobileRenewShare: 'renewMobileFileShare',
  publicShare: 'readPublicFileShare',
  publicAccess: 'createPublicFileShareAccessSession',
  publicDownload: 'createPublicFileShareDownloadSession',
  publicDownloadReceipt: 'recordPublicFileShareDownloadSuccess'
} as const;

export const BIM_LW_VIEWER_OPERATIONS = {
  dataHubReadyModels: 'listDataHubBimLwReadyModels',
  dataHubLaunch: 'createDataHubBimLwViewerLaunch',
  dataHubExchange: 'exchangeDataHubBimLwViewerLaunch',
  dataHubCatalog: 'listDataHubBimLwViewerArtifacts',
  dataHubComponents: 'listDataHubBimLwViewerComponents',
  dataHubContent: 'readDataHubBimLwViewerArtifactContent',
  dataHubHead: 'headDataHubBimLwViewerArtifactContent',
  collaborationLaunch: 'createCollaborationBimLwViewerLaunch',
  collaborationReadyModels: 'listCollaborationBimLwReadyModels',
  collaborationExchange: 'exchangeCollaborationBimLwViewerLaunch',
  collaborationCatalog: 'listCollaborationBimLwViewerArtifacts',
  collaborationComponents: 'listCollaborationBimLwViewerComponents',
  collaborationContent: 'readCollaborationBimLwViewerArtifactContent',
  collaborationHead: 'headCollaborationBimLwViewerArtifactContent',
  collaborationOpenFilePreview: 'openCollaborationFileModelPreview',
  collaborationReadFilePreviewStatus: 'readCollaborationFileModelPreviewStatus',
  collaborationRetryFilePreview: 'retryCollaborationFileModelPreview',
  collaborationPrioritizeFilePreview: 'prioritizeCollaborationFileModelPreview',
  collaborationProjectDashboard: 'readCollaborationProjectBimLwDashboard',
  collaborationUpdateProjectAutomationPolicy: 'updateCollaborationProjectBimLwAutomationPolicy',
  collaborationActivity: 'listCollaborationModelActivity',
  dataHubReadGlobalAutomationPolicy: 'readGlobalBimLwAutomationPolicy',
  dataHubUpdateGlobalAutomationPolicy: 'updateGlobalBimLwAutomationPolicy',
  mobileLaunch: 'createMobileBimLwViewerLaunch',
  mobileReadyModels: 'listMobileBimLwReadyModels',
  mobileExchange: 'exchangeMobileBimLwViewerLaunch',
  mobileCatalog: 'listMobileBimLwViewerArtifacts',
  mobileComponents: 'listMobileBimLwViewerComponents',
  mobileContent: 'readMobileBimLwViewerArtifactContent',
  mobileHead: 'headMobileBimLwViewerArtifactContent',
  dataHubTimeline: 'readDataHubBimLwModelTimeline',
  dataHubCreatePreviewShare: 'createDataHubBimLwPreviewShare',
  dataHubExtendPreviewShare: 'extendDataHubBimLwPreviewShare',
  dataHubRevokePreviewShare: 'revokeDataHubBimLwPreviewShare',
  collaborationTimeline: 'readCollaborationBimLwModelTimeline',
  collaborationCreatePreviewShare: 'createCollaborationBimLwPreviewShare',
  collaborationExtendPreviewShare: 'extendCollaborationBimLwPreviewShare',
  collaborationRevokePreviewShare: 'revokeCollaborationBimLwPreviewShare',
  mobileTimeline: 'readMobileBimLwModelTimeline',
  mobileCreatePreviewShare: 'createMobileBimLwPreviewShare',
  mobileExtendPreviewShare: 'extendMobileBimLwPreviewShare',
  mobileRevokePreviewShare: 'revokeMobileBimLwPreviewShare',
  publicExchangePreviewShare: 'exchangePublicBimLwPreviewShare',
  publicPreviewContext: 'readPublicBimLwPreviewContext',
  publicPreviewResources: 'listPublicBimLwPreviewResources',
  publicPreviewComponents: 'listPublicBimLwPreviewComponents',
  publicPreviewComponentProperties: 'readPublicBimLwPreviewComponentProperties',
  publicPreviewResource: 'readPublicBimLwPreviewResource',
  publicPreviewResourceHead: 'headPublicBimLwPreviewResource'
} as const;

export const BIM_LW_VIEWER_SESSION_HEADER = 'X-Zhuoyu-BIM-Viewer-Session' as const;

function segment(value: string): string {
  return encodeURIComponent(value);
}

type BimLwViewerSurface = 'datahub' | 'collaboration' | 'mobile';

function bimLwViewerRoot(surface: BimLwViewerSurface, projectId: string): string {
  const prefix = surface === 'datahub'
    ? '/api/data-steward/projects'
    : surface === 'collaboration'
      ? '/api/collaboration/projects'
      : '/api/mobile/v1/projects';
  return `${prefix}/${segment(projectId)}/bim-lw`;
}

function bimLwViewerLaunchPath(
  surface: BimLwViewerSurface,
  projectId: string,
  modelId: string,
  revisionId: string
): string {
  return `${bimLwViewerRoot(surface, projectId)}/models/${segment(modelId)}`
    + `/revisions/${segment(revisionId)}/viewer-launches`;
}

function bimLwViewerReadyModelsPath(
  surface: BimLwViewerSurface,
  projectId: string
): string {
  return `${bimLwViewerRoot(surface, projectId)}/ready-models`;
}

export const dataHubBimLwReadyModelsPath = (projectId: string): string =>
  bimLwViewerReadyModelsPath('datahub', projectId);
export const collaborationBimLwReadyModelsPath = (projectId: string): string =>
  bimLwViewerReadyModelsPath('collaboration', projectId);
export const mobileBimLwReadyModelsPath = (projectId: string): string =>
  bimLwViewerReadyModelsPath('mobile', projectId);

function bimLwViewerExchangePath(
  surface: BimLwViewerSurface,
  projectId: string
): string {
  return `${bimLwViewerRoot(surface, projectId)}`
    + '/viewer-launches:exchange';
}

function bimLwViewerCatalogPath(
  surface: BimLwViewerSurface,
  projectId: string
): string {
  return `${bimLwViewerRoot(surface, projectId)}`
    + '/viewer-session/artifacts';
}

function bimLwViewerArtifactContentPath(
  surface: BimLwViewerSurface,
  projectId: string,
  artifactHandle: string
): string {
  return `${bimLwViewerCatalogPath(surface, projectId)}`
    + `/${segment(artifactHandle)}/content`;
}

function bimLwViewerComponentsPath(
  surface: BimLwViewerSurface,
  projectId: string
): string {
  return `${bimLwViewerRoot(surface, projectId)}`
    + '/viewer-session/components';
}

function bimLwModelTimelinePath(
  surface: BimLwViewerSurface,
  projectId: string,
  modelId: string
): string {
  return `${bimLwViewerRoot(surface, projectId)}`
    + `/models/${segment(modelId)}/versions`;
}

function bimLwPreviewShareCollectionPath(
  surface: BimLwViewerSurface,
  projectId: string,
  modelId: string,
  revisionId: string
): string {
  return `${bimLwViewerRoot(surface, projectId)}`
    + `/models/${segment(modelId)}/revisions/${segment(revisionId)}/preview-shares`;
}

function bimLwPreviewSharePath(
  surface: BimLwViewerSurface,
  projectId: string,
  shareId: string
): string {
  return `${bimLwViewerRoot(surface, projectId)}`
    + `/preview-shares/${segment(shareId)}`;
}

export const dataHubBimLwViewerLaunchPath = (
  projectId: string, modelId: string, revisionId: string
): string => bimLwViewerLaunchPath('datahub', projectId, modelId, revisionId);
export const collaborationBimLwViewerLaunchPath = (
  projectId: string, modelId: string, revisionId: string
): string => bimLwViewerLaunchPath('collaboration', projectId, modelId, revisionId);
export const mobileBimLwViewerLaunchPath = (
  projectId: string, modelId: string, revisionId: string
): string => bimLwViewerLaunchPath('mobile', projectId, modelId, revisionId);

export const dataHubBimLwViewerExchangePath = (
  projectId: string
): string => bimLwViewerExchangePath('datahub', projectId);
export const collaborationBimLwViewerExchangePath = (
  projectId: string
): string => bimLwViewerExchangePath('collaboration', projectId);
export const mobileBimLwViewerExchangePath = (
  projectId: string
): string => bimLwViewerExchangePath('mobile', projectId);

export const dataHubBimLwViewerCatalogPath = (
  projectId: string
): string => bimLwViewerCatalogPath('datahub', projectId);
export const collaborationBimLwViewerCatalogPath = (
  projectId: string
): string => bimLwViewerCatalogPath('collaboration', projectId);
export const mobileBimLwViewerCatalogPath = (
  projectId: string
): string => bimLwViewerCatalogPath('mobile', projectId);

export const dataHubBimLwViewerComponentsPath = (
  projectId: string
): string => bimLwViewerComponentsPath('datahub', projectId);
export const collaborationBimLwViewerComponentsPath = (
  projectId: string
): string => bimLwViewerComponentsPath('collaboration', projectId);
export const mobileBimLwViewerComponentsPath = (
  projectId: string
): string => bimLwViewerComponentsPath('mobile', projectId);

export const dataHubBimLwViewerArtifactContentPath = (
  projectId: string, artifactHandle: string
): string => bimLwViewerArtifactContentPath(
  'datahub', projectId, artifactHandle
);
export const collaborationBimLwViewerArtifactContentPath = (
  projectId: string, artifactHandle: string
): string => bimLwViewerArtifactContentPath(
  'collaboration', projectId, artifactHandle
);

function collaborationFileModelPreviewRoot(
  projectId: string,
  fileId: string
): string {
  return `/api/collaboration/projects/${segment(projectId)}`
    + `/files-v2/files/${segment(fileId)}`;
}

export const collaborationFileModelPreviewOpenPath = (
  projectId: string,
  fileId: string
): string => `${collaborationFileModelPreviewRoot(projectId, fileId)}:open-model-preview`;

export const collaborationFileModelPreviewStatusPath = (
  projectId: string,
  fileId: string
): string => `${collaborationFileModelPreviewRoot(projectId, fileId)}/model-preview-status`;

export const collaborationFileModelPreviewRetryPath = (
  projectId: string,
  fileId: string
): string => `${collaborationFileModelPreviewRoot(projectId, fileId)}:retry-model-preview`;

export const collaborationFileModelPreviewPrioritizePath = (
  projectId: string,
  fileId: string
): string => `${collaborationFileModelPreviewRoot(projectId, fileId)}:prioritize-model-preview`;

export const collaborationProjectBimLwDashboardPath = (
  projectId: string
): string => `/api/collaboration/projects/${segment(projectId)}/bim-lw/dashboard`;

export const collaborationProjectBimLwAutomationPolicyPath = (
  projectId: string
): string => `/api/collaboration/projects/${segment(projectId)}/bim-lw/automation-policy`;

export const collaborationBimLwActivityPath = (
  projectId: string
): string => `/api/collaboration/projects/${segment(projectId)}/bim-lw/activity`;

export const dataHubGlobalBimLwAutomationPolicyPath =
  '/api/core/admin/bim-lw/automation-policy' as const;
export const mobileBimLwViewerArtifactContentPath = (
  projectId: string, artifactHandle: string
): string => bimLwViewerArtifactContentPath(
  'mobile', projectId, artifactHandle
);

export const dataHubBimLwModelTimelinePath = (
  projectId: string, modelId: string
): string => bimLwModelTimelinePath('datahub', projectId, modelId);
export const collaborationBimLwModelTimelinePath = (
  projectId: string, modelId: string
): string => bimLwModelTimelinePath('collaboration', projectId, modelId);
export const mobileBimLwModelTimelinePath = (
  projectId: string, modelId: string
): string => bimLwModelTimelinePath('mobile', projectId, modelId);

export const dataHubBimLwPreviewShareCollectionPath = (
  projectId: string, modelId: string, revisionId: string
): string => bimLwPreviewShareCollectionPath(
  'datahub', projectId, modelId, revisionId
);
export const collaborationBimLwPreviewShareCollectionPath = (
  projectId: string, modelId: string, revisionId: string
): string => bimLwPreviewShareCollectionPath(
  'collaboration', projectId, modelId, revisionId
);
export const mobileBimLwPreviewShareCollectionPath = (
  projectId: string, modelId: string, revisionId: string
): string => bimLwPreviewShareCollectionPath(
  'mobile', projectId, modelId, revisionId
);

export const dataHubBimLwPreviewSharePath = (
  projectId: string, shareId: string
): string => bimLwPreviewSharePath('datahub', projectId, shareId);
export const collaborationBimLwPreviewSharePath = (
  projectId: string, shareId: string
): string => bimLwPreviewSharePath('collaboration', projectId, shareId);
export const mobileBimLwPreviewSharePath = (
  projectId: string, shareId: string
): string => bimLwPreviewSharePath('mobile', projectId, shareId);

export const dataHubBimLwPreviewShareExpiryPath = (
  projectId: string, shareId: string
): string => `${dataHubBimLwPreviewSharePath(projectId, shareId)}/expiry`;
export const collaborationBimLwPreviewShareExpiryPath = (
  projectId: string, shareId: string
): string => `${collaborationBimLwPreviewSharePath(projectId, shareId)}/expiry`;
export const mobileBimLwPreviewShareExpiryPath = (
  projectId: string, shareId: string
): string => `${mobileBimLwPreviewSharePath(projectId, shareId)}/expiry`;

export const PUBLIC_BIM_LW_PREVIEW_PATHS = {
  exchange: '/api/public/bim-lw/model-preview/shares:exchange',
  context: '/api/public/bim-lw/model-preview/session',
  resources: '/api/public/bim-lw/model-preview/session/resources',
  components: '/api/public/bim-lw/model-preview/session/components'
} as const;

export const publicBimLwPreviewComponentPropertiesPath = (
  componentRef: string
): string => `${PUBLIC_BIM_LW_PREVIEW_PATHS.components}`
  + `/${segment(componentRef)}/properties`;

export const publicBimLwPreviewResourceContentPath = (
  resourceHandle: string
): string => `${PUBLIC_BIM_LW_PREVIEW_PATHS.resources}`
  + `/${segment(resourceHandle)}/content`;

function dataHubProjectPath(projectId: string): string {
  return `/api/data-steward/projects/${segment(projectId)}`;
}

function dataHubFileDeliveryProjectPath(projectId: string): string {
  return `/api/data-steward/file-delivery/projects/${segment(projectId)}`;
}

export function dataHubFileDeliveryPreparationPath(projectId: string, fileId: string): string {
  return `${dataHubFileDeliveryProjectPath(projectId)}/files/${segment(fileId)}/preparations`;
}

export function dataHubFileDeliveryPreparationStatusPath(
  projectId: string,
  preparationId: string
): string {
  return `${dataHubFileDeliveryProjectPath(projectId)}/preparations/${segment(preparationId)}`;
}

export function dataHubFileDeliveryDownloadSessionPath(
  projectId: string,
  fileId: string
): string {
  return `${dataHubFileDeliveryProjectPath(projectId)}/files/${segment(fileId)}/download-sessions`;
}

export function dataHubCurrentFileDownloadDecisionPath(
  projectId: string,
  fileId: string
): string {
  return `${dataHubFileDeliveryProjectPath(projectId)}/files/${segment(fileId)}/download-decisions`;
}

export function dataHubFileRevisionDownloadDecisionPath(
  projectId: string,
  fileId: string,
  revisionId: string
): string {
  return `${dataHubFileDeliveryProjectPath(projectId)}/files/${segment(fileId)}`
    + `/revisions/${segment(revisionId)}/download-decisions`;
}

export function dataHubFileSharePath(projectId: string, fileId: string): string {
  return `${dataHubFileDeliveryProjectPath(projectId)}/files/${segment(fileId)}/shares`;
}

export function dataHubFileShareStatusPath(projectId: string, shareId: string): string {
  return `${dataHubFileDeliveryProjectPath(projectId)}/shares/${segment(shareId)}`;
}

export function dataHubFileShareRevokePath(projectId: string, shareId: string): string {
  return `${dataHubFileShareStatusPath(projectId, shareId)}:revoke`;
}

export function dataHubFileShareRenewPath(projectId: string, shareId: string): string {
  return `${dataHubFileShareStatusPath(projectId, shareId)}:renew`;
}

function mobileFileDeliveryProjectPath(projectId: string): string {
  return `/api/mobile/v1/projects/${segment(projectId)}/files-v2`;
}

export function mobileFileDeliveryPreparationPath(projectId: string, fileId: string): string {
  return `${mobileFileDeliveryProjectPath(projectId)}/files/${segment(fileId)}/delivery-preparations`;
}

export function mobileFileDeliveryPreparationStatusPath(
  projectId: string,
  preparationId: string
): string {
  return `${mobileFileDeliveryProjectPath(projectId)}/delivery-preparations/${segment(preparationId)}`;
}

export function mobileFileDeliveryDownloadSessionPath(
  projectId: string,
  fileId: string
): string {
  return `${mobileFileDeliveryProjectPath(projectId)}/files/${segment(fileId)}/delivery-download-sessions`;
}

export function mobileCurrentFileDownloadDecisionPath(
  projectId: string,
  fileId: string
): string {
  return `${mobileFileDeliveryProjectPath(projectId)}/files/${segment(fileId)}/download-decisions`;
}

export function mobileFileRevisionDownloadDecisionPath(
  projectId: string,
  fileId: string,
  revisionId: string
): string {
  return `${mobileFileDeliveryProjectPath(projectId)}/files/${segment(fileId)}`
    + `/revisions/${segment(revisionId)}/download-decisions`;
}

export function mobileFileShareResolvePath(projectId: string, fileId: string): string {
  return `${mobileFileDeliveryProjectPath(projectId)}/files/${segment(fileId)}/shares:resolve`;
}

export function mobileFileShareRetryPreparationPath(
  projectId: string,
  shareId: string
): string {
  return `${mobileFileDeliveryProjectPath(projectId)}/shares/${segment(shareId)}:retry-preparation`;
}

export function collaborationFileDeliveryDownloadSessionPath(
  projectId: string,
  fileId: string
): string {
  return `/api/collaboration/projects/${segment(projectId)}/files-v2/files/${segment(fileId)}/delivery-download-sessions`;
}

export function collaborationCurrentFileDownloadDecisionPath(
  projectId: string,
  fileId: string
): string {
  return `/api/collaboration/projects/${segment(projectId)}/files-v2/files/${segment(fileId)}`
    + '/download-decisions';
}

export function collaborationFileRevisionDownloadDecisionPath(
  projectId: string,
  fileId: string,
  revisionId: string
): string {
  return `/api/collaboration/projects/${segment(projectId)}/files-v2/files/${segment(fileId)}`
    + `/revisions/${segment(revisionId)}/download-decisions`;
}

function collaborationFileManagerProjectPath(projectId: string): string {
  return `/api/collaboration/projects/${segment(projectId)}/files-v2`;
}

export function collaborationFileManagerDirectoryPath(projectId: string): string {
  return `${collaborationFileManagerProjectPath(projectId)}/directories`;
}

export function collaborationFileManagerFileCommandPath(
  projectId: string,
  fileId: string,
  action: 'move' | 'copy' | 'trash'
): string {
  return `${collaborationFileManagerProjectPath(projectId)}/files/${segment(fileId)}:${action}`;
}

export function collaborationFileManagerUploadPartPath(
  projectId: string,
  sessionId: string,
  entryOrdinal: number,
  partNumber: number
): string {
  return `${collaborationFileManagerProjectPath(projectId)}/uploads/${segment(sessionId)}`
    + `/entries/${entryOrdinal}/parts/${partNumber}`;
}

export function collaborationFileManagerFileVersionsPath(
  projectId: string,
  fileId: string
): string {
  return `${collaborationFileManagerProjectPath(projectId)}/files/${segment(fileId)}/versions`;
}

export function collaborationFileManagerVersionUploadPath(
  projectId: string,
  fileId: string
): string {
  return `${collaborationFileManagerFileVersionsPath(projectId, fileId)}/uploads`;
}

export function collaborationFileManagerSwitchVersionPath(
  projectId: string,
  fileId: string,
  revisionId: string
): string {
  return `${collaborationFileManagerProjectPath(projectId)}/files/${segment(fileId)}`
    + `/revisions/${segment(revisionId)}:switch-current`;
}

export function collaborationFileManagerDirectoryCopyPath(
  projectId: string,
  directoryId: string
): string {
  return `${collaborationFileManagerProjectPath(projectId)}/directories/${segment(directoryId)}:copy`;
}

export function collaborationFileManagerBatchPath(projectId: string): string {
  return `${collaborationFileManagerProjectPath(projectId)}/batch`;
}

export function collaborationFileManagerZipTasksPath(projectId: string): string {
  return `${collaborationFileManagerProjectPath(projectId)}/zip-tasks`;
}

export function collaborationFileManagerTaskPath(
  projectId: string,
  taskId: string
): string {
  return `${collaborationFileManagerProjectPath(projectId)}/tasks/${segment(taskId)}`;
}

export function collaborationFileManagerTaskCancelPath(
  projectId: string,
  taskId: string
): string {
  return `${collaborationFileManagerTaskPath(projectId, taskId)}:cancel`;
}

export function collaborationFileManagerZipDownloadTicketPath(
  projectId: string,
  taskId: string
): string {
  return `${collaborationFileManagerProjectPath(projectId)}/zip-tasks/${segment(taskId)}/download-tickets`;
}

export function mobileFileSharePath(projectId: string, fileId: string): string {
  return `${mobileFileDeliveryProjectPath(projectId)}/files/${segment(fileId)}/shares`;
}

export function mobileFileShareStatusPath(projectId: string, shareId: string): string {
  return `${mobileFileDeliveryProjectPath(projectId)}/shares/${segment(shareId)}`;
}

export function mobileFileShareRevokePath(projectId: string, shareId: string): string {
  return `${mobileFileShareStatusPath(projectId, shareId)}:revoke`;
}

export function mobileFileShareRenewPath(projectId: string, shareId: string): string {
  return `${mobileFileShareStatusPath(projectId, shareId)}:renew`;
}

export function publicFileSharePath(shareToken: string): string {
  return `/api/public/file-shares/${segment(shareToken)}`;
}

export function publicFileShareAccessPath(shareToken: string): string {
  return `${publicFileSharePath(shareToken)}/access-sessions`;
}

export function publicFileShareDownloadPath(
  shareToken: string,
  accessSessionId: string
): string {
  return `${publicFileShareAccessPath(shareToken)}/${segment(accessSessionId)}/download-sessions`;
}

export function publicFileShareDownloadReceiptPath(
  shareToken: string,
  downloadSessionId: string
): string {
  return `${publicFileSharePath(shareToken)}/download-sessions/${segment(downloadSessionId)}:record-success`;
}

export function dataHubResumableUploadsPath(projectId: string): string {
  return `${dataHubProjectPath(projectId)}/uploads`;
}

export function dataHubResumableUploadSessionPath(projectId: string, sessionId: string): string {
  return `${dataHubResumableUploadsPath(projectId)}/${segment(sessionId)}`;
}

export function dataHubResumableUploadTargetPath(projectId: string): string {
  return `${dataHubResumableUploadsPath(projectId)}/upload-targets:resolve`;
}

export function dataHubResumableUploadPartPath(
  projectId: string,
  sessionId: string,
  entryOrdinal: number,
  partNumber: number
): string {
  return `${dataHubResumableUploadSessionPath(projectId, sessionId)}/entries/${entryOrdinal}/parts/${partNumber}`;
}

export function dataHubResumableUploadFinalizePath(
  projectId: string,
  sessionId: string,
  entryOrdinal: number
): string {
  return `${dataHubResumableUploadSessionPath(projectId, sessionId)}/entries/${entryOrdinal}:finalize`;
}

export function dataHubResumableUploadConflictPath(
  projectId: string,
  sessionId: string,
  entryOrdinal: number
): string {
  return `${dataHubResumableUploadSessionPath(projectId, sessionId)}/entries/${entryOrdinal}:conflict`;
}

export function dataHubResumableUploadSessionActionPath(
  projectId: string,
  sessionId: string,
  action: 'pause' | 'resume' | 'cancel'
): string {
  return `${dataHubResumableUploadSessionPath(projectId, sessionId)}:${action}`;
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

export function mobileCurrentThumbnailTicketPath(projectId: string, fileId: string): string {
  return `${mobileFilePath(projectId, fileId)}/thumbnail-tickets`;
}

export function mobileCurrentThumbnailContentPath(
  projectId: string,
  fileId: string,
  ticket: string
): string {
  return `${mobileFilePath(projectId, fileId)}/thumbnail-content/${segment(ticket)}`;
}

export function collaborationCurrentThumbnailTicketPath(
  projectId: string,
  fileId: string
): string {
  return `/api/collaboration/projects/${segment(projectId)}/files-v2/files/${segment(fileId)}/thumbnail-tickets`;
}

export function collaborationCurrentThumbnailContentPath(
  projectId: string,
  fileId: string,
  ticket: string
): string {
  return `/api/collaboration/projects/${segment(projectId)}/files-v2/files/${segment(fileId)}/thumbnail-content/${segment(ticket)}`;
}

export function collaborationFileNotificationsPath(projectId: string): string {
  return `${collaborationFileManagerProjectPath(projectId)}/notifications`;
}

export function collaborationFileNotificationsUnreadCountPath(projectId: string): string {
  return `${collaborationFileNotificationsPath(projectId)}/unread-count`;
}

export function collaborationFileNotificationReadPath(
  projectId: string,
  notificationId: string
): string {
  return `${collaborationFileNotificationsPath(projectId)}/${segment(notificationId)}:read`;
}

export function collaborationOfficeUploadGrantPath(
  projectId: string,
  sessionId: string
): string {
  return `${collaborationFileManagerProjectPath(projectId)}/uploads/${segment(sessionId)}/office-grants`;
}

export function officeUploadPartPath(
  projectId: string,
  sessionId: string,
  entryOrdinal: number,
  partNumber: number
): string {
  return `/api/office-upload/v1/projects/${segment(projectId)}/uploads/${segment(sessionId)}`
    + `/entries/${entryOrdinal}/parts/${partNumber}`;
}

export function collaborationCurrentNasPreviewPath(
  projectId: string,
  fileId: string
): string {
  return `${collaborationFileModelPreviewRoot(projectId, fileId)}/nas-preview`;
}

export function collaborationCurrentNasDownloadPath(
  projectId: string,
  fileId: string
): string {
  return `${collaborationFileModelPreviewRoot(projectId, fileId)}/nas-download`;
}

export function collaborationRevisionOfficePreviewRetryPath(
  projectId: string,
  fileId: string,
  revisionId: string
): string {
  return `${collaborationFileModelPreviewRoot(projectId, fileId)}`
    + `/revisions/${segment(revisionId)}/preview-tasks:retry`;
}

export function collaborationRelatedFilesPath(
  projectId: string,
  fileId: string
): string {
  return `${collaborationFileModelPreviewRoot(projectId, fileId)}/related-files`;
}

export function collaborationRelatedFileActionPath(
  projectId: string,
  fileId: string,
  relatedFileId: string,
  action: 'add' | 'remove'
): string {
  return `${collaborationRelatedFilesPath(projectId, fileId)}/${segment(relatedFileId)}/${action}`;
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

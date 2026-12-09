export type OpenApiSchema = {
  type?: string | string[];
  enum?: unknown[];
  nullable?: boolean;
  properties?: Record<string, OpenApiSchema>;
  required?: string[];
  items?: OpenApiSchema;
  $ref?: string;
  allOf?: OpenApiSchema[];
  anyOf?: OpenApiSchema[];
  oneOf?: OpenApiSchema[];
  not?: OpenApiSchema;
  additionalProperties?: boolean | OpenApiSchema;
};

export type OpenApiDocument = {
  components?: {
    schemas?: Record<string, OpenApiSchema>;
    parameters?: Record<string, OpenApiParameter>;
  };
  security?: Array<Record<string, string[]>>;
  paths?: Record<string, OpenApiPathItem>;
};

type OpenApiParameter = {
  $ref?: string;
  name?: string;
  in?: string;
  required?: boolean;
  schema?: OpenApiSchema;
};

type OpenApiPathItem = {
  parameters?: OpenApiParameter[];
  get?: OpenApiOperation;
  head?: OpenApiOperation;
  post?: OpenApiOperation;
  put?: OpenApiOperation;
  patch?: OpenApiOperation;
  delete?: OpenApiOperation;
};

type OpenApiOperation = {
  operationId?: string;
  parameters?: OpenApiParameter[];
  security?: Array<Record<string, string[]>>;
  requestBody?: {
    required?: boolean;
    content?: Record<string, { schema?: OpenApiSchema }>;
  };
  responses?: Record<string, {
    content?: Record<string, { schema?: OpenApiSchema }>;
  }>;
};

const MOBILE_FILE_ACCESS_OPERATION_GATES = [
  [
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/preview-tickets',
    'post',
    'createMobileCurrentFilePreviewTicket'
  ],
  [
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/download-tickets',
    'post',
    'createMobileCurrentFileDownloadTicket'
  ],
  [
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tickets',
    'post',
    'createMobileRevisionFilePreviewTicket'
  ],
  [
    '/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-tickets',
    'post',
    'createMobileRevisionFileDownloadTicket'
  ],
  [
    '/api/mobile/v1/file-content/{ticket}',
    'get',
    'readMobileFileAccessTicketContent'
  ]
] as const;

const NAS_INITIALIZATION_OPERATION_GATES = [
  ['/discoveries', 'post', 'discoverNasProjectRoots'],
  ['/candidates/{candidateHandle}:preflight', 'post', 'preflightNasProject'],
  ['/candidates/{candidateHandle}:initialize', 'post', 'initializeNasProject'],
  ['/candidates/{candidateHandle}:rebind', 'post', 'rebindNasProjectRoot'],
  ['/projects/{projectHandle}/runs/{runHandle}', 'get', 'readNasProjectInitialization'],
  ['/projects/{projectHandle}/runs', 'get', 'listNasProjectInitializations'],
  ['/projects/by-id/{projectId}/current', 'get', 'readCurrentNasProjectInitialization'],
  ['/projects:current', 'post', 'readCurrentNasProjectInitializationBatch'],
  ['/projects/{projectHandle}/runs/{runHandle}:pause', 'post', 'pauseNasProjectInitialization'],
  ['/projects/{projectHandle}/runs/{runHandle}:retry-failed', 'post', 'retryFailedNasProjectInitialization'],
  ['/projects/{projectHandle}/runs/{runHandle}:cancel', 'post', 'cancelNasProjectInitialization'],
  ['/projects/{projectHandle}/runs/{runHandle}:resume', 'post', 'resumeNasProjectInitialization']
] as const;

const NAS_INITIALIZATION_SCHEMA_NAMES = [
  'NasProjectCreationKind', 'NasProjectAttributes',
  'NasInitializationMode', 'NasInitializationStatus', 'NasInitializationPhase', 'NasInitializationRoot',
  'NasInitializationProgress', 'NasInitializationRun', 'NasInitializationDeferred', 'NasInitializationDeferredReason',
  'NasInitializationCapacityDetail', 'NasProjectCandidate', 'NasProjectDiscovery', 'NasProjectPreflight',
  'NasInitializationStartRequest', 'NasInitializationResumeRequest', 'NasRootRebindRequest', 'NasInitializationVersionRequest',
  'NasInitializationRunPage', 'NasProjectInitializationCurrent', 'NasProjectInitializationSummary',
  'NasProjectInitializationBatch', 'NasProjectInitializationBatchRequest'
] as const;

const NAS_COPY_CLEANUP_SCHEMA_NAMES = [
  'NasCopyCleanupPlanRequest', 'NasCopyCleanupCommandRequest', 'NasCopyCleanupPauseRequest',
  'NasCopyCleanupPlanItem', 'NasCopyCleanupItemCounts', 'NasCopyCleanupPlanSummary', 'NasCopyCleanupPlanResult',
  'NasCopyCleanupCommandReceipt', 'NasCopyCleanupCommandResult'
] as const;

const NAS_COPY_CLEANUP_OPERATIONS = [
  ['/plans', 'post', 'prepareNasCopyCleanupPlan'],
  ['/plans/{planHandle}', 'get', 'getNasCopyCleanupPlan'],
  ['/plans/{planHandle}:execute', 'post', 'executeNasCopyCleanupPlan'],
  ['/plans/{planHandle}:pause', 'post', 'pauseNasCopyCleanupPlan'],
  ['/plans/{planHandle}:retry', 'post', 'retryNasCopyCleanupPlan']
] as const;

const PRIVATE_NAS_FIELDS = new Set([
  'sourcepath', 'naspath', 'mappingid', 'identitydigest', 'authorityidentitydigest', 'rootidentitydigest',
  'leasetoken', 'leasetokendigest', 'objectkey', 'bucket', 'bucketname', 'storageuri', 'workerhandle'
]);

const COLLABORATION_FILE_MANAGER_M1_OPERATION_GATES = [
  ['/api/collaboration/projects/{projectId}/files-v2/directories', 'post', 'createCollaborationDirectory'],
  ['/api/collaboration/projects/{projectId}/files-v2/directories/{directoryId}/name', 'patch', 'renameCollaborationDirectory'],
  ['/api/collaboration/projects/{projectId}/files-v2/directories/{directoryId}:move', 'post', 'moveCollaborationDirectory'],
  ['/api/collaboration/projects/{projectId}/files-v2/directories/{directoryId}:trash', 'post', 'trashCollaborationDirectory'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/name', 'patch', 'renameCollaborationFile'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}:move', 'post', 'moveCollaborationFile'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}:copy', 'post', 'copyCollaborationFile'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}:trash', 'post', 'trashCollaborationFile'],
  ['/api/collaboration/projects/{projectId}/files-v2/trash', 'get', 'listCollaborationTrash'],
  ['/api/collaboration/projects/{projectId}/files-v2/trash/{trashEntryId}:restore', 'post', 'restoreCollaborationResource'],
  ['/api/collaboration/projects/{projectId}/files-v2/uploads', 'post', 'prepareCollaborationUpload'],
  ['/api/collaboration/projects/{projectId}/files-v2/uploads/{sessionId}', 'get', 'readCollaborationUploadSession'],
  ['/api/collaboration/projects/{projectId}/files-v2/uploads/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}', 'put', 'storeCollaborationUploadPart'],
  ['/api/collaboration/projects/{projectId}/files-v2/uploads/{sessionId}/entries/{entryOrdinal}:finalize', 'post', 'finalizeCollaborationUploadEntry'],
  ['/api/collaboration/projects/{projectId}/files-v2/uploads/{sessionId}/entries/{entryOrdinal}:conflict', 'post', 'resolveCollaborationUploadConflict'],
  ['/api/collaboration/projects/{projectId}/files-v2/uploads/{sessionId}:{action}', 'post', 'changeCollaborationUploadState'],
  ['/api/collaboration/projects/{projectId}/files-v2/changes', 'get', 'readCollaborationProjectChanges']
] as const;

const COLLABORATION_FILE_MANAGER_M2_OPERATION_GATES = [
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/versions', 'get', 'listCollaborationFileVersions'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/versions/uploads', 'post', 'prepareCollaborationFileVersionUpload'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}:switch-current', 'post', 'switchCollaborationCurrentFileVersion'],
  ['/api/collaboration/projects/{projectId}/files-v2/directories/{directoryId}:copy', 'post', 'copyCollaborationDirectory'],
  ['/api/collaboration/projects/{projectId}/files-v2/batch', 'post', 'createCollaborationBatchFileTask'],
  ['/api/collaboration/projects/{projectId}/files-v2/zip-tasks', 'post', 'prepareCollaborationZipTask'],
  ['/api/collaboration/projects/{projectId}/files-v2/tasks/{taskId}', 'get', 'readCollaborationFileTask'],
  ['/api/collaboration/projects/{projectId}/files-v2/tasks/{taskId}:cancel', 'post', 'cancelCollaborationFileTask'],
  ['/api/collaboration/projects/{projectId}/files-v2/zip-tasks/{taskId}/download-tickets', 'post', 'createCollaborationZipDownloadTicket'],
  ['/api/collaboration/projects/{projectId}/files-v2/zip-content/{ticket}', 'get', 'readCollaborationZipContent']
] as const;

const COLLABORATION_FILE_SUPPLEMENTAL_OPERATION_GATES = [
  ['/api/collaboration/projects/{projectId}/files-v2/notifications', 'get', 'listCollaborationFileNotifications'],
  ['/api/collaboration/projects/{projectId}/files-v2/notifications/unread-count', 'get', 'countCollaborationUnreadFileNotifications'],
  ['/api/collaboration/projects/{projectId}/files-v2/notifications/{notificationId}:read', 'patch', 'markCollaborationFileNotificationRead'],
  ['/api/collaboration/projects/{projectId}/files-v2/uploads/{sessionId}/office-grants', 'post', 'issueCollaborationOfficeUploadGrant'],
  ['/api/office-upload/v1/projects/{projectId}/uploads/{sessionId}/entries/{ordinal}/parts/{number}', 'put', 'storeOfficeUploadPart'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/nas-preview', 'get', 'previewCollaborationCurrentNasFile'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/nas-download', 'get', 'downloadCollaborationCurrentNasFile'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tasks:retry', 'post', 'retryCollaborationRevisionOfficePreview'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/related-files', 'get', 'listCollaborationRelatedFiles'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/related-files/{relatedFileId}/add', 'post', 'addCollaborationRelatedFile'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/related-files/{relatedFileId}/remove', 'post', 'removeCollaborationRelatedFile']
] as const;

const RESUMABLE_UPLOAD_OPERATION_GATES = [
  ['/api/data-steward/projects/{projectId}/uploads', 'post', 'createResumableUploadSession'],
  ['/api/data-steward/projects/{projectId}/uploads/{sessionId}', 'get', 'readResumableUploadSession'],
  ['/api/data-steward/projects/{projectId}/uploads/upload-targets:resolve', 'post', 'resolveResumableUploadTarget'],
  ['/api/data-steward/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}', 'put', 'uploadResumableUploadPart'],
  ['/api/data-steward/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}:finalize', 'post', 'finalizeResumableUploadEntry'],
  ['/api/data-steward/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}:conflict', 'post', 'resolveResumableUploadConflict'],
  ['/api/data-steward/projects/{projectId}/uploads/{sessionId}:pause', 'post', 'pauseResumableUploadSession'],
  ['/api/data-steward/projects/{projectId}/uploads/{sessionId}:resume', 'post', 'resumeResumableUploadSession'],
  ['/api/data-steward/projects/{projectId}/uploads/{sessionId}:cancel', 'post', 'cancelResumableUploadSession']
] as const;

const FILE_DELIVERY_OPERATION_GATES = [
  ['/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/download-decisions', 'post', 'decideDataHubFileDownload'],
  ['/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/revisions/{revisionId}/download-decisions', 'post', 'decideDataHubFileRevisionDownload'],
  ['/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/preparations', 'post', 'createDataHubFileDeliveryPreparation'],
  ['/api/data-steward/file-delivery/projects/{projectId}/preparations/{preparationId}', 'get', 'readDataHubFileDeliveryPreparation'],
  ['/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/download-sessions', 'post', 'createDataHubFileDeliveryDownloadSession'],
  ['/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/shares', 'post', 'createDataHubFileShare'],
  ['/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/shares', 'get', 'listDataHubFileShares'],
  ['/api/data-steward/file-delivery/projects/{projectId}/shares/{shareId}', 'get', 'readDataHubFileShare'],
  ['/api/data-steward/file-delivery/projects/{projectId}/shares/{shareId}:revoke', 'post', 'revokeDataHubFileShare'],
  ['/api/data-steward/file-delivery/projects/{projectId}/shares/{shareId}:renew', 'post', 'renewDataHubFileShare'],
  ['/api/data-steward/file-delivery/cache-usage', 'get', 'readDataHubFileDeliveryCacheUsage'],
  ['/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/delivery-preparations', 'post', 'createMobileFileDeliveryPreparation'],
  ['/api/mobile/v1/projects/{projectId}/files-v2/delivery-preparations/{preparationId}', 'get', 'readMobileFileDeliveryPreparation'],
  ['/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/delivery-download-sessions', 'post', 'createMobileFileDeliveryDownloadSession'],
  ['/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/download-decisions', 'post', 'decideMobileFileDownload'],
  ['/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-decisions', 'post', 'decideMobileFileRevisionDownload'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/delivery-download-sessions', 'post', 'createCollaborationFileDeliveryDownloadSession'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/download-decisions', 'post', 'decideCollaborationFileDownload'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-decisions', 'post', 'decideCollaborationFileRevisionDownload'],
  ['/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/shares', 'post', 'createMobileFileShare'],
  ['/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/shares:resolve', 'post', 'resolveMobileFileShare'],
  ['/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/shares', 'get', 'listMobileFileShares'],
  ['/api/mobile/v1/projects/{projectId}/files-v2/shares/{shareId}', 'get', 'readMobileFileShare'],
  ['/api/mobile/v1/projects/{projectId}/files-v2/shares/{shareId}:revoke', 'post', 'revokeMobileFileShare'],
  ['/api/mobile/v1/projects/{projectId}/files-v2/shares/{shareId}:renew', 'post', 'renewMobileFileShare'],
  ['/api/mobile/v1/projects/{projectId}/files-v2/shares/{shareId}:retry-preparation', 'post', 'retryMobileFileSharePreparation'],
  ['/api/public/file-shares/{shareToken}', 'get', 'readPublicFileShare'],
  ['/api/public/file-shares/{shareToken}/access-sessions', 'post', 'createPublicFileShareAccessSession'],
  ['/api/public/file-shares/{shareToken}/access-sessions/{accessSessionId}/download-sessions', 'post', 'createPublicFileShareDownloadSession'],
  ['/api/public/file-shares/{shareToken}/download-sessions/{downloadSessionId}:record-success', 'post', 'recordPublicFileShareDownloadSuccess']
] as const;

const BIM_LW_VIEWER_OPERATION_GATES = [
  ['/api/data-steward/projects/{projectId}/bim-lw/ready-models', 'get', 'listDataHubBimLwReadyModels'],
  ['/api/data-steward/projects/{projectId}/bim-lw/models/{modelId}/revisions/{revisionId}/viewer-launches', 'post', 'createDataHubBimLwViewerLaunch'],
  ['/api/data-steward/projects/{projectId}/bim-lw/viewer-launches:exchange', 'post', 'exchangeDataHubBimLwViewerLaunch'],
  ['/api/data-steward/projects/{projectId}/bim-lw/viewer-session/artifacts', 'get', 'listDataHubBimLwViewerArtifacts'],
  ['/api/data-steward/projects/{projectId}/bim-lw/viewer-session/components', 'get', 'listDataHubBimLwViewerComponents'],
  ['/api/data-steward/projects/{projectId}/bim-lw/viewer-session/artifacts/{artifactHandle}/content', 'get', 'readDataHubBimLwViewerArtifactContent'],
  ['/api/data-steward/projects/{projectId}/bim-lw/viewer-session/artifacts/{artifactHandle}/content', 'head', 'headDataHubBimLwViewerArtifactContent'],
  ['/api/collaboration/projects/{projectId}/bim-lw/models/{modelId}/revisions/{revisionId}/viewer-launches', 'post', 'createCollaborationBimLwViewerLaunch'],
  ['/api/collaboration/projects/{projectId}/bim-lw/ready-models', 'get', 'listCollaborationBimLwReadyModels'],
  ['/api/collaboration/projects/{projectId}/bim-lw/viewer-launches:exchange', 'post', 'exchangeCollaborationBimLwViewerLaunch'],
  ['/api/collaboration/projects/{projectId}/bim-lw/viewer-session/artifacts', 'get', 'listCollaborationBimLwViewerArtifacts'],
  ['/api/collaboration/projects/{projectId}/bim-lw/viewer-session/components', 'get', 'listCollaborationBimLwViewerComponents'],
  ['/api/collaboration/projects/{projectId}/bim-lw/viewer-session/artifacts/{artifactHandle}/content', 'get', 'readCollaborationBimLwViewerArtifactContent'],
  ['/api/collaboration/projects/{projectId}/bim-lw/viewer-session/artifacts/{artifactHandle}/content', 'head', 'headCollaborationBimLwViewerArtifactContent'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}:open-model-preview', 'post', 'openCollaborationFileModelPreview'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/model-preview-status', 'get', 'readCollaborationFileModelPreviewStatus'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}:retry-model-preview', 'post', 'retryCollaborationFileModelPreview'],
  ['/api/collaboration/projects/{projectId}/files-v2/files/{fileId}:prioritize-model-preview', 'post', 'prioritizeCollaborationFileModelPreview'],
  ['/api/collaboration/projects/{projectId}/bim-lw/dashboard', 'get', 'readCollaborationProjectBimLwDashboard'],
  ['/api/collaboration/projects/{projectId}/bim-lw/automation-policy', 'patch', 'updateCollaborationProjectBimLwAutomationPolicy'],
  ['/api/collaboration/projects/{projectId}/bim-lw/activity', 'get', 'listCollaborationModelActivity'],
  ['/api/core/admin/bim-lw/automation-policy', 'get', 'readGlobalBimLwAutomationPolicy'],
  ['/api/core/admin/bim-lw/automation-policy', 'patch', 'updateGlobalBimLwAutomationPolicy'],
  ['/api/mobile/v1/projects/{projectId}/bim-lw/models/{modelId}/revisions/{revisionId}/viewer-launches', 'post', 'createMobileBimLwViewerLaunch'],
  ['/api/mobile/v1/projects/{projectId}/bim-lw/ready-models', 'get', 'listMobileBimLwReadyModels'],
  ['/api/mobile/v1/projects/{projectId}/bim-lw/viewer-launches:exchange', 'post', 'exchangeMobileBimLwViewerLaunch'],
  ['/api/mobile/v1/projects/{projectId}/bim-lw/viewer-session/artifacts', 'get', 'listMobileBimLwViewerArtifacts'],
  ['/api/mobile/v1/projects/{projectId}/bim-lw/viewer-session/components', 'get', 'listMobileBimLwViewerComponents'],
  ['/api/mobile/v1/projects/{projectId}/bim-lw/viewer-session/artifacts/{artifactHandle}/content', 'get', 'readMobileBimLwViewerArtifactContent'],
  ['/api/mobile/v1/projects/{projectId}/bim-lw/viewer-session/artifacts/{artifactHandle}/content', 'head', 'headMobileBimLwViewerArtifactContent'],
  ['/api/data-steward/projects/{projectId}/bim-lw/models/{modelId}/versions', 'get', 'readDataHubBimLwModelTimeline'],
  ['/api/data-steward/projects/{projectId}/bim-lw/models/{modelId}/revisions/{revisionId}/preview-shares', 'post', 'createDataHubBimLwPreviewShare'],
  ['/api/data-steward/projects/{projectId}/bim-lw/preview-shares/{shareId}/expiry', 'patch', 'extendDataHubBimLwPreviewShare'],
  ['/api/data-steward/projects/{projectId}/bim-lw/preview-shares/{shareId}', 'delete', 'revokeDataHubBimLwPreviewShare'],
  ['/api/collaboration/projects/{projectId}/bim-lw/models/{modelId}/versions', 'get', 'readCollaborationBimLwModelTimeline'],
  ['/api/collaboration/projects/{projectId}/bim-lw/models/{modelId}/revisions/{revisionId}/preview-shares', 'post', 'createCollaborationBimLwPreviewShare'],
  ['/api/collaboration/projects/{projectId}/bim-lw/preview-shares/{shareId}/expiry', 'patch', 'extendCollaborationBimLwPreviewShare'],
  ['/api/collaboration/projects/{projectId}/bim-lw/preview-shares/{shareId}', 'delete', 'revokeCollaborationBimLwPreviewShare'],
  ['/api/mobile/v1/projects/{projectId}/bim-lw/models/{modelId}/versions', 'get', 'readMobileBimLwModelTimeline'],
  ['/api/mobile/v1/projects/{projectId}/bim-lw/models/{modelId}/revisions/{revisionId}/preview-shares', 'post', 'createMobileBimLwPreviewShare'],
  ['/api/mobile/v1/projects/{projectId}/bim-lw/preview-shares/{shareId}/expiry', 'patch', 'extendMobileBimLwPreviewShare'],
  ['/api/mobile/v1/projects/{projectId}/bim-lw/preview-shares/{shareId}', 'delete', 'revokeMobileBimLwPreviewShare'],
  ['/api/public/bim-lw/model-preview/shares:exchange', 'post', 'exchangePublicBimLwPreviewShare'],
  ['/api/public/bim-lw/model-preview/session', 'get', 'readPublicBimLwPreviewContext'],
  ['/api/public/bim-lw/model-preview/session/resources', 'get', 'listPublicBimLwPreviewResources'],
  ['/api/public/bim-lw/model-preview/session/components', 'get', 'listPublicBimLwPreviewComponents'],
  ['/api/public/bim-lw/model-preview/session/components/{componentRef}/properties', 'get', 'readPublicBimLwPreviewComponentProperties'],
  ['/api/public/bim-lw/model-preview/session/resources/{resourceHandle}/content', 'get', 'readPublicBimLwPreviewResource'],
  ['/api/public/bim-lw/model-preview/session/resources/{resourceHandle}/content', 'head', 'headPublicBimLwPreviewResource']
] as const;

const COLLABORATION_MESSAGING_OPERATION_GATES = [
  [
    '/api/collaboration/projects/{projectId}/conversations',
    'get',
    'listCollaborationConversations',
    'ConversationListResponse',
    null
  ],
  [
    '/api/collaboration/projects/{projectId}/direct-conversations',
    'post',
    'openCollaborationDirectConversation',
    'DirectConversationResponse',
    'DirectConversationRequest'
  ],
  [
    '/api/collaboration/projects/{projectId}/conversations/{conversationId}/messages',
    'get',
    'listCollaborationMessages',
    'MessagePage',
    null
  ],
  [
    '/api/collaboration/projects/{projectId}/conversations/{conversationId}/messages',
    'post',
    'sendCollaborationMessage',
    'SendMessageResponse',
    'SendMessageRequest'
  ],
  [
    '/api/collaboration/projects/{projectId}/conversations/{conversationId}/read-position',
    'put',
    'updateCollaborationReadPosition',
    'ReadPositionResponse',
    'ReadPositionRequest'
  ],
  [
    '/api/collaboration/projects/{projectId}/unread-summary',
    'get',
    'getCollaborationUnreadSummary',
    'UnreadSummaryResponse',
    null
  ],
  [
    '/api/collaboration/projects/{projectId}/mentions/me',
    'get',
    'listCollaborationMentions',
    'MentionPage',
    null
  ],
  [
    '/api/collaboration/projects/{projectId}/audit-events',
    'get',
    'listCollaborationAuditEvents',
    'AuditEventPage',
    null
  ],
  [
    '/api/collaboration/projects/{projectId}/mention-candidates',
    'get',
    'listCollaborationMentionCandidates',
    'MentionCandidateListResponse',
    null
  ]
] as const;

const MOBILE_MESSAGING_OPERATION_GATES = [
  [
    '/api/mobile/v1/messaging/inbox',
    'get',
    'listMobileMessagingInbox',
    'MobileMessagingInboxResponse',
    null
  ],
  [
    '/api/mobile/v1/messaging/unread-summary',
    'get',
    'getMobileMessagingUnreadSummary',
    'MobileMessagingUnreadSummaryResponse',
    null
  ],
  [
    '/api/mobile/v1/messaging/mentions/me',
    'get',
    'listMobileMessagingMentions',
    'MobileMessagingMentionPage',
    null
  ],
  [
    '/api/mobile/v1/messaging/notification-preference',
    'get',
    'getMobileMessagingNotificationPreference',
    'MobileMessagingNotificationStatus',
    null
  ],
  [
    '/api/mobile/v1/messaging/notification-preference',
    'put',
    'updateMobileMessagingNotificationPreference',
    'MobileMessagingNotificationStatus',
    'MobileMessagingNotificationPreferenceRequest'
  ],
  [
    '/api/mobile/v1/projects/{projectId}/conversations',
    'get',
    'listMobileProjectConversations',
    'ConversationListResponse',
    null
  ],
  [
    '/api/mobile/v1/projects/{projectId}/direct-conversations',
    'post',
    'openMobileDirectConversation',
    'DirectConversationResponse',
    'DirectConversationRequest'
  ],
  [
    '/api/mobile/v1/projects/{projectId}/conversations/{conversationId}/messages',
    'get',
    'listMobileConversationMessages',
    'MessagePage',
    null
  ],
  [
    '/api/mobile/v1/projects/{projectId}/conversations/{conversationId}/messages',
    'post',
    'sendMobileConversationMessage',
    'SendMessageResponse',
    'SendMessageRequest'
  ],
  [
    '/api/mobile/v1/projects/{projectId}/conversations/{conversationId}/read-position',
    'put',
    'updateMobileConversationReadPosition',
    'ReadPositionResponse',
    'ReadPositionRequest'
  ],
  [
    '/api/mobile/v1/projects/{projectId}/mention-candidates',
    'get',
    'listMobileMentionCandidates',
    'MentionCandidateListResponse',
    null
  ]
] as const;

const PROJECT_CONTRACT_QUERY_OPERATION_GATES = [
  [
    '/api/data-steward/projects/{projectId}/contract-profile',
    'get',
    'getDataHubProjectContractProfile'
  ],
  [
    '/api/collaboration/projects/{projectId}/contract-profile',
    'get',
    'getCollaborationProjectContractProfile'
  ],
  [
    '/api/mobile/v1/projects/{projectId}/contract-profile',
    'get',
    'getMobileProjectContractProfile'
  ]
] as const;

const CONTRACT_SCHEMA_NAMES = [
  'FileAction',
  'FileAvailabilityReason',
  'UnifiedFileStorageState',
  'UnifiedFileErrorCode',
  'UnifiedFileResourceIdentity',
  'UnifiedFileResourceAccess',
  'UnifiedFileContentSafety',
  'FileSearchScope',
  'FileSearchMatchType',
  'FileDirectoryIdentityMode',
  'FileThumbnailSource',
  'UnifiedFileBreadcrumb',
  'UnifiedFileBrowserEntry',
  'UnifiedFileBrowserPage',
  'UnifiedFileDetail',
  'UnifiedFileAccessTicket',
  'UnifiedFileThumbnail',
  'UnifiedFileThumbnailAccessTicket',
  'UnifiedFileCreateDirectoryRequest',
  'UnifiedFileRenameRequest',
  'UnifiedFileMoveRequest',
  'UnifiedFileCopyFileRequest',
  'UnifiedFileTrashRequest',
  'UnifiedFileRestoreRequest',
  'UnifiedFileCommandResult',
  'UnifiedFileTrashEntry',
  'UnifiedFileTrashPage',
  'UnifiedFilePrepareUploadEntry',
  'UnifiedFilePrepareUploadRequest',
  'UnifiedFileUploadEntry',
  'UnifiedFileUploadReceivedPart',
  'UnifiedFileUploadSession',
  'UnifiedFileUploadPart',
  'UnifiedFileProjectChange',
  'UnifiedFileProjectChanges',
  'UnifiedFileFileVersion',
  'UnifiedFileFileVersionPage',
  'UnifiedFilePrepareVersionUploadRequest',
  'UnifiedFileSwitchCurrentVersionRequest',
  'UnifiedFileDirectoryCopyRequest',
  'UnifiedFileBatchCommandItem',
  'UnifiedFileBatchCommandRequest',
  'UnifiedFileBatchCommandItemResult',
  'UnifiedFileBatchCommandResult',
  'UnifiedFileZipSelection',
  'UnifiedFileZipPrepareRequest',
  'UnifiedFileCancelTaskRequest',
  'UnifiedFileFileTaskFailure',
  'UnifiedFileFileTask',
  'UnifiedFileZipDownloadTicket',
  'CollaborationFileNotificationItem',
  'CollaborationFileNotificationPage',
  'CollaborationFileNotificationUnreadCount',
  'OfficeUploadGrant',
  'RelatedFileLink',
  'RelatedFilesPage'
] as const;

const RESUMABLE_UPLOAD_CONTRACT_SCHEMA_NAMES = [
  'ResumableUploadState',
  'ResumableUploadConflictAction',
  'ResumableUploadErrorCode',
  'ResumableUploadPrepareEntry',
  'ResumableUploadPrepareRequest',
  'ResumableUploadEntry',
  'ResumableUploadReceivedPart',
  'ResumableUploadSession',
  'ResumableUploadPartReceipt',
  'ResumableUploadTarget',
  'ResumableUploadConflictDecision'
] as const;

const FILE_DELIVERY_CONTRACT_SCHEMA_NAMES = [
  'FileDeliveryDownloadMode',
  'FileDeliveryPreparationState',
  'FileDeliveryCacheState',
  'FileDeliveryShareState',
  'FileDeliveryErrorCode',
  'FileDeliveryPreparation',
  'FileDeliveryShareCreateRequest',
  'FileDeliveryShareRenewRequest',
  'FileDeliveryShareCreateResult',
  'FileDeliveryShareResolveResult',
  'FileDeliveryShareGrant',
  'FileDeliveryShareAccessRequest',
  'FileDeliveryPublicShareSummary',
  'FileDeliveryShareAccessSession',
  'FileDeliveryShareDownloadSession',
  'FileDeliveryShareDownloadReceiptRequest',
  'FileDeliveryShareDownloadReceipt',
  'FileDeliveryAuthenticatedDownloadSession',
  'FileDeliveryUnifiedDownloadDecision',
  'FileDeliveryCacheUsageSummary',
  'FileDeliveryNotification'
] as const;

const BIM_LW_VIEWER_CONTRACT_SCHEMA_NAMES = [
  'ViewerAction',
  'FileModelPreviewResult',
  'ProjectBimLwSummary',
  'ProjectBimLwItem',
  'ProjectBimLwExecutionCapability',
  'ProjectBimLwDashboard',
  'CollaborationModelActivityStatus',
  'CollaborationModelActivityItem',
  'CollaborationModelActivityPage',
  'AutomationPolicyView',
  'WorkerNodeView',
  'ProjectBimLwQueueSummary',
  'AutomationPolicyUpdateRequest',
  'PriorityUpdateResult',
  'ViewerArtifactCode',
  'ReadyModelSummary',
  'ReadyModelPage',
  'ViewerLaunch',
  'ViewerLaunchExchangeRequest',
  'ViewerSession',
  'ViewerArtifact',
  'ViewerArtifactCatalog',
  'StandardMappingStatus',
  'ComponentRow',
  'ComponentPage',
  'ReadinessLevel',
  'ViewerCapability',
  'ModelTimeline',
  'ModelVersion',
  'CreatePreviewShareRequest',
  'ExtendPreviewShareRequest',
  'PreviewShare',
  'PublicExchangeRequest',
  'PublicViewerContext',
  'Vector3',
  'ComponentBounds',
  'PreviewComponentSummary',
  'PreviewComponentPage',
  'PropertyItem',
  'PropertyGroup',
  'PreviewComponentProperties',
  'PublicViewerResource',
  'PublicViewerResourceCatalog'
] as const;

const COLLABORATION_CONTRACT_SCHEMA_NAMES = [
  'DirectConversationState',
  'CollaborationProjectMemberDirectoryEntry',
  'CollaborationMessageType',
  'CollaborationConversationType',
  'MemberSummary',
  'Message',
  'ConversationSummary',
  'ConversationListResponse',
  'DirectConversationRequest',
  'DirectConversationResponse',
  'SendMessageRequest',
  'SendMessageResponse',
  'MessagePage',
  'ReadPositionRequest',
  'ReadPositionResponse',
  'UnreadSummaryResponse',
  'MentionPage',
  'MentionCandidateListResponse',
  'MobileMessagingErrorCode',
  'MobileNotificationDeliveryState',
  'MobileMessagingProjectSummary',
  'MobileMessagingInboxItem',
  'MobileMessagingInboxResponse',
  'MobileMessagingProjectUnreadSummary',
  'MobileMessagingUnreadSummaryResponse',
  'MobileMessagingMentionItem',
  'MobileMessagingMentionPage',
  'MobileMessagingNotificationPreferenceRequest',
  'MobileMessagingNotificationStatus',
  'AuditTarget',
  'AuditEvent',
  'AuditEventPage'
] as const;

const PROJECT_CONTRACT_SCHEMA_NAMES = [
  'ProjectContractPaymentStatus',
  'ProjectContractAction',
  'ProjectContractStage',
  'ProjectContractLegacySummary',
  'ProjectContractProfile'
] as const;

const PROJECT_MEMBER_DIRECTORY_FIELDS = [
  'memberId',
  'userId',
  'displayName',
  'phoneMasked',
  'memberType',
  'unitId',
  'unitName',
  'roleIds',
  'roleNames',
  'status',
  'authVersion',
  'directConversationState',
  'directConversationTargetId',
  'isCurrentUser'
] as const;

const PROJECT_MEMBER_DIRECTORY_NULLABLE_FIELDS = new Set([
  'phoneMasked',
  'unitId',
  'unitName',
  'directConversationTargetId'
]);

const PROJECT_MEMBER_DIRECTORY_SCALAR_TYPES: Record<string, string> = {
  memberId: 'integer',
  userId: 'integer',
  displayName: 'string',
  phoneMasked: 'string',
  memberType: 'string',
  unitId: 'integer',
  unitName: 'string',
  status: 'string',
  authVersion: 'integer',
  directConversationTargetId: 'string',
  isCurrentUser: 'boolean'
};

const ENUM_CONSTANT_NAMES: Record<string, string> = {
  NasProjectCreationKind: 'NAS_PROJECT_CREATION_KINDS',
  NasInitializationMode: 'NAS_INITIALIZATION_MODES',
  NasInitializationStatus: 'NAS_INITIALIZATION_STATUSES',
  NasInitializationPhase: 'NAS_INITIALIZATION_PHASES',
  ModelFileInventoryState: 'MODEL_FILE_INVENTORY_STATES',
  CollaborationConversationType: 'COLLABORATION_CONVERSATION_TYPES',
  CollaborationMessageType: 'COLLABORATION_MESSAGE_TYPES',
  DirectConversationState: 'DIRECT_CONVERSATION_STATES',
  MobileMessagingErrorCode: 'MOBILE_MESSAGING_ERROR_CODES',
  MobileNotificationDeliveryState: 'MOBILE_NOTIFICATION_DELIVERY_STATES',
  FileAction: 'FILE_ACTIONS',
  FileAvailabilityReason: 'FILE_AVAILABILITY_REASONS',
  UnifiedFileStorageState: 'UNIFIED_FILE_STORAGE_STATES',
  CollaborationModelActivityStatus: 'COLLABORATION_MODEL_ACTIVITY_STATUSES',
  ResumableUploadState: 'RESUMABLE_UPLOAD_STATES',
  ResumableUploadConflictAction: 'RESUMABLE_UPLOAD_CONFLICT_ACTIONS',
  ResumableUploadErrorCode: 'RESUMABLE_UPLOAD_ERROR_CODES',
  FileDeliveryPreparationState: 'FILE_DELIVERY_PREPARATION_STATES',
  FileDeliveryDownloadMode: 'FILE_DELIVERY_DOWNLOAD_MODES',
  FileDeliveryCacheState: 'FILE_DELIVERY_CACHE_STATES',
  FileDeliveryShareState: 'FILE_DELIVERY_SHARE_STATES',
  FileDeliveryErrorCode: 'FILE_DELIVERY_ERROR_CODES',
  ViewerAction: 'BIM_LW_VIEWER_ACTIONS',
  ViewerArtifactCode: 'BIM_LW_VIEWER_ARTIFACT_CODES',
  ReadinessLevel: 'BIM_LW_READINESS_LEVELS',
  ViewerCapability: 'BIM_LW_VIEWER_CAPABILITIES',
  StandardMappingStatus: 'STANDARD_MAPPING_STATUSES',
  UnifiedFileErrorCode: 'UNIFIED_FILE_ERROR_CODES',
  FileSearchScope: 'FILE_SEARCH_SCOPES',
  FileSearchMatchType: 'FILE_SEARCH_MATCH_TYPES',
  FileDirectoryIdentityMode: 'FILE_DIRECTORY_IDENTITY_MODES',
  FileThumbnailSource: 'FILE_THUMBNAIL_SOURCES',
  ProjectContractPaymentStatus: 'PROJECT_CONTRACT_PAYMENT_STATUSES',
  ProjectContractAction: 'PROJECT_CONTRACT_ACTIONS'
};

const FORBIDDEN_COLLABORATION_PUBLIC_FIELDS = new Set([
  'bucket',
  'bucketname',
  'body',
  'cookie',
  'csrf',
  'databaseid',
  'dbid',
  'detailsjson',
  'internalid',
  'miniokey',
  'naspath',
  'objectkey',
  'password',
  'storageid',
  'storageobjectid',
  'token'
]);

const OPAQUE_COLLABORATION_ID_FIELDS = new Set([
  'conversationid',
  'lastreadmessageid',
  'memberid',
  'messageid',
  'userid'
]);

const FORBIDDEN_FILE_DELIVERY_FIELDS = new Set([
  'bucket',
  'bucketname',
  'objectkey',
  'extractcodeciphertext',
  'extractcodenonce',
  'extractcodekeyversion',
  'naspath',
  'secretid',
  'secretkey',
  'storageuri'
]);

export function renderTemporaryWorkspaceContracts(document: OpenApiDocument): string {
  const names = ['TemporaryWorkspaceCreateRequest', 'TemporaryWorkspace', 'TemporaryWorkspaceCreateResult',
    'TemporaryWorkspaceCapabilities', 'TemporaryWorkspaceEmployee', 'ModelFileInventoryState',
    'ModelFileInventorySummary', 'ModelFileInventoryItem', 'ModelFileInventoryPage'];
  const sourceSchemas = document.components?.schemas;
  if (!sourceSchemas) throw new Error('OpenAPI document has no components.schemas');
  const schemas = {...sourceSchemas};
  const inlineState = schemas.ModelFileInventoryItem?.properties?.state;
  if (!schemas.ModelFileInventoryState && inlineState?.type === 'string' && inlineState.enum?.length
    && inlineState.enum.every(value => typeof value === 'string')) {
    schemas.ModelFileInventoryState = inlineState;
  }
  const missing = names.filter(name => !schemas[name]);
  if (missing.length) throw new Error(`OpenAPI is missing temporary workspace schemas: ${missing.join(', ')}`);
  for (const name of names) assertNoForbiddenFileDeliveryFields(schemas[name]!, name, schemas, new Set([name]));
  return ['// Generated from the backend OpenAPI document. Do not edit by hand.',
    "import type { UnifiedFileBrowserEntry } from './unified-file-contracts.js';",
    "import type { ProjectBimLwItem } from './bim-lw-viewer-contracts.js';", '',
    ...names.map(name => name === 'ModelFileInventorySummary'
      ? renderInterface(name, schemas[name]!, field => field.type === 'object'
        && typeof field.additionalProperties === 'object'
        ? `Record<string, ${renderType(field.additionalProperties)}>` : renderType(field))
      : renderNamedSchema(name, schemas[name]!))].join('\n').trimEnd() + '\n';
}

export function renderUnifiedFileContracts(document: OpenApiDocument): string {
  const schemas = document.components?.schemas;
  if (!schemas) {
    throw new Error('OpenAPI document has no components.schemas');
  }
  const missing = CONTRACT_SCHEMA_NAMES.filter(name => !schemas[name]);
  if (missing.length > 0) {
    throw new Error(`OpenAPI is missing unified file schemas: ${missing.join(', ')}`);
  }

  const sections = CONTRACT_SCHEMA_NAMES.map(name => renderNamedSchema(name, schemas[name]!));
  return [
    '// Generated from the backend OpenAPI document. Do not edit by hand.',
    '',
    ...sections
  ].join('\n').trimEnd() + '\n';
}

export function renderNasInitializationContracts(document: OpenApiDocument): string {
  const schemas = document.components?.schemas ?? {};
  const missing = NAS_INITIALIZATION_SCHEMA_NAMES.filter(name => !schemas[name]);
  if (missing.length) throw new Error(`OpenAPI is missing NAS initialization schemas: ${missing.join(', ')}`);
  const visit = (schema: OpenApiSchema, path: string): void => {
    for (const [field, value] of Object.entries(schema.properties ?? {})) {
      if (PRIVATE_NAS_FIELDS.has(field.toLowerCase())) throw new Error(`private NAS initialization field: ${path}.${field}`);
      visit(value, `${path}.${field}`);
    }
    if (schema.items) visit(schema.items, `${path}[]`);
    for (const variant of [...schema.allOf ?? [], ...schema.anyOf ?? [], ...schema.oneOf ?? []]) visit(variant, path);
    if (schema.additionalProperties && typeof schema.additionalProperties === 'object') visit(schema.additionalProperties, path);
    if (schema.$ref) {
      const name = localSchemaReferenceName(schema.$ref);
      if (!(NAS_INITIALIZATION_SCHEMA_NAMES as readonly string[]).includes(name)) {
        throw new Error(`private NAS initialization field: unexpected schema reference ${name}`);
      }
    }
  };
  for (const name of NAS_INITIALIZATION_SCHEMA_NAMES) visit(schemas[name]!, name);
  return ['// Generated from the backend OpenAPI document. Do not edit by hand.', '',
    ...NAS_INITIALIZATION_SCHEMA_NAMES.map(name => renderNamedSchema(name, schemas[name]!))].join('\n').trimEnd() + '\n';
}

export function renderNasCopyCleanupContracts(document: OpenApiDocument): string {
  const schemas = document.components?.schemas ?? {};
  const missing = NAS_COPY_CLEANUP_SCHEMA_NAMES.filter(name => !schemas[name]);
  if (missing.length) throw new Error(`OpenAPI is missing NAS copy cleanup schemas: ${missing.join(', ')}`);
  const privateFields = new Set([...PRIVATE_NAS_FIELDS, 'physicalversion', 'versionid', 'etag', 'providerdigest',
    'sourceuridigest', 'sourcepathdigest', 'intentdigest', 'commandid', 'executiontokendigest']);
  const visit = (schema: OpenApiSchema): void => {
    for (const [field, value] of Object.entries(schema.properties ?? {})) {
      if (privateFields.has(field.toLowerCase())) throw new Error(`private NAS copy cleanup field: ${field}`);
      visit(value);
    }
    if (schema.items) visit(schema.items);
    for (const variant of [...schema.allOf ?? [], ...schema.anyOf ?? [], ...schema.oneOf ?? []]) visit(variant);
    if (schema.additionalProperties && typeof schema.additionalProperties === 'object') visit(schema.additionalProperties);
    if (schema.$ref && !(NAS_COPY_CLEANUP_SCHEMA_NAMES as readonly string[]).includes(localSchemaReferenceName(schema.$ref)))
      throw new Error('private NAS copy cleanup field: unexpected schema reference');
  };
  for (const name of NAS_COPY_CLEANUP_SCHEMA_NAMES) visit(schemas[name]!);
  return ['// Generated from the backend OpenAPI document. Do not edit by hand.', '',
    ...NAS_COPY_CLEANUP_SCHEMA_NAMES.map(name => renderNamedSchema(name, schemas[name]!))].join('\n').trimEnd() + '\n';
}

export function assertNasCopyCleanupOperations(document: OpenApiDocument): void {
  const base = '/api/data-steward/storage-copy-cleanup';
  for (const [suffix, method, expected] of NAS_COPY_CLEANUP_OPERATIONS) {
    const operation = document.paths?.[base + suffix]?.[method];
    if (operation?.operationId !== expected) throw new Error(`NAS copy cleanup operation drift: ${method.toUpperCase()} ${base + suffix}`);
    if (method !== 'post') continue;
    const parameters = operation.parameters?.map(parameter => resolveOpenApiParameter(document, parameter, new Set())) ?? [];
    if (!parameters.some(parameter => parameter.in === 'header' && parameter.name?.toLowerCase() === 'idempotency-key'
      && parameter.required && parameter.schema?.type === 'string')) throw new Error('NAS copy cleanup requires Idempotency-Key');
    if (!operation.requestBody?.required) throw new Error('NAS copy cleanup requires a command body');
  }
}

export function assertNasInitializationOperations(document: OpenApiDocument): void {
  const base = '/api/data-steward/nas-initialization';
  for (const [suffix, method, expected] of NAS_INITIALIZATION_OPERATION_GATES) {
    if (document.paths?.[base + suffix]?.[method]?.operationId !== expected) {
      throw new Error(`NAS initialization operation drift: ${method.toUpperCase()} ${base + suffix}`);
    }
  }
  const operation = document.paths![base + '/candidates/{candidateHandle}:initialize']!.post!;
  const parameters = operation.parameters?.map(parameter => resolveOpenApiParameter(document, parameter, new Set())) ?? [];
  if (!parameters.some(parameter => parameter.in === 'header' && parameter.name?.toLowerCase() === 'idempotency-key'
    && parameter.required && parameter.schema?.type === 'string')) {
    throw new Error('NAS initialization requires Idempotency-Key');
  }
}

export function renderResumableUploadContracts(document: OpenApiDocument): string {
  const schemas = document.components?.schemas;
  if (!schemas) {
    throw new Error('OpenAPI document has no components.schemas');
  }
  const missing = RESUMABLE_UPLOAD_CONTRACT_SCHEMA_NAMES.filter(name => !schemas[name]);
  if (missing.length > 0) {
    throw new Error(`OpenAPI is missing resumable upload schemas: ${missing.join(', ')}`);
  }
  const sections = RESUMABLE_UPLOAD_CONTRACT_SCHEMA_NAMES.map(name => renderNamedSchema(name, schemas[name]!));
  return [
    '// Generated from the backend OpenAPI document. Do not edit by hand.',
    '',
    ...sections
  ].join('\n').trimEnd() + '\n';
}

export function renderFileDeliveryContracts(document: OpenApiDocument): string {
  const schemas = document.components?.schemas;
  if (!schemas) {
    throw new Error('OpenAPI document has no components.schemas');
  }
  const missing = FILE_DELIVERY_CONTRACT_SCHEMA_NAMES.filter(name => !schemas[name]);
  if (missing.length > 0) {
    throw new Error(`OpenAPI is missing file delivery schemas: ${missing.join(', ')}`);
  }
  for (const name of FILE_DELIVERY_CONTRACT_SCHEMA_NAMES) {
    assertNoForbiddenFileDeliveryFields(
      schemas[name]!,
      name,
      schemas,
      new Set([name])
    );
  }
  const sections = FILE_DELIVERY_CONTRACT_SCHEMA_NAMES.map(
    name => renderNamedSchema(name, schemas[name]!)
  );
  return [
    '// Generated from the backend OpenAPI document. Do not edit by hand.',
    '',
    ...sections
  ].join('\n').trimEnd() + '\n';
}

export function renderBimLwViewerContracts(document: OpenApiDocument): string {
  const schemas = document.components?.schemas;
  if (!schemas) {
    throw new Error('OpenAPI document has no components.schemas');
  }
  const missing = BIM_LW_VIEWER_CONTRACT_SCHEMA_NAMES.filter(name => !schemas[name]);
  if (missing.length > 0) {
    throw new Error(`OpenAPI is missing BIM-LW Viewer schemas: ${missing.join(', ')}`);
  }
  for (const name of BIM_LW_VIEWER_CONTRACT_SCHEMA_NAMES) {
    assertNoForbiddenFileDeliveryFields(schemas[name]!, name, schemas, new Set([name]));
  }
  const sections = BIM_LW_VIEWER_CONTRACT_SCHEMA_NAMES.map(
    name => renderNamedSchema(name, schemas[name]!)
  );
  const errors = [
    'BIM_LW_VIEWER_NOT_READY',
    'BIM_LW_VIEWER_LAUNCH_INVALID',
    'BIM_LW_VIEWER_SESSION_INVALID',
    'BIM_LW_VIEWER_SOURCE_CHANGED',
    'BIM_LW_VIEWER_ARTIFACT_NOT_FOUND',
    'BIM_LW_VIEWER_ARTIFACT_UNAVAILABLE',
    'BIM_LW_VIEWER_RANGE_NOT_SATISFIABLE',
    'BIM_LW_VIEWER_COMPONENT_QUERY_INVALID',
    'BIM_LW_VIEWER_COMPONENTS_NOT_READY',
    'BIM_LW_VIEWER_READY_MODEL_QUERY_INVALID',
    'BIM_LW_SOURCE_NOT_FOUND',
    'BIM_LW_SOURCE_NOT_READY',
    'BIM_LW_SOURCE_CHANGED',
    'BIM_LW_SOURCE_UNSUPPORTED',
    'BIM_LW_RETRY_NOT_AVAILABLE',
    'BIM_LW_PREVIEW_MODEL_NOT_FOUND',
    'BIM_LW_INTERACTIVE_NOT_READY',
    'BIM_LW_GEOMETRY_NOT_READY',
    'BIM_LW_PUBLIC_SHARE_UNSUPPORTED',
    'BIM_LW_PREVIEW_SHARE_FORBIDDEN',
    'BIM_LW_PREVIEW_SHARE_INACTIVE',
    'BIM_LW_PREVIEW_SHARE_NOT_FOUND',
    'BIM_LW_PREVIEW_SHARE_SOURCE_INVALID',
    'BIM_LW_PUBLIC_VIEWER_SESSION_EXPIRED',
    'BIM_LW_COMPONENT_QUERY_INVALID',
    'BIM_LW_COMPONENT_NOT_FOUND',
    'BIM_LW_COMPONENT_PROPERTIES_UNAVAILABLE',
    'BIM_LW_COMPONENT_PROPERTIES_TOO_LARGE',
    'BIM_LW_VIEWER_RESOURCE_NOT_FOUND',
    'BIM_LW_PREVIEW_SHARE_CONFLICT',
    'BIM_LW_PREVIEW_SHARE_EXPIRY_INVALID'
  ];
  const errorSection = `export const BIM_LW_VIEWER_ERROR_CODES = [`
    + `${errors.map(tsLiteral).join(', ')}] as const;\n`
    + 'export type BimLwViewerErrorCode = '
    + '(typeof BIM_LW_VIEWER_ERROR_CODES)[number];\n';
  const previewAliases = [
    "export type ModelPreviewState = FileModelPreviewResult['state'];",
    "export type ModelPreviewAction = NonNullable<FileModelPreviewResult['allowedActions']>[number];",
    ''
  ].join('\n');
  return [
    '// Generated from the backend OpenAPI document. Do not edit by hand.',
    '',
    ...sections,
    previewAliases,
    errorSection
  ].join('\n').trimEnd() + '\n';
}

function assertNoForbiddenFileDeliveryFields(
  schema: OpenApiSchema,
  path: string,
  schemas: Record<string, OpenApiSchema>,
  activeReferences: ReadonlySet<string>
): void {
  if (schema.$ref) {
    const referencedName = localSchemaReferenceName(schema.$ref);
    const referencedSchema = schemas[referencedName];
    if (!referencedSchema) {
      throw new Error(`missing file delivery schema reference ${schema.$ref} at ${path}`);
    }
    if (!activeReferences.has(referencedName)) {
      assertNoForbiddenFileDeliveryFields(
        referencedSchema,
        `${path}->${referencedName}`,
        schemas,
        new Set([...activeReferences, referencedName])
      );
    }
  }
  for (const [fieldName, fieldSchema] of Object.entries(schema.properties ?? {})) {
    const normalized = fieldName.toLowerCase().replace(/[^a-z0-9]/g, '');
    if (FORBIDDEN_FILE_DELIVERY_FIELDS.has(normalized)) {
      throw new Error(`forbidden file delivery field ${fieldName}`);
    }
    assertNoForbiddenFileDeliveryFields(
      fieldSchema,
      `${path}.${fieldName}`,
      schemas,
      activeReferences
    );
  }
  if (schema.items) {
    assertNoForbiddenFileDeliveryFields(schema.items, `${path}[]`, schemas, activeReferences);
  }
}

export function renderCollaborationContracts(document: OpenApiDocument): string {
  const schemas = document.components?.schemas;
  if (!schemas) {
    throw new Error('OpenAPI document has no components.schemas');
  }
  const missing = COLLABORATION_CONTRACT_SCHEMA_NAMES.filter(name => !schemas[name]);
  if (missing.length > 0) {
    throw new Error(
      `OpenAPI is missing collaboration schemas: ${missing.join(', ')}`
    );
  }
  assertProviderNeutralCollaborationSchemas(document);

  const sections = COLLABORATION_CONTRACT_SCHEMA_NAMES.map(
    name => renderNamedSchema(name, schemas[name]!)
  );
  return [
    '// Generated from the backend OpenAPI document. Do not edit by hand.',
    '',
    ...sections
  ].join('\n').trimEnd() + '\n';
}

export function renderProjectContractContracts(document: OpenApiDocument): string {
  const schemas = document.components?.schemas;
  if (!schemas) {
    throw new Error('OpenAPI document has no components.schemas');
  }
  const missing = PROJECT_CONTRACT_SCHEMA_NAMES.filter(name => !schemas[name]);
  if (missing.length > 0) {
    throw new Error(
      `OpenAPI is missing project contract schemas: ${missing.join(', ')}`
    );
  }

  const sections = PROJECT_CONTRACT_SCHEMA_NAMES.map(
    name => renderNamedSchema(name, schemas[name]!)
  );
  return [
    '// Generated from the backend OpenAPI document. Do not edit by hand.',
    '',
    ...sections
  ].join('\n').trimEnd() + '\n';
}

export function assertProviderNeutralCollaborationSchemas(
  document: OpenApiDocument
): void {
  const schemas = document.components?.schemas ?? {};
  assertExactProjectMemberDirectorySchema(schemas);
  for (const schemaName of COLLABORATION_CONTRACT_SCHEMA_NAMES) {
    const schema = schemas[schemaName];
    if (schema) {
      assertNoForbiddenFields(schema, schemaName, schemas, new Set([schemaName]));
    }
  }
}

export function assertMobileUnifiedFileAccessOperations(document: OpenApiDocument): void {
  for (const [path, method, expectedOperationId] of MOBILE_FILE_ACCESS_OPERATION_GATES) {
    const operationId = document.paths?.[path]?.[method]?.operationId;
    if (operationId !== expectedOperationId) {
      throw new Error(
        `mobile unified file operation drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedOperationId}, received ${operationId ?? 'missing'}`
      );
    }
  }
}

export function assertCollaborationFileManagerM1Operations(document: OpenApiDocument): void {
  for (const [path, method, expectedOperationId] of COLLABORATION_FILE_MANAGER_M1_OPERATION_GATES) {
    const operationId = document.paths?.[path]?.[method]?.operationId;
    if (operationId !== expectedOperationId) {
      throw new Error(
        `collaboration file manager M1 operation drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedOperationId}, received ${operationId ?? 'missing'}`
      );
    }
  }
}

export function assertCollaborationFileManagerM2Operations(document: OpenApiDocument): void {
  for (const [path, method, expectedOperationId] of COLLABORATION_FILE_MANAGER_M2_OPERATION_GATES) {
    const operationId = document.paths?.[path]?.[method]?.operationId;
    if (operationId !== expectedOperationId) {
      throw new Error(
        `collaboration file manager M2 operation drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedOperationId}, received ${operationId ?? 'missing'}`
      );
    }
  }
}

export function assertCollaborationFileSupplementalOperations(document: OpenApiDocument): void {
  for (const [path, method, expectedOperationId] of COLLABORATION_FILE_SUPPLEMENTAL_OPERATION_GATES) {
    const operationId = document.paths?.[path]?.[method]?.operationId;
    if (operationId !== expectedOperationId) {
      throw new Error(
        `collaboration file supplemental operation drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedOperationId}, received ${operationId ?? 'missing'}`
      );
    }
  }
}

export function assertResumableUploadOperations(document: OpenApiDocument): void {
  for (const [path, method, expectedOperationId] of RESUMABLE_UPLOAD_OPERATION_GATES) {
    const operationId = document.paths?.[path]?.[method]?.operationId;
    if (operationId !== expectedOperationId) {
      throw new Error(
        `resumable upload operation drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedOperationId}, received ${operationId ?? 'missing'}`
      );
    }
  }
}

export function assertFileDeliveryOperations(document: OpenApiDocument): void {
  for (const [path, method, expectedOperationId] of FILE_DELIVERY_OPERATION_GATES) {
    const operationId = document.paths?.[path]?.[method]?.operationId;
    if (operationId !== expectedOperationId) {
      throw new Error(
        `file delivery operation drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedOperationId}, received ${operationId ?? 'missing'}`
      );
    }
  }
}

export function assertBimLwViewerOperations(document: OpenApiDocument): void {
  for (const [path, method, expectedOperationId] of BIM_LW_VIEWER_OPERATION_GATES) {
    const operationId = document.paths?.[path]?.[method]?.operationId;
    if (operationId !== expectedOperationId) {
      throw new Error(
        `BIM-LW Viewer operation drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedOperationId}, received ${operationId ?? 'missing'}`
      );
    }
  }
}

export function assertProjectContractQueryOperations(document: OpenApiDocument): void {
  for (const [path, method, expectedOperationId] of PROJECT_CONTRACT_QUERY_OPERATION_GATES) {
    const operationId = document.paths?.[path]?.[method]?.operationId;
    if (operationId !== expectedOperationId) {
      throw new Error(
        `project contract query operation drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedOperationId}, received ${operationId ?? 'missing'}`
      );
    }
  }
}

export function assertCollaborationMessagingOperations(document: OpenApiDocument): void {
  const schemas = document.components?.schemas;
  if (!schemas) {
    throw new Error('OpenAPI document has no components.schemas');
  }
  assertExactProjectMemberDirectorySchema(schemas);
  const directoryPath = '/api/collaboration/projects/{projectId}/members';
  const directoryOperation = document.paths?.[directoryPath]?.get;
  if (directoryOperation?.operationId !== 'members') {
    throw new Error(
      'project member directory operation drift:'
      + ' GET /api/collaboration/projects/{projectId}/members'
      + ` expected members, received ${directoryOperation?.operationId ?? 'missing'}`
    );
  }
  const directorySuccessfulStatuses = Object.keys(directoryOperation.responses ?? {})
    .filter(status => /^2(?:\d{2}|XX)$/i.test(status));
  if (
    directorySuccessfulStatuses.length !== 1
    || directorySuccessfulStatuses[0] !== '200'
  ) {
    throw new Error(
      'project member directory successful response status drift:'
      + ' GET /api/collaboration/projects/{projectId}/members'
      + ` expected 200, received ${directorySuccessfulStatuses.join(', ') || 'missing'}`
    );
  }
  const directoryResponseRefs = new Set(
    Object.values(directoryOperation.responses?.['200']?.content ?? {})
      .map(mediaType => mediaType.schema?.$ref ?? 'inline')
  );
  const directoryResponseRef = [...directoryResponseRefs][0];
  const directoryResponseSchema = directoryResponseRefs.size === 1
    && directoryResponseRef !== undefined
    && directoryResponseRef !== 'inline'
    ? schemas[localSchemaReferenceName(directoryResponseRef)]
    : undefined;
  const directoryDataSchema = directoryResponseSchema?.properties?.data;
  if (
    !directoryDataSchema
    || !schemaIncludesType(directoryDataSchema, 'array')
    || directoryDataSchema.items?.$ref
      !== '#/components/schemas/CollaborationProjectMemberDirectoryEntry'
  ) {
    throw new Error(
      'project member directory response data schema drift:'
      + ' GET /api/collaboration/projects/{projectId}/members'
      + ' expected an array of CollaborationProjectMemberDirectoryEntry'
    );
  }
  assertNoForbiddenFields(
    { $ref: directoryResponseRef },
    'GET /api/collaboration/projects/{projectId}/members response',
    schemas,
    new Set()
  );
  const directoryEffectiveParameters = effectiveOperationParameters(
    document,
    directoryPath,
    directoryOperation
  );
  const directorySessionParameters = directoryEffectiveParameters.filter(
    parameter => parameter.name === 'X-Collaboration-Session'
  );
  const directoryHeaderParameters = directoryEffectiveParameters.filter(
    parameter => parameter.in === 'header'
  );
  const directorySessionParameter = directorySessionParameters[0];
  const directoryEffectiveSecurity =
    directoryOperation.security ?? document.security ?? [];
  if (
    directorySessionParameters.length !== 1
    || directoryHeaderParameters.length !== 1
    || directorySessionParameter?.in !== 'header'
    || directorySessionParameter.required !== false
    || directorySessionParameter.schema?.type !== 'string'
    || directoryEffectiveSecurity.length !== 0
  ) {
    throw new Error(
      'project member directory security binding drift:'
      + ' GET /api/collaboration/projects/{projectId}/members'
      + ' expected one optional string X-Collaboration-Session header'
      + ' and no alternate OpenAPI security scheme'
    );
  }
  for (
    const [
      path,
      method,
      expectedOperationId,
      expectedResponseSchema,
      expectedRequestSchema
    ]
    of COLLABORATION_MESSAGING_OPERATION_GATES
  ) {
    const operation = document.paths?.[path]?.[method];
    const operationId = operation?.operationId;
    if (operationId !== expectedOperationId) {
      throw new Error(
        `collaboration messaging operation drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedOperationId}, received ${operationId ?? 'missing'}`
      );
    }
    const successfulStatuses = Object.keys(operation?.responses ?? {})
      .filter(status => /^2(?:\d{2}|XX)$/i.test(status));
    if (successfulStatuses.length !== 1 || successfulStatuses[0] !== '200') {
      throw new Error(
        `collaboration messaging successful response status drift:`
        + ` ${method.toUpperCase()} ${path} expected 200, received`
        + ` ${successfulStatuses.join(', ') || 'missing'}`
      );
    }
    const responseRefs = new Set(
      Object.values(operation?.responses?.['200']?.content ?? {})
        .map(mediaType => mediaType.schema?.$ref ?? 'inline')
    );
    const expectedResponseRef =
      `#/components/schemas/ApiResponse${expectedResponseSchema}`;
    if (responseRefs.size !== 1 || !responseRefs.has(expectedResponseRef)) {
      throw new Error(
        `collaboration messaging response schema drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedResponseRef}, received ${[...responseRefs].join(', ') || 'missing'}`
      );
    }
    const expectedDataRef = `#/components/schemas/${expectedResponseSchema}`;
    const responseDataRef = schemas[`ApiResponse${expectedResponseSchema}`]
      ?.properties?.data?.$ref;
    if (responseDataRef !== expectedDataRef) {
      throw new Error(
        `collaboration messaging response data schema drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedDataRef}, received ${responseDataRef ?? 'missing'}`
      );
    }
    assertNoForbiddenFields(
      { $ref: expectedResponseRef },
      `${method.toUpperCase()} ${path} response`,
      schemas,
      new Set()
    );
    const requestContent = operation?.requestBody?.content ?? {};
    const requestMediaTypes = Object.keys(requestContent);
    const requestRefs = new Set(
      Object.values(requestContent)
        .map(mediaType => mediaType.schema?.$ref ?? 'inline')
    );
    const expectedRequestRef = expectedRequestSchema === null
      ? undefined
      : `#/components/schemas/${expectedRequestSchema}`;
    if (
      expectedRequestRef !== undefined
      && (
        requestMediaTypes.length !== 1
        || requestMediaTypes[0] !== 'application/json'
      )
    ) {
      throw new Error(
        `collaboration messaging request media type drift:`
        + ` ${method.toUpperCase()} ${path} expected application/json, received`
        + ` ${requestMediaTypes.join(', ') || 'missing'}`
      );
    }
    if (
      (
        expectedRequestRef === undefined
          ? operation?.requestBody !== undefined
          : (
              requestRefs.size !== 1
              || !requestRefs.has(expectedRequestRef)
              || operation?.requestBody?.required !== true
            )
      )
    ) {
      throw new Error(
        `collaboration messaging request schema drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedRequestRef ?? 'none'}, received`
        + ` ${[...requestRefs].join(', ') || 'missing'}`
      );
    }
    if (expectedRequestRef) {
      assertNoForbiddenFields(
        { $ref: expectedRequestRef },
        `${method.toUpperCase()} ${path} request`,
        schemas,
        new Set()
      );
    }
    const effectiveParameters = effectiveOperationParameters(
      document,
      path,
      operation
    );
    const sessionParameters = effectiveParameters.filter(
      parameter => parameter.name === 'X-Collaboration-Session'
    );
    const headerParameters = effectiveParameters.filter(
      parameter => parameter.in === 'header'
    );
    const sessionParameter = sessionParameters[0];
    const effectiveSecurity = operation?.security ?? document.security ?? [];
    if (
      sessionParameters.length !== 1
      || headerParameters.length !== 1
      || sessionParameter?.in !== 'header'
      || sessionParameter.required !== false
      || !sessionParameter.schema
      || sessionParameter.schema.type !== 'string'
      || effectiveSecurity.length !== 0
    ) {
      throw new Error(
        `collaboration messaging security binding drift: ${method.toUpperCase()} ${path}`
        + ' expected one optional string X-Collaboration-Session header'
        + ' and no alternate OpenAPI security scheme'
      );
    }
  }
}

function effectiveOperationParameters(
  document: OpenApiDocument,
  path: string,
  operation: OpenApiOperation | undefined
): OpenApiParameter[] {
  const effective = new Map<string, OpenApiParameter>();
  const pathParameters = resolveUniqueParameterLevel(
    document,
    document.paths?.[path]?.parameters ?? [],
    'path'
  );
  const operationParameters = resolveUniqueParameterLevel(
    document,
    operation?.parameters ?? [],
    'operation'
  );
  for (const resolved of pathParameters) {
    effective.set(`${resolved.in ?? ''}:${resolved.name ?? ''}`, resolved);
  }
  for (const resolved of operationParameters) {
    effective.set(`${resolved.in ?? ''}:${resolved.name ?? ''}`, resolved);
  }
  return [...effective.values()];
}

function resolveUniqueParameterLevel(
  document: OpenApiDocument,
  parameters: OpenApiParameter[],
  level: 'path' | 'operation'
): OpenApiParameter[] {
  const resolvedParameters: OpenApiParameter[] = [];
  const keys = new Set<string>();
  for (const parameter of parameters) {
    const resolved = resolveOpenApiParameter(document, parameter, new Set());
    const key = `${resolved.in ?? ''}:${resolved.name ?? ''}`;
    if (keys.has(key)) {
      throw new Error(`duplicate OpenAPI ${level} parameter ${key}`);
    }
    keys.add(key);
    resolvedParameters.push(resolved);
  }
  return resolvedParameters;
}

function resolveOpenApiParameter(
  document: OpenApiDocument,
  parameter: OpenApiParameter,
  activeReferences: ReadonlySet<string>
): OpenApiParameter {
  if (!parameter.$ref) {
    return parameter;
  }
  const prefix = '#/components/parameters/';
  if (!parameter.$ref.startsWith(prefix)) {
    throw new Error(`unsafe OpenAPI parameter reference ${parameter.$ref}`);
  }
  const encodedName = parameter.$ref.slice(prefix.length);
  if (!encodedName || encodedName.includes('/')) {
    throw new Error(`unsafe OpenAPI parameter reference ${parameter.$ref}`);
  }
  const name = encodedName.replace(/~1/g, '/').replace(/~0/g, '~');
  if (activeReferences.has(name)) {
    throw new Error(`cyclic OpenAPI parameter reference ${parameter.$ref}`);
  }
  const resolved = document.components?.parameters?.[name];
  if (!resolved) {
    throw new Error(`missing OpenAPI parameter reference ${parameter.$ref}`);
  }
  return resolveOpenApiParameter(
    document,
    resolved,
    new Set([...activeReferences, name])
  );
}

function assertExactProjectMemberDirectorySchema(
  schemas: Record<string, OpenApiSchema>
): void {
  const directory = schemas.CollaborationProjectMemberDirectoryEntry;
  if (!directory) {
    return;
  }
  const expectedProperties = [...PROJECT_MEMBER_DIRECTORY_FIELDS].sort();
  const actualProperties = Object.keys(directory.properties ?? {}).sort();
  if (
    expectedProperties.length !== actualProperties.length
    || expectedProperties.some((name, index) => name !== actualProperties[index])
  ) {
    throw new Error(
      'project member directory properties drift:'
      + ` expected ${expectedProperties.join(', ')},`
      + ` received ${actualProperties.join(', ') || 'missing'}`
    );
  }
  const actualRequired = [...(directory.required ?? [])].sort();
  if (
    expectedProperties.length !== actualRequired.length
    || expectedProperties.some((name, index) => name !== actualRequired[index])
  ) {
    throw new Error(
      'project member directory required fields drift:'
      + ` expected ${expectedProperties.join(', ')},`
      + ` received ${actualRequired.join(', ') || 'missing'}`
    );
  }
  for (const fieldName of PROJECT_MEMBER_DIRECTORY_FIELDS) {
    const fieldSchema = directory.properties![fieldName]!;
    const expectedNullable = PROJECT_MEMBER_DIRECTORY_NULLABLE_FIELDS.has(fieldName);
    const actualNullable = fieldSchema.nullable === true
      || (Array.isArray(fieldSchema.type) && fieldSchema.type.includes('null'));
    if (actualNullable !== expectedNullable) {
      throw new Error(
        'project member directory nullability drift:'
        + ` ${fieldName} expected ${expectedNullable ? 'nullable' : 'non-nullable'}`
      );
    }
  }
  for (const [fieldName, expectedType] of Object.entries(
    PROJECT_MEMBER_DIRECTORY_SCALAR_TYPES
  )) {
    const fieldSchema = directory.properties![fieldName]!;
    const actualTypes = (
      Array.isArray(fieldSchema.type) ? fieldSchema.type : [fieldSchema.type]
    ).filter(type => type !== undefined && type !== 'null');
    if (actualTypes.length !== 1 || actualTypes[0] !== expectedType) {
      throw new Error(
        `project member directory field type drift: ${fieldName}`
        + ` expected ${expectedType}`
      );
    }
  }
  for (const [fieldName, expectedItemType] of [
    ['roleIds', 'integer'],
    ['roleNames', 'string']
  ] as const) {
    const fieldSchema = directory.properties![fieldName]!;
    if (
      fieldSchema.type !== 'array'
      || fieldSchema.items?.type !== expectedItemType
    ) {
      throw new Error(
        `project member directory field type drift: ${fieldName}`
        + ` expected ${expectedItemType}[]`
      );
    }
  }
  if (
    directory.properties!.directConversationState?.$ref
      !== '#/components/schemas/DirectConversationState'
  ) {
    throw new Error(
      'project member directory field type drift: directConversationState'
      + ' expected DirectConversationState'
    );
  }
}

export function assertMobileMessagingOperations(document: OpenApiDocument): void {
  const schemas = document.components?.schemas;
  if (!schemas) {
    throw new Error('OpenAPI document has no components.schemas');
  }
  for (
    const [
      path,
      method,
      expectedOperationId,
      expectedResponseSchema,
      expectedRequestSchema
    ]
    of MOBILE_MESSAGING_OPERATION_GATES
  ) {
    const operation = document.paths?.[path]?.[method];
    if (operation?.operationId !== expectedOperationId) {
      throw new Error(
        `mobile messaging operation drift: ${method.toUpperCase()} ${path}`
        + ` expected ${expectedOperationId}, received ${operation?.operationId ?? 'missing'}`
      );
    }
    const successfulStatuses = Object.keys(operation.responses ?? {})
      .filter(status => /^2(?:\d{2}|XX)$/i.test(status));
    if (successfulStatuses.length !== 1 || successfulStatuses[0] !== '200') {
      throw new Error(
        `mobile messaging successful response status drift:`
        + ` ${method.toUpperCase()} ${path} expected 200, received`
        + ` ${successfulStatuses.join(', ') || 'missing'}`
      );
    }
    const expectedResponseRef =
      `#/components/schemas/ApiResponse${expectedResponseSchema}`;
    const responseRefs = new Set(
      Object.values(operation.responses?.['200']?.content ?? {})
        .map(mediaType => mediaType.schema?.$ref ?? 'inline')
    );
    if (responseRefs.size !== 1 || !responseRefs.has(expectedResponseRef)) {
      throw new Error(
        `mobile messaging response schema drift: ${method.toUpperCase()} ${path}`
      );
    }
    const expectedDataRef = `#/components/schemas/${expectedResponseSchema}`;
    if (
      schemas[`ApiResponse${expectedResponseSchema}`]?.properties?.data?.$ref
      !== expectedDataRef
    ) {
      throw new Error(
        `mobile messaging response data schema drift: ${method.toUpperCase()} ${path}`
      );
    }
    const requestContent = operation.requestBody?.content ?? {};
    const requestMediaTypes = Object.keys(requestContent);
    const requestRefs = new Set(
      Object.values(requestContent)
        .map(mediaType => mediaType.schema?.$ref ?? 'inline')
    );
    const expectedRequestRef = expectedRequestSchema === null
      ? undefined
      : `#/components/schemas/${expectedRequestSchema}`;
    if (
      expectedRequestRef === undefined
        ? operation.requestBody !== undefined
        : (
            operation.requestBody?.required !== true
            || requestMediaTypes.length !== 1
            || requestMediaTypes[0] !== 'application/json'
            || requestRefs.size !== 1
            || !requestRefs.has(expectedRequestRef)
          )
    ) {
      throw new Error(
        `mobile messaging request schema drift: ${method.toUpperCase()} ${path}`
      );
    }
    const forbiddenWorkspaceHeader = effectiveOperationParameters(
      document,
      path,
      operation
    ).some(
      parameter => (
        parameter.in === 'header'
        && parameter.name?.toLowerCase() === 'x-collaboration-session'
      )
    );
    if (forbiddenWorkspaceHeader) {
      throw new Error(
        `mobile messaging operations must not accept Web workspace headers:`
        + ` ${method.toUpperCase()} ${path}`
      );
    }
    assertNoForbiddenFields(
      { $ref: expectedResponseRef },
      `${method.toUpperCase()} ${path} response`,
      schemas,
      new Set()
    );
    if (expectedRequestRef) {
      assertNoForbiddenFields(
        { $ref: expectedRequestRef },
        `${method.toUpperCase()} ${path} request`,
        schemas,
        new Set()
      );
    }
  }
}

function renderNamedSchema(name: string, schema: OpenApiSchema): string {
  if (schema.enum) {
    const constantName = ENUM_CONSTANT_NAMES[name];
    if (!constantName) {
      throw new Error(`Missing enum constant name for ${name}`);
    }
    const values = schema.enum.map(tsLiteral).join(', ');
    return `export const ${constantName} = [${values}] as const;\n`
      + `export type ${name} = (typeof ${constantName})[number];\n`;
  }
  if (schema.type === 'object' || schema.properties) {
    return renderInterface(name, schema) + '\n';
  }
  throw new Error(`Unsupported generated contract schema: ${name}`);
}

function assertNoForbiddenFields(
  schema: OpenApiSchema,
  path: string,
  schemas: Record<string, OpenApiSchema>,
  activeReferences: ReadonlySet<string>
): void {
  if (schema.$ref) {
    const referencedName = localSchemaReferenceName(schema.$ref);
    const referencedSchema = schemas[referencedName];
    if (!referencedSchema) {
      throw new Error(`missing public schema reference ${schema.$ref} at ${path}`);
    }
    if (!activeReferences.has(referencedName)) {
      assertNoForbiddenFields(
        referencedSchema,
        `${path}->${referencedName}`,
        schemas,
        new Set([...activeReferences, referencedName])
      );
    }
  }
  for (const [fieldName, fieldSchema] of Object.entries(schema.properties ?? {})) {
    const fieldPath = `${path}.${fieldName}`;
    const normalizedFieldName = fieldName
      .toLowerCase()
      .replace(/[^a-z0-9]/g, '');
    const numericDirectoryCompatibilityField =
      schema === schemas.CollaborationProjectMemberDirectoryEntry
      && (
        normalizedFieldName === 'memberid'
        || normalizedFieldName === 'userid'
      )
      && schemaIncludesType(fieldSchema, 'integer');
    if (
      FORBIDDEN_COLLABORATION_PUBLIC_FIELDS.has(normalizedFieldName)
      || normalizedFieldName.endsWith('token')
    ) {
      throw new Error(`forbidden public field ${fieldPath}`);
    }
    if (
      normalizedFieldName.endsWith('sequence')
      && !schemaIncludesType(fieldSchema, 'string')
    ) {
      throw new Error(`public sequence ${fieldPath} must be a string`);
    }
    if (
      OPAQUE_COLLABORATION_ID_FIELDS.has(normalizedFieldName)
      && !numericDirectoryCompatibilityField
      && !schemaIncludesType(fieldSchema, 'string')
    ) {
      throw new Error(`opaque public id ${fieldPath} must be a string`);
    }
    if (
      normalizedFieldName === 'mentionedmemberids'
      && (
        !schemaIncludesType(fieldSchema, 'array')
        || !fieldSchema.items
        || !schemaIncludesType(fieldSchema.items, 'string')
      )
    ) {
      throw new Error(`opaque public ids ${fieldPath} must be strings`);
    }
    assertNoForbiddenFields(fieldSchema, fieldPath, schemas, activeReferences);
  }
  if (schema.items) {
    assertNoForbiddenFields(schema.items, `${path}[]`, schemas, activeReferences);
  }
  for (const [operator, alternatives] of [
    ['allOf', schema.allOf],
    ['anyOf', schema.anyOf],
    ['oneOf', schema.oneOf]
  ] as const) {
    for (const item of alternatives ?? []) {
      assertNoForbiddenFields(
        item,
        `${path}.${operator}`,
        schemas,
        activeReferences
      );
    }
  }
  if (schema.not) {
    assertNoForbiddenFields(schema.not, `${path}.not`, schemas, activeReferences);
  }
  if (
    schema.additionalProperties
    && typeof schema.additionalProperties !== 'boolean'
  ) {
    assertNoForbiddenFields(
      schema.additionalProperties,
      `${path}.*`,
      schemas,
      activeReferences
    );
  }
}

function localSchemaReferenceName(reference: string): string {
  const prefix = '#/components/schemas/';
  if (!reference.startsWith(prefix)) {
    throw new Error(`unsafe public schema reference ${reference}`);
  }
  const encodedName = reference.slice(prefix.length);
  if (!encodedName || encodedName.includes('/')) {
    throw new Error(`unsafe public schema reference ${reference}`);
  }
  return encodedName.replace(/~1/g, '/').replace(/~0/g, '~');
}

function schemaIncludesType(schema: OpenApiSchema, expectedType: string): boolean {
  return Array.isArray(schema.type)
    ? schema.type.includes(expectedType)
    : schema.type === expectedType;
}

function renderInterface(name: string, schema: OpenApiSchema, fieldType: (field: OpenApiSchema) => string = renderType): string {
  const required = new Set(schema.required ?? []);
  const fields = Object.entries(schema.properties ?? {}).map(([fieldName, fieldSchema]) => {
    const optional = required.has(fieldName) ? '' : '?';
    return `  ${fieldName}${optional}: ${fieldType(fieldSchema)};`;
  });
  return `export interface ${name} {\n${fields.join('\n')}\n}`;
}

function renderType(schema: OpenApiSchema): string {
  const nullable = schema.nullable === true
    || (Array.isArray(schema.type) && schema.type.includes('null'));
  const core = renderNonNullableType(schema);
  return nullable && core !== 'null' ? `${core} | null` : core;
}

function renderNonNullableType(schema: OpenApiSchema): string {
  if (schema.$ref) {
    const name = schema.$ref.split('/').pop();
    if (!name || !/^[A-Za-z_$][\w$]*$/.test(name)) {
      throw new Error(`Unsafe OpenAPI schema reference: ${schema.$ref}`);
    }
    return name;
  }
  if (schema.allOf?.length) {
    return schema.allOf.map(renderType).join(' & ');
  }
  if (schema.oneOf?.length) {
    return schema.oneOf.map(renderType).join(' | ');
  }
  if (schema.anyOf?.length) {
    return schema.anyOf.map(renderType).join(' | ');
  }
  if (schema.enum) {
    return schema.enum.map(tsLiteral).join(' | ') || 'never';
  }

  const rawType = Array.isArray(schema.type)
    ? schema.type.find(value => value !== 'null')
    : schema.type;
  if (rawType === 'array') {
    const itemType = renderType(schema.items ?? {});
    return /[|&]/.test(itemType) ? `(${itemType})[]` : `${itemType}[]`;
  }
  if (rawType === 'string') return 'string';
  if (rawType === 'boolean') return 'boolean';
  if (rawType === 'number' || rawType === 'integer') return 'number';
  if (rawType === 'null') return 'null';
  return 'unknown';
}

function tsLiteral(value: unknown): string {
  if (typeof value === 'string') {
    return `'${value.replace(/\\/g, '\\\\').replace(/'/g, "\\'")}'`;
  }
  return JSON.stringify(value);
}

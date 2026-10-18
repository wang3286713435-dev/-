export type CollaborationFileSummary = {
  fileId: number;
  originalName: string;
  fileKind: string;
  mimeType: string | null;
  sizeBytes: number;
  currentRevisionId: number | null;
};

export type CollaborationAssetAccessTicket = {
  handle: string;
  expiresAt: string;
};

export type CollaborationModelSummary = {
  modelId: number;
  modelName: string;
  sectionNodeId: number | null;
  currentReadyRevisionId: number | null;
  latestUploadedRevisionId: number | null;
  archived: boolean;
};

export type PrepareNewModelUploadRequest = {
  idempotencyKey: string;
  modelName: string;
  sectionNodeId?: number | null;
  remark?: string;
  originalName: string;
  contentType: string;
  sizeBytes: number;
  checksum?: string;
};

export type PrepareModelVersionUploadRequest = Omit<
  PrepareNewModelUploadRequest,
  'modelName' | 'sectionNodeId'
>;

export type PreparedModelUpload = {
  uploadSessionId: string;
  uploadTicket: string;
  uploadUrl: string;
  expiresAt: string;
  maxBytes: number;
  allowedContentTypes: string[];
};

export type ModelUploadStatus =
  | 'PREPARED'
  | 'UPLOADED'
  | 'FINALIZED'
  | 'ABORTED'
  | 'EXPIRED';

export type CollaborationModelUpload = {
  uploadSessionId: string;
  status: ModelUploadStatus;
  modelId: number | null;
  revisionId: number | null;
  expiresAt: string;
};

export type FinalizedModelUpload = {
  modelId: number;
  revisionId: number;
};

export type ModelRevisionStatus = 'PROCESSING' | 'READY' | 'FAILED';

export type CollaborationModelRevision = {
  revisionId: number;
  revisionNo: number;
  versionLabel: string;
  originalName: string;
  sizeBytes: number;
  remark: string | null;
  status: ModelRevisionStatus;
  failureCode: string | null;
  failureMessage: string | null;
  uploadedBy: number | null;
  uploadedByName?: string | null;
  uploadedAt: string;
  processedAt: string | null;
};

export type AddModelRevisionNoteRequest = {
  content: string;
};

export type CollaborationViewerAccessTicket = {
  handle: string;
  revisionId: number;
  viewerTaskId: number;
  expiresAt: string;
};

export type BimLwV2ViewerLaunch = {
  launchCode: string;
  projectId: string;
  modelId: string;
  revisionId: string;
  artifactSetDigest: string;
  expiresAt: string;
  allowedActions: string[];
};

export type BimLwV2ViewerSession = {
  sessionHandle: string;
  projectId: string;
  modelId: string;
  revisionId: string;
  artifactSetDigest: string;
  expiresAt: string;
  allowedActions: string[];
};

export type BimLwV2ViewerArtifact = {
  artifactHandle: string;
  artifactCode: 'FRAGMENTS_MODEL' | 'PROPERTIES' | 'RELATIONS'
    | 'COMPONENT_INDEX' | 'MODEL_METADATA' | 'QUALITY_REPORT'
    | 'THUMBNAIL_IMAGE' | 'PREVIEW_IMAGE' | 'MANIFEST';
  contentType: string;
  sizeBytes: number;
  checksum: string;
  rangeSupported: boolean;
};

export type BimLwV2ViewerArtifactCatalog = {
  sessionHandle: string;
  projectId: string;
  modelId: string;
  revisionId: string;
  artifactSetDigest: string;
  artifacts: BimLwV2ViewerArtifact[];
};

export type UpdateModelEngineeringNodeRequest = {
  sectionNodeId: number | null;
  reason: string;
};

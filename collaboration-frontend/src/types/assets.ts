/**
 * Minimum file-list candidate for FE-CONTRACT.
 * CONTRACT-0 pending: the collaboration facade still needs to freeze the exact
 * list DTO field names; no storage URI or object-store credential may be added.
 */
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

/**
 * Minimum model-list candidate for FE-CONTRACT.
 * CONTRACT-0 pending: the collaboration model facade still needs to freeze
 * display-only fields such as node path and uploader name.
 */
export type CollaborationModelSummary = {
  modelId: number;
  modelName: string;
  sectionNodeId: number | null;
  currentRevisionId: number | null;
  archived: boolean;
};

/**
 * Prepare payload names are the FE-CONTRACT minimum candidate.
 * CONTRACT-0 pending: Java DTO validation and checksum syntax are not frozen.
 */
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
  uploadedBy: number;
  uploadedAt: string;
  processedAt: string | null;
};

/** CONTRACT-0 pending: Java note DTO field naming is not frozen. */
export type AddModelRevisionNoteRequest = {
  content: string;
};

export type CollaborationViewerAccessTicket = {
  handle: string;
  revisionId: number;
  viewerTaskId: number;
  expiresAt: string;
};

/** CONTRACT-0 pending: Java move-node request field naming is not frozen. */
export type UpdateModelEngineeringNodeRequest = {
  sectionNodeId: number | null;
  reason: string;
};

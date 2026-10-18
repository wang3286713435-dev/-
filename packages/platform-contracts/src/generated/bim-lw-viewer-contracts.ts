// Generated from the backend OpenAPI document. Do not edit by hand.

export const BIM_LW_VIEWER_ACTIONS = ['VIEW_MODEL', 'VIEW_COMPONENT_LIST', 'VIEW_COMPONENT_PROPERTIES', 'VIEW_MODEL_DRAWINGS'] as const;
export type ViewerAction = (typeof BIM_LW_VIEWER_ACTIONS)[number];

export interface FileModelPreviewResult {
  projectId?: string;
  fileId?: string;
  sourceRevisionId?: string;
  state?: 'READY' | 'QUEUED' | 'RUNNING' | 'FAILED' | 'SOURCE_NOT_READY' | 'UNSUPPORTED' | 'QUEUE_PAUSED';
  allowedActions?: ('VIEW_MODEL' | 'SUBMIT_LIGHTWEIGHT' | 'RETRY_LIGHTWEIGHT')[];
  modelId?: string;
  revisionId?: string;
  jobId?: string;
  pollAfterMs?: number;
  phase?: string;
  progressBasisPoints?: number;
  completedUnits?: number;
  totalUnits?: number;
  loadedBytes?: number;
  totalBytes?: number;
  progressUpdatedAt?: string;
  progressStaleAfterMs?: number;
  failureCode?: string;
  failureSummary?: string;
  viewerLaunch?: ViewerLaunch;
}

export interface ProjectBimLwSummary {
  ifcTotal: number;
  rvtTotal: number;
  ready: number;
  queued: number;
  running: number;
  failed: number;
  notLightweighted: number;
  sourceNotReady: number;
}

export interface ProjectBimLwItem {
  fileId: string;
  fileName: string;
  sourceFormat: 'IFC' | 'RVT';
  sourceRevisionId?: string;
  sourceChecksum?: string;
  sourceSizeBytes: number;
  state: 'READY' | 'QUEUED' | 'RUNNING' | 'FAILED' | 'NOT_LIGHTWEIGHTED' | 'SOURCE_NOT_READY' | 'UNSUPPORTED' | 'QUEUE_PAUSED';
  modelId?: string;
  revisionId?: string;
  jobId?: string;
  phase?: string;
  progressBasisPoints?: number;
  completedUnits?: number;
  totalUnits?: number;
  loadedBytes?: number;
  totalBytes?: number;
  progressUpdatedAt?: string;
  progressStaleAfterMs?: number;
  failureCode?: string;
  failureSummary?: string;
  allowedActions: ('VIEW_MODEL' | 'SUBMIT_LIGHTWEIGHT' | 'RETRY_LIGHTWEIGHT')[];
}

export interface ProjectBimLwDashboard {
  projectId: string;
  summary: ProjectBimLwSummary;
  items: ProjectBimLwItem[];
  nextCursor?: string;
  hasMore: boolean;
}

export const BIM_LW_VIEWER_ARTIFACT_CODES = ['FRAGMENTS_MODEL', 'PROPERTIES', 'RELATIONS', 'COMPONENT_INDEX', 'MODEL_METADATA', 'QUALITY_REPORT', 'THUMBNAIL_IMAGE', 'PREVIEW_IMAGE', 'MANIFEST'] as const;
export type ViewerArtifactCode = (typeof BIM_LW_VIEWER_ARTIFACT_CODES)[number];

export interface ReadyModelSummary {
  modelId: string;
  revisionId: string;
  modelName: string;
  revisionLabel: string;
  originalName: string;
  componentCount: number;
  artifactSetDigest: string;
  readyAt: string;
}

export interface ReadyModelPage {
  projectId: string;
  items: ReadyModelSummary[];
  nextCursor: string | null;
  hasMore: boolean;
  total: number;
}

export interface ViewerLaunch {
  launchCode: string;
  projectId: string;
  modelId: string;
  revisionId: string;
  artifactSetDigest: string;
  expiresAt: string;
  allowedActions: ViewerAction[];
}

export interface ViewerLaunchExchangeRequest {
  launchCode: string;
}

export interface ViewerSession {
  sessionHandle: string;
  projectId: string;
  modelId: string;
  revisionId: string;
  artifactSetDigest: string;
  expiresAt: string;
  allowedActions: ViewerAction[];
}

export interface ViewerArtifact {
  artifactHandle: string;
  artifactCode: ViewerArtifactCode;
  contentType: string;
  sizeBytes: number;
  checksum: string;
  rangeSupported: boolean;
}

export interface ViewerArtifactCatalog {
  projectId: string;
  modelId: string;
  revisionId: string;
  artifactSetDigest: string;
  artifacts: ViewerArtifact[];
}

export const STANDARD_MAPPING_STATUSES = ['UNMAPPED', 'MAPPED', 'AMBIGUOUS'] as const;
export type StandardMappingStatus = (typeof STANDARD_MAPPING_STATUSES)[number];

export interface ComponentRow {
  componentUuid: string | null;
  platformComponentLocator: string | null;
  componentLocalId: string;
  componentName: string;
  componentCategory: string | null;
  componentType: string | null;
  floorName: string | null;
  componentLocalCode: string | null;
  sourceNativeId: string | null;
  standardMappingStatus: StandardMappingStatus;
}

export interface ComponentPage {
  projectId: string;
  modelId: string;
  revisionId: string;
  filePlatformCode: string | null;
  items: ComponentRow[];
  nextCursor: string | null;
  hasMore: boolean;
  total: number;
}

export type ModelPreviewState = FileModelPreviewResult['state'];
export type ModelPreviewAction = NonNullable<FileModelPreviewResult['allowedActions']>[number];

export const BIM_LW_VIEWER_ERROR_CODES = ['BIM_LW_VIEWER_NOT_READY', 'BIM_LW_VIEWER_LAUNCH_INVALID', 'BIM_LW_VIEWER_SESSION_INVALID', 'BIM_LW_VIEWER_SOURCE_CHANGED', 'BIM_LW_VIEWER_ARTIFACT_NOT_FOUND', 'BIM_LW_VIEWER_ARTIFACT_UNAVAILABLE', 'BIM_LW_VIEWER_RANGE_NOT_SATISFIABLE', 'BIM_LW_VIEWER_COMPONENT_QUERY_INVALID', 'BIM_LW_VIEWER_READY_MODEL_QUERY_INVALID', 'BIM_LW_SOURCE_NOT_FOUND', 'BIM_LW_SOURCE_NOT_READY', 'BIM_LW_SOURCE_CHANGED', 'BIM_LW_SOURCE_UNSUPPORTED', 'BIM_LW_RETRY_NOT_AVAILABLE'] as const;
export type BimLwViewerErrorCode = (typeof BIM_LW_VIEWER_ERROR_CODES)[number];

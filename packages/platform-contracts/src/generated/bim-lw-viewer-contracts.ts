// Generated from the backend OpenAPI document. Do not edit by hand.

export const BIM_LW_VIEWER_ACTIONS = ['VIEW_MODEL', 'VIEW_COMPONENT_LIST', 'VIEW_COMPONENT_PROPERTIES', 'VIEW_MODEL_DRAWINGS'] as const;
export type ViewerAction = (typeof BIM_LW_VIEWER_ACTIONS)[number];

export interface FileModelPreviewResult {
  projectId?: string;
  fileId?: string;
  sourceRevisionId?: string;
  state?: 'READY' | 'QUEUED' | 'RUNNING' | 'FAILED' | 'SOURCE_NOT_READY' | 'UNSUPPORTED' | 'QUEUE_PAUSED' | 'WORKER_UNAVAILABLE';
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
  sourceRevisionId?: string | null;
  sourceChecksum?: string | null;
  sourceSizeBytes: number;
  state: 'READY' | 'QUEUED' | 'RUNNING' | 'FAILED' | 'NOT_LIGHTWEIGHTED' | 'SOURCE_NOT_READY' | 'UNSUPPORTED' | 'QUEUE_PAUSED';
  modelId?: string | null;
  revisionId?: string | null;
  jobId?: string | null;
  phase?: string | null;
  progressBasisPoints?: number | null;
  completedUnits?: number | null;
  totalUnits?: number | null;
  loadedBytes?: number | null;
  totalBytes?: number | null;
  progressUpdatedAt?: string | null;
  progressStaleAfterMs?: number | null;
  failureCode?: string | null;
  failureSummary?: string | null;
  allowedActions: ('VIEW_MODEL' | 'SUBMIT_LIGHTWEIGHT' | 'RETRY_LIGHTWEIGHT')[];
  queuePosition?: number | null;
  priorityClass?: 'MANUAL_HIGH' | 'AUTO_NORMAL' | 'LEGACY' | null;
  requestOrigin?: 'MANUAL' | 'AUTO' | 'LEGACY' | null;
  firstQueuedAt?: string | null;
  queuedForSeconds?: number | null;
}

export interface ProjectBimLwExecutionCapability {
  route: string;
  availability: string;
  maxConcurrent: number | null;
}

export interface ProjectBimLwDashboard {
  projectId: string;
  summary: ProjectBimLwSummary;
  items: ProjectBimLwItem[];
  nextCursor?: string | null;
  hasMore: boolean;
  automation: AutomationPolicyView;
  workers: WorkerNodeView[];
  queue: ProjectBimLwQueueSummary;
  executionCapability?: ProjectBimLwExecutionCapability | null;
}

export const COLLABORATION_MODEL_ACTIVITY_STATUSES = ['QUEUED', 'RUNNING', 'READY', 'FAILED', 'CANCELLED'] as const;
export type CollaborationModelActivityStatus = (typeof COLLABORATION_MODEL_ACTIVITY_STATUSES)[number];

export interface CollaborationModelActivityItem {
  id: string;
  status: CollaborationModelActivityStatus;
  title: string;
  message: string;
  updatedAt: string;
  progressPercent: number | null;
}

export interface CollaborationModelActivityPage {
  projectId: string;
  items: CollaborationModelActivityItem[];
}

export interface AutomationPolicyView {
  safetyEnabled: boolean;
  globalEnabled: boolean;
  projectEnabled: boolean;
  effectiveEnabled: boolean;
  globalRowVersion: number;
  projectRowVersion: number;
  modifiableScopes: ('GLOBAL' | 'PROJECT')[];
}

export interface WorkerNodeView {
  nodeHandle: string;
  displayName: string;
  status: 'ACTIVE' | 'PAUSED' | 'DRAINING' | 'OFFLINE';
  sourceFormats: string[];
  lastHeartbeatAt: string;
  maxConcurrency: number;
  activeAttempts: number;
  currentAttemptHandle: string | null;
}

export interface ProjectBimLwQueueSummary {
  manualHighWaiting: number;
  autoNormalWaiting: number;
  nextManualQueuedAt: string | null;
  nextAutoQueuedAt: string | null;
}

export interface AutomationPolicyUpdateRequest {
  enabled: boolean;
  expectedRowVersion: number;
  reason: string;
}

export interface PriorityUpdateResult {
  preview: FileModelPreviewResult;
  priorityClass: 'MANUAL_HIGH' | 'AUTO_NORMAL' | 'LEGACY';
  promoted: boolean;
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

export const BIM_LW_READINESS_LEVELS = ['NOT_READY', 'GEOMETRY_READY', 'INTERACTIVE_READY'] as const;
export type ReadinessLevel = (typeof BIM_LW_READINESS_LEVELS)[number];

export const BIM_LW_VIEWER_CAPABILITIES = ['ROTATE', 'PAN', 'ZOOM', 'PICK', 'COMPONENT_TREE', 'COMPONENT_SEARCH', 'COMPONENT_PROPERTIES'] as const;
export type ViewerCapability = (typeof BIM_LW_VIEWER_CAPABILITIES)[number];

export interface ModelTimeline {
  modelId: string;
  modelName: string;
  sourceFormat: string;
  versions: ModelVersion[];
}

export interface ModelVersion {
  revisionId: string;
  versionLabel: string;
  currentModelVersion: boolean;
  currentReadyVersion: boolean;
  readiness: ReadinessLevel;
  readyAt: string | null;
  share: PreviewShare | null;
}

export interface CreatePreviewShareRequest {
  expiresAt: string;
}

export interface ExtendPreviewShareRequest {
  expiresAt: string;
}

export interface PreviewShare {
  shareId: string;
  publicUrl: string;
  versionLabel: string;
  expiresAt: string;
  createdAt: string;
  createdByMe: boolean;
}

export interface PublicExchangeRequest {
  shareToken: string;
}

export interface PublicViewerContext {
  modelName: string;
  versionLabel: string;
  expiresAt: string;
  readiness: ReadinessLevel;
  capabilities: ViewerCapability[];
}

export interface Vector3 {
  x: number;
  y: number;
  z: number;
}

export interface ComponentBounds {
  minimum: Vector3;
  maximum: Vector3;
}

export interface PreviewComponentSummary {
  componentRef: string;
  parentComponentRef: string | null;
  name: string;
  category: string | null;
  discipline: string | null;
  floor: string | null;
  externalId: string | null;
  bounds: ComponentBounds | null;
  hasChildren: boolean;
}

export interface PreviewComponentPage {
  items: PreviewComponentSummary[];
  nextCursor: string | null;
  hasMore: boolean;
  total: number;
}

export interface PropertyItem {
  name: string;
  value: string;
}

export interface PropertyGroup {
  name: string;
  items: PropertyItem[];
}

export interface PreviewComponentProperties {
  componentRef: string;
  name: string;
  groups: PropertyGroup[];
}

export interface PublicViewerResource {
  resourceHandle: string;
  artifactCode: ViewerArtifactCode;
  contentType: string;
  sizeBytes: number;
}

export interface PublicViewerResourceCatalog {
  resources: PublicViewerResource[];
}

export type ModelPreviewState = FileModelPreviewResult['state'];
export type ModelPreviewAction = NonNullable<FileModelPreviewResult['allowedActions']>[number];

export const BIM_LW_VIEWER_ERROR_CODES = ['BIM_LW_VIEWER_NOT_READY', 'BIM_LW_VIEWER_LAUNCH_INVALID', 'BIM_LW_VIEWER_SESSION_INVALID', 'BIM_LW_VIEWER_SOURCE_CHANGED', 'BIM_LW_VIEWER_ARTIFACT_NOT_FOUND', 'BIM_LW_VIEWER_ARTIFACT_UNAVAILABLE', 'BIM_LW_VIEWER_RANGE_NOT_SATISFIABLE', 'BIM_LW_VIEWER_COMPONENT_QUERY_INVALID', 'BIM_LW_VIEWER_COMPONENTS_NOT_READY', 'BIM_LW_VIEWER_READY_MODEL_QUERY_INVALID', 'BIM_LW_SOURCE_NOT_FOUND', 'BIM_LW_SOURCE_NOT_READY', 'BIM_LW_SOURCE_CHANGED', 'BIM_LW_SOURCE_UNSUPPORTED', 'BIM_LW_RETRY_NOT_AVAILABLE', 'BIM_LW_PREVIEW_MODEL_NOT_FOUND', 'BIM_LW_INTERACTIVE_NOT_READY', 'BIM_LW_GEOMETRY_NOT_READY', 'BIM_LW_PUBLIC_SHARE_UNSUPPORTED', 'BIM_LW_PREVIEW_SHARE_FORBIDDEN', 'BIM_LW_PREVIEW_SHARE_INACTIVE', 'BIM_LW_PREVIEW_SHARE_NOT_FOUND', 'BIM_LW_PREVIEW_SHARE_SOURCE_INVALID', 'BIM_LW_PUBLIC_VIEWER_SESSION_EXPIRED', 'BIM_LW_COMPONENT_QUERY_INVALID', 'BIM_LW_COMPONENT_NOT_FOUND', 'BIM_LW_COMPONENT_PROPERTIES_UNAVAILABLE', 'BIM_LW_COMPONENT_PROPERTIES_TOO_LARGE', 'BIM_LW_VIEWER_RESOURCE_NOT_FOUND', 'BIM_LW_PREVIEW_SHARE_CONFLICT', 'BIM_LW_PREVIEW_SHARE_EXPIRY_INVALID'] as const;
export type BimLwViewerErrorCode = (typeof BIM_LW_VIEWER_ERROR_CODES)[number];

import { http } from '@/app/http';
import { readSession } from '@/app/session';
import type { ApiResponse } from '@/modules/core/api/types';
import type { FileDeliveryUnifiedDownloadDecision } from '@zhuoyu/platform-contracts';

const OBJECTIFICATION_READ_TIMEOUT_MS = 45_000;
const OBJECTIFICATION_WRITE_TIMEOUT_MS = 120_000;
const RECONCILIATION_REQUEST_TIMEOUT_MS = 300_000;
const objectificationReadRequest = { timeout: OBJECTIFICATION_READ_TIMEOUT_MS };
const objectificationWriteRequest = { timeout: OBJECTIFICATION_WRITE_TIMEOUT_MS };
const reconciliationRequest = { timeout: RECONCILIATION_REQUEST_TIMEOUT_MS };
const ASSET_PROJECTS_CACHE_TTL_MS = 60_000;

let assetProjectsCache: {
  key: string;
  expiresAt: number;
  rows?: AssetProject[];
  inFlight?: Promise<AssetProject[]>;
} | null = null;

export interface FileResource {
  id: number;
  assetUuid: string;
  projectId: number;
  originalName: string;
  fileKind: string;
  mimeType: string | null;
  sizeBytes: number;
  storageUri: string | null;
  checksum: string | null;
  businessTag: string | null;
  versionNo: string;
  processStatus: string;
  processedAt: string | null;
}

export interface FileResourcePayload {
  originalName: string;
  fileKind: string;
  mimeType?: string;
  sizeBytes?: number;
  storageUri: string;
  checksum?: string;
  businessTag?: string;
  versionNo?: string;
  processStatus?: string;
}

export interface FileResourcePageQuery {
  fileKind?: string;
  keyword?: string;
  processStatus?: string;
  pageNo?: number;
  pageSize?: number;
}

export interface FileResourcePageResult {
  page: number;
  pageSize: number;
  total: number;
  rows: FileResource[];
}

export interface ModelIntegration {
  id: number;
  projectId: number;
  name: string;
  modelFileId: number;
  versionNo: string;
  status: string;
  componentCount: number;
  publishedAt: string | null;
  publishedBy: number | null;
  adapterPayloadJson: string | null;
}

export interface ModelIntegrationPayload {
  name: string;
  modelFileId: number;
  versionNo?: string;
  componentCount?: number;
  adapterPayloadJson?: string;
}

export interface BimLightweightStatus {
  projectId: number;
  integrationId: number;
  modelFileId: number;
  modelName: string;
  modelFormat: string;
  integrationStatus: string;
  engineMode: string;
  engineConnected: boolean;
  lightweightStatus: string;
  viewerAvailable: boolean;
  taskStatus: string;
  conversionRequired: boolean;
  componentIndexStatus: string;
  previewMode: string;
  statusLabel: string;
  actionHint: string;
  blockedReason: string;
  supportedOperations: string[];
  forbiddenOperations: string[];
}

export interface BimLightweightPlan {
  projectId: number;
  integrationId: number;
  modelFileId: number;
  modelName: string;
  modelFormat: string;
  engineMode: string;
  dryRun: boolean;
  taskCreated: boolean;
  engineBindingRequired: boolean;
  realConversionExecuted: boolean;
  nasFileTouched: boolean;
  viewerAvailable: boolean;
  requiredConditions: string[];
  futureSteps: string[];
  riskWarnings: string[];
  supportedOperations: string[];
  forbiddenOperations: string[];
}

export interface ManagedObject {
  id: number;
  projectId: number;
  modelIntegrationId: number;
  sectionNodeId: number | null;
  code: string;
  name: string;
  objectType: string;
  externalId: string | null;
  discipline: string | null;
  status: string;
  propertiesJson: string | null;
}

export interface ManagedObjectPayload {
  modelIntegrationId: number;
  sectionNodeId?: number | null;
  code: string;
  name: string;
  objectType?: string;
  externalId?: string;
  discipline?: string;
  status?: string;
  propertiesJson?: string;
}

export interface AssetProject {
  projectId: number;
  canEnterCollaboration: boolean;
  canManageIdentity: boolean;
  code: string;
  sequenceNo: number | null;
  codePrefix: string | null;
  displayCode: string;
  name: string;
  industryType: string | null;
  projectStage: string | null;
  projectManagerName: string | null;
  assetStatus: string;
  assetSource: string | null;
  modelCount: number | null;
  totalSizeBytes: number | null;
  lastModelUpdatedAt: string | null;
  projectSource?: string | null;
  projectCategory?: string | null;
  onboardingStatus?: string | null;
  fileCount?: number | null;
  dominantFileKinds?: string[];
  lastScanAt?: string | null;
  hasMasterData?: boolean;
  hasDeliveryStandard?: boolean;
  governanceReady?: boolean;
  businessProfile?: ProjectBusinessProfileSummary | null;
  membersSummary?: ProjectMembersSummary | null;
  favorite?: boolean;
}

export type PaymentStatus = 'UNSET' | 'NOT_STARTED' | 'PARTIAL' | 'COMPLETED' | 'OVERDUE';

export interface ProjectBusinessProfileSummary {
  budgetAmount: number | null;
  contractAmount: number | null;
  receivedAmount: number | null;
  paymentProgressPercent: number | null;
  contractClientName: string | null;
  projectProgressPercent: number | null;
  sourcePaymentProgressPercent: number | null;
  paymentStatus: PaymentStatus | string;
  plannedDeliveryDate: string | null;
  currencyCode: string | null;
  profileSource: string | null;
  lastSyncedAt: string | null;
  financialVisible: boolean;
}

export interface ProjectMembersSummary {
  memberCount: number;
  projectAdminCount: number;
  deliveryEngineerCount: number;
  viewerCount: number;
}

export interface ProjectBusinessProfile {
  rowVersion: number;
  projectId: number;
  projectCode: string;
  projectName: string;
  budgetAmount: number | null;
  contractAmount: number | null;
  receivedAmount: number | null;
  paymentProgressPercent: number | null;
  contractClientName: string | null;
  projectProgressPercent: number | null;
  sourcePaymentProgressPercent: number | null;
  paymentStatus: PaymentStatus | string;
  expectedPaymentDate: string | null;
  plannedStartDate: string | null;
  plannedDeliveryDate: string | null;
  actualDeliveryDate: string | null;
  currencyCode: string | null;
  businessRemark: string | null;
  stagePaymentSummaryJson: string | null;
  feishuRecordId: string | null;
  feishuLastModifiedAt: string | null;
  profileSource: string | null;
  lastSyncDirection: string | null;
  lastSyncedAt: string | null;
  membersSummary: ProjectMembersSummary;
  editable: boolean;
  financialVisible: boolean;
}

export interface ProjectBusinessProfilePayload {
  expectedVersion?: number;
  budgetAmount?: number | null;
  contractAmount?: number | null;
  receivedAmount?: number | null;
  contractClientName?: string | null;
  projectProgressPercent?: number | null;
  sourcePaymentProgressPercent?: number | null;
  paymentStatus?: PaymentStatus | string | null;
  expectedPaymentDate?: string | null;
  plannedStartDate?: string | null;
  plannedDeliveryDate?: string | null;
  actualDeliveryDate?: string | null;
  currencyCode?: string | null;
  businessRemark?: string | null;
  stagePaymentSummaryJson?: string | null;
  feishuRecordId?: string | null;
}

export interface ProjectContractStage {
  stageNo: number;
  stageName: string;
  plannedPercent: number | null;
  receivedPercent: number | null;
  plannedAmount: number | null;
  receivedAmount: number | null;
  outstandingAmount: number | null;
  rowVersion: number;
}

export interface ProjectContractLegacySummary {
  contractAmount: number | null;
  receivedAmount: number | null;
  paymentProgressPercent: number | null;
  requiresAllocation: boolean;
}

export interface ProjectContractProfile {
  contractVersion: 'PROJECT_CONTRACT_QUERY_V1';
  projectId: number;
  projectCode: string;
  projectName: string;
  contractClientName: string | null;
  contractAmount: number | null;
  receivedAmount: number;
  outstandingAmount: number | null;
  paymentProgressPercent: number;
  paymentStatus: PaymentStatus | string;
  expectedPaymentDate: string | null;
  paymentReminderLeadDays: 0 | 3 | 7;
  businessRemark: string | null;
  stages: ProjectContractStage[];
  nextIncompleteStageNo: number | null;
  nextIncompleteStageName: string | null;
  legacySummary: ProjectContractLegacySummary | null;
  editable: boolean;
  availableActions: Array<'VIEW' | 'MANAGE'>;
  rowVersion: number;
}

export interface ProjectContractStagePayload {
  stageNo: number;
  stageName: string;
  plannedPercent: number;
  receivedPercent: number;
}

export interface ProjectContractPayload {
  expectedVersion: number;
  projectName: string;
  contractClientName: string | null;
  contractAmount: number;
  expectedPaymentDate: string | null;
  paymentReminderLeadDays: 0 | 3 | 7;
  businessRemark: string | null;
  stages: ProjectContractStagePayload[];
}

export interface ProjectBusinessProfileImportRowPreview {
  rowNo: number;
  projectCode: string | null;
  projectName: string | null;
  matchedProjectId: number | null;
  matchedProjectCode: string | null;
  matchedProjectName: string | null;
  matchStatus: string;
  action: string;
  errorCode: string | null;
  errorMessage: string | null;
  contractAmount: number | null;
  receivedAmount: number | null;
  paymentProgressPercent: number | null;
  projectProgressPercent: number | null;
  contractClientName: string | null;
  stagePaymentSummaryJson: string | null;
  feishuRecordId: string | null;
  paymentStatus: PaymentStatus | string;
  currencyCode: string | null;
  expectedPaymentDate: string | null;
  plannedDeliveryDate: string | null;
  businessRemark: string | null;
  changes: string[];
}

export interface ProjectBusinessProfileImportResponse {
  sourceName: string;
  applied: boolean;
  totalCount: number;
  matchedCount: number;
  unmatchedCount: number;
  invalidCount: number;
  changedCount: number;
  unchangedCount: number;
  appliedCount: number;
  rows: ProjectBusinessProfileImportRowPreview[];
}

export interface ProjectBusinessProfileFeishuSyncHealth {
  enabled: boolean;
  configured: boolean;
  status: string;
  baseUrl: string;
  appCredentialConfigured: boolean;
  bitableAppConfigured: boolean;
  tableIdConfigured: boolean;
  viewIdConfigured: boolean;
  pageSize: number;
  maxRecords: number;
  unavailableReason: string;
}

export interface ProjectBusinessProfileFeishuSyncResponse {
  sourceName: string;
  applied: boolean;
  feishuConfigured: boolean;
  feishuRecordCount: number;
  maxRecords: number;
  importPreview: ProjectBusinessProfileImportResponse;
}

export interface ProjectBusinessProfileFeishuBindingRow {
  feishuRecordId: string | null;
  projectCode: string | null;
  projectName: string | null;
  boundProjectId: number | null;
  boundProjectCode: string | null;
  boundProjectName: string | null;
  bindingStatus: string;
  matchStatus: string;
  action: string;
  errorCode: string | null;
  errorMessage: string | null;
}

export interface ProjectBusinessProfileFeishuBindingListResponse {
  sourceName: string;
  feishuConfigured: boolean;
  feishuRecordCount: number;
  maxRecords: number;
  rows: ProjectBusinessProfileFeishuBindingRow[];
}

export interface ProjectBusinessProfileFeishuBindingResponse {
  feishuRecordId: string;
  projectId: number | null;
  projectCode: string | null;
  projectName: string | null;
  bindingStatus: string;
}

export interface ProjectBusinessProfilePaymentRiskReminder {
  projectId: number;
  projectCode: string | null;
  projectName: string | null;
  expectedPaymentDate: string | null;
  daysUntilDue: number | null;
  contractAmount: number | null;
  receivedAmount: number | null;
  paymentProgressPercent: number | null;
  paymentStatus: PaymentStatus | string;
  riskLevel: string;
  reminderMessage: string;
  notificationPlaceholder: string;
}

export interface ProjectBusinessProfileFeishuWritebackRow {
  projectId: number | null;
  projectCode: string | null;
  projectName: string | null;
  feishuRecordId: string | null;
  action: string;
  changes: string[];
  riskLevel: string | null;
  riskMessage: string | null;
  notificationPlaceholder: string | null;
  errorCode: string | null;
  errorMessage: string | null;
}

export interface ProjectBusinessProfileFeishuWritebackResponse {
  sourceName: string;
  applied: boolean;
  feishuConfigured: boolean;
  feishuRecordCount: number;
  maxRecords: number;
  totalCount: number;
  changedCount: number;
  appliedCount: number;
  failedCount: number;
  rows: ProjectBusinessProfileFeishuWritebackRow[];
  reminders: ProjectBusinessProfilePaymentRiskReminder[];
}

export interface ProjectBusinessProfileImportPayload {
  sourceName?: string;
  csvText?: string;
  file?: File | null;
  confirmed?: boolean;
}

export interface AssetProjectCreatePayload {
  code: string;
  name: string;
  industryType?: string | null;
  projectStage?: string | null;
  projectManagerName?: string | null;
  ownerOrgName?: string | null;
  assetSource?: string | null;
}

export interface ProjectLifecycleCreateResponse {
  projectId: number;
  projectCode: string;
  projectName: string;
  projectAdminGranted: boolean;
  storageWorkspaceStatus: string;
  sectionRootStatus: string;
  sectionRootNodeId: number;
  project: AssetProject;
}

export interface AssetProjectArchivePayload {
  confirmed: boolean;
  confirmText: string;
}

export interface AssetProjectArchiveResponse {
  projectId: number;
  projectCode: string;
  projectName: string;
  archived: boolean;
  archiveStatus: string;
  objectStorageDeleted: boolean;
  nasTouched: boolean;
}

export interface AssetCapacityByFileKind {
  fileKind: string;
  fileCount: number;
  totalSizeBytes: number;
}

export interface AssetCapacityByDiscipline {
  discipline: string;
  fileCount: number;
  totalSizeBytes: number;
}

export interface AssetCapacityByProject {
  projectId: number;
  projectCode: string;
  projectName: string;
  fileCount: number;
  totalSizeBytes: number;
}

export interface AssetStatistics {
  projectCount: number;
  fileCount: number;
  modelFileCount: number;
  drawingFileCount: number;
  totalSizeBytes: number;
  byFileKind: AssetCapacityByFileKind[];
  byDiscipline: AssetCapacityByDiscipline[];
  topProjects: AssetCapacityByProject[];
  lastUpdatedAt: string | null;
}

export interface AssetQualityMetric {
  code: string;
  label: string;
  severity: string;
  count: number;
  description: string;
}

export interface AssetQualityProjectRisk {
  projectId: number;
  projectCode: string;
  projectName: string;
  missingChecksumCount: number;
  missingConfidenceCount: number;
  missingDisciplineCount: number;
  missingVersionCount: number;
  missingStoragePathCount: number;
  zeroSizeFileCount: number;
  pendingReviewCount: number;
  failedScanCount: number;
  totalRiskCount: number;
}

export interface AssetQualityEvent {
  id: number;
  eventType: string;
  projectId: number | null;
  aggregateType: string | null;
  aggregateId: string | null;
  actionCode: string;
  operatorId: number | null;
  sourceType: string | null;
  summary: string | null;
  payloadJson: string | null;
  traceId: string | null;
  createdAt: string;
}

export interface AssetQualityOverview {
  riskSignalCount: number;
  pendingReviewCount: number;
  failedScanCount: number;
  runningScanCount: number;
  missingChecksumCount: number;
  missingConfidenceCount: number;
  missingDisciplineCount: number;
  missingVersionCount: number;
  missingStoragePathCount: number;
  zeroSizeFileCount: number;
  nonstandardPendingCount: number;
  nonstandardApprovedCount: number;
  latestAssetUpdatedAt: string | null;
  latestEventAt: string | null;
  metrics: AssetQualityMetric[];
  topRiskProjects: AssetQualityProjectRisk[];
  recentEvents: AssetQualityEvent[];
}

export interface StorageReconciliationProjectSummary {
  projectId: number;
  projectCode: string;
  projectName: string;
  totalCount: number;
  nasSourceCount: number;
  nonNasExcludedCount: number;
  objectStorageNativeCount: number;
  metadataOnlyCount: number;
  currentReadableCount: number;
  objectifiedCount: number;
  nasOnlyCount: number;
  sourceStateCounts: Record<string, number>;
  missingCandidateCount: number;
  relocationCandidateCount: number;
}

export interface StorageReconciliationOverview {
  dryRun: boolean;
  reportCode: string;
  totalProjectCount: number;
  totalCount: number;
  nasSourceCount: number;
  nonNasExcludedCount: number;
  currentReadableCount: number;
  missingCandidateCount: number;
  checkedAt: string;
  projects: StorageReconciliationProjectSummary[];
}

export interface ReconciliationGovernancePreview {
  dryRun: boolean;
  persisted: boolean;
  projectId: number;
  projectCode: string;
  projectName: string;
  scanGateVersion: string;
  scanCompletedAt: string | null;
  scanGateStatus: string;
  m3y2Eligible: boolean;
  evidenceHash: string;
  totalCount: number;
  uniqueCount: number;
  ambiguousCount: number;
  noMatchCount: number;
  blockedCount: number;
  checkedAt: string;
}

export interface ReconciliationGovernanceBatch {
  batchId: number;
  projectId: number;
  projectCode: string;
  projectName: string;
  scanGateVersion: string;
  scanCompletedAt: string | null;
  evidenceHash: string;
  status: 'DRAFT' | 'REVIEWING' | 'CANCELED';
  totalCount: number;
  uniqueCount: number;
  ambiguousCount: number;
  noMatchCount: number;
  blockedCount: number;
  batchVersion: number;
  createdBy: number | null;
  updatedBy: number | null;
  createdAt: string;
  updatedAt: string;
}

export interface ReconciliationGovernanceItem {
  itemId: number;
  batchId: number;
  projectId: number;
  sourceFileId: number;
  sourceAssetUuid: string;
  sourceFileName: string;
  sourceSizeBytes: number;
  sourcePathHint: string | null;
  sourcePathDigest: string;
  candidateFileId: number | null;
  candidateAssetUuid: string | null;
  candidateFileName: string | null;
  candidateSizeBytes: number | null;
  candidateFileIds: number[];
  candidateCount: number;
  matchStatus: 'UNIQUE' | 'AMBIGUOUS' | 'NO_MATCH';
  reviewStatus: 'PENDING' | 'REJECTED' | 'BLOCKED' | 'APPROVED' | 'RETIRED' | 'ROLLED_BACK';
  blockCode: string | null;
  ownershipReferenceCount: number;
  deliveryReferenceCount: number;
  modelReferenceCount: number;
  activeObjectVersionCount: number;
  sourceStateBefore: string;
  evidenceHash: string;
  reviewNote: string | null;
  reviewedBy: number | null;
  reviewedAt: string | null;
  rowVersion: number;
  createdAt: string;
  updatedAt: string;
}

export interface ReconciliationGovernanceItemsPage {
  items: ReconciliationGovernanceItem[];
  pageNo: number;
  pageSize: number;
  total: number;
}

export interface RelocationCandidate {
  fileId: number;
  assetUuid: string;
  fileName: string;
  sizeBytes: number;
  logicalDirectory: string;
  updatedAt: string | null;
}

export interface RelocationAmbiguityItem {
  batchId: number;
  itemId: number;
  projectId: number;
  sourceFileName: string;
  sourceSizeBytes: number;
  sourcePathHint: string | null;
  candidates: RelocationCandidate[];
  rowVersion: number;
  updatedAt: string | null;
}

export interface RelocationAmbiguityItemsPage {
  items: RelocationAmbiguityItem[];
  pageNo: number;
  pageSize: number;
  total: number;
}

export type FileSourceGovernanceAction =
  | 'CONFIRM_RELOCATION'
  | 'MARK_INDEPENDENT_COPY'
  | 'REQUEST_RESCAN'
  | 'CONFIRM_SOFT_RETIREMENT'
  | 'DEFER';

export type FileSourceGovernanceCandidateId = string;

export interface FileSourceGovernanceGroup {
  groupId: string;
  projectId: number;
  projectCode: string;
  projectName: string;
  issueType: string;
  disposition: string;
  confidence: string;
  representativeFileName: string;
  affectedFileCount: number;
  candidateCount: number;
  reason: string;
  suggestedAction: string;
  status: string;
  lastEvidenceAt: string | null;
  rowVersion: number;
  allowedActions: FileSourceGovernanceAction[];
}

export interface FileSourceGovernanceCandidate {
  candidateId: FileSourceGovernanceCandidateId;
  fileName: string;
  confidence?: string | null;
  reason?: string | null;
  lastEvidenceAt?: string | null;
}

export interface FileSourceGovernanceMember {
  memberId: string;
  fileName: string;
  reason?: string | null;
  status?: string | null;
  lastEvidenceAt?: string | null;
}

export interface FileSourceGovernanceGroupDetail extends FileSourceGovernanceGroup {
  aggregationReason?: string | null;
  candidates?: FileSourceGovernanceCandidate[];
  members?: FileSourceGovernanceMember[];
}

export interface FileSourceGovernanceGroupsPage {
  totalGroups: number;
  affectedFileCount: number;
  manualGroupTarget: number;
  overTarget: boolean;
  pageNo?: number;
  pageSize?: number;
  items: FileSourceGovernanceGroup[];
}

export interface FileSourceGovernanceGroupsQuery {
  projectId?: number;
  status?: string;
  disposition?: string;
  pageNo?: number;
  pageSize?: number;
}

export interface FileSourceGovernanceResolvePayload {
  action: FileSourceGovernanceAction;
  candidateId?: FileSourceGovernanceCandidateId;
  rowVersion: number;
  note?: string;
}

export interface ReconciliationSoftRetirementRequest {
  itemIds: number[];
  batchVersion: number;
  requestId: string;
  confirmed?: boolean;
  note?: string;
}

export interface ReconciliationSoftRetirementPreviewItem {
  itemId: number;
  sourceFileId: number;
  sourceAssetUuid: string;
  sourceFileName: string;
  candidateFileId: number | null;
  candidateAssetUuid: string | null;
  candidateFileName: string | null;
  sourceState: string;
  reviewStatus: string;
  eligible: boolean;
  blockedReason: string | null;
}

export interface ReconciliationSoftRetirementPreview {
  dryRun: boolean;
  persisted: boolean;
  batchId: number;
  projectId: number;
  batchVersion: number;
  requestId: string;
  totalCount: number;
  eligibleCount: number;
  blockedCount: number;
  rows: ReconciliationSoftRetirementPreviewItem[];
  checkedAt: string;
}

export interface ReconciliationSoftRetirementExecutionItem {
  executionItemId: number;
  governanceItemId: number;
  sourceFileId: number;
  sourceAssetUuid: string;
  sourceFileName: string;
  candidateFileId: number;
  candidateAssetUuid: string;
  candidateFileName: string;
  status: 'RETIRED' | 'ROLLED_BACK';
}

export interface ReconciliationSoftRetirementExecution {
  executionId: number;
  batchId: number;
  projectId: number;
  requestId: string;
  status: 'EXECUTING' | 'SUCCEEDED' | 'FAILED' | 'ROLLED_BACK';
  itemCount: number;
  note: string | null;
  failureCode: string | null;
  failureReason: string | null;
  executedBy: number;
  executedAt: string | null;
  rolledBackBy: number | null;
  rolledBackAt: string | null;
  executionVersion: number;
  items: ReconciliationSoftRetirementExecutionItem[];
}

export interface FileAsset {
  fileId: number;
  assetUuid: string;
  projectId: number;
  projectCode: string;
  projectName: string;
  fileName: string;
  fileExt: string;
  fileKind: string;
  discipline: string | null;
  versionNo: string;
  sizeBytes: number;
  checksum: string | null;
  storageProvider: string;
  storagePath: string | null;
  logicalPath: string | null;
  sourceType: string | null;
  processStatus: string;
  reviewStatus: string;
  confidenceLevel: string | null;
  createdAt: string;
  updatedAt: string;
  permissionTags?: string[];
  projectScope?: string | null;
  confidentialityLevel?: string | null;
  lastSeenAt?: string | null;
  lifecycleStatus?: string | null;
  indexEligibility?: string | null;
}

export interface FileAssetQuery {
  projectId?: number;
  fileKind?: string;
  discipline?: string;
  fileName?: string;
  fileExt?: string;
  sourceType?: string;
  keyword?: string;
  assetSource?: string;
  qualityIssue?: string;
  pageNo?: number;
  pageSize?: number;
}

export interface FileAssetPageResult {
  page: number;
  pageSize: number;
  total: number;
  rows: FileAsset[];
}

export interface FileAssetMetadataPayload {
  fileKind?: string;
  discipline?: string;
  versionNo?: string;
  confidenceLevel?: string;
  reviewStatus?: string;
}

export interface FilePreview {
  fileId: number;
  projectId: number;
  projectCode: string;
  projectName: string;
  fileName: string;
  fileExt: string;
  fileKind: string;
  previewStatus: string;
  previewMode: string;
  previewAvailable: boolean;
  conversionStatus: string;
  conversionRequired: boolean;
  message: string;
  supportedActions: string[];
  downloadOnly: boolean;
  statusLabel: string;
  actionHint: string;
  riskLevel: string;
  previewAllowed: boolean;
  downloadAllowed: boolean;
  accessPolicyMessage: string;
  viewerRoute: string;
  updatedAt: string | null;
}

export interface PreviewArtifact {
  fileId: number;
  assetUuid: string;
  projectId: number;
  artifactType: string;
  previewStatus: string;
  conversionRequired: boolean;
  generationStatus: string;
  storageState: string;
  contentType: string | null;
  sizeBytes: number | null;
  lastVerifiedAt: string | null;
  message: string;
}

export interface FileAccessTicket {
  ticketId: number;
  ticket: string;
  accessUrl: string;
  expiresAt: string;
  action: 'PREVIEW' | 'DOWNLOAD';
  traceId: string;
  fileId: number;
  fileName: string;
  fileSizeBytes: number;
  largeFileThresholdBytes: number;
  previewable: boolean;
  downloadable: boolean;
  acceleratedDownloadCandidate: boolean;
  recommendedDownloadMethod: 'STANDARD_FILE_ACCESS' | 'ACCELERATED_DOWNLOAD_CANDIDATE' | string;
  downloadProxyMode: string;
  cloudCacheHit?: boolean;
  storageStatus: string;
  readSource: string;
  fallbackUsed: boolean;
  fallbackReason: string;
  storageHealth: string;
  objectReadable: boolean;
  userMessage: string;
  message: string;
}

export interface FileDownloadStrategy {
  fileId: number;
  fileName: string;
  fileSizeBytes: number;
  largeFileThresholdBytes: number;
  storageStatus: string;
  readSource: string;
  objectReadable: boolean;
  downloadable: boolean;
  acceleratedDownloadCandidate: boolean;
  recommendedDownloadMethod: 'STANDARD_FILE_ACCESS' | 'ACCELERATED_DOWNLOAD_CANDIDATE' | string;
  downloadProxyMode: string;
  cloudCacheHit?: boolean;
  traceId: string;
  message: string;
}

export type FileDeliveryPreparationState =
  | 'NOT_CACHED'
  | 'QUEUED'
  | 'UPLOADING'
  | 'VERIFYING'
  | 'READY'
  | 'QUOTA_WAITING'
  | 'FAILED'
  | 'CANCELLED';

export type FileDeliveryShareState =
  | 'PENDING_CACHE'
  | 'PREPARATION_FAILED'
  | 'ACTIVE'
  | 'EXPIRED'
  | 'REVOKED'
  | 'EXHAUSTED'
  | 'SOURCE_INVALID';

export interface FileDeliveryPreparation {
  preparationId: string;
  projectId: string;
  fileId: string;
  revisionId: string;
  checksum: string;
  state: FileDeliveryPreparationState;
  cacheHit: boolean;
  uploadedBytes: number;
  totalBytes: number;
  progressPercent: number | null;
  errorCode: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface FileDeliveryShareGrant {
  shareId: string;
  projectId: string;
  fileId: string;
  revisionId: string;
  checksum: string;
  fileName: string;
  sizeBytes: number;
  mimeType: string;
  expiresAt: string | null;
  maxDownloads: number;
  usedDownloads: number;
  state: FileDeliveryShareState;
  cacheState: string;
  createdAt: string;
}

export interface FileDeliveryShareCreateResult {
  grant: FileDeliveryShareGrant;
  publicUrl: string;
  extractCode: string;
}

export interface FileDeliveryAuthenticatedDownloadSession {
  downloadSessionId: string;
  projectId: string;
  fileId: string;
  revisionId: string;
  checksum: string;
  downloadUrl: string;
  expiresAt: string;
  rangeSupported: boolean;
  cacheHit: boolean;
  sourceClient: 'DATAHUB' | 'COLLAB' | 'MOBILE' | string;
  newlyIssued: boolean;
}

export interface StorageMigrationSummary {
  projectId: number;
  totalFileCount: number;
  objectStoredCount: number;
  nasOnlyCount: number;
  runningTaskCount: number;
  failedTaskCount: number;
  latestTaskId: number | null;
  latestTaskUpdatedAt: string | null;
  maxFilesPerTask: number;
  maxFileSizeBytes: number;
  policyMessage: string;
}

export interface StorageProviderReadiness {
  providerCode: string;
  configured: boolean;
  reachable: boolean;
  readable: boolean;
  writable: boolean;
  endpointType: 'LOCAL_DEV_MINIO' | 'NAS_SIDE_MINIO' | 'UNKNOWN' | string;
  readinessStatus: 'READY' | 'NOT_CONFIGURED' | 'UNREACHABLE' | 'LOCAL_DEV_ONLY' | 'WRITE_UNAVAILABLE' | string;
  message: string;
}

export interface StorageReadPolicy {
  objectFirstEnabled: boolean;
  nasFallbackEnabled: boolean;
  totalFileCount: number;
  objectStoredCount: number;
  nasOnlyCount: number;
  migrationPendingCount: number;
  migrationFailedCount: number;
  objectUnreadableCount: number;
  recentObjectReadFailureCount: number;
  recentNasFallbackCount: number;
  policyMessage: string;
}

export interface NasLedgerProjectHealth {
  projectId: number;
  projectCode: string | null;
  projectName: string | null;
  status: 'OK' | 'DEGRADED' | 'MOUNT_UNAVAILABLE' | 'NO_MAPPING' | string;
  mappingCount: number;
  reachableMappingCount: number;
  unreachableMappingCount: number;
  parentReachableMappingCount: number;
  totalFiles: number;
  objectStoredFiles: number;
  nasOnlyFiles: number;
  failedObjectificationItems: number;
  actionRequired: string;
}

export interface NasLedgerHealth {
  status: 'OK' | 'DEGRADED' | 'MOUNT_UNAVAILABLE' | string;
  enabledMappingCount: number;
  reachableMappingCount: number;
  unreachableMappingCount: number;
  parentReachableMappingCount: number;
  totalFiles: number;
  objectStoredFiles: number;
  nasOnlyFiles: number;
  failedObjectificationItems: number;
  checkedAt: string;
  warnings: string[];
  projects: NasLedgerProjectHealth[];
}

export interface ProjectStorageObjectificationInventory {
  projectId: number;
  projectCode: string;
  projectName: string;
  projectStage: string | null;
  assetSource: string | null;
  projectCategory: string;
  realNasProject: boolean;
  totalFiles: number;
  totalBytes: number;
  objectStoredFiles: number;
  objectStoredBytes: number;
  nasOnlyFiles: number;
  nasOnlyBytes: number;
  estimatedObjectificationBytes: number;
  migrationPendingFiles: number;
  migrationFailedFiles: number;
  checksumCoveredFiles: number;
  checksumCoverageRate: number;
  modelFiles: number;
  drawingFiles: number;
  documentFiles: number;
  largeFileCount: number;
  unreadablePathFiles: number;
  objectificationCoverageRate: number;
  riskLevel: string;
  riskMessages: string[];
  fileKindDistribution: StorageObjectificationDistributionItem[];
  extensionDistribution: StorageObjectificationDistributionItem[];
}

export interface StorageObjectificationDistributionItem {
  code: string;
  fileCount: number;
  totalBytes: number;
}

export interface StorageObjectificationInventory {
  allProjects: boolean;
  projectId: number | null;
  projectCode: string | null;
  projectName: string | null;
  totalProjects: number;
  totalFiles: number;
  totalBytes: number;
  objectStoredFiles: number;
  objectStoredBytes: number;
  nasOnlyFiles: number;
  migrationPendingFiles: number;
  migrationFailedFiles: number;
  objectificationCoverageRate: number;
  projects: ProjectStorageObjectificationInventory[];
}

export interface StorageObjectificationCoverageSummary {
  totalProjects: number;
  completedProjects: number;
  partialProjects: number;
  nasOnlyProjects: number;
  failedOrGovernanceProjects: number;
  excludedProjects: number;
  totalFiles: number;
  objectStoredFiles: number;
  nasOnlyFiles: number;
  failedFiles: number;
  overallObjectificationRate: number;
  totalSizeBytes: number;
  objectStoredSizeBytes: number;
  checksumCoverageRate: number;
}

export interface StorageObjectificationClosureAssessment {
  m3ClosureReady: boolean;
  blockingReasons: string[];
  warnings: string[];
  nextActions: string[];
}

export interface ProjectStorageObjectificationCoverage {
  projectId: number;
  projectCode: string;
  projectName: string;
  projectStage: string | null;
  assetSource: string | null;
  projectCategory: string;
  onboardingStatus: string;
  totalFiles: number;
  objectStoredCount: number;
  nasOnlyCount: number;
  migrationFailedCount: number;
  governanceCount: number;
  unreadableCount: number;
  checksumCoverageRate: number;
  objectificationCoverageRate: number;
  totalSizeBytes: number;
  objectStoredSizeBytes: number;
  lastObjectifiedAt: string | null;
  readStrategySummary: 'OBJECT_FIRST' | 'LEGACY_NAS' | 'MIXED' | 'EXCLUDED' | string;
  status: 'COMPLETED' | 'PARTIAL' | 'NAS_ONLY' | 'FAILED_NEEDS_GOVERNANCE' | 'EXCLUDED' | string;
  failureSummary: StorageObjectificationFailureSummary[];
  warnings: string[];
  nextActions: string[];
}

export interface StorageObjectificationCoverageReport {
  dryRun: boolean;
  reportCode: string;
  summary: StorageObjectificationCoverageSummary;
  closureAssessment: StorageObjectificationClosureAssessment;
  projects: ProjectStorageObjectificationCoverage[];
}

export interface StorageObjectificationDryRunPayload {
  directoryPath?: string;
  fileKinds?: string[];
  extensions?: string[];
  minSizeBytes?: number;
  maxSizeBytes?: number;
  checksumState?: 'ANY' | 'HAS_CHECKSUM' | 'MISSING_CHECKSUM';
  storageState?: 'ANY' | 'NAS_ONLY' | 'MIGRATION_FAILED';
  limit?: number;
  maxTotalBytes?: number;
}

export interface StorageObjectificationPlanSampleItem {
  fileId: number;
  assetUuid: string | null;
  fileName: string;
  fileKind: string;
  extension: string;
  sizeBytes: number;
  checksumStatus: string;
  storageStatus: string;
  reason: string;
}

export interface StorageObjectificationDryRun {
  dryRun: boolean;
  migrationStarted: boolean;
  projectId: number;
  selectedFileCount: number;
  selectedTotalBytes: number;
  objectStoredSkipCount: number;
  missingChecksumCount: number;
  oversizedCount: number;
  unreadableRiskCount: number;
  estimatedBatches: number;
  riskMessages: string[];
  sampleItems: StorageObjectificationPlanSampleItem[];
}

export interface StorageObjectificationFullPlanPayload {
  directoryPath?: string;
  fileKinds?: string[];
  extensions?: string[];
  minSizeBytes?: number;
  maxSizeBytes?: number;
  checksumState?: 'ANY' | 'HAS_CHECKSUM' | 'MISSING_CHECKSUM';
  batchFileLimit?: number;
  batchBytesLimit?: number;
}

export interface StorageObjectificationFailureSummary {
  reasonCode: string;
  message: string;
  fileCount: number;
}

export interface StorageObjectificationFullPlan {
  dryRun: boolean;
  migrationStarted: boolean;
  projectId: number;
  projectCode: string;
  projectName: string;
  totalFileCount: number;
  totalBytes: number;
  objectStoredCount: number;
  objectStoredBytes: number;
  nasOnlyCount: number;
  nasOnlyBytes: number;
  migrationPendingCount: number;
  migrationFailedCount: number;
  skippedCount: number;
  checksumCoveredFiles: number;
  checksumCoverageRate: number;
  objectificationCoverageRate: number;
  eligibleRemainingCount: number;
  eligibleRemainingBytes: number;
  maxFilesPerTask: number;
  maxFileSizeBytes: number;
  batchFileLimit: number;
  batchBytesLimit: number;
  nextBatchFileCount: number;
  nextBatchTotalBytes: number;
  hasNextBatch: boolean;
  estimatedRemainingBatches: number;
  latestTaskId: number | null;
  latestTaskStatus: string | null;
  latestTaskSuccessCount: number | null;
  latestTaskSkippedCount: number | null;
  latestTaskFailureCount: number | null;
  latestTaskUpdatedAt: string | null;
  failureReasons: StorageObjectificationFailureSummary[];
  riskMessages: string[];
  nextBatchSuggestions: string[];
  nextBatchItems: StorageObjectificationPlanSampleItem[];
  governanceItems: StorageObjectificationPlanSampleItem[];
}

export interface StorageObjectificationLongRunPayload {
  batchFileLimit?: number;
  batchBytesLimit?: number;
  maxFileSizeBytes?: number;
  maxContinuousBatches?: number;
  continueOnFailure?: boolean;
  confirmed?: boolean;
  targetProvider?: string;
}

export type StorageObjectificationLongRunState =
  | 'IDLE'
  | 'RUNNING'
  | 'PAUSED'
  | 'COMPLETED'
  | 'PARTIAL_WITH_FAILURES'
  | 'FAILED';

export interface StorageObjectificationLongRun {
  dryRun: boolean;
  executionStarted: boolean;
  projectId: number;
  projectCode: string;
  projectName: string;
  runState: StorageObjectificationLongRunState;
  paused: boolean;
  totalFileCount: number;
  totalBytes: number;
  objectStoredCount: number;
  objectStoredBytes: number;
  nasOnlyCount: number;
  nasOnlyBytes: number;
  migrationFailedCount: number;
  skippedCount: number;
  checksumCoveredFiles: number;
  checksumCoverageRate: number;
  objectificationCoverageRate: number;
  eligibleRemainingCount: number;
  eligibleRemainingBytes: number;
  governanceItemCount: number;
  batchFileLimit: number;
  batchBytesLimit: number;
  maxFileSizeBytes: number;
  maxContinuousBatches: number;
  continueOnFailure: boolean;
  processedBatchCount: number;
  processedFileCount: number;
  createdTaskCount: number;
  createdTaskIds: number[];
  createdCount: number;
  skippedThisRun: number;
  failedCount: number;
  lastRunAt: string | null;
  lastFailureReason: string | null;
  latestTaskId: number | null;
  latestTaskStatus: string | null;
  latestTaskSuccessCount: number | null;
  latestTaskSkippedCount: number | null;
  latestTaskFailureCount: number | null;
  failureReasons: StorageObjectificationFailureSummary[];
  governanceReasons: StorageObjectificationFailureSummary[];
  warnings: string[];
  nextBatchSuggestions: string[];
  governanceItems: StorageObjectificationPlanSampleItem[];
  batchResults: MultiProjectStorageObjectificationExecutionProject[];
}

export interface MultiProjectStorageObjectificationDryRunPayload extends StorageObjectificationDryRunPayload {
  projectIds?: number[];
  fileIds?: number[];
  realProjectsOnly?: boolean;
  maxFilesPerProject?: number;
  maxBytesPerProject?: number;
  concurrencyLimit?: number;
  rateLimitBytesPerMinute?: number;
}

export interface MultiProjectStorageObjectificationExecutePayload extends MultiProjectStorageObjectificationDryRunPayload {
  confirmed: boolean;
  targetProvider?: string;
}

export interface MultiProjectStorageObjectificationPlanProject {
  projectId: number;
  projectCode: string;
  projectName: string;
  assetSource: string | null;
  projectCategory: string;
  realNasProject: boolean;
  selectedFileCount: number;
  selectedTotalBytes: number;
  objectStoredSkipCount: number;
  missingChecksumCount: number;
  oversizedCount: number;
  unreadableRiskCount: number;
  estimatedBatches: number;
  riskMessages: string[];
  sampleItems: StorageObjectificationPlanSampleItem[];
}

export interface MultiProjectStorageObjectificationDryRun {
  dryRun: boolean;
  migrationStarted: boolean;
  taskSource: string;
  requestedProjectCount: number;
  plannedProjectCount: number;
  selectedFileCount: number;
  selectedTotalBytes: number;
  objectStoredSkipCount: number;
  missingChecksumCount: number;
  oversizedCount: number;
  unreadableRiskCount: number;
  estimatedBatches: number;
  maxFilesPerTask: number;
  maxFileSizeBytes: number;
  maxTotalBytes: number | null;
  maxFilesPerProject: number;
  maxBytesPerProject: number | null;
  concurrencyLimit: number;
  rateLimitBytesPerMinute: number | null;
  riskMessages: string[];
  projects: MultiProjectStorageObjectificationPlanProject[];
}

export interface MultiProjectStorageObjectificationExecutionProject {
  projectId: number;
  projectCode: string;
  projectName: string;
  selectedFileCount: number;
  selectedTotalBytes: number;
  taskId: number;
  taskStatus: string;
  successCount: number;
  skippedCount: number;
  failureCount: number;
  failureReason: string | null;
  fileIds: number[];
}

export interface MultiProjectStorageObjectificationExecuteResult {
  dryRun: boolean;
  executionStarted: boolean;
  taskSource: string;
  selectedProjectCount: number;
  selectedFileCount: number;
  selectedTotalBytes: number;
  maxTotalBytes: number;
  maxFilesPerProject: number;
  maxBytesPerProject: number;
  createdTaskCount: number;
  createdTaskIds: number[];
  createdCount: number;
  skippedCount: number;
  failedCount: number;
  failureReasons: string[];
  warnings: string[];
  projectResults: MultiProjectStorageObjectificationExecutionProject[];
}

export interface StorageObjectificationWaveProject {
  projectId: number;
  projectCode: string;
  projectName: string;
  projectCategory: string;
  realNasProject: boolean;
  executable: boolean;
  waveStatus: string;
  exclusionReason: string | null;
  totalFiles: number;
  totalBytes: number;
  objectStoredFiles: number;
  nasOnlyFiles: number;
  nasOnlyBytes: number;
  migrationFailedFiles: number;
  unreadablePathFiles: number;
  recommendedFileCount: number;
  recommendedBytes: number;
  objectificationCoverageRate: number;
  checksumCoverageRate: number;
  riskMessages: string[];
}

export interface StorageObjectificationWaveCandidates {
  dryRun: boolean;
  waveCode: string;
  maxProjectCount: number;
  maxTotalFiles: number;
  maxTotalBytes: number;
  maxFilesPerProject: number;
  maxBytesPerProject: number;
  maxFileSizeBytes: number;
  warnings: string[];
  candidates: StorageObjectificationWaveProject[];
  excludedProjects: StorageObjectificationWaveProject[];
}

export interface StorageObjectificationWaveDryRunPayload {
  projectIds?: number[];
  maxProjects?: number;
  limit?: number;
  maxTotalBytes?: number;
  maxFilesPerProject?: number;
  maxBytesPerProject?: number;
  extensions?: string[];
}

export interface StorageObjectificationWaveExecutePayload {
  projectIds: number[];
  fileIds: number[];
  confirmed: boolean;
  targetProvider?: string;
  limit?: number;
  maxTotalBytes?: number;
  maxFilesPerProject?: number;
  maxBytesPerProject?: number;
}

export interface StorageObjectificationWaveReports {
  allProjects: boolean;
  waveCode: string;
  projectCount: number;
  totalFiles: number;
  objectStoredFiles: number;
  nasOnlyFiles: number;
  migrationFailedFiles: number;
  objectificationCoverageRate: number;
  warnings: string[];
  projects: StorageObjectificationWaveProject[];
}

export interface StorageObjectificationRunProject {
  projectId: number;
  projectCode: string;
  projectName: string;
  projectCategory: string;
  queueStatus: string;
  queueReason: string;
  realNasProject: boolean;
  executable: boolean;
  totalFiles: number;
  totalBytes: number;
  objectStoredFiles: number;
  nasOnlyFiles: number;
  nasOnlyBytes: number;
  migrationFailedFiles: number;
  unreadablePathFiles: number;
  governanceItemCount: number;
  checksumCoveredFiles: number;
  objectificationCoverageRate: number;
  checksumCoverageRate: number;
  riskMessages: string[];
}

export interface StorageObjectificationRunOverview {
  dryRun: boolean;
  runCode: string;
  runState: string;
  paused: boolean;
  totalFiles: number;
  objectStoredFiles: number;
  nasOnlyFiles: number;
  migrationFailedFiles: number;
  governanceItemCount: number;
  checksumCoveredFiles: number;
  objectificationCoverageRate: number;
  checksumCoverageRate: number;
  executableProjectCount: number;
  governanceProjectCount: number;
  completedProjectCount: number;
  skippedProjectCount: number;
  maxProjectCount: number;
  maxTotalFiles: number;
  maxTotalBytes: number;
  maxFilesPerProject: number;
  maxBytesPerProject: number;
  maxFileSizeBytes: number;
  maxContinuousBatches: number;
  warnings: string[];
  projects: StorageObjectificationRunProject[];
}

export interface StorageObjectificationRunProjects {
  runCode: string;
  executableProjectCount: number;
  governanceProjectCount: number;
  completedProjectCount: number;
  skippedProjectCount: number;
  warnings: string[];
  projects: StorageObjectificationRunProject[];
}

export interface StorageObjectificationRunPayload {
  projectIds?: number[];
  maxProjects?: number;
  maxTotalFiles?: number;
  maxTotalBytes?: number;
  maxFilesPerProject?: number;
  maxBytesPerProject?: number;
  maxFileSizeBytes?: number;
  maxContinuousBatches?: number;
  rateLimitBytesPerMinute?: number;
  continueOnFailure?: boolean;
  confirmed?: boolean;
  targetProvider?: string;
}

export interface StorageObjectificationQueueProjectProgress {
  projectId: number;
  projectCode: string;
  projectName: string;
  totalFiles: number;
  objectStoredFiles: number;
  nasOnlyFiles: number;
  migrationFailedFiles: number;
  queuedFiles: number;
  runningFiles: number;
  failedQueueFiles: number;
  objectificationCoverageRate: number;
  queueStatus: string;
}

export interface StorageObjectificationQueueJobSummary {
  jobId: number;
  jobCode: string;
  jobName: string;
  scopeType: string;
  jobStatus: string;
  targetProvider: string;
  totalFiles: number;
  processedFiles: number;
  successFiles: number;
  failedFiles: number;
  skippedFiles: number;
  totalBytes: number;
  processedBytes: number;
  maxFilesPerTick: number;
  maxBytesPerTick: number;
  maxFileSizeBytes: number;
  continueOnFailure: boolean;
  parentJobId: number | null;
  continuationRootId: number | null;
  continuationSequence: number;
  consecutiveFailedBatches: number;
  dominantFailureCategory: string | null;
  circuitState: string;
  terminalReason: string | null;
  leaseActive: boolean;
  workerHeartbeatAt: string | null;
  startedAt: string | null;
  pausedAt: string | null;
  finishedAt: string | null;
  updatedAt: string | null;
  progressMessage: string;
}

export interface StorageObjectificationQueueJobItem {
  itemId: number;
  jobId: number;
  projectId: number;
  projectCode: string;
  projectName: string;
  fileId: number;
  fileName: string;
  itemStatus: string;
  failureReason: string | null;
  failureCode: string | null;
  failureCategory: string | null;
  retryDisposition: string | null;
  retryCount: number;
  autoRetryCount: number;
  nextRetryAt: string | null;
  lastFailedAt: string | null;
  sizeBytes: number;
  migrationTaskId: number | null;
  objectStored: boolean;
  startedAt: string | null;
  completedAt: string | null;
  updatedAt: string | null;
}

export interface StorageObjectificationQueueOverview {
  queueCode: string;
  queueState: string;
  totalFiles: number;
  objectStoredFiles: number;
  nasOnlyFiles: number;
  migrationFailedFiles: number;
  governanceItemCount: number;
  objectificationCoverageRate: number;
  queuedJobCount: number;
  runningJobCount: number;
  pausedJobCount: number;
  failedJobCount: number;
  completedJobCount: number;
  completedWithFailuresJobCount: number;
  circuitOpenJobCount: number;
  retryWaitItemCount: number;
  warnings: string[];
  projects: StorageObjectificationQueueProjectProgress[];
  activeJobs: StorageObjectificationQueueJobSummary[];
  recentItems: StorageObjectificationQueueJobItem[];
  failedItems: StorageObjectificationQueueJobItem[];
}

export interface StorageObjectificationQueueJobDetail {
  job: StorageObjectificationQueueJobSummary;
  items: StorageObjectificationQueueJobItem[];
  failedItems: StorageObjectificationQueueJobItem[];
  warnings: string[];
}

export interface StorageObjectificationFailurePool {
  pageNo: number;
  pageSize: number;
  totalCount: number;
  items: StorageObjectificationQueueJobItem[];
}

export interface StorageObjectificationFailurePoolFilters {
  projectId?: number;
  failureCategory?: string;
  retryDisposition?: string;
  pageNo?: number;
  pageSize?: number;
}

export interface StorageObjectificationFailureRetryResult {
  requestedCount: number;
  retriedCount: number;
  skippedCount: number;
  affectedJobIds: number[];
}

export interface StorageObjectificationQueueDryRun {
  dryRun: boolean;
  jobCreated: boolean;
  queueCode: string;
  scopeType: string;
  selectedFileCount: number;
  selectedTotalBytes: number;
  plannedProjectCount: number;
  maxFilesPerTick: number;
  maxBytesPerTick: number;
  maxFileSizeBytes: number;
  warnings: string[];
  projects: MultiProjectStorageObjectificationPlanProject[];
}

export interface StorageObjectificationQueueJobPayload {
  jobName?: string;
  scopeType?: string;
  projectIds?: number[];
  maxTotalFiles?: number;
  maxTotalBytes?: number;
  maxFilesPerTick?: number;
  maxBytesPerTick?: number;
  maxFileSizeBytes?: number;
  continueOnFailure?: boolean;
  confirmed?: boolean;
  targetProvider?: string;
}

export interface StorageObjectificationAutopilotProject {
  projectId: number;
  projectCode: string;
  projectName: string;
  totalFiles: number;
  objectStoredFiles: number;
  nasOnlyFiles: number;
  eligibleCandidateFiles: number;
  failurePoolFiles: number;
  sourceUnavailableFiles: number;
  ambiguousGovernanceFiles: number;
  governanceItemCount: number;
  objectificationCoverageRate: number;
  status: string;
  activeJobId: number | null;
  priorityRank: number | null;
}

export interface StorageObjectificationAutopilotCurrentTask {
  jobId: number;
  projectId: number;
  projectCode: string;
  projectName: string;
  fileId: number;
  fileName: string;
  sizeBytes: number;
  itemStatus: string;
  startedAt: string | null;
}

export interface StorageObjectificationAutopilotRecentMetrics {
  processedFiles: number;
  successfulFiles: number;
  failedFiles: number;
  processedBytes: number;
  successRate: number;
  averageBytesPerSecond: number;
  estimatedRemainingSeconds: number | null;
  dynamicEstimate: boolean;
  windowStartedAt: string;
  calculatedAt: string;
}

export interface StorageObjectificationAutopilotStatus {
  autopilotStatus: 'STOPPED' | 'RUNNING' | 'PAUSED' | 'BLOCKED' | 'DEGRADED';
  configuredStatus: 'STOPPED' | 'RUNNING' | 'PAUSED';
  enabled: boolean;
  objectStoreReady: boolean;
  objectStoreStatus: string;
  databaseReady: boolean;
  nasMounted: boolean;
  capacitySafe: boolean;
  availableCapacityBytes: number | null;
  eligibleCandidateCount: number;
  totalFiles: number;
  objectStoredFiles: number;
  nasOnlyFiles: number;
  failurePoolFiles: number;
  governanceItemCount: number;
  objectificationCoverageRate: number;
  currentProject: StorageObjectificationAutopilotProject | null;
  nextProject: StorageObjectificationAutopilotProject | null;
  activeJobId: number | null;
  currentTask: StorageObjectificationAutopilotCurrentTask | null;
  lastScanCompletedAt: string | null;
  lastTickAt: string | null;
  lastHeartbeatAt: string | null;
  recentHour: StorageObjectificationAutopilotRecentMetrics;
  lastOutcomeCode: string | null;
  lastOutcomeMessage: string | null;
  lastErrorReason: string | null;
  recommendedAction: string | null;
  warnings: string[];
  projects: StorageObjectificationAutopilotProject[];
}

export interface StorageMigrationTaskPayload {
  fileIds: number[];
  targetProvider?: string;
}

export interface StorageMigrationTaskListItem {
  taskId: number;
  projectId: number;
  targetProvider: string;
  taskStatus: string;
  storageState: string;
  totalCount: number;
  successCount: number;
  failureCount: number;
  skippedCount: number;
  message: string;
  startedAt: string | null;
  completedAt: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface StorageMigrationTaskRow {
  rowId: number;
  fileId: number;
  assetUuid: string | null;
  fileName: string;
  fileKind: string;
  sizeBytes: number;
  migrationStatus: string;
  storageState: string;
  resultCode: string | null;
  message: string;
  objectStored: boolean;
  startedAt: string | null;
  completedAt: string | null;
  lastVerifiedAt: string | null;
}

export interface StorageMigrationTaskDetail extends StorageMigrationTaskListItem {
  rows: StorageMigrationTaskRow[];
}

export interface AssetDiscipline {
  id: number;
  code: string;
  name: string;
  projectId: number | null;
  scope: string;
  sortOrder: number;
}

export interface AssetJob {
  id: number;
  jobType: string;
  status: string;
  projectId: number | null;
  targetType: string | null;
  targetId: number | null;
  requestPayload: string | null;
  progressCurrent: number | null;
  progressTotal: number | null;
  progressPercent: number | null;
  progressMessage: string | null;
  failureReason: string | null;
  retryCount: number;
  maxRetries: number;
  createdBy: number | null;
  startedAt: string | null;
  completedAt: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface AssetJobQuery {
  jobType?: string;
  status?: string;
  projectId?: number;
  limit?: number;
}

export interface AssetScanTask {
  id: number;
  rootCode: string;
  rootPath: string;
  projectId: number | null;
  projectCode: string | null;
  recursive: boolean;
  extensions: string | null;
  skipLowValueDirectories: boolean;
  skipDirectoryKeywords: string | null;
  status: string;
  progressMessage: string | null;
  progressCurrent: number | null;
  progressTotal: number | null;
  progressPercent: number | null;
  cancelRequested: boolean;
  totalScanned: number;
  autoIngested: number;
  pendingReview: number;
  failedCount: number;
  skippedLowValue: number;
  skippedDirectories: number;
  lastScannedPath: string | null;
  failureReason: string | null;
  scanReportJson: string | null;
  startedAt: string | null;
  completedAt: string | null;
  createdAt: string;
  updatedAt: string;
  createdBy: number | null;
}

export interface AssetScanReport {
  scanTaskId: number;
  rootCode: string;
  rootPath: string;
  projectId: number | null;
  projectCode: string | null;
  status: string;
  progressCurrent: number | null;
  progressTotal: number | null;
  progressPercent: number | null;
  progressMessage: string | null;
  totalScanned: number;
  autoIngested: number;
  pendingReview: number;
  failedCount: number;
  skippedLowValue: number;
  skippedDirectories: number;
  lastScannedPath: string | null;
  failureReason: string | null;
  scanReportJson: string | null;
  startedAt: string | null;
  completedAt: string | null;
}

export interface AssetScanPayload {
  rootCode: string;
  rootPath: string;
  projectId?: number | null;
  projectCode?: string;
  recursive?: boolean;
  extensions?: string[];
  skipLowValueDirectories?: boolean;
  skipDirectoryKeywords?: string[];
}

export interface AssetPathMapping {
  id: number;
  projectId: number;
  projectCode: string;
  projectName: string;
  providerCode: string;
  nasPath: string;
  matchStrategy: string;
  enabled: boolean;
  sortOrder: number | null;
  remark: string | null;
  createdAt: string;
}

export interface NonstandardDirectory {
  id: number;
  providerCode: string;
  rootPath: string;
  directoryName: string;
  nasPath: string;
  directoryType: string;
  riskType: string;
  governanceStatus: string;
  suggestedProjectCode: string | null;
  suggestedProjectName: string | null;
  duplicateBaseCode: string | null;
  standardFoldersJson: string | null;
  reviewReason: string | null;
  agentSuggestion: string | null;
  manualDecision: string | null;
  decisionReason: string | null;
  ownerName: string | null;
  decidedBy: number | null;
  decidedAt: string | null;
  createdAt: string;
  updatedAt: string;
  createdBy: number | null;
}

export interface NonstandardDirectoryQuery {
  governanceStatus?: string;
  riskType?: string;
  keyword?: string;
  limit?: number;
}

export interface NonstandardDirectoryDiscoverPayload {
  rootPath: string;
  providerCode?: string;
  deferredProjectCodes?: string[];
  ownerName?: string;
}

export interface NonstandardDirectoryDiscoverResult {
  rootPath: string;
  discoveredCount: number;
  createdOrUpdatedCount: number;
  rows: NonstandardDirectory[];
}

export interface NonstandardDirectoryUpdatePayload {
  governanceStatus?: string;
  riskType?: string;
  suggestedProjectCode?: string;
  suggestedProjectName?: string;
  reviewReason?: string;
  agentSuggestion?: string;
  manualDecision?: string;
  decisionReason?: string;
  ownerName?: string;
}

export async function createFileResource(projectId: number, payload: FileResourcePayload) {
  const { data } = await http.post<ApiResponse<FileResource>>(
    `/api/data-steward/projects/${projectId}/file-resources`,
    payload
  );
  return data.data;
}

export async function fetchFileResources(projectId: number, fileKind?: string) {
  const { data } = await http.get<ApiResponse<FileResource[]>>(
    `/api/data-steward/projects/${projectId}/file-resources`,
    { params: fileKind ? { fileKind } : undefined }
  );
  return data.data;
}

export async function fetchFileResourcesPage(
  projectId: number,
  query: FileResourcePageQuery = {},
  signal?: AbortSignal
): Promise<FileResourcePageResult> {
  const params = Object.fromEntries(
    Object.entries(query).filter(([, value]) => value !== undefined && value !== null && value !== '')
  );
  const { data } = await http.get<ApiResponse<{ pageNo: number; pageSize: number; total: number; items: FileResource[] }>>(
    `/api/data-steward/projects/${projectId}/file-resources`,
    { params, signal }
  );
  return {
    page: data.data?.pageNo ?? query.pageNo ?? 1,
    pageSize: data.data?.pageSize ?? query.pageSize ?? 50,
    total: data.data?.total ?? 0,
    rows: data.data?.items ?? []
  };
}

export async function processFileResource(projectId: number, fileId: number, processStatus = 'PROCESSED') {
  const { data } = await http.patch<ApiResponse<FileResource>>(
    `/api/data-steward/projects/${projectId}/file-resources/${fileId}:process`,
    { processStatus }
  );
  return data.data;
}

export async function createModelIntegration(projectId: number, payload: ModelIntegrationPayload) {
  const { data } = await http.post<ApiResponse<ModelIntegration>>(
    `/api/data-steward/projects/${projectId}/model-integrations`,
    payload
  );
  return data.data;
}

export async function fetchModelIntegrations(projectId: number) {
  const { data } = await http.get<ApiResponse<ModelIntegration[]>>(
    `/api/data-steward/projects/${projectId}/model-integrations`
  );
  return data.data;
}

export async function publishModelIntegration(projectId: number, integrationId: number) {
  const { data } = await http.patch<ApiResponse<ModelIntegration>>(
    `/api/data-steward/projects/${projectId}/model-integrations/${integrationId}:publish`
  );
  return data.data;
}

export async function fetchBimLightweightStatus(projectId: number, integrationId: number) {
  const { data } = await http.get<ApiResponse<BimLightweightStatus>>(
    `/api/visualization-adapter/projects/${projectId}/model-integrations/${integrationId}/lightweight-status`
  );
  return data.data;
}

export async function fetchBimLightweightPlan(projectId: number, integrationId: number) {
  const { data } = await http.get<ApiResponse<BimLightweightPlan>>(
    `/api/visualization-adapter/projects/${projectId}/model-integrations/${integrationId}/lightweight-plan`
  );
  return data.data;
}

export async function createManagedObject(projectId: number, payload: ManagedObjectPayload) {
  const { data } = await http.post<ApiResponse<ManagedObject>>(
    `/api/data-steward/projects/${projectId}/managed-objects`,
    payload
  );
  return data.data;
}

export async function fetchManagedObjects(projectId: number) {
  const { data } = await http.get<ApiResponse<ManagedObject[]>>(
    `/api/data-steward/projects/${projectId}/managed-objects`
  );
  return data.data;
}

export async function updateManagedObject(projectId: number, objectId: number, payload: ManagedObjectPayload) {
  const { data } = await http.patch<ApiResponse<ManagedObject>>(
    `/api/data-steward/projects/${projectId}/managed-objects/${objectId}`,
    payload
  );
  return data.data;
}

export async function deleteManagedObject(projectId: number, objectId: number) {
  await http.delete<ApiResponse<null>>(`/api/data-steward/projects/${projectId}/managed-objects/${objectId}`);
}

function assetProjectsCacheKey(keyword?: string, assetSource?: string) {
  const token = readSession()?.accessToken ?? '';
  return JSON.stringify({
    token,
    keyword: keyword ?? '',
    assetSource: assetSource ?? ''
  });
}

export function invalidateAssetProjectsCache() {
  assetProjectsCache = null;
}

export async function fetchAssetProjects(keyword?: string, assetSource?: string) {
  const key = assetProjectsCacheKey(keyword, assetSource);
  const now = Date.now();
  if (assetProjectsCache?.key === key && assetProjectsCache.expiresAt > now) {
    if (assetProjectsCache.rows) return assetProjectsCache.rows;
    if (assetProjectsCache.inFlight) return assetProjectsCache.inFlight;
  }
  const inFlight = http.get<ApiResponse<AssetProject[]>>('/api/data-steward/assets/projects', {
    params: {
      ...(keyword ? { keyword } : {}),
      ...(assetSource ? { assetSource } : {})
    }
  }).then(({ data }) => data.data ?? []);
  assetProjectsCache = {
    key,
    expiresAt: now + ASSET_PROJECTS_CACHE_TTL_MS,
    inFlight
  };
  const rows = await inFlight;
  if (assetProjectsCache?.key === key) {
    assetProjectsCache = {
      key,
      expiresAt: Date.now() + ASSET_PROJECTS_CACHE_TTL_MS,
      rows
    };
  }
  return rows;
}

export async function updateAssetProjectIdentity(
  projectId: number,
  payload: { codePrefix: string | null }
) {
  const { data } = await http.patch<ApiResponse<AssetProject>>(
    `/api/data-steward/assets/projects/${projectId}/identity`,
    payload
  );
  invalidateAssetProjectsCache();
  return data.data;
}

export async function createLifecycleProject(payload: AssetProjectCreatePayload) {
  const { data } = await http.post<ApiResponse<ProjectLifecycleCreateResponse>>(
    '/api/data-steward/assets/projects:lifecycle-create',
    payload
  );
  invalidateAssetProjectsCache();
  return data.data;
}

export async function archiveAssetProject(projectId: number, payload: AssetProjectArchivePayload) {
  const { data } = await http.post<ApiResponse<AssetProjectArchiveResponse>>(
    `/api/data-steward/assets/projects/${projectId}:archive`,
    payload
  );
  invalidateAssetProjectsCache();
  return data.data;
}

export async function setAssetProjectFavorite(projectId: number, favorite: boolean) {
  const { data } = await http.put<ApiResponse<AssetProject>>(
    `/api/data-steward/assets/projects/${projectId}:favorite`,
    { favorite }
  );
  invalidateAssetProjectsCache();
  return data.data;
}

export async function fetchProjectBusinessProfile(projectId: number) {
  const { data } = await http.get<ApiResponse<ProjectBusinessProfile>>(
    `/api/data-steward/projects/${projectId}/business-profile`
  );
  return data.data;
}

export async function updateProjectBusinessProfile(projectId: number, payload: ProjectBusinessProfilePayload) {
  const { data } = await http.put<ApiResponse<ProjectBusinessProfile>>(
    `/api/data-steward/projects/${projectId}/business-profile`,
    payload
  );
  invalidateAssetProjectsCache();
  return data.data;
}

export async function fetchProjectContractProfile(projectId: number) {
  const { data } = await http.get<ApiResponse<ProjectContractProfile>>(
    `/api/data-steward/projects/${projectId}/contract-profile`
  );
  return data.data;
}

export async function updateProjectContractProfile(projectId: number, payload: ProjectContractPayload) {
  const { data } = await http.put<ApiResponse<ProjectContractProfile>>(
    `/api/data-steward/projects/${projectId}/contract-profile`,
    payload
  );
  invalidateAssetProjectsCache();
  return data.data;
}

function businessProfileImportBody(payload: ProjectBusinessProfileImportPayload) {
  if (payload.file) {
    const body = new FormData();
    body.append('file', payload.file);
    if (payload.sourceName) body.append('sourceName', payload.sourceName);
    if (payload.confirmed !== undefined) body.append('confirmed', String(payload.confirmed));
    return body;
  }
  return {
    sourceName: payload.sourceName || 'FEISHU_PROJECT_STATISTICS',
    csvText: payload.csvText || '',
    confirmed: payload.confirmed
  };
}

export async function previewProjectBusinessProfileImport(payload: ProjectBusinessProfileImportPayload) {
  const body = businessProfileImportBody(payload);
  const { data } = await http.post<ApiResponse<ProjectBusinessProfileImportResponse>>(
    '/api/data-steward/projects/business-profiles/import-preview',
    body,
    payload.file ? { headers: { 'Content-Type': 'multipart/form-data' } } : undefined
  );
  return data.data;
}

export async function applyProjectBusinessProfileImport(payload: ProjectBusinessProfileImportPayload) {
  const body = businessProfileImportBody({ ...payload, confirmed: true });
  const { data } = await http.post<ApiResponse<ProjectBusinessProfileImportResponse>>(
    '/api/data-steward/projects/business-profiles/import-apply',
    body,
    payload.file ? { headers: { 'Content-Type': 'multipart/form-data' } } : undefined
  );
  invalidateAssetProjectsCache();
  return data.data;
}

export async function fetchProjectBusinessProfileFeishuSyncHealth() {
  const { data } = await http.get<ApiResponse<ProjectBusinessProfileFeishuSyncHealth>>(
    '/api/data-steward/projects/business-profiles/feishu-sync/health'
  );
  return data.data;
}

export async function previewProjectBusinessProfileFeishuSync(maxRecords?: number) {
  const { data } = await http.post<ApiResponse<ProjectBusinessProfileFeishuSyncResponse>>(
    '/api/data-steward/projects/business-profiles/feishu-sync/preview',
    { maxRecords }
  );
  return data.data;
}

export async function applyProjectBusinessProfileFeishuSync(maxRecords?: number) {
  const { data } = await http.post<ApiResponse<ProjectBusinessProfileFeishuSyncResponse>>(
    '/api/data-steward/projects/business-profiles/feishu-sync/apply',
    { maxRecords, confirmed: true }
  );
  invalidateAssetProjectsCache();
  return data.data;
}

export async function previewBoundProjectBusinessProfileFeishuSync(maxRecords?: number) {
  const { data } = await http.post<ApiResponse<ProjectBusinessProfileFeishuSyncResponse>>(
    '/api/data-steward/projects/business-profiles/feishu-sync/bindings:preview-sync',
    { maxRecords }
  );
  return data.data;
}

export async function applyBoundProjectBusinessProfileFeishuSync(maxRecords?: number) {
  const { data } = await http.post<ApiResponse<ProjectBusinessProfileFeishuSyncResponse>>(
    '/api/data-steward/projects/business-profiles/feishu-sync/bindings:sync',
    { maxRecords, confirmed: true }
  );
  invalidateAssetProjectsCache();
  return data.data;
}

export async function previewBoundProjectBusinessProfileFeishuWriteback(maxRecords?: number) {
  const { data } = await http.post<ApiResponse<ProjectBusinessProfileFeishuWritebackResponse>>(
    '/api/data-steward/projects/business-profiles/feishu-sync/bindings:preview-push',
    { maxRecords }
  );
  return data.data;
}

export async function applyBoundProjectBusinessProfileFeishuWriteback(maxRecords?: number) {
  const { data } = await http.post<ApiResponse<ProjectBusinessProfileFeishuWritebackResponse>>(
    '/api/data-steward/projects/business-profiles/feishu-sync/bindings:push',
    { maxRecords, confirmed: true }
  );
  return data.data;
}

export async function fetchProjectBusinessProfileFeishuPaymentRisks() {
  const { data } = await http.get<ApiResponse<ProjectBusinessProfilePaymentRiskReminder[]>>(
    '/api/data-steward/projects/business-profiles/feishu-sync/payment-risks'
  );
  return data.data;
}

export async function fetchProjectBusinessProfileFeishuBindings(maxRecords?: number) {
  const { data } = await http.post<ApiResponse<ProjectBusinessProfileFeishuBindingListResponse>>(
    '/api/data-steward/projects/business-profiles/feishu-sync/bindings',
    { maxRecords }
  );
  return data.data;
}

export async function bindProjectBusinessProfileFeishuRecord(payload: {
  feishuRecordId: string;
  projectId: number;
}) {
  const { data } = await http.post<ApiResponse<ProjectBusinessProfileFeishuBindingResponse>>(
    '/api/data-steward/projects/business-profiles/feishu-sync/bindings:bind',
    { ...payload, confirmed: true }
  );
  return data.data;
}

export async function unbindProjectBusinessProfileFeishuRecord(feishuRecordId: string) {
  const { data } = await http.post<ApiResponse<ProjectBusinessProfileFeishuBindingResponse>>(
    '/api/data-steward/projects/business-profiles/feishu-sync/bindings:unbind',
    { feishuRecordId, confirmed: true }
  );
  return data.data;
}

export async function fetchProjectMembersSummary(projectId: number) {
  const { data } = await http.get<ApiResponse<ProjectMembersSummary>>(
    `/api/data-steward/projects/${projectId}/members-summary`
  );
  return data.data;
}

export async function fetchAssetStatistics(projectId?: number, assetSource?: string) {
  const { data } = await http.get<ApiResponse<AssetStatistics>>('/api/data-steward/assets/statistics', {
    params: {
      ...(projectId ? { projectId } : {}),
      ...(assetSource ? { assetSource } : {})
    }
  });
  return data.data;
}

export async function fetchAssetQualityOverview(projectId?: number, assetSource?: string) {
  const { data } = await http.get<ApiResponse<AssetQualityOverview>>(
    '/api/data-steward/assets/quality/overview',
    {
      params: {
        ...(projectId ? { projectId } : {}),
        ...(assetSource ? { assetSource } : {})
      }
    }
  );
  return data.data;
}

export async function fetchStorageReconciliationOverview() {
  const { data } = await http.get<ApiResponse<StorageReconciliationOverview>>(
    '/api/data-steward/storage-reconciliation/overview',
    reconciliationRequest
  );
  return data.data;
}

export async function previewReconciliationGovernance(projectId: number) {
  const { data } = await http.post<ApiResponse<ReconciliationGovernancePreview>>(
    `/api/data-steward/projects/${projectId}/storage-reconciliation-batches:preview`,
    {},
    reconciliationRequest
  );
  return data.data;
}

export async function createReconciliationGovernanceBatch(projectId: number) {
  const { data } = await http.post<ApiResponse<ReconciliationGovernanceBatch>>(
    `/api/data-steward/projects/${projectId}/storage-reconciliation-batches`,
    { confirmed: true },
    reconciliationRequest
  );
  return data.data;
}

export async function fetchReconciliationGovernanceBatches(projectId: number) {
  const { data } = await http.get<ApiResponse<ReconciliationGovernanceBatch[]>>(
    `/api/data-steward/projects/${projectId}/storage-reconciliation-batches`,
    reconciliationRequest
  );
  return data.data;
}

export async function fetchReconciliationGovernanceBatch(batchId: number) {
  const { data } = await http.get<ApiResponse<ReconciliationGovernanceBatch>>(
    `/api/data-steward/storage-reconciliation-batches/${batchId}`,
    reconciliationRequest
  );
  return data.data;
}

export async function fetchReconciliationGovernanceItems(
  batchId: number,
  params: {
    matchStatus?: string;
    reviewStatus?: string;
    blockedOnly?: boolean;
    pageNo?: number;
    pageSize?: number;
  } = {}
) {
  const normalized = Object.fromEntries(
    Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')
  );
  const { data } = await http.get<ApiResponse<ReconciliationGovernanceItemsPage>>(
    `/api/data-steward/storage-reconciliation-batches/${batchId}/items`,
    { ...reconciliationRequest, params: normalized }
  );
  return data.data;
}

export async function reviewReconciliationGovernanceItem(
  batchId: number,
  itemId: number,
  payload: { reviewStatus: 'PENDING' | 'REJECTED' | 'APPROVED'; rowVersion: number; note?: string }
) {
  const { data } = await http.put<ApiResponse<ReconciliationGovernanceItem>>(
    `/api/data-steward/storage-reconciliation-batches/${batchId}/items/${itemId}/review`,
    { ...payload, confirmed: true },
    reconciliationRequest
  );
  return data.data;
}

export async function cancelReconciliationGovernanceBatch(batchId: number) {
  const { data } = await http.post<ApiResponse<ReconciliationGovernanceBatch>>(
    `/api/data-steward/storage-reconciliation-batches/${batchId}:cancel`,
    { confirmed: true },
    reconciliationRequest
  );
  return data.data;
}

export async function fetchRelocationAmbiguities(
  projectId: number,
  params: { pageNo?: number; pageSize?: number } = {}
) {
  const { data } = await http.get<ApiResponse<RelocationAmbiguityItemsPage>>(
    `/api/data-steward/projects/${projectId}/storage-relocation-ambiguities`,
    { ...reconciliationRequest, params }
  );
  return data.data;
}

export async function resolveRelocationAmbiguity(
  projectId: number,
  batchId: number,
  itemId: number,
  payload: { candidateFileId: number; rowVersion: number; note?: string }
) {
  const { data } = await http.put<ApiResponse<RelocationAmbiguityItem>>(
    `/api/data-steward/projects/${projectId}/storage-relocation-ambiguities/${batchId}/items/${itemId}:resolve`,
    { ...payload, confirmed: true },
    reconciliationRequest
  );
  return data.data;
}

export async function fetchFileSourceGovernanceGroups(
  params: FileSourceGovernanceGroupsQuery = {}
) {
  const normalized = Object.fromEntries(
    Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')
  );
  const { data } = await http.get<ApiResponse<FileSourceGovernanceGroupsPage>>(
    '/api/data-steward/file-source-governance/groups',
    { ...reconciliationRequest, params: normalized }
  );
  return data.data;
}

export async function fetchFileSourceGovernanceGroup(groupId: string) {
  const { data } = await http.get<ApiResponse<FileSourceGovernanceGroupDetail>>(
    `/api/data-steward/file-source-governance/groups/${encodeURIComponent(groupId)}`,
    reconciliationRequest
  );
  return data.data;
}

export async function resolveFileSourceGovernanceGroup(
  groupId: string,
  payload: FileSourceGovernanceResolvePayload
) {
  const { data } = await http.post<ApiResponse<FileSourceGovernanceGroupDetail>>(
    `/api/data-steward/file-source-governance/groups/${encodeURIComponent(groupId)}:resolve`,
    { ...payload, confirmed: true },
    reconciliationRequest
  );
  return data.data;
}

export async function previewReconciliationSoftRetirement(
  batchId: number,
  payload: ReconciliationSoftRetirementRequest
) {
  const { data } = await http.post<ApiResponse<ReconciliationSoftRetirementPreview>>(
    `/api/data-steward/storage-reconciliation-batches/${batchId}/soft-retirement:preview`,
    payload,
    reconciliationRequest
  );
  return data.data;
}

export async function executeReconciliationSoftRetirement(
  batchId: number,
  payload: ReconciliationSoftRetirementRequest
) {
  const { data } = await http.post<ApiResponse<ReconciliationSoftRetirementExecution>>(
    `/api/data-steward/storage-reconciliation-batches/${batchId}/soft-retirement:execute`,
    { ...payload, confirmed: true },
    reconciliationRequest
  );
  return data.data;
}

export async function fetchReconciliationSoftRetirementExecutions(batchId: number) {
  const { data } = await http.get<ApiResponse<ReconciliationSoftRetirementExecution[]>>(
    '/api/data-steward/storage-reconciliation-executions',
    { ...reconciliationRequest, params: { batchId } }
  );
  return data.data;
}

export async function rollbackReconciliationSoftRetirement(
  executionId: number,
  payload: { executionVersion: number; requestId: string; note?: string }
) {
  const { data } = await http.post<ApiResponse<ReconciliationSoftRetirementExecution>>(
    `/api/data-steward/storage-reconciliation-executions/${executionId}:rollback`,
    { ...payload, confirmed: true },
    reconciliationRequest
  );
  return data.data;
}

export async function fetchAssetDisciplines(projectId?: number) {
  const { data } = await http.get<ApiResponse<AssetDiscipline[]>>('/api/data-steward/assets/disciplines', {
    params: projectId ? { projectId } : undefined
  });
  return data.data;
}

export async function fetchFileAssets(params: FileAssetQuery = {}) {
  const normalized = Object.fromEntries(
    Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')
  );
  const { data } = await http.get<ApiResponse<FileAsset[]>>('/api/data-steward/assets/files', {
    params: normalized
  });
  return data.data;
}

export async function fetchFileAssetsPage(params: FileAssetQuery = {}): Promise<FileAssetPageResult> {
  const normalized = Object.fromEntries(
    Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')
  );
  const { data } = await http.get<ApiResponse<{ pageNo: number; pageSize: number; total: number; items: FileAsset[] }>>(
    '/api/data-steward/assets/files:page',
    { params: normalized }
  );
  return {
    page: data.data?.pageNo ?? params.pageNo ?? 1,
    pageSize: data.data?.pageSize ?? params.pageSize ?? 50,
    total: data.data?.total ?? 0,
    rows: data.data?.items ?? []
  };
}

export async function fetchFileAsset(fileId: number) {
  const { data } = await http.get<ApiResponse<FileAsset>>(`/api/data-steward/assets/files/${fileId}`);
  return data.data;
}

export async function fetchFilePreview(fileId: number) {
  const { data } = await http.get<ApiResponse<FilePreview>>(`/api/data-steward/assets/files/${fileId}/preview`);
  return data.data;
}

export async function fetchPreviewArtifacts(fileId: number) {
  const { data } = await http.get<ApiResponse<PreviewArtifact[]>>(
    `/api/data-steward/assets/files/${fileId}/preview-artifacts`
  );
  return data.data ?? [];
}

export async function preparePreviewArtifact(fileId: number) {
  const { data } = await http.post<ApiResponse<PreviewArtifact>>(
    `/api/data-steward/assets/files/${fileId}/preview-artifacts:prepare`
  );
  return data.data;
}

export async function createFileAccessTicket(fileId: number, action: 'PREVIEW' | 'DOWNLOAD') {
  const { data } = await http.post<ApiResponse<FileAccessTicket>>(
    `/api/data-steward/assets/files/${fileId}/access-tickets`,
    { action }
  );
  return data.data;
}

export async function fetchFileDownloadStrategy(fileId: number) {
  const { data } = await http.get<ApiResponse<FileDownloadStrategy>>(
    `/api/data-steward/assets/files/${fileId}/download-strategy`
  );
  return data.data;
}

export async function createAcceleratedDownloadTicket(fileId: number) {
  const { data } = await http.post<ApiResponse<FileAccessTicket>>(
    `/api/data-steward/assets/files/${fileId}/accelerated-download-tickets`
  );
  return data.data;
}

export async function createFileDeliveryDownloadSession(
  projectId: number,
  fileId: number,
  idempotencyKey: string
) {
  const { data } = await http.post<ApiResponse<FileDeliveryAuthenticatedDownloadSession>>(
    `/api/data-steward/file-delivery/projects/${projectId}/files/${fileId}/download-sessions`,
    undefined,
    { headers: { 'Idempotency-Key': idempotencyKey } }
  );
  return data.data;
}

export async function decideCurrentFileDownload(
  projectId: number,
  fileId: number,
  idempotencyKey: string
): Promise<FileDeliveryUnifiedDownloadDecision> {
  const { data } = await http.post<ApiResponse<FileDeliveryUnifiedDownloadDecision>>(
    `/api/data-steward/file-delivery/projects/${projectId}/files/${fileId}/download-decisions`,
    undefined,
    { headers: { 'Idempotency-Key': idempotencyKey } }
  );
  return data.data;
}

export async function prepareFileDeliveryShare(projectId: number, fileId: number) {
  const { data } = await http.post<ApiResponse<FileDeliveryPreparation>>(
    `/api/data-steward/file-delivery/projects/${projectId}/files/${fileId}/preparations`
  );
  return data.data;
}

export async function readFileDeliveryPreparation(projectId: number, preparationId: string) {
  const { data } = await http.get<ApiResponse<FileDeliveryPreparation>>(
    `/api/data-steward/file-delivery/projects/${projectId}/preparations/${encodeURIComponent(preparationId)}`
  );
  return data.data;
}

export async function createFileDeliveryShare(
  projectId: number,
  fileId: number,
  payload: { revisionId: string; checksum: string; expiresInDays: number; maxDownloads: number }
) {
  const { data } = await http.post<ApiResponse<FileDeliveryShareCreateResult>>(
    `/api/data-steward/file-delivery/projects/${projectId}/files/${fileId}/shares`,
    payload
  );
  return data.data;
}

export async function listFileDeliveryShares(projectId: number, fileId: number) {
  const { data } = await http.get<ApiResponse<FileDeliveryShareGrant[]>>(
    `/api/data-steward/file-delivery/projects/${projectId}/files/${fileId}/shares`
  );
  return data.data ?? [];
}

export async function revokeFileDeliveryShare(projectId: number, shareId: string) {
  const { data } = await http.post<ApiResponse<FileDeliveryShareGrant>>(
    `/api/data-steward/file-delivery/projects/${projectId}/shares/${encodeURIComponent(shareId)}:revoke`
  );
  return data.data;
}

export async function fetchStorageMigrationSummary(projectId: number) {
  const { data } = await http.get<ApiResponse<StorageMigrationSummary>>(
    `/api/data-steward/projects/${projectId}/storage-migration-summary`
  );
  return data.data;
}

export async function fetchStorageProviderReadiness() {
  const { data } = await http.get<ApiResponse<StorageProviderReadiness>>(
    '/api/data-steward/storage-provider-readiness',
    objectificationReadRequest
  );
  return data.data;
}

export async function fetchStorageReadPolicy() {
  const { data } = await http.get<ApiResponse<StorageReadPolicy>>('/api/data-steward/storage-read-policy');
  return data.data;
}

export async function fetchStorageObjectificationInventory(projectId?: number) {
  const url = projectId
    ? `/api/data-steward/projects/${projectId}/storage-objectification-inventory`
    : '/api/data-steward/storage-objectification-inventory';
  const { data } = await http.get<ApiResponse<StorageObjectificationInventory>>(url, objectificationReadRequest);
  return data.data;
}

export async function fetchStorageObjectificationCoverage() {
  const { data } = await http.get<ApiResponse<StorageObjectificationCoverageReport>>(
    '/api/data-steward/storage-objectification-coverage',
    objectificationReadRequest
  );
  return data.data;
}

export async function dryRunStorageObjectificationPlan(
  projectId: number,
  payload: StorageObjectificationDryRunPayload
) {
  const { data } = await http.post<ApiResponse<StorageObjectificationDryRun>>(
    `/api/data-steward/projects/${projectId}/storage-objectification-plans:dry-run`,
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function fetchStorageObjectificationFullPlan(
  projectId: number,
  payload: StorageObjectificationFullPlanPayload
) {
  const { data } = await http.post<ApiResponse<StorageObjectificationFullPlan>>(
    `/api/data-steward/projects/${projectId}/storage-objectification-full-plan`,
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function fetchStorageObjectificationLongRun(projectId: number) {
  const { data } = await http.get<ApiResponse<StorageObjectificationLongRun>>(
    `/api/data-steward/projects/${projectId}/storage-objectification-long-run`,
    objectificationReadRequest
  );
  return data.data;
}

export async function startStorageObjectificationLongRun(
  projectId: number,
  payload: StorageObjectificationLongRunPayload
) {
  const { data } = await http.post<ApiResponse<StorageObjectificationLongRun>>(
    `/api/data-steward/projects/${projectId}/storage-objectification-long-run:start`,
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function pauseStorageObjectificationLongRun(projectId: number) {
  const { data } = await http.post<ApiResponse<StorageObjectificationLongRun>>(
    `/api/data-steward/projects/${projectId}/storage-objectification-long-run:pause`,
    {},
    objectificationWriteRequest
  );
  return data.data;
}

export async function resumeStorageObjectificationLongRun(
  projectId: number,
  payload: StorageObjectificationLongRunPayload
) {
  const { data } = await http.post<ApiResponse<StorageObjectificationLongRun>>(
    `/api/data-steward/projects/${projectId}/storage-objectification-long-run:resume`,
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function retryStorageObjectificationLongRunFailures(
  projectId: number,
  payload: StorageObjectificationLongRunPayload
) {
  const { data } = await http.post<ApiResponse<StorageObjectificationLongRun>>(
    `/api/data-steward/projects/${projectId}/storage-objectification-long-run:retry-failures`,
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function dryRunMultiProjectStorageObjectificationPlan(
  payload: MultiProjectStorageObjectificationDryRunPayload
) {
  const { data } = await http.post<ApiResponse<MultiProjectStorageObjectificationDryRun>>(
    '/api/data-steward/storage-objectification-plans:dry-run',
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function executeMultiProjectStorageObjectificationPlan(
  payload: MultiProjectStorageObjectificationExecutePayload
) {
  const { data } = await http.post<ApiResponse<MultiProjectStorageObjectificationExecuteResult>>(
    '/api/data-steward/storage-objectification-plans:execute',
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function fetchStorageObjectificationWaveCandidates() {
  const { data } = await http.get<ApiResponse<StorageObjectificationWaveCandidates>>(
    '/api/data-steward/storage-objectification-wave/candidates',
    objectificationReadRequest
  );
  return data.data;
}

export async function dryRunStorageObjectificationWave(
  payload: StorageObjectificationWaveDryRunPayload
) {
  const { data } = await http.post<ApiResponse<MultiProjectStorageObjectificationDryRun>>(
    '/api/data-steward/storage-objectification-wave:dry-run',
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function executeStorageObjectificationWave(
  payload: StorageObjectificationWaveExecutePayload
) {
  const { data } = await http.post<ApiResponse<MultiProjectStorageObjectificationExecuteResult>>(
    '/api/data-steward/storage-objectification-wave:execute',
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function fetchStorageObjectificationWaveReports() {
  const { data } = await http.get<ApiResponse<StorageObjectificationWaveReports>>(
    '/api/data-steward/storage-objectification-wave/reports',
    objectificationReadRequest
  );
  return data.data;
}

export async function fetchStorageObjectificationRunOverview() {
  const { data } = await http.get<ApiResponse<StorageObjectificationRunOverview>>(
    '/api/data-steward/storage-objectification-run/overview',
    objectificationReadRequest
  );
  return data.data;
}

export async function fetchStorageObjectificationRunProjects() {
  const { data } = await http.get<ApiResponse<StorageObjectificationRunProjects>>(
    '/api/data-steward/storage-objectification-run/projects',
    objectificationReadRequest
  );
  return data.data;
}

export async function dryRunStorageObjectificationRun(payload: StorageObjectificationRunPayload) {
  const { data } = await http.post<ApiResponse<MultiProjectStorageObjectificationDryRun>>(
    '/api/data-steward/storage-objectification-run:dry-run',
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function startStorageObjectificationRun(payload: StorageObjectificationRunPayload) {
  const { data } = await http.post<ApiResponse<MultiProjectStorageObjectificationExecuteResult>>(
    '/api/data-steward/storage-objectification-run:start',
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function continueStorageObjectificationRun(payload: StorageObjectificationRunPayload) {
  const { data } = await http.post<ApiResponse<MultiProjectStorageObjectificationExecuteResult>>(
    '/api/data-steward/storage-objectification-run:continue',
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function pauseStorageObjectificationRun() {
  const { data } = await http.post<ApiResponse<StorageObjectificationRunOverview>>(
    '/api/data-steward/storage-objectification-run:pause',
    {},
    objectificationWriteRequest
  );
  return data.data;
}

export async function retryFailedStorageObjectificationRun(payload: StorageObjectificationRunPayload) {
  const { data } = await http.post<ApiResponse<MultiProjectStorageObjectificationExecuteResult>>(
    '/api/data-steward/storage-objectification-run/retry-failed',
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function fetchStorageObjectificationQueueOverview() {
  const { data } = await http.get<ApiResponse<StorageObjectificationQueueOverview>>(
    '/api/data-steward/storage-objectification-queue/overview',
    objectificationReadRequest
  );
  return data.data;
}

export async function fetchStorageObjectificationAutopilotStatus() {
  const { data } = await http.get<ApiResponse<StorageObjectificationAutopilotStatus>>(
    '/api/data-steward/storage-objectification-autopilot/status',
    objectificationReadRequest
  );
  return data.data;
}

async function updateStorageObjectificationAutopilot(action: 'start' | 'pause' | 'resume' | 'tick') {
  const { data } = await http.post<ApiResponse<StorageObjectificationAutopilotStatus>>(
    `/api/data-steward/storage-objectification-autopilot:${action}`,
    { confirmed: true },
    objectificationWriteRequest
  );
  return data.data;
}

export function startStorageObjectificationAutopilot() {
  return updateStorageObjectificationAutopilot('start');
}

export function pauseStorageObjectificationAutopilot() {
  return updateStorageObjectificationAutopilot('pause');
}

export function resumeStorageObjectificationAutopilot() {
  return updateStorageObjectificationAutopilot('resume');
}

export function tickStorageObjectificationAutopilot() {
  return updateStorageObjectificationAutopilot('tick');
}

export async function fetchNasLedgerHealth() {
  const { data } = await http.get<ApiResponse<NasLedgerHealth>>(
    '/api/data-steward/nas-ledger/health',
    objectificationReadRequest
  );
  return data.data;
}

export async function dryRunStorageObjectificationQueueJob(payload: StorageObjectificationQueueJobPayload) {
  const { data } = await http.post<ApiResponse<StorageObjectificationQueueDryRun>>(
    '/api/data-steward/storage-objectification-queue/jobs:dry-run',
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function createStorageObjectificationQueueJob(payload: StorageObjectificationQueueJobPayload) {
  const { data } = await http.post<ApiResponse<StorageObjectificationQueueJobDetail>>(
    '/api/data-steward/storage-objectification-queue/jobs',
    payload,
    objectificationWriteRequest
  );
  return data.data;
}

export async function pauseStorageObjectificationQueueJob(jobId: number) {
  const { data } = await http.post<ApiResponse<StorageObjectificationQueueJobDetail>>(
    `/api/data-steward/storage-objectification-queue/jobs/${jobId}:pause`,
    {},
    objectificationWriteRequest
  );
  return data.data;
}

export async function resumeStorageObjectificationQueueJob(jobId: number) {
  const { data } = await http.post<ApiResponse<StorageObjectificationQueueJobDetail>>(
    `/api/data-steward/storage-objectification-queue/jobs/${jobId}:resume`,
    {},
    objectificationWriteRequest
  );
  return data.data;
}

export async function retryFailedStorageObjectificationQueueJob(jobId: number) {
  const { data } = await http.post<ApiResponse<StorageObjectificationQueueJobDetail>>(
    `/api/data-steward/storage-objectification-queue/jobs/${jobId}:retry-failed`,
    {},
    objectificationWriteRequest
  );
  return data.data;
}

export async function fetchStorageObjectificationFailurePool(
  filters: StorageObjectificationFailurePoolFilters = {}
) {
  const { data } = await http.get<ApiResponse<StorageObjectificationFailurePool>>(
    '/api/data-steward/storage-objectification-queue/failures',
    { ...objectificationReadRequest, params: filters }
  );
  return data.data;
}

export async function retryStorageObjectificationFailureItems(itemIds: number[]) {
  const { data } = await http.post<ApiResponse<StorageObjectificationFailureRetryResult>>(
    '/api/data-steward/storage-objectification-queue/failures:retry',
    { itemIds, confirmed: true },
    objectificationWriteRequest
  );
  return data.data;
}

export async function resetStorageObjectificationQueueCircuit(jobId: number) {
  const { data } = await http.post<ApiResponse<StorageObjectificationQueueJobDetail>>(
    `/api/data-steward/storage-objectification-queue/jobs/${jobId}:reset-circuit`,
    { confirmed: true },
    objectificationWriteRequest
  );
  return data.data;
}

export async function cancelStorageObjectificationQueueJob(jobId: number) {
  const { data } = await http.post<ApiResponse<StorageObjectificationQueueJobDetail>>(
    `/api/data-steward/storage-objectification-queue/jobs/${jobId}:cancel`,
    {},
    objectificationWriteRequest
  );
  return data.data;
}

export async function fetchStorageMigrationTasks(projectId: number) {
  const { data } = await http.get<ApiResponse<StorageMigrationTaskListItem[]>>(
    `/api/data-steward/projects/${projectId}/storage-migration-tasks`
  );
  return data.data ?? [];
}

export async function fetchStorageMigrationTask(taskId: number) {
  const { data } = await http.get<ApiResponse<StorageMigrationTaskDetail>>(
    `/api/data-steward/storage-migration-tasks/${taskId}`
  );
  return data.data;
}

export async function createStorageMigrationTask(projectId: number, payload: StorageMigrationTaskPayload) {
  const { data } = await http.post<ApiResponse<StorageMigrationTaskDetail>>(
    `/api/data-steward/projects/${projectId}/storage-migration-tasks`,
    payload
  );
  return data.data;
}

export async function retryStorageMigrationTask(taskId: number) {
  const { data } = await http.post<ApiResponse<StorageMigrationTaskDetail>>(
    `/api/data-steward/storage-migration-tasks/${taskId}:retry`
  );
  return data.data;
}

export async function updateFileAssetMetadata(fileId: number, payload: FileAssetMetadataPayload) {
  const { data } = await http.patch<ApiResponse<FileAsset>>(
    `/api/data-steward/assets/files/${fileId}/metadata`,
    payload
  );
  return data.data;
}

export async function createChecksumJob(fileId: number) {
  const { data } = await http.post<ApiResponse<AssetJob>>('/api/data-steward/assets/checksum-jobs', { fileId });
  return data.data;
}

export async function createBatchChecksumJobs(projectId: number) {
  const { data } = await http.post<ApiResponse<number>>('/api/data-steward/assets/checksum-jobs/batch', { projectId });
  return data.data ?? 0;
}

export async function fetchAssetJobs(params: AssetJobQuery = {}) {
  const normalized = Object.fromEntries(
    Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')
  );
  const { data } = await http.get<ApiResponse<AssetJob[]>>('/api/data-steward/assets/jobs', {
    params: normalized
  });
  return data.data;
}

export async function fetchAssetJob(jobId: number) {
  const { data } = await http.get<ApiResponse<AssetJob>>(`/api/data-steward/assets/jobs/${jobId}`);
  return data.data;
}

export async function retryAssetJob(jobId: number) {
  await http.post<ApiResponse<null>>(`/api/data-steward/assets/jobs/${jobId}:retry`);
}

export async function fetchAssetScanTasks() {
  const { data } = await http.get<ApiResponse<AssetScanTask[]>>('/api/data-steward/assets/nas-scans');
  return data.data;
}

export async function createAssetScan(payload: AssetScanPayload) {
  const { data } = await http.post<ApiResponse<AssetScanTask>>('/api/data-steward/assets/nas-scans', payload);
  return data.data;
}

export async function runAssetScan(scanTaskId: number) {
  const { data } = await http.post<ApiResponse<AssetScanTask>>(
    `/api/data-steward/assets/nas-scans/${scanTaskId}:run`
  );
  return data.data;
}

export async function cancelAssetScan(scanTaskId: number) {
  const { data } = await http.post<ApiResponse<AssetScanTask>>(
    `/api/data-steward/assets/nas-scans/${scanTaskId}:cancel`
  );
  return data.data;
}

export async function resumeAssetScan(scanTaskId: number) {
  const { data } = await http.post<ApiResponse<AssetScanTask>>(
    `/api/data-steward/assets/nas-scans/${scanTaskId}:resume`
  );
  return data.data;
}

export async function fetchAssetScanReport(scanTaskId: number) {
  const { data } = await http.get<ApiResponse<AssetScanReport>>(
    `/api/data-steward/assets/nas-scans/${scanTaskId}/report`
  );
  return data.data;
}

export async function fetchAssetPathMappings(projectId?: number) {
  const { data } = await http.get<ApiResponse<AssetPathMapping[]>>('/api/data-steward/assets/path-mappings', {
    params: projectId ? { projectId, enabled: true } : { enabled: true }
  });
  return data.data;
}

export async function fetchNonstandardDirectories(params: NonstandardDirectoryQuery = {}) {
  const normalized = Object.fromEntries(
    Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')
  );
  const { data } = await http.get<ApiResponse<NonstandardDirectory[]>>(
    '/api/data-steward/assets/nonstandard-directories',
    { params: normalized }
  );
  return data.data;
}

export async function discoverNonstandardDirectories(payload: NonstandardDirectoryDiscoverPayload) {
  const { data } = await http.post<ApiResponse<NonstandardDirectoryDiscoverResult>>(
    '/api/data-steward/assets/nonstandard-directories:discover',
    payload
  );
  return data.data;
}

export async function updateNonstandardDirectory(directoryId: number, payload: NonstandardDirectoryUpdatePayload) {
  const { data } = await http.patch<ApiResponse<NonstandardDirectory>>(
    `/api/data-steward/assets/nonstandard-directories/${directoryId}`,
    payload
  );
  return data.data;
}

// ===== phase2 batch1: readonly catalog =====

export interface CatalogProject {
  projectId: number;
  projectCode: string;
  projectName: string;
  projectStage: string | null;
  assetSource: string | null;
  fileCount: number;
  totalSizeBytes: number;
  confidenceLevel: string | null;
}

export interface CatalogDirectory {
  directoryPath: string;
  projectId: number;
  projectCode: string;
  fileCount: number;
  totalSizeBytes: number;
  directoryName?: string | null;
  hasChildren?: boolean | null;
  physicalDirectory?: boolean | null;
}

export interface CatalogFile {
  fileId: number | null;
  assetUuid: string | null;
  projectId: number;
  projectCode: string;
  projectName: string;
  fileName: string;
  fileExt: string;
  fileKind: string;
  disciplineCode: string | null;
  disciplineName: string | null;
  version: string;
  sizeBytes: number;
  checksum: string | null;
  status: string;
  confidenceLevel: string | null;
  storageProvider: string;
  storageState?: string | null;
  accessSource?: string | null;
  logicalPath: string | null;
  storagePathVisible: boolean;
  storagePathVisibilityReason: string;
  qualityFlags: string[];
  lastVerifiedAt: string | null;
  updatedAt: string | null;
  agentReadable: boolean;
  agentReadReason: string;
  agentContractView: string[];
  ownershipStatus?: string;
  ownershipType?: string | null;
  ownershipNodeKey?: string | null;
  ownershipNodeLabel?: string | null;
  ownershipNodePath?: string | null;
  ownershipConfidence?: string | null;
  ownershipSource?: string | null;
  registered?: boolean;
  registrationStatus?: string | null;
  capabilities?: {
    allowedActions: CatalogFileAction[];
    disabledReason: string | null;
  } | null;
}

export type CatalogFileAction =
  | 'VIEW'
  | 'PREVIEW'
  | 'DOWNLOAD'
  | 'CREATE_DIR'
  | 'UPLOAD'
  | 'UPLOAD_VERSION'
  | 'COPY'
  | 'MOVE'
  | 'RENAME'
  | 'SWITCH_CURRENT'
  | 'TRASH'
  | 'RESTORE'
  | 'ZIP';

export interface CatalogFileDetail extends CatalogFile {
  storagePath: string | null;
}

export interface CatalogEventSummary {
  eventId: number;
  eventType: string;
  actionCode: string;
  summary: string | null;
  createdAt: string;
}

export interface AuditContext {
  fileId: number;
  totalEventCount: number;
  recentEvents: CatalogEventSummary[];
}

export interface PermissionEvidence {
  type: string;
  label: string;
  value: string;
  sensitive: boolean;
}

export interface PermissionProof {
  allowed: boolean;
  decision: string;
  actorType: string;
  projectScope: string | null;
  reasonCode: string;
  reasonText: string;
  evidence: PermissionEvidence[];
  traceId: string;
  checkedAt: string;
}

export interface HermesCapabilities {
  agentName: string;
  mode: string;
  contractVersion: string;
  supports: {
    catalogQuery: boolean;
    missingEvidence: boolean;
    operationPlanDraft: boolean;
    documentContentAnswer: boolean;
    dbCrud: boolean;
    nasCrud: boolean;
    fullBimParse: boolean;
    productionRollout: boolean;
  };
  safety: {
    failClosed: boolean;
    requiresProjectScope: boolean;
    requiresCitationForContentAnswer: boolean;
  };
  authorityHealth: HermesAuthorityHealth;
}

export interface HermesAuthorityHealth {
  safetyHealth: string;
  capabilityHealth: string;
  architectureAuthorityHealth: string;
  mode: string;
}

export interface HermesHealth {
  status: string;
  hermesAvailable: boolean;
  mode: string;
  contractVersion: string;
  gatewayEnabled: boolean;
  readonly: boolean;
  runtimeWriteEnabled: boolean;
  agentAnswerIntegrationEnabled: boolean;
  unavailableReason: string;
  checkedAt: string;
  authorityHealth: HermesAuthorityHealth;
}

export interface HermesChatRequest {
  pageType: string;
  projectId: number;
  assetId?: number;
  sourceView?: string;
  currentRoute?: string;
  projectCode?: string;
  projectName?: string;
  pageTitle?: string;
  sessionId?: string;
  threadId?: string;
  previousResponseId?: string;
  sanitizedContextRefs?: Record<string, unknown>[];
  question: string;
}

export interface HermesCitation {
  citationType: string;
  sourceView: string;
  assetRef: string;
  projectRef: string;
  displayLabel: string;
  safeToOpen: boolean;
}

export interface HermesPermissionResult {
  permissionStatus: string;
  projectScopeChecked: boolean;
  permissionTagsChecked: boolean;
  failClosedApplied: boolean;
  reasonCode: string | null;
}

export interface HermesMissingEvidence {
  reason: string;
  message: string;
}

export interface HermesPathHint {
  displayPath: string;
  pathHint: string;
  provider: string;
  matchStrategy: string;
}

export interface HermesOperationAction {
  actionType: string;
  status: string;
}

export interface HermesOperationPlan {
  available: boolean;
  requiresHumanApproval: boolean;
  actions: HermesOperationAction[];
}

export interface HermesTrace {
  requestId: string;
  agentMode: string;
  productionRollout: boolean;
}

export interface HermesChatResponse {
  responseId: string;
  status: 'ok' | 'denied' | 'missing_evidence' | 'catalog_only' | 'error' | string;
  evidenceMode: 'catalog_only' | 'missing_evidence' | string;
  assetCatalogOnly: boolean;
  queryId: string;
  traceId: string;
  sourceView: string;
  fileId: number | null;
  modelId: number | null;
  pathHints: HermesPathHint[];
  answer: string;
  citations: HermesCitation[];
  permission: HermesPermissionResult;
  missingEvidence: HermesMissingEvidence[];
  operationPlan: HermesOperationPlan;
  trace: HermesTrace;
  sessionRef: string;
  threadRef: string;
  previousResponseRef: string;
  authorityHealth: HermesAuthorityHealth;
  safeMemoryCandidates: Record<string, unknown>[];
  sanitizedContextRefs: Record<string, unknown>[];
}

const HERMES_CHAT_TIMEOUT_MS = 45_000;

export interface CatalogSearchRequest {
  query: string;
  projectFilters?: string[];
  filters?: {
    assetKind?: string[];
    fileExt?: string[];
    lifecycleStatus?: string[];
    indexEligibility?: string[];
  };
  page?: {
    limit?: number;
    cursor?: string | null;
  };
}

export interface CatalogSearchResult {
  assetRef: string;
  assetKind: string;
  sourceView: string;
  fileId: number;
  assetUuid: string;
  modelId: number | null;
  projectId: number;
  projectCode: string;
  projectName: string;
  fileName: string;
  displayPath: string;
  pathHint: string;
  fileExt: string;
  disciplineCode: string | null;
  version: string | null;
  sizeBucket: string;
  lifecycleStatus: string;
  indexEligibility: string;
  contentEvidenceAvailable: boolean;
  missingEvidence: string[];
  updatedAt: string | null;
}

export interface CatalogSearchResponse {
  queryId: string;
  traceId: string;
  assetCatalogOnly: boolean;
  permissionDecision: string;
  evidenceMode: string;
  results: CatalogSearchResult[];
  nextCursor: string | null;
  safety: {
    rawRowsOutput: boolean;
    trueNasPathOutput: boolean;
    secretPrinted: boolean;
  };
  authorityHealth: HermesAuthorityHealth;
}

export interface CatalogFilesQuery {
  projectId?: number;
  keyword?: string;
  directoryPath?: string;
  directOnly?: boolean;
  fileExt?: string;
  fileKind?: string;
  disciplineCode?: string;
  version?: string;
  qualityIssue?: string;
  ownershipStatus?: string;
  page?: number;
  pageSize?: number;
}

export interface CatalogDirectoryChildrenQuery extends CatalogFilesQuery {
  projectId: number;
}

export interface CatalogDirectoryChildrenResult {
  projectId: number;
  projectCode: string | null;
  directoryPath: string;
  directories: CatalogDirectory[];
  files: {
    page: number;
    pageSize: number;
    total: number;
    rows: CatalogFile[];
  };
}

export interface FileOwnershipTypeSummary {
  ownershipType: string;
  label: string;
  fileCount: number;
}

export interface FileOwnershipStatusSummary {
  status: string;
  label: string;
  fileCount: number;
}

export interface FileOwnershipCoverage {
  projectId: number;
  projectCode: string;
  projectName: string;
  totalFiles: number;
  assignedFiles: number;
  confirmedFiles: number;
  suggestedFiles: number;
  rejectedFiles: number;
  unassignedFiles: number;
  assignmentCoverageRate: number;
  byOwnershipType: FileOwnershipTypeSummary[];
  byStatus: FileOwnershipStatusSummary[];
}

export interface FileOwnershipTreeNode {
  nodeKey: string;
  nodeLabel: string;
  nodePath: string;
  ownershipType: string;
  status: string;
  source: string;
  sectionNodeId: number | null;
  fileCount: number;
  confirmedFileCount: number;
  suggestedFileCount: number;
  unassignedFileCount: number;
  deliveryRequiredCount: number;
  deliveryBoundCount: number;
  deliveryMissingCount: number;
  children: FileOwnershipTreeNode[];
}

export interface FileOwnershipTree {
  projectId: number;
  projectCode: string;
  projectName: string;
  totalFiles: number;
  assignedFiles: number;
  unassignedFiles: number;
  nodes: FileOwnershipTreeNode[];
}

export interface FileOwnershipFileRow {
  fileId: number;
  fileName: string;
  fileKind: string;
  fileExt: string;
  disciplineCode: string | null;
  version: string | null;
  displayPath: string;
  ownershipStatus: string;
  ownershipType: string;
  ownershipNodeKey: string;
  ownershipNodeLabel: string;
  ownershipNodePath: string;
  ownershipConfidence: string;
  ownershipSource: string;
  reason: string;
  evidenceSummary: string;
}

export interface FileOwnershipRecommendation {
  recommendationId: string;
  fileId: number;
  fileName: string;
  fileKind: string;
  fileExt: string;
  disciplineCode: string | null;
  version: string | null;
  displayPath: string;
  suggestedNodeKey: string;
  suggestedNodeLabel: string;
  suggestedNodePath: string;
  ownershipType: string;
  confidence: string;
  source: string;
  reason: string;
  evidenceSummary: string;
  metadataGovernanceRequired: boolean;
  risks: string[];
}

export interface FileOwnershipRecommendationResponse {
  projectId: number;
  totalCount: number;
  rows: FileOwnershipRecommendation[];
}

export interface FileOwnershipApplyResult {
  projectId: number;
  requestedCount: number;
  createdCount: number;
  updatedCount: number;
  skippedCount: number;
  failedCount: number;
  rows: Array<{
    fileId: number;
    fileName: string;
    status: string;
    message: string;
    nodeKey: string;
    nodeLabel: string;
  }>;
}

export type FileOwnershipReviewAction = 'CONFIRM' | 'REJECT' | 'UPDATE_TYPE' | 'MOVE_NODE' | 'UPDATE_NODE_AND_TYPE';

export interface FileOwnershipBatchReviewPayload {
  confirmed: boolean;
  fileIds: number[];
  action: FileOwnershipReviewAction;
  ownershipType?: string;
  nodeKey?: string;
  nodeLabel?: string;
  nodePath?: string;
  reason?: string;
}

export interface FileOwnershipTreeDraftNode {
  nodeKey: string;
  nodeLabel: string;
  suggestedNodePath: string;
  fileCount: number;
  drawingCount: number;
  modelCount: number;
  confirmedOwnershipCount: number;
  pendingReviewCount: number;
  formalDeliveryCandidateCount: number;
  currentMissingDeliverableCount: number;
  recommendationReason: string;
  riskHints: string[];
}

export interface FileOwnershipTreeDraft {
  projectId: number;
  projectCode: string;
  projectName: string;
  draftOnly: boolean;
  formalTreeOverwritten: boolean;
  evidenceMode: string;
  analysisBoundary: string;
  totalFiles: number;
  nodeCount: number;
  nodes: FileOwnershipTreeDraftNode[];
}

export interface FileOwnershipTreeDraftApplyPayload {
  confirmed: boolean;
  nodeKeys?: string[];
}

export interface FileOwnershipTreeDraftApplyResult {
  projectId: number;
  confirmed: boolean;
  formalTreeOverwritten: boolean;
  requestedNodeCount: number;
  appliedNodeCount: number;
  assignmentUpdatedCount: number;
  message: string;
}

export interface ModelDrawingGapRow {
  nodeKey: string;
  nodeLabel: string;
  nodePath: string;
  gapStatus: string;
  fileCount: number;
  modelCount: number;
  drawingCount: number;
  processCount: number;
  pendingReviewCount: number;
  sampleFileIds: number[];
  sampleFileNames: string[];
  recommendation: string;
  evidenceMode: string;
  missingEvidenceReason: string;
}

export interface ModelDrawingGap {
  projectId: number;
  projectCode: string;
  projectName: string;
  evidenceMode: string;
  analysisBoundary: string;
  totalNodeCount: number;
  hasModelAndDrawingCount: number;
  drawingMissingModelCount: number;
  modelMissingDrawingCount: number;
  processOnlyCount: number;
  needsReviewCount: number;
  rows: ModelDrawingGapRow[];
}

export interface NasOperationResponse {
  operationId: number;
  projectId: number;
  operationType: string;
  targetType: string;
  targetId: number | null;
  fileId: number | null;
  directoryId: number | null;
  quarantineRecordId: number | null;
  status: string;
  displayName: string;
  displayPath: string;
  pathHint: string;
  message: string;
  traceId: string;
  createdAt: string;
  assetUuid?: string | null;
  checksum?: string | null;
  storageStatus?: string | null;
  storageProvider?: string | null;
  sizeBytes?: number | null;
}

export interface NasOperationRecord {
  operationId: number;
  projectId: number;
  operationType: string;
  targetType: string;
  targetId: number | null;
  fileId: number | null;
  directoryId: number | null;
  quarantineRecordId: number | null;
  sourceDisplayPath: string | null;
  targetDisplayPath: string | null;
  status: string;
  message: string | null;
  failureReason: string | null;
  traceId: string | null;
  createdAt: string;
  createdBy: number | null;
}

export interface NasQuarantineRecord {
  quarantineRecordId: number;
  projectId: number;
  targetType: string;
  fileId: number | null;
  directoryId: number | null;
  originalDisplayPath: string;
  displayName: string;
  status: string;
  reason: string | null;
  quarantineUntil: string;
  createdAt: string;
  createdBy: number | null;
  restoredBy: number | null;
  restoredAt: string | null;
  failureReason: string | null;
}

export interface NasWriteTrialStatus {
  projectId: number;
  enabled: boolean;
  allowedRelativeRoots: string[];
  allowedRoleCodes: string[];
  allowedUserIds: number[];
  trialModeNotice: string | null;
  currentUserRoleCode: string;
  roleAllowed: boolean;
  accountAllowed: boolean;
  directoryAllowed: boolean;
  canWrite: boolean;
  checkedDirectory: string;
  disabledReason: string;
  traceId: string;
  updatedAt: string | null;
  writeMode: 'OBJECT_PRIMARY_LOGICAL' | 'LEGACY_NAS';
  logicalDirectoryId: number | null;
  objectPrimaryReady: boolean;
  canUploadObject: boolean;
  canManageObjectFiles: boolean;
  canCreateDirectory: boolean;
  canRenameDirectory: boolean;
  canMoveDirectory: boolean;
  canTrashDirectory: boolean;
  canRestore: boolean;
}

export interface NasWriteTrialConfigPayload {
  enabled: boolean;
  allowedRelativeRoots: string[];
  allowedRoleCodes?: string[];
  allowedUserIds?: number[];
  trialModeNotice?: string;
}

export async function fetchCatalogProjects(assetSource?: string) {
  const { data } = await http.get<ApiResponse<CatalogProject[]>>('/api/data-steward/catalog/projects', {
    params: assetSource ? { assetSource } : undefined
  });
  return data.data;
}

export async function fetchCatalogDirectories(projectId: number) {
  const { data } = await http.get<ApiResponse<CatalogDirectory[]>>(
    '/api/data-steward/catalog/directories',
    { params: { projectId } }
  );
  return data.data;
}

export async function fetchCatalogFiles(params: CatalogFilesQuery = {}) {
  const normalized = Object.fromEntries(
    Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')
  );
  const resp = await http.get<ApiResponse<{ pageNo: number; pageSize: number; total: number; items: CatalogFile[] }>>(
    '/api/data-steward/catalog/files',
    { params: normalized }
  );
  return {
    page: resp.data.data?.pageNo ?? 1,
    pageSize: resp.data.data?.pageSize ?? 20,
    total: resp.data.data?.total ?? 0,
    rows: resp.data.data?.items ?? []
  };
}

export async function fetchCatalogDirectoryChildren(params: CatalogDirectoryChildrenQuery) {
  const normalized = Object.fromEntries(
    Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')
  );
  const resp = await http.get<ApiResponse<{
    projectId: number;
    projectCode: string | null;
    directoryPath: string;
    directories: CatalogDirectory[];
    files: { pageNo: number; pageSize: number; total: number; items: CatalogFile[] };
  }>>('/api/data-steward/catalog/directory-children', { params: normalized });
  const payload = resp.data.data;
  return {
    projectId: payload.projectId,
    projectCode: payload.projectCode,
    directoryPath: payload.directoryPath,
    directories: payload.directories ?? [],
    files: {
      page: payload.files?.pageNo ?? 1,
      pageSize: payload.files?.pageSize ?? 20,
      total: payload.files?.total ?? 0,
      rows: payload.files?.items ?? []
    }
  };
}

export async function fetchFileOwnershipCoverage(projectId: number) {
  const { data } = await http.get<ApiResponse<FileOwnershipCoverage>>(
    `/api/data-steward/projects/${projectId}/file-ownership/coverage`
  );
  return data.data;
}

export async function fetchFileOwnershipTree(projectId: number) {
  const { data } = await http.get<ApiResponse<FileOwnershipTree>>(
    `/api/data-steward/projects/${projectId}/file-ownership/tree`
  );
  return data.data;
}

export async function fetchFileOwnershipTreeDraft(projectId: number) {
  const { data } = await http.get<ApiResponse<FileOwnershipTreeDraft>>(
    `/api/data-steward/projects/${projectId}/file-ownership/tree-draft`
  );
  return data.data;
}

export async function applyFileOwnershipTreeDraft(projectId: number, payload: FileOwnershipTreeDraftApplyPayload) {
  const { data } = await http.post<ApiResponse<FileOwnershipTreeDraftApplyResult>>(
    `/api/data-steward/projects/${projectId}/file-ownership/tree-draft:apply`,
    payload
  );
  return data.data;
}

export async function fetchModelDrawingGap(projectId: number) {
  const { data } = await http.get<ApiResponse<ModelDrawingGap>>(
    `/api/data-steward/projects/${projectId}/file-ownership/model-drawing-gap`
  );
  return data.data;
}

export async function fetchFileOwnershipNodeFiles(
  projectId: number,
  params: { nodePath?: string; status?: string; ownershipType?: string; reviewOnly?: boolean; page?: number; pageSize?: number } = {}
) {
  const { data } = await http.get<ApiResponse<{ pageNo: number; pageSize: number; total: number; items: FileOwnershipFileRow[] }>>(
    `/api/data-steward/projects/${projectId}/file-ownership/files`,
    { params }
  );
  return {
    page: data.data?.pageNo ?? params.page ?? 1,
    pageSize: data.data?.pageSize ?? params.pageSize ?? 20,
    total: data.data?.total ?? 0,
    rows: data.data?.items ?? []
  };
}

export async function reviewFileOwnershipAssignments(projectId: number, payload: FileOwnershipBatchReviewPayload) {
  const { data } = await http.put<ApiResponse<FileOwnershipApplyResult>>(
    `/api/data-steward/projects/${projectId}/file-ownership/assignments:review`,
    payload
  );
  return data.data;
}

export async function fetchUnassignedFileOwnership(projectId: number, page = 1, pageSize = 20) {
  const { data } = await http.get<ApiResponse<{ pageNo: number; pageSize: number; total: number; items: FileOwnershipRecommendation[] }>>(
    `/api/data-steward/projects/${projectId}/file-ownership/unassigned`,
    { params: { page, pageSize } }
  );
  return {
    page: data.data?.pageNo ?? page,
    pageSize: data.data?.pageSize ?? pageSize,
    total: data.data?.total ?? 0,
    rows: data.data?.items ?? []
  };
}

export async function recommendFileOwnership(
  projectId: number,
  payload: { limit?: number; includeAssigned?: boolean; fileIds?: number[]; source?: string } = {}
) {
  const { data } = await http.post<ApiResponse<FileOwnershipRecommendationResponse>>(
    `/api/data-steward/projects/${projectId}/file-ownership/recommendations`,
    payload
  );
  return data.data;
}

export async function applyFileOwnershipRecommendations(
  projectId: number,
  payload: {
    confirmed: boolean;
    applyAllUnassigned?: boolean;
    recommendations?: FileOwnershipRecommendation[];
    source?: string;
  }
) {
  const { data } = await http.post<ApiResponse<FileOwnershipApplyResult>>(
    `/api/data-steward/projects/${projectId}/file-ownership/recommendations:apply`,
    payload
  );
  return data.data;
}

export async function fetchNasWriteTrialStatus(projectId: number, directoryPath?: string) {
  const { data } = await http.get<ApiResponse<NasWriteTrialStatus>>(
    `/api/data-steward/projects/${projectId}/nas/write-trial`,
    { params: { directoryPath: directoryPath || '' } }
  );
  return data.data;
}

export async function updateNasWriteTrialConfig(projectId: number, payload: NasWriteTrialConfigPayload) {
  const { data } = await http.put<ApiResponse<NasWriteTrialStatus>>(
    `/api/data-steward/projects/${projectId}/nas/write-trial`,
    payload
  );
  return data.data;
}

export async function createNasDirectory(projectId: number, payload: { parentPath?: string; name: string; confirmed: true }) {
  const { data } = await http.post<ApiResponse<NasOperationResponse>>(
    `/api/data-steward/projects/${projectId}/nas/directories`,
    payload
  );
  return data.data;
}

export async function uploadNasFile(
  projectId: number,
  payload: { parentPath?: string; file: File; fileKind?: string; discipline?: string; versionNo?: string }
) {
  const form = new FormData();
  form.append('file', payload.file);
  if (payload.parentPath) form.append('parentPath', payload.parentPath);
  if (payload.fileKind) form.append('fileKind', payload.fileKind);
  if (payload.discipline) form.append('discipline', payload.discipline);
  if (payload.versionNo) form.append('versionNo', payload.versionNo);
  const { data } = await http.post<ApiResponse<NasOperationResponse>>(
    `/api/data-steward/projects/${projectId}/nas/files:upload`,
    form,
    { timeout: 60_000 }
  );
  return data.data;
}

export interface ResumableUploadPreparedEntry {
  entryOrdinal: number;
  requestedRelativePath: string | null;
  originalName: string;
  contentType: string | null;
  state: string;
  sizeBytes: number;
  chunkSizeBytes: number;
  partCount: number;
  receivedPartNumbers: number[];
  targetDirectoryId: string;
}

export interface ResumableUploadSession {
  sessionId: string;
  projectId: string;
  state: string;
  expiresAt: string;
  entries: ResumableUploadPreparedEntry[];
}

export interface ResumableUploadPartReceipt {
  partNumber: number;
  receivedBytes: number;
  idempotent: boolean;
  state: string;
}

export interface ResumableUploadPrepareEntry {
  targetDirectoryId: string;
  requestedRelativePath: string;
  originalName: string;
  contentType?: string;
  declaredSizeBytes: number;
  declaredChecksum?: string;
}

export async function resolveResumableUploadTarget(projectId: number, directoryPath?: string) {
  const { data } = await http.post<ApiResponse<{ targetDirectoryId: string }>>(
    `/api/data-steward/projects/${projectId}/uploads/upload-targets:resolve`,
    { directoryPath: directoryPath || '' }
  );
  return data.data;
}

export async function prepareResumableUploadSession(
  projectId: number,
  payload: { idempotencyKey: string; entries: ResumableUploadPrepareEntry[] }
) {
  const { data } = await http.post<ApiResponse<ResumableUploadSession>>(
    `/api/data-steward/projects/${projectId}/uploads`, payload
  );
  return data.data;
}

export async function fetchResumableUploadSession(projectId: number, sessionId: string) {
  const { data } = await http.get<ApiResponse<ResumableUploadSession>>(
    `/api/data-steward/projects/${projectId}/uploads/${encodeURIComponent(sessionId)}`
  );
  return data.data;
}

export async function uploadResumableUploadPart(
  projectId: number,
  sessionId: string,
  entryOrdinal: number,
  partNumber: number,
  content: Blob,
  checksum: string,
  contentType?: string
) {
  const { data } = await http.put<ApiResponse<ResumableUploadPartReceipt>>(
    `/api/data-steward/projects/${projectId}/uploads/${encodeURIComponent(sessionId)}`
      + `/entries/${entryOrdinal}/parts/${partNumber}`,
    content,
    {
      headers: {
        'Content-Type': 'application/octet-stream',
        'X-Upload-Part-Checksum': checksum,
        ...(contentType ? { 'X-Upload-Content-Type': contentType } : {})
      },
      timeout: 0
    }
  );
  return data.data;
}

export async function finalizeResumableUploadEntry(projectId: number, sessionId: string, entryOrdinal: number) {
  const { data } = await http.post<ApiResponse<ResumableUploadPreparedEntry>>(
    `/api/data-steward/projects/${projectId}/uploads/${encodeURIComponent(sessionId)}`
      + `/entries/${entryOrdinal}:finalize`
  );
  return data.data;
}

export async function resolveResumableUploadConflict(
  projectId: number,
  sessionId: string,
  entryOrdinal: number,
  action: 'OVERWRITE' | 'SKIP'
) {
  const { data } = await http.post<ApiResponse<ResumableUploadPreparedEntry>>(
    `/api/data-steward/projects/${projectId}/uploads/${encodeURIComponent(sessionId)}`
      + `/entries/${entryOrdinal}:conflict`,
    { action }
  );
  return data.data;
}

export async function changeResumableUploadSessionState(
  projectId: number,
  sessionId: string,
  action: 'PAUSE' | 'RESUME' | 'CANCEL'
) {
  const lower = action.toLowerCase();
  const { data } = await http.post<ApiResponse<ResumableUploadSession>>(
    `/api/data-steward/projects/${projectId}/uploads/${encodeURIComponent(sessionId)}:${lower}`
  );
  return data.data;
}

export async function renameNasFile(projectId: number, fileId: number, newName: string) {
  const { data } = await http.patch<ApiResponse<NasOperationResponse>>(
    `/api/data-steward/projects/${projectId}/nas/files/${fileId}:rename`,
    { newName, confirmed: true }
  );
  return data.data;
}

export async function moveNasFile(projectId: number, fileId: number, targetDirectory?: string) {
  const { data } = await http.post<ApiResponse<NasOperationResponse>>(
    `/api/data-steward/projects/${projectId}/nas/files/${fileId}:move`,
    { targetDirectory: targetDirectory || '', confirmed: true }
  );
  return data.data;
}

export async function copyNasFile(
  projectId: number,
  fileId: number,
  payload: { targetDirectory?: string; targetName?: string; idempotencyKey: string }
) {
  const { data } = await http.post<ApiResponse<NasOperationResponse>>(
    `/api/data-steward/projects/${projectId}/nas/files/${fileId}:copy`,
    {
      targetDirectory: payload.targetDirectory || '',
      targetName: payload.targetName || '',
      idempotencyKey: payload.idempotencyKey,
      confirmed: true
    }
  );
  return data.data;
}

export async function quarantineNasFile(projectId: number, fileId: number, reason?: string) {
  const { data } = await http.post<ApiResponse<NasOperationResponse>>(
    `/api/data-steward/projects/${projectId}/nas/files/${fileId}:quarantine`,
    { reason: reason || '', confirmed: true }
  );
  return data.data;
}

export async function renameNasDirectory(projectId: number, payload: { sourcePath: string; newName: string }) {
  const { data } = await http.patch<ApiResponse<NasOperationResponse>>(
    `/api/data-steward/projects/${projectId}/nas/directories:rename`,
    { ...payload, confirmed: true }
  );
  return data.data;
}

export async function moveNasDirectory(projectId: number, payload: { sourcePath: string; targetDirectory?: string }) {
  const { data } = await http.post<ApiResponse<NasOperationResponse>>(
    `/api/data-steward/projects/${projectId}/nas/directories:move`,
    { sourcePath: payload.sourcePath, targetDirectory: payload.targetDirectory || '', confirmed: true }
  );
  return data.data;
}

export async function quarantineNasDirectory(projectId: number, payload: { sourcePath: string; reason?: string }) {
  const { data } = await http.post<ApiResponse<NasOperationResponse>>(
    `/api/data-steward/projects/${projectId}/nas/directories:quarantine`,
    { sourcePath: payload.sourcePath, reason: payload.reason || '', confirmed: true }
  );
  return data.data;
}

export async function restoreNasQuarantine(projectId: number, recordId: number) {
  const { data } = await http.post<ApiResponse<NasOperationResponse>>(
    `/api/data-steward/projects/${projectId}/nas/quarantine/${recordId}:restore`,
    undefined,
    { params: { confirmed: true } }
  );
  return data.data;
}

export interface LogicalDirectory {
  directoryId: number;
  projectId: number;
  parentDirectoryId: number | null;
  name: string;
  displayPath: string;
  pathHint: string;
  sortOrder: number;
  status: string;
  directoryMode: 'LOGICAL_OBJECT' | 'LEGACY_NAS';
  root: boolean;
}

export async function fetchLogicalDirectories(projectId: number) {
  const { data } = await http.get<ApiResponse<LogicalDirectory[]>>(
    `/api/data-steward/projects/${projectId}/logical-directories`
  );
  return data.data ?? [];
}

export async function createLogicalDirectory(
  projectId: number,
  payload: { parentDirectoryId?: number; name: string; sortOrder?: number }
) {
  const { data } = await http.post<ApiResponse<LogicalDirectory>>(
    `/api/data-steward/projects/${projectId}/logical-directories`,
    { ...payload, confirmed: true }
  );
  return data.data;
}

export async function updateLogicalDirectory(
  projectId: number,
  directoryId: number,
  payload: { parentDirectoryId?: number; name?: string; sortOrder?: number }
) {
  const { data } = await http.patch<ApiResponse<LogicalDirectory>>(
    `/api/data-steward/projects/${projectId}/logical-directories/${directoryId}`,
    { ...payload, confirmed: true }
  );
  return data.data;
}

export async function fetchNasOperations(projectId: number, limit = 50) {
  const { data } = await http.get<ApiResponse<NasOperationRecord[]>>(
    `/api/data-steward/projects/${projectId}/nas/operations`,
    { params: { limit } }
  );
  return data.data;
}

export async function fetchNasQuarantine(projectId: number, status?: string, limit = 50) {
  const { data } = await http.get<ApiResponse<NasQuarantineRecord[]>>(
    `/api/data-steward/projects/${projectId}/nas/quarantine`,
    { params: { status, limit } }
  );
  return data.data;
}

export async function fetchCatalogFileDetail(fileId: number) {
  const { data } = await http.get<ApiResponse<CatalogFileDetail>>(
    `/api/data-steward/catalog/files/${fileId}`
  );
  return data.data;
}

export async function fetchFileAuditContext(fileId: number) {
  const { data } = await http.get<ApiResponse<AuditContext>>(
    `/api/data-steward/catalog/files/${fileId}/audit-context`
  );
  return data.data;
}

export async function fetchFilePermissionProof(fileId: number) {
  const { data } = await http.get<ApiResponse<PermissionProof>>(
    `/api/data-steward/catalog/files/${fileId}/permission-proof`
  );
  return data.data;
}

export async function checkPermissionProofs(fileIds: number[], actorType = 'USER') {
  const { data } = await http.post<ApiResponse<PermissionProof[]>>(
    '/api/data-steward/catalog/permission-proofs:check',
    { fileIds, actorType }
  );
  return data.data;
}

export async function fetchHermesCapabilities() {
  const { data } = await http.get<ApiResponse<HermesCapabilities>>('/api/data-steward/hermes/capabilities');
  return data.data;
}

export async function askHermes(request: HermesChatRequest) {
  const { data } = await http.post<ApiResponse<HermesChatResponse>>('/api/data-steward/chat', request, {
    timeout: HERMES_CHAT_TIMEOUT_MS
  });
  return data.data;
}

export async function fetchHermesHealth() {
  const { data } = await http.get<ApiResponse<HermesHealth>>('/api/data-steward/hermes/health');
  return data.data;
}

export async function searchCatalogPreview(request: CatalogSearchRequest) {
  const { data } = await http.post<ApiResponse<CatalogSearchResponse>>('/api/data-steward/catalog/search', request);
  return data.data;
}

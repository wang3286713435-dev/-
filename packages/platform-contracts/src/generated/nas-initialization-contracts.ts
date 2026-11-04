// Generated from the backend OpenAPI document. Do not edit by hand.

export const NAS_PROJECT_CREATION_KINDS = ['EXISTING_FOLDER', 'EMPTY_FOLDER'] as const;
export type NasProjectCreationKind = (typeof NAS_PROJECT_CREATION_KINDS)[number];

export interface NasProjectAttributes {
  projectName?: string | null;
  projectProgressPercent?: number | null;
  budgetAmount?: number | null;
  currencyCode?: string | null;
  contractClientName?: string | null;
  plannedStartDate?: string | null;
  plannedDeliveryDate?: string | null;
}

export const NAS_INITIALIZATION_MODES = ['INITIALIZE', 'REBUILD', 'RECONCILE'] as const;
export type NasInitializationMode = (typeof NAS_INITIALIZATION_MODES)[number];

export const NAS_INITIALIZATION_STATUSES = ['QUEUED', 'RUNNING', 'PAUSING', 'PAUSED', 'CANCELLED', 'FAILED', 'COMPLETED', 'COMPLETED_WITH_ISSUES'] as const;
export type NasInitializationStatus = (typeof NAS_INITIALIZATION_STATUSES)[number];

export const NAS_INITIALIZATION_PHASES = ['DISCOVER', 'INVENTORY', 'STABILIZE', 'RECONCILE', 'OBJECTIFY', 'VERIFY', 'SWITCH', 'HEALTHY'] as const;
export type NasInitializationPhase = (typeof NAS_INITIALIZATION_PHASES)[number];

export interface NasInitializationRoot {
  projectHandle: string;
  rowVersion: number;
  latestGeneration: number;
  publishedGeneration: number;
  ruleVersion: string;
}

export interface NasInitializationProgress {
  observed: number;
  eligible: number;
  objectified: number;
  verified: number;
  excluded: number;
  waiting: number;
  problem: number;
  observedBytes: number;
  verifiedBytes: number;
  inventoryComplete: boolean;
  totalFiles: number | null;
  totalBytes: number | null;
  transferredBytes: number | null;
}

export interface NasInitializationRun {
  projectHandle: string;
  runHandle: string;
  generation: number;
  rowVersion: number;
  mode: NasInitializationMode;
  status: NasInitializationStatus;
  phase: NasInitializationPhase;
  progress: NasInitializationProgress;
  updatedAt: string;
  canCancel: boolean;
  canResume: boolean;
  canPause: boolean;
  canRetry: boolean;
  projectNavigationPath: string | null;
  deferred?: NasInitializationDeferred | null;
}

export interface NasInitializationDeferred {
  available: boolean;
  deferredFiles: number | null;
  reasons: NasInitializationDeferredReason[];
  nextRetryAt: string | null;
  capacity: NasInitializationCapacityDetail | null;
}

export interface NasInitializationDeferredReason {
  reasonCode: 'CAPACITY_LIMIT' | 'LARGE_FILE_BUSY' | 'SOURCE_NOT_STABLE' | 'RETRY_PENDING';
  files: number;
  nextRetryAt: string | null;
}

export interface NasInitializationCapacityDetail {
  configurationKey: 'delivery.storage.nas-intake.content.max-file-bytes';
  maxFileBytes: number;
  largestDeferredFileBytes: number;
}

export interface NasProjectCandidate {
  candidateHandle: string;
  name: string;
  identityAvailable: boolean;
}

export interface NasProjectDiscovery {
  scanHandle: string;
  observedAt: string;
  excludedEntries: number;
  projects: NasProjectCandidate[];
}

export interface NasProjectPreflight {
  candidateHandle: string;
  name: string;
  disposition: 'EXISTING_PROJECT' | 'NEW_PROJECT' | 'RENAME_REVIEW' | 'BLOCKED';
  canInitialize: boolean;
  projectHandle: string | null;
  rootRowVersion: number | null;
  reasonCode: string | null;
  candidateRowVersion: number;
  proofExpiresAt: string;
  canCreateProject: boolean;
  currentRun: NasInitializationRun | null;
}

export interface NasInitializationStartRequest {
  expectedCandidateRowVersion: number;
  expectedRootRowVersion: number;
  mode: NasInitializationMode;
  createProject: boolean;
  projectManagerUserId?: number | null;
  creationKind?: NasProjectCreationKind | null;
  projectAttributes?: NasProjectAttributes | null;
}

export interface NasInitializationResumeRequest {
  candidateHandle: string;
  expectedCandidateRowVersion: number;
  expectedRowVersion: number;
}

export interface NasRootRebindRequest {
  projectHandle: string;
  expectedCandidateRowVersion: number;
  expectedRootRowVersion: number;
}

export interface NasInitializationVersionRequest {
  expectedRowVersion: number;
}

export interface NasInitializationRunPage {
  items: NasInitializationRun[];
  nextBeforeGeneration: number | null;
}

export interface NasProjectInitializationCurrent {
  projectHandle: string | null;
  currentRun: NasInitializationRun | null;
  canInitialize: boolean;
}

export interface NasProjectInitializationSummary {
  projectId: number;
  projectHandle: string | null;
  currentRun: NasInitializationRun | null;
  canInitialize: boolean;
}

export interface NasProjectInitializationBatch {
  items: NasProjectInitializationSummary[];
}

export interface NasProjectInitializationBatchRequest {
  projectIds: number[];
}

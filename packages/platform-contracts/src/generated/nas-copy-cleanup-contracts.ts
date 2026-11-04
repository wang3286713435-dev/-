// Generated from the backend OpenAPI document. Do not edit by hand.

export interface NasCopyCleanupPlanRequest {
  projectId: number;
  storageObjectIds: number[];
  cutoffAt: string;
  maxDeleteBytes: number;
}

export interface NasCopyCleanupCommandRequest {
  manifestSha256: string;
  expectedRowVersion: number;
  limit: number;
}

export interface NasCopyCleanupPauseRequest {
  manifestSha256: string;
  expectedRowVersion: number;
}

export interface NasCopyCleanupPlanItem {
  itemHandle: string;
  sequence: number;
  status: 'READY' | 'RETAINED' | 'DELETE_REQUESTED' | 'OUTCOME_UNKNOWN' | 'ABSENT_CONFIRMED' | 'FAILED';
  reasonCode: string | null;
  sizeBytes: number | null;
  rowVersion: number;
}

export interface NasCopyCleanupItemCounts {
  READY: number;
  RETAINED: number;
  DELETE_REQUESTED: number;
  OUTCOME_UNKNOWN: number;
  ABSENT_CONFIRMED: number;
  FAILED: number;
}

export interface NasCopyCleanupPlanSummary {
  planHandle: string;
  status: 'DRAFT' | 'RUNNING' | 'PAUSING' | 'PAUSED' | 'COMPLETED' | 'COMPLETED_WITH_ISSUES';
  manifestSha256: string;
  rowVersion: number;
  cutoffAt: string;
  expiresAt: string;
  expired: boolean;
  maxDeleteBytes: number;
  itemCounts: NasCopyCleanupItemCounts;
}

export interface NasCopyCleanupPlanResult {
  planHandle: string;
  outcome: 'READ_BACK_CONFIRMED' | 'RELOAD_REQUIRED';
  summary: NasCopyCleanupPlanSummary | null;
  items: NasCopyCleanupPlanItem[];
}

export interface NasCopyCleanupCommandReceipt {
  planHandle: string;
  planStatus: 'DRAFT' | 'RUNNING' | 'PAUSING' | 'PAUSED' | 'COMPLETED' | 'COMPLETED_WITH_ISSUES';
  rowVersion: number;
  readyItems: number | null;
  retainedItems: number | null;
  absentItems: number | null;
  uncertainItems: number | null;
  failedItems: number | null;
}

export interface NasCopyCleanupCommandResult {
  planHandle: string;
  outcome: 'PERSISTED' | 'RELOAD_REQUIRED';
  operation: 'EXECUTE' | 'PAUSE' | 'RETRY' | null;
  status: 'RECEIVED' | 'RUNNING' | 'COMPLETED' | 'FAILED' | null;
  receipt: NasCopyCleanupCommandReceipt | null;
}

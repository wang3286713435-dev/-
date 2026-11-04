import type { ProjectIngestionDeferred, ProjectIngestionSnapshot } from './projectIngestionProgress';

/** Structural boundary accepts both the previous generated contract and F1. */
export interface NasInitializationProgressSource {
  projectHandle: string;
  runHandle: string;
  generation: number;
  rowVersion: number;
  status: string;
  phase: string;
  updatedAt: string;
  deferred?: ProjectIngestionDeferred | null;
  progress: {
    observed: number;
    eligible: number;
    objectified: number;
    verified: number;
    excluded: number;
    waiting: number;
    problem: number;
    observedBytes: number;
    verifiedBytes: number;
    inventoryComplete?: boolean;
    totalFiles?: number | null;
    totalBytes?: number | null;
    transferredBytes?: number | null;
  };
}

export function toProjectIngestionSnapshot(run: NasInitializationProgressSource): ProjectIngestionSnapshot {
  const progress = run.progress;
  const known = progress.inventoryComplete === true
    && isCount(progress.totalFiles) && isCount(progress.totalBytes);
  return {
    runId: run.runHandle,
    projectId: run.projectHandle,
    generation: run.generation,
    state: run.status === 'COMPLETED_WITH_ISSUES' ? 'COMPLETED_WITH_ERRORS' : run.status,
    phase: run.phase,
    discoveryComplete: known,
    discoveredFiles: progress.observed,
    totalFiles: known ? progress.totalFiles! : null,
    verifiedFiles: progress.verified,
    discoveredBytes: progress.observedBytes,
    totalBytes: known ? progress.totalBytes! : null,
    verifiedBytes: progress.verifiedBytes,
    waitingFiles: progress.waiting,
    failedFiles: progress.problem,
    excludedFiles: progress.excluded,
    updatedAt: run.updatedAt,
    deferred: run.deferred == null ? run.deferred : {
      available: run.deferred.available, deferredFiles: run.deferred.deferredFiles,
      nextRetryAt: run.deferred.nextRetryAt, reasons: run.deferred.reasons.map(reason => ({
        reasonCode: reason.reasonCode, files: reason.files, nextRetryAt: reason.nextRetryAt
      }))
    }
  };
}

function isCount(value: number | null | undefined): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

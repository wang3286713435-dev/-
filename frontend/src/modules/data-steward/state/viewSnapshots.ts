import type {
  FileSourceGovernanceGroupsPage,
  StorageObjectificationAutopilotStatus,
  StorageObjectificationCoverageReport
} from '@/modules/data-steward/api/dataSteward';

export interface StorageOverviewSnapshot {
  coverage: StorageObjectificationCoverageReport | null;
  autopilot: StorageObjectificationAutopilotStatus | null;
  savedAt: number;
}

const qualitySnapshots = new Map<number, FileSourceGovernanceGroupsPage>();
const storageSnapshots = new Map<number, StorageOverviewSnapshot>();

export function readQualityWorklistSnapshot(userId: number | null | undefined) {
  return userId ? qualitySnapshots.get(userId) ?? null : null;
}

export function writeQualityWorklistSnapshot(
  userId: number | null | undefined,
  snapshot: FileSourceGovernanceGroupsPage
) {
  if (userId) qualitySnapshots.set(userId, snapshot);
}

export function readStorageOverviewSnapshot(userId: number | null | undefined) {
  return userId ? storageSnapshots.get(userId) ?? null : null;
}

export function writeStorageOverviewSnapshot(
  userId: number | null | undefined,
  snapshot: StorageOverviewSnapshot
) {
  if (userId) storageSnapshots.set(userId, snapshot);
}

export type ProjectGovernanceMode = 'STANDARD' | 'LEGACY_ASSET_ONLY';

export interface ProjectGovernanceProjectLike {
  assetSource?: string | null;
  projectSource?: string | null;
  projectCategory?: string | null;
  onboardingStatus?: string | null;
  hasMasterData?: boolean | null;
  hasDeliveryStandard?: boolean | null;
  governanceReady?: boolean | null;
  fileCount?: number | null;
}

const REAL_NAS_MARKERS = new Set(['REAL_NAS', 'REAL_NAS_PROJECT', 'NAS_REAL_PILOT']);

function hasRealNasMarker(project: ProjectGovernanceProjectLike) {
  return [project.assetSource, project.projectSource, project.projectCategory]
    .some((value) => Boolean(value && REAL_NAS_MARKERS.has(value)));
}

export function resolveProjectGovernanceMode(
  project: ProjectGovernanceProjectLike | null | undefined,
  fallbackFileCount = 0
): ProjectGovernanceMode {
  if (!project) return 'STANDARD';
  if (
    project.governanceReady
    || project.hasMasterData
    || project.hasDeliveryStandard
    || project.onboardingStatus === 'MASTERDATA_INITIALIZED'
    || project.onboardingStatus === 'GOVERNANCE_READY'
  ) {
    return 'STANDARD';
  }

  const fileCount = Number(project.fileCount ?? fallbackFileCount ?? 0);
  if (hasRealNasMarker(project) && project.onboardingStatus === 'ASSETS_REGISTERED' && fileCount > 0) {
    return 'LEGACY_ASSET_ONLY';
  }

  return 'STANDARD';
}

export function isLegacyAssetOnlyProject(
  project: ProjectGovernanceProjectLike | null | undefined,
  fallbackFileCount = 0
) {
  return resolveProjectGovernanceMode(project, fallbackFileCount) === 'LEGACY_ASSET_ONLY';
}

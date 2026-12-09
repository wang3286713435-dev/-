/** Candidate-scale gate only. Admission is not a device-memory or VRAM guarantee. */
export const PRECISION_CANDIDATE_LIMITS = Object.freeze({
  triangleCount: 2_000_000,
  geometricComponentCount: 10_000,
  componentCount: 20_000,
  fragmentBytes: 8 * 1024 * 1024,
});

/** Caller must obtain all four inputs through the same fixed-revision Viewer session. */
export function evaluatePrecisionAdmission({ metadata, expectedFragmentBytes,
  actualFragmentBytes, geometricComponentCount } = {}) {
  if (metadata?.schemaVersion !== 'bim-lw-model-metadata/1'
    || ['componentCount', 'geometricComponentCount', 'triangleCount']
      .some((field) => !positiveInteger(metadata[field]))) {
    return Object.freeze({ allowed: false, code: 'PRECISION_METADATA_INVALID' });
  }
  if (!positiveInteger(geometricComponentCount)) {
    return Object.freeze({ allowed: false, code: 'PRECISION_GEOMETRY_COUNT_INVALID' });
  }
  if (geometricComponentCount !== metadata.geometricComponentCount) {
    return Object.freeze({ allowed: false, code: 'PRECISION_GEOMETRY_COUNT_MISMATCH' });
  }
  if (!positiveInteger(expectedFragmentBytes) || !positiveInteger(actualFragmentBytes)) {
    return Object.freeze({ allowed: false, code: 'PRECISION_FRAGMENT_SIZE_INVALID' });
  }
  if (expectedFragmentBytes !== actualFragmentBytes) {
    return Object.freeze({ allowed: false, code: 'PRECISION_FRAGMENT_SIZE_MISMATCH' });
  }
  if (metadata.triangleCount > PRECISION_CANDIDATE_LIMITS.triangleCount
    || metadata.geometricComponentCount > PRECISION_CANDIDATE_LIMITS.geometricComponentCount
    || metadata.componentCount > PRECISION_CANDIDATE_LIMITS.componentCount
    || expectedFragmentBytes > PRECISION_CANDIDATE_LIMITS.fragmentBytes) {
    return Object.freeze({ allowed: false, code: 'PRECISION_CANDIDATE_LIMIT_EXCEEDED' });
  }
  return Object.freeze({ allowed: true, code: 'PRECISION_CANDIDATE_ADMITTED' });
}

function positiveInteger(value) {
  return Number.isSafeInteger(value) && value > 0;
}

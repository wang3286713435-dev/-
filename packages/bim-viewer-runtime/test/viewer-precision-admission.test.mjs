import test from 'node:test';
import assert from 'node:assert/strict';
import { evaluatePrecisionAdmission, PRECISION_CANDIDATE_LIMITS } from '../src/viewer-precision-admission.mjs';

test('rejects missing or unsupported metadata before precision geometry is requested', () => {
  for (const metadata of [undefined, null, {}, { schemaVersion: 'unknown/1' }]) {
    assert.deepEqual(evaluatePrecisionAdmission({ metadata }), {
      allowed: false, code: 'PRECISION_METADATA_INVALID',
    });
  }
});

test('admits a consistent candidate without treating semantic components as geometry items', () => {
  const result = evaluatePrecisionAdmission(candidate());
  assert.deepEqual(result, { allowed: true, code: 'PRECISION_CANDIDATE_ADMITTED' });
  assert.equal(Object.isFrozen(result), true);
});

test('requires every metadata count to be a safe positive integer without coercion', () => {
  for (const field of ['componentCount', 'geometricComponentCount', 'triangleCount']) {
    for (const value of [undefined, null, 0, -1, 1.5, NaN, Infinity, '5667', Number.MAX_SAFE_INTEGER + 1]) {
      const input = candidate();
      input.metadata[field] = value;
      assert.deepEqual(evaluatePrecisionAdmission(input), {
        allowed: false, code: 'PRECISION_METADATA_INVALID',
      }, `${field}: ${String(value)}`);
    }
  }
});

test('requires the runtime geometric item count to be a safe positive integer', () => {
  for (const geometricComponentCount of [undefined, null, 0, -1, 1.5, NaN, Infinity, '5667', Number.MAX_SAFE_INTEGER + 1]) {
    assert.deepEqual(evaluatePrecisionAdmission({ ...candidate(), geometricComponentCount }), {
      allowed: false, code: 'PRECISION_GEOMETRY_COUNT_INVALID',
    });
  }
});

test('rejects metadata from a mismatched geometry item population', () => {
  assert.deepEqual(evaluatePrecisionAdmission({ ...candidate(), geometricComponentCount: 5_668 }), {
    allowed: false, code: 'PRECISION_GEOMETRY_COUNT_MISMATCH',
  });
});

test('requires both the catalog and actual fragment lengths as safe positive integers', () => {
  for (const field of ['expectedFragmentBytes', 'actualFragmentBytes']) {
    for (const value of [undefined, null, 0, -1, 1.5, NaN, Infinity, '4655677', Number.MAX_SAFE_INTEGER + 1]) {
      assert.deepEqual(evaluatePrecisionAdmission({ ...candidate(), [field]: value }), {
        allowed: false, code: 'PRECISION_FRAGMENT_SIZE_INVALID',
      }, `${field}: ${String(value)}`);
    }
  }
});

test('rejects a fragment whose actual bytes do not match its exact catalog length', () => {
  assert.deepEqual(evaluatePrecisionAdmission({ ...candidate(), actualFragmentBytes: 4_655_676 }), {
    allowed: false, code: 'PRECISION_FRAGMENT_SIZE_MISMATCH',
  });
});

test('rejects a candidate above any independently enforced scale limit', () => {
  const aboveTriangles = candidate();
  aboveTriangles.metadata.triangleCount = 2_000_001;
  const aboveComponents = candidate();
  aboveComponents.metadata.componentCount = 20_001;
  const aboveGeometry = candidate();
  aboveGeometry.metadata.geometricComponentCount = 10_001;
  aboveGeometry.geometricComponentCount = 10_001;
  const aboveBytes = { ...candidate(), expectedFragmentBytes: 8_388_609, actualFragmentBytes: 8_388_609 };
  for (const input of [aboveTriangles, aboveComponents, aboveGeometry, aboveBytes]) {
    assert.deepEqual(evaluatePrecisionAdmission(input), {
      allowed: false, code: 'PRECISION_CANDIDATE_LIMIT_EXCEEDED',
    });
  }
});

test('admits exact inclusive scale limits without claiming a VRAM guarantee', () => {
  assert.deepEqual(PRECISION_CANDIDATE_LIMITS, {
    triangleCount: 2_000_000, geometricComponentCount: 10_000,
    componentCount: 20_000, fragmentBytes: 8_388_608,
  });
  assert.equal(Object.isFrozen(PRECISION_CANDIDATE_LIMITS), true);
  const input = {
    ...candidate(),
    metadata: { schemaVersion: 'bim-lw-model-metadata/1', triangleCount: 2_000_000,
      componentCount: 20_000, geometricComponentCount: 10_000 },
    expectedFragmentBytes: 8_388_608, actualFragmentBytes: 8_388_608,
    geometricComponentCount: 10_000,
  };
  assert.deepEqual(evaluatePrecisionAdmission(input), {
    allowed: true, code: 'PRECISION_CANDIDATE_ADMITTED',
  });
});

function candidate() {
  return {
    metadata: { schemaVersion: 'bim-lw-model-metadata/1', triangleCount: 1_572_662,
      componentCount: 14_664, geometricComponentCount: 5_667 },
    expectedFragmentBytes: 4_655_677,
    actualFragmentBytes: 4_655_677,
    geometricComponentCount: 5_667,
  };
}

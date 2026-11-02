import assert from 'node:assert/strict';
import test from 'node:test';
import { nasPreflightReason, nasByteCount } from './nasInitializationPresentation';

test('NAS byte counters format actual persisted byte quantities without estimating completion', () => {
  assert.equal(nasByteCount(0), '0 B');
  assert.equal(nasByteCount(1023), '1,023 B');
  assert.equal(nasByteCount(1024), '1 KiB');
  assert.equal(nasByteCount(1572864), '1.5 MiB');
  assert.equal(nasByteCount(3234964121044), '2.94 TiB');
  for (const value of [null, undefined, -1, 0.5, NaN, Infinity, Number.MAX_SAFE_INTEGER + 1]) {
    assert.equal(nasByteCount(value), '暂无数据');
  }
});

test('NAS preflight explains the actual server reason codes without exposing unknown raw messages', () => {
  for (const code of ['NAS_ROOT_IDENTITY_UNAVAILABLE', 'NAS_ROOT_MAPPING_NOT_CANONICAL', 'NAS_ROOT_MAPPING_AMBIGUOUS',
    'NAS_PROJECT_CREATION_REQUIRED', 'NAS_ROOT_REBIND_REQUIRED', 'NAS_ROOT_PROJECT_OR_MAPPING_INACTIVE', 'NAS_ROOT_PROJECT_CONFLICT', 'NAS_ROOT_SOURCE_REPLACED']) {
    const result = nasPreflightReason(code);
    assert.ok(result.length > 8);
    assert.ok(!result.includes(code));
  }
  assert.match(nasPreflightReason('NAS_PROJECT_CREATION_REQUIRED'), /负责人/);
  assert.match(nasPreflightReason('NAS_ROOT_REBIND_REQUIRED'), /绑定/);
  assert.doesNotMatch(nasPreflightReason('/Volumes/private/internal-location'), /Volumes|private|internal-location/);
});

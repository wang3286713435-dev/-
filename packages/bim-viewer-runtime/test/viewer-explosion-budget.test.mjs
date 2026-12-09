import test from 'node:test';
import assert from 'node:assert/strict';
import { evaluateExplosionBudget } from '../src/viewer-explosion-budget.mjs';

const MiB = 1024 * 1024;

test('an iPhone without deviceMemory may open a small scene but cannot allocate an oversized explosion', () => {
  const phone = { mobile: true, cores: 6 };
  assert.equal(evaluateExplosionBudget({...phone, geometryCount: 7_973, fragmentBytes: 5 * MiB, triangleCount: 1_209_110}).allowed, true);
  assert.deepEqual(evaluateExplosionBudget({...phone, geometryCount: 55_771, fragmentBytes: Math.round(29.04 * MiB), triangleCount: 44_252_442}),
    {allowed: false, reason: 'LIMIT'});
});

test('missing triangle metadata uses conservative mobile fallback without disabling normal desktop scenes', () => {
  const model = { geometryCount: 7_973, fragmentBytes: 4 * MiB };
  assert.equal(evaluateExplosionBudget({...model,mobile:false,cores:8}).allowed,true);
  assert.deepEqual(evaluateExplosionBudget({...model,mobile:true,cores:6,memoryGiB:4}),{allowed:false,reason:'SIZE_UNKNOWN'});
});

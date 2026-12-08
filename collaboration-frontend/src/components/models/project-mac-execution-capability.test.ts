import assert from 'node:assert/strict';
import test from 'node:test';
import { normalizeProjectMacExecutionCapability } from './project-mac-execution-capability';

test('keeps the reported Mac limit without taking a limit from legacy worker nodes', () => {
  assert.deepEqual(normalizeProjectMacExecutionCapability({ route: 'MAC_OCI', availability: 'BUSY', maxConcurrent: 1 }),
    { route: 'MAC_OCI', availability: 'BUSY', maxConcurrent: 1 });
  assert.deepEqual(normalizeProjectMacExecutionCapability({ route: 'MAC_OCI', availability: 'PAUSED' }),
    { route: 'MAC_OCI', availability: 'PAUSED', maxConcurrent: null });
  assert.equal(normalizeProjectMacExecutionCapability({ route: 'WINDOWS_ONE_STOP', availability: 'AVAILABLE', maxConcurrent: 1 }), null);
});

test('never infers Mac availability or a limit from absent, unknown or malformed fixture fields', () => {
  for (const raw of [null, undefined, { workers: [{ status: 'ACTIVE', maxConcurrency: 1 }] }]) {
    assert.equal(normalizeProjectMacExecutionCapability(raw), null);
  }
  for (const availability of [undefined, null, 'ONLINE', { status: 'AVAILABLE' }]) {
    assert.deepEqual(normalizeProjectMacExecutionCapability({ route: 'MAC_OCI', availability, maxConcurrent: 1 }),
      { route: 'MAC_OCI', availability: 'UNKNOWN', maxConcurrent: null });
  }
  for (const maxConcurrent of [null, 0, -1, 1.5, '1']) {
    assert.deepEqual(normalizeProjectMacExecutionCapability({ route: 'MAC_OCI', availability: 'UNAVAILABLE', maxConcurrent }),
      { route: 'MAC_OCI', availability: 'UNAVAILABLE', maxConcurrent: null });
  }
});

import assert from 'node:assert/strict';
import test from 'node:test';

import { buildProjectIngestionProgress } from './projectIngestionProgress';
import { toProjectIngestionSnapshot, type NasInitializationProgressSource } from './nasInitializationProgress';

function run(): NasInitializationProgressSource {
  return {
    projectHandle: 'project_opaque', runHandle: 'run_opaque', generation: 4,
    rowVersion: 9, status: 'RUNNING', phase: 'OBJECTIFY', updatedAt: '2026-11-02T08:00:00Z',
    progress: {
      observed: 14, eligible: 12, objectified: 8, verified: 6,
      excluded: 2, waiting: 4, problem: 2, observedBytes: 12000, verifiedBytes: 3000
    }
  };
}

test('processing deferrals remain separate from source-stability waiting and keep real retry reasons', () => {
  const source = { ...run(), deferred: { available: true, deferredFiles: 2,
    nextRetryAt: '2026-11-04T12:00:30Z', reasons: [
      { reasonCode: 'CAPACITY_LIMIT', files: 1, nextRetryAt: '2026-11-04T12:05:00Z' },
      { reasonCode: 'LARGE_FILE_BUSY', files: 1, nextRetryAt: '2026-11-04T12:00:30Z' }
    ] } };
  const adapted = toProjectIngestionSnapshot(source);
  assert.equal(adapted.waitingFiles, 4);
  assert.deepEqual(adapted.deferred, source.deferred);
});

test('legacy responses preserve opaque identities and measured counts without inventing totals from phase', () => {
  for (const phase of ['DISCOVER', 'OBJECTIFY', 'VERIFY', 'HEALTHY']) {
    const adapted = toProjectIngestionSnapshot({ ...run(), phase, status: 'COMPLETED' });
    assert.equal(adapted.projectId, 'project_opaque');
    assert.equal(adapted.runId, 'run_opaque');
    assert.equal(adapted.generation, 4);
    assert.equal(adapted.discoveryComplete, false);
    assert.equal(adapted.totalFiles, null);
    assert.equal(adapted.totalBytes, null);
    assert.equal(adapted.verifiedFiles, 6);
    assert.equal(adapted.verifiedBytes, 3000);
    assert.equal(buildProjectIngestionProgress(adapted).completed, false);
  }
});

test('F1 complete inventory supplies explicit file and byte denominators', () => {
  const source = run();
  source.progress = { ...source.progress, inventoryComplete: true, totalFiles: 12, totalBytes: 12000 };
  const adapted = toProjectIngestionSnapshot(source);
  assert.equal(adapted.discoveryComplete, true);
  assert.equal(adapted.totalFiles, 12);
  assert.equal(adapted.totalBytes, 12000);
  const view = buildProjectIngestionProgress(adapted);
  assert.equal(view.valid, true);
  assert.equal(view.files.percentage, 50);
  assert.equal(view.bytes.percentage, 25);
});

test('incomplete, partial or invalid total fields stay unknown even when the phase is HEALTHY', () => {
  const patches: Partial<NasInitializationProgressSource['progress']>[] = [
    { inventoryComplete: false, totalFiles: 12, totalBytes: 12000 },
    { totalFiles: 12, totalBytes: 12000 },
    { inventoryComplete: true, totalFiles: 12 },
    { inventoryComplete: true, totalFiles: null, totalBytes: 12000 },
    { inventoryComplete: true, totalFiles: -1, totalBytes: 12000 },
    { inventoryComplete: true, totalFiles: 12, totalBytes: Number.NaN },
    { inventoryComplete: true, totalFiles: Number.POSITIVE_INFINITY, totalBytes: 12000 },
    { inventoryComplete: true, totalFiles: 12, totalBytes: Number.MAX_SAFE_INTEGER + 1 },
    { inventoryComplete: true, totalFiles: 12.5, totalBytes: 12000 }
  ];
  for (const patch of patches) {
    const source = run();
    const adapted = toProjectIngestionSnapshot({
      ...source, phase: 'HEALTHY', progress: { ...source.progress, ...patch }
    });
    assert.equal(adapted.discoveryComplete, false, JSON.stringify(patch));
    assert.equal(adapted.totalFiles, null);
    assert.equal(adapted.totalBytes, null);
  }
});

test('COMPLETED_WITH_ISSUES stays partial and keeps problems in the file denominator', () => {
  const source = run();
  const adapted = toProjectIngestionSnapshot({
    ...source, status: 'COMPLETED_WITH_ISSUES',
    progress: { ...source.progress, inventoryComplete: true, totalFiles: 12, totalBytes: 12000 }
  });
  assert.equal(adapted.state, 'COMPLETED_WITH_ERRORS');
  assert.equal(adapted.failedFiles, 2);
  assert.equal(adapted.totalFiles, 12);
  assert.equal(adapted.waitingFiles, 4);
  const view = buildProjectIngestionProgress(adapted);
  assert.equal(view.stateLabel, '部分完成');
  assert.equal(view.files.percentage, 50);
  assert.equal(view.completed, false);
});

test('transported bytes and objectified files never substitute for verified availability', () => {
  for (const transferredBytes of [0, 12000, 24000, null, undefined]) {
    const source = run();
    const adapted = toProjectIngestionSnapshot({
      ...source, progress: {
        ...source.progress, objectified: 12, inventoryComplete: true,
        totalFiles: 12, totalBytes: 12000, transferredBytes
      }
    });
    assert.equal(adapted.verifiedFiles, 6);
    assert.equal(adapted.verifiedBytes, 3000);
    const view = buildProjectIngestionProgress(adapted);
    assert.equal(view.files.percentage, 50);
    assert.equal(view.bytes.percentage, 25);
  }
});

test('PAUSING is distinct from PAUSED and legitimate empty F1 inventories remain valid', () => {
  assert.equal(buildProjectIngestionProgress(toProjectIngestionSnapshot({
    ...run(), status: 'PAUSING'
  })).stateLabel, '正在暂停');
  const adapted = toProjectIngestionSnapshot({
    ...run(), status: 'COMPLETED', phase: 'HEALTHY', progress: {
      observed: 0, eligible: 0, objectified: 0, verified: 0, excluded: 0, waiting: 0,
      problem: 0, observedBytes: 0, verifiedBytes: 0, inventoryComplete: true,
      totalFiles: 0, totalBytes: 0, transferredBytes: 0
    }
  });
  const view = buildProjectIngestionProgress(adapted);
  assert.equal(view.valid, true);
  assert.equal(view.empty, true);
  assert.equal(view.completed, true);
});

import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';

import { buildProjectIngestionProgress, type ProjectIngestionSnapshot } from './projectIngestionProgress';

function snapshot(overrides: Partial<ProjectIngestionSnapshot> = {}): ProjectIngestionSnapshot {
  return {
    runId: 'run-1', projectId: 503, generation: 'generation-1',
    state: 'RUNNING', phase: 'DISCOVERING', discoveryComplete: false,
    discoveredFiles: 12, totalFiles: null, verifiedFiles: 0,
    discoveredBytes: 8192, totalBytes: null, verifiedBytes: 0,
    waitingFiles: 12, failedFiles: 0, excludedFiles: 2,
    updatedAt: '2026-11-02T08:00:00Z',
    ...overrides
  };
}

test('compact project progress keeps the actual phase and update time visible', () => {
  const source = readFileSync(new URL('../components/ProjectIngestionProgress.vue', import.meta.url), 'utf8');
  const footer = source.match(/<footer\b[^>]*>/)?.[0];
  assert.ok(footer);
  assert.doesNotMatch(footer, /compact/);
  assert.match(source, /DISCOVER:\s*'清点并校验目录'/);
  assert.match(source, /INVENTORY:\s*'清点并校验目录'/);
  assert.match(source, /RECONCILE:\s*'登记目录与文件'/);
});

test('a queued scan with measured progress waits to continue rather than pretending it never started', () => {
  const view = buildProjectIngestionProgress(snapshot({ state: 'QUEUED', phase: 'INVENTORY', discoveredFiles: 5992 }));
  assert.equal(view.stateLabel, '等待继续处理');
  assert.equal(view.discoveryText, '已发现 5,992 个目录条目，文件清单尚未确定');
  assert.equal(view.files.percentage, null);
  assert.match(view.inventoryNotice, /先清点并校验目录，再上传到对象存储/);
  assert.equal(buildProjectIngestionProgress(snapshot({ state: 'QUEUED', discoveredFiles: 0,
    discoveredBytes: 0, waitingFiles: 0, excludedFiles: 0 })).stateLabel, '等待接入');
});

test('nonrunning and stale scans retain observed entries without claiming active discovery', () => {
  for (const state of ['QUEUED', 'PAUSED', 'PAUSING', 'FAILED', 'CANCELLED', 'BLOCKED']) {
    const view = buildProjectIngestionProgress(snapshot({ state }));
    assert.equal(view.discoveryText, '已发现 12 个目录条目，文件清单尚未确定');
    assert.equal(view.files.percentage, null);
    assert.equal(view.completed, false);
  }
  assert.equal(buildProjectIngestionProgress(snapshot(), { stale: true }).discoveryText,
    '已发现 12 个目录条目，文件清单尚未确定');
  const complete = buildProjectIngestionProgress(snapshot({ discoveryComplete: true, totalFiles: 12, totalBytes: 8192 }));
  assert.equal(complete.inventoryNotice, '');
});

test('deferred reasons explain capacity and resource waits without presenting them as content failures', () => {
  const view = buildProjectIngestionProgress(snapshot({ waitingFiles: 0, deferred: {
    available: true, deferredFiles: 2, nextRetryAt: '2026-11-04T12:00:30Z', reasons: [
      { reasonCode: 'CAPACITY_LIMIT', files: 1, nextRetryAt: '2026-11-04T12:05:00Z' },
      { reasonCode: 'LARGE_FILE_BUSY', files: 1, nextRetryAt: '2026-11-04T12:00:30Z' }
    ]
  } }));
  assert.equal(view.deferred.files, 2);
  assert.deepEqual(view.deferred.reasons.map(reason => reason.label), ['超过当前处理上限', '等待大文件处理资源']);
  assert.ok(view.deferred.nextRetryLabel.includes('下次重试'));
  assert.equal(view.completed, false);
});

test('unknown or malformed deferred summaries never become zero or apparent completion', () => {
  const ready = snapshot({ state: 'COMPLETED', discoveryComplete: true, totalFiles: 12, verifiedFiles: 12,
    totalBytes: 8192, verifiedBytes: 8192, waitingFiles: 0 });
  for (const deferred of [
    { available: false, deferredFiles: null, reasons: [], nextRetryAt: null },
    { available: true, deferredFiles: 1, reasons: [], nextRetryAt: null },
    { available: true, deferredFiles: 1, reasons: [{ reasonCode: 'private-unknown-code', files: 1, nextRetryAt: null }], nextRetryAt: null }
  ]) {
    const view = buildProjectIngestionProgress({ ...ready, deferred });
    assert.equal(view.deferred.files, null);
    assert.equal(view.deferred.notice, '暂缓处理数量待确认');
    assert.deepEqual(view.deferred.reasons, []);
    assert.equal(view.completed, false);
  }
});

test('discovery with an unknown denominator never presents a percentage or completion', () => {
  const view = buildProjectIngestionProgress(snapshot());
  assert.equal(view.valid, true);
  assert.equal(view.files.percentage, null);
  assert.equal(view.files.percentageLabel, '总量待确认');
  assert.equal(view.bytes.percentage, null);
  assert.equal(view.completed, false);
  assert.equal(view.discoveryText, '正在清点目录，已发现 12 个条目');
});

test('known totals use only verified files and bytes, keeping failed items in the denominator', () => {
  const view = buildProjectIngestionProgress(snapshot({
    phase: 'OBJECTIFYING', discoveryComplete: true,
    discoveredFiles: 10, totalFiles: 10, verifiedFiles: 6,
    discoveredBytes: 1000, totalBytes: 1000, verifiedBytes: 250,
    waitingFiles: 2, failedFiles: 2
  }));
  assert.equal(view.files.percentage, 60);
  assert.equal(view.files.percentageLabel, '60%');
  assert.equal(view.bytes.percentage, 25);
  assert.equal(view.completed, false);
});

test('completion requires final server state, a complete inventory and every file and byte verified', () => {
  const ready = snapshot({
    state: 'COMPLETED', phase: 'COMPLETED', discoveryComplete: true,
    totalFiles: 12, verifiedFiles: 12, totalBytes: 8192, verifiedBytes: 8192,
    waitingFiles: 0
  });
  assert.equal(buildProjectIngestionProgress(ready).completed, true);
  assert.equal(buildProjectIngestionProgress({ ...ready, state: 'RUNNING' }).completed, false);
  assert.equal(buildProjectIngestionProgress({ ...ready, verifiedBytes: 8000 }).completed, false);
  assert.equal(buildProjectIngestionProgress({ ...ready, discoveryComplete: false }).completed, false);
  assert.equal(buildProjectIngestionProgress({ ...ready, failedFiles: 1 }).completed, false);
});

test('invalid counters are rejected rather than clamped into apparent completion', () => {
  const normal = snapshot({
    discoveryComplete: true, totalFiles: 12, totalBytes: 8192, waitingFiles: 0
  });
  for (const patch of [
    { verifiedFiles: -1 }, { verifiedFiles: 13 }, { verifiedFiles: Number.NaN },
    { totalFiles: Number.POSITIVE_INFINITY }, { totalFiles: Number.MAX_SAFE_INTEGER + 1 },
    { verifiedBytes: 8193 }, { waitingFiles: 13 }, { failedFiles: -1 },
    { excludedFiles: 0.5 }, { discoveredBytes: -1 },
    { verifiedFiles: 10, waitingFiles: 2, failedFiles: 1 }
  ]) {
    const view = buildProjectIngestionProgress({ ...normal, ...patch });
    assert.equal(view.valid, false, JSON.stringify(patch));
    assert.equal(view.completed, false);
    assert.equal(view.files.percentage, null);
    assert.equal(view.files.percentageLabel, '进度待核对');
    assert.equal(view.bytes.percentage, null);
  }
});

test('empty directories and zero-byte files have distinct truthful progress', () => {
  const empty = snapshot({
    state: 'COMPLETED', phase: 'COMPLETED', discoveryComplete: true,
    discoveredFiles: 0, totalFiles: 0, verifiedFiles: 0,
    discoveredBytes: 0, totalBytes: 0, verifiedBytes: 0, waitingFiles: 0, excludedFiles: 0
  });
  const emptyView = buildProjectIngestionProgress(empty);
  assert.equal(emptyView.completed, true);
  assert.equal(emptyView.empty, true);
  assert.equal(emptyView.files.percentageLabel, '本轮无文件');
  assert.equal(emptyView.files.percentage, null);
  assert.equal(emptyView.discoveryText, '扫描完成，目录为空');
  const zeroByteView = buildProjectIngestionProgress({
    ...empty, state: 'RUNNING', discoveredFiles: 2, totalFiles: 2, verifiedFiles: 1
  });
  assert.equal(zeroByteView.empty, false);
  assert.equal(zeroByteView.files.percentage, 50);
  assert.equal(zeroByteView.files.percentageLabel, '50%');
  assert.equal(zeroByteView.bytes.percentage, null);
  assert.equal(zeroByteView.bytes.description, '本轮文件均为 0 B，以文件数核对进度');
  assert.equal(zeroByteView.completed, false);
});

test('an inventory containing only an empty child directory is known zero only after discovery completes', () => {
  const emptyChild = snapshot({
    state: 'COMPLETED', discoveryComplete: true, discoveredFiles: 1,
    totalFiles: 0, verifiedFiles: 0, discoveredBytes: 0,
    totalBytes: 0, verifiedBytes: 0, waitingFiles: 0, excludedFiles: 0
  });
  const view = buildProjectIngestionProgress(emptyChild);
  assert.equal(view.valid, true);
  assert.equal(view.completed, true);
  assert.equal(view.files.percentageLabel, '本轮无文件');
  assert.equal(view.files.percentage, null);
  const pending = buildProjectIngestionProgress({ ...emptyChild, discoveryComplete: false });
  assert.equal(pending.files.percentageLabel, '总量待确认');
  assert.equal(pending.files.percentage, null);
  assert.equal(pending.completed, false);
});

test('stale snapshots retain measured counts but clearly label the information as not current', () => {
  const view = buildProjectIngestionProgress(snapshot({
    discoveryComplete: true, totalFiles: 12, verifiedFiles: 3,
    totalBytes: 8192, verifiedBytes: 4096, waitingFiles: 9
  }), { stale: true, loadError: '连接暂时中断' });
  assert.equal(view.files.percentage, 25);
  assert.equal(view.files.percentageLabel, '25%');
  assert.equal(view.bytes.percentage, 50);
  assert.equal(view.stale, true);
  assert.equal(view.notice, '状态尚未更新，以下为最近一次已确认的进度。连接暂时中断');
  assert.equal(view.tone, 'warning');
});

test('a stale known-zero result retains its measured label together with the explicit stale warning', () => {
  const empty = snapshot({
    state: 'COMPLETED', discoveryComplete: true, discoveredFiles: 0,
    totalFiles: 0, verifiedFiles: 0, discoveredBytes: 0,
    totalBytes: 0, verifiedBytes: 0, waitingFiles: 0, excludedFiles: 0
  });
  const view = buildProjectIngestionProgress(empty, { stale: true, loadError: '连接暂时中断' });
  assert.equal(view.files.percentageLabel, '本轮无文件');
  assert.equal(view.files.percentage, null);
  assert.equal(view.stale, true);
  assert.equal(view.tone, 'warning');
  assert.equal(view.notice, '状态尚未更新，以下为最近一次已确认的进度。连接暂时中断');
  const invalid = buildProjectIngestionProgress({ ...empty, totalBytes: 1 }, { stale: true });
  assert.equal(invalid.valid, false);
  assert.equal(invalid.files.percentageLabel, '进度待核对');
  assert.equal(invalid.files.percentage, null);
});

test('state labels distinguish pausing, paused, dependency blocks and incomplete completion claims', () => {
  assert.equal(buildProjectIngestionProgress(snapshot({ state: 'PAUSING' })).stateLabel, '正在暂停');
  assert.equal(buildProjectIngestionProgress(snapshot({ state: 'PAUSED' })).stateLabel, '已暂停');
  assert.equal(buildProjectIngestionProgress(snapshot({ state: 'BLOCKED' })).stateLabel, '等待恢复');
  assert.equal(buildProjectIngestionProgress(snapshot({ state: 'COMPLETED' })).stateLabel, '等待结果确认');
  assert.equal(buildProjectIngestionProgress(snapshot({ state: 'SOMETHING_NEW' })).stateLabel, '状态待确认');
});

test('missing or contradictory completed inventory totals cannot be presented as a valid measured snapshot', () => {
  for (const patch of [
    { discoveryComplete: true, totalFiles: null, totalBytes: 8192 },
    { discoveryComplete: true, totalFiles: 12, totalBytes: null },
    { discoveryComplete: true, totalFiles: 0, totalBytes: 8192, waitingFiles: 0 },
    { discoveredFiles: 1, verifiedFiles: 2, waitingFiles: 0 },
    { discoveredBytes: 8, verifiedBytes: 9, waitingFiles: 0 }
  ]) {
    const view = buildProjectIngestionProgress(snapshot(patch));
    assert.equal(view.valid, false, JSON.stringify(patch));
    assert.equal(view.files.percentage, null);
    assert.equal(view.completed, false);
  }
});

test('excluded-only inventory is disclosed instead of labelled as an empty folder', () => {
  const view = buildProjectIngestionProgress(snapshot({
    state: 'COMPLETED', discoveryComplete: true, discoveredFiles: 2,
    totalFiles: 0, verifiedFiles: 0, discoveredBytes: 0,
    totalBytes: 0, verifiedBytes: 0, waitingFiles: 0, excludedFiles: 2
  }));
  assert.equal(view.empty, false);
  assert.equal(view.files.percentageLabel, '本轮无文件');
  assert.equal(view.discoveryText, '扫描完成，本轮没有待接入文件；已按规则排除 2 个');
});

test('display descriptions preserve distinct file and byte measurements without rounding unfinished work to 100%', () => {
  const view = buildProjectIngestionProgress(snapshot({
    projectId: 'project_opaque', discoveryComplete: true, discoveredFiles: 10000,
    totalFiles: 10000, verifiedFiles: 9999, waitingFiles: 1,
    discoveredBytes: 2048, totalBytes: 2048, verifiedBytes: 1024
  }));
  assert.equal(view.files.percentage, 99.9);
  assert.equal(view.files.percentageLabel, '99.9%');
  assert.equal(view.files.description, '已验证可用 9,999 / 10,000 个文件');
  assert.equal(view.bytes.percentage, 50);
  assert.equal(view.bytes.description, '已验证 1 KiB / 2 KiB');
  assert.equal(view.completed, false);
});

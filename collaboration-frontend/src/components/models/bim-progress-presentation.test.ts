import assert from 'node:assert/strict';
import test from 'node:test';

import { presentBimConversionProgress } from './bim-progress-presentation';

test('presents a persisted basis-point snapshot as real determinate progress', () => {
  const presentation = presentBimConversionProgress({
    state: 'RUNNING',
    phase: 'CONVERTING',
    progressBasisPoints: 3850,
    completedUnits: 4081,
    totalUnits: 5667,
    progressUpdatedAt: '2026-08-20T09:59:58.000Z'
  }, Date.parse('2026-08-20T10:00:00.000Z'));

  assert.deepEqual(presentation, {
    phase: 'CONVERTING',
    label: '正在生成轻量化几何包',
    determinate: true,
    percent: 38.5,
    detail: '4,081 / 5,667',
    freshness: 'FRESH',
    updatedAt: '2026-08-20T09:59:58.000Z'
  });
});

test('derives progress only from a valid real numerator and denominator', () => {
  const presentation = presentBimConversionProgress({
    state: 'RUNNING',
    phase: 'UPLOADING_ARTIFACTS',
    loadedBytes: 1_700_000,
    totalBytes: 4_400_000,
    progressUpdatedAt: '2026-08-20T10:00:00.000Z'
  }, Date.parse('2026-08-20T10:00:03.000Z'));

  assert.equal(presentation.determinate, true);
  assert.equal(presentation.percent, 38.64);
  assert.equal(presentation.detail, '1.62 MB / 4.20 MB');
});

test('never invents a percentage when the backend only knows the phase', () => {
  const presentation = presentBimConversionProgress({
    state: 'RUNNING',
    phase: 'VALIDATING',
    progressUpdatedAt: '2026-08-20T09:59:50.000Z'
  }, Date.parse('2026-08-20T10:00:00.000Z'));

  assert.equal(presentation.label, '正在校验转换结果');
  assert.equal(presentation.determinate, false);
  assert.equal(presentation.percent, null);
  assert.equal(presentation.detail, '仍在处理');
  assert.equal(presentation.freshness, 'PROCESSING');
});

test('marks progress stale only when the backend supplies a stale threshold', () => {
  const presentation = presentBimConversionProgress({
    state: 'RUNNING',
    phase: 'CONVERTING',
    progressUpdatedAt: '2026-08-20T09:59:30.000Z',
    progressStaleAfterMs: 20_000
  }, Date.parse('2026-08-20T10:00:00.000Z'));

  assert.equal(presentation.freshness, 'STALE');
  assert.equal(presentation.detail, '进度暂未更新，任务状态仍由服务器确认');
});

test('rejects malformed counters instead of turning them into a fake percentage', () => {
  const presentation = presentBimConversionProgress({
    state: 'RUNNING',
    phase: 'CONVERTING',
    progressBasisPoints: 20_000,
    completedUnits: 9,
    totalUnits: 3,
    loadedBytes: -1,
    totalBytes: 0
  }, Date.parse('2026-08-20T10:00:00.000Z'));

  assert.equal(presentation.determinate, false);
  assert.equal(presentation.percent, null);
  assert.equal(presentation.detail, '正在读取最新进度');
});

test('shows an active conversion without a percentage before the worker reports a phase', () => {
  const presentation = presentBimConversionProgress({ state: 'RUNNING', phase: null });
  assert.equal(presentation.phase, 'RUNNING');
  assert.equal(presentation.label, '正在转换模型');
  assert.equal(presentation.determinate, false);
  assert.equal(presentation.percent, null);
});

test('uses QUEUED as a truthful fallback phase for older responses', () => {
  const presentation = presentBimConversionProgress({ state: 'QUEUED' }, 0);

  assert.equal(presentation.phase, 'QUEUED');
  assert.equal(presentation.label, '等待轻量化 Worker 领取');
  assert.equal(presentation.determinate, false);
});

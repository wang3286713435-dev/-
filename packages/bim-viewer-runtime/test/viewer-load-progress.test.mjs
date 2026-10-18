import assert from 'node:assert/strict';
import test from 'node:test';

import {
  applyViewerLoadProgress,
  createViewerLoadProgressState,
  presentViewerLoadProgress,
} from '../src/viewer-load-progress.mjs';

test('advances one Viewer load generation without accepting stale or regressive events', () => {
  const initial = createViewerLoadProgressState(7);
  const downloading = applyViewerLoadProgress(initial, {
    generation: 7,
    phase: 'DOWNLOADING_GEOMETRY',
    loadedBytes: 512,
    totalBytes: 1_024,
    progressUpdatedAt: '2026-08-20T10:00:00.000Z',
  });
  const stale = applyViewerLoadProgress(downloading, {
    generation: 6,
    phase: 'READY',
    progressUpdatedAt: '2026-08-20T10:00:01.000Z',
  });
  const regressive = applyViewerLoadProgress(stale, {
    generation: 7,
    phase: 'CREATING_SESSION',
    progressUpdatedAt: '2026-08-20T10:00:02.000Z',
  });

  assert.deepEqual(downloading, {
    generation: 7,
    phase: 'DOWNLOADING_GEOMETRY',
    progressBasisPoints: 5_000,
    loadedBytes: 512,
    totalBytes: 1_024,
    completedUnits: null,
    totalUnits: null,
    progressUpdatedAt: '2026-08-20T10:00:00.000Z',
    terminal: false,
  });
  assert.equal(stale, downloading);
  assert.equal(regressive, downloading);
});

test('does not invent a percentage or move backwards when the total is unknown', () => {
  const initial = createViewerLoadProgressState(8);
  const unknownTotal = applyViewerLoadProgress(initial, {
    generation: 8,
    phase: 'DOWNLOADING_GEOMETRY',
    loadedBytes: 768,
    progressUpdatedAt: '2026-08-20T10:01:00.000Z',
  });
  const knownTotal = applyViewerLoadProgress(unknownTotal, {
    generation: 8,
    phase: 'DOWNLOADING_GEOMETRY',
    loadedBytes: 800,
    totalBytes: 1_000,
    progressUpdatedAt: '2026-08-20T10:01:01.000Z',
  });
  const regressiveBytes = applyViewerLoadProgress(knownTotal, {
    generation: 8,
    phase: 'DOWNLOADING_GEOMETRY',
    loadedBytes: 600,
    totalBytes: 1_000,
    progressUpdatedAt: '2026-08-20T10:01:02.000Z',
  });

  assert.equal(unknownTotal.progressBasisPoints, null);
  assert.equal(knownTotal.progressBasisPoints, 8_000);
  assert.equal(regressiveBytes, knownTotal);
});

test('presents real byte progress and keeps an unknown-total phase indeterminate', () => {
  const known = presentViewerLoadProgress({
    ...createViewerLoadProgressState(9),
    phase: 'DOWNLOADING_GEOMETRY',
    progressBasisPoints: 2_500,
    loadedBytes: 1_048_576,
    totalBytes: 4_194_304,
  });
  const unknown = presentViewerLoadProgress({
    ...createViewerLoadProgressState(9),
    phase: 'PARSING_COMPONENTS',
  });

  assert.deepEqual(known, {
    label: '正在下载几何包',
    detail: '1.00 MB / 4.00 MB · 25%',
    progressBasisPoints: 2_500,
    terminal: false,
  });
  assert.deepEqual(unknown, {
    label: '正在解析模型构件',
    detail: '正在读取真实解析进度',
    progressBasisPoints: null,
    terminal: false,
  });
});

import assert from 'node:assert/strict';
import test from 'node:test';
import type { OverlayCandidateItem } from '@/api/project-overlays';
import {
  formatCandidateFullTooltip,
  matchesOverlayCandidate
} from './overlay-candidate-filter';

function makeCandidate(overrides: Partial<OverlayCandidateItem> = {}): OverlayCandidateItem {
  return {
    fileId: 'file-1',
    name: '2020-440300-73-01-014785_深圳中能高重复频率X射线自由电子激光项目_高频束流测试大厅_S(6).ifc',
    directoryPath: '02-结构',
    versionLabel: 'V1',
    sizeBytes: 34_300_000,
    disciplineCode: 'STRUCTURE',
    disciplineName: '结构',
    storeyLabel: 'F2',
    lightweightState: 'READY',
    cosReady: true,
    progressPercent: 100,
    stageMessage: 'COS 就绪',
    updatedAt: '2026-12-25T07:02:29Z',
    ...overrides
  };
}

test('fuzzy and multi-token search matches Chinese name, discipline, storey, and compact suffix', () => {
  const item = makeCandidate();
  assert.equal(matchesOverlayCandidate(item, '大厅 结构', '', 'ALL'), true);
  assert.equal(matchesOverlayCandidate(item, 's6 ifc', '', 'ALL'), true);
  assert.equal(matchesOverlayCandidate(item, 'F2 束流', '', 'ALL'), true);
  assert.equal(matchesOverlayCandidate(item, '暖通', '', 'ALL'), false);
});

test('discipline and lightweight status filters work cleanly together', () => {
  const readyStruct = makeCandidate({ lightweightState: 'READY', disciplineCode: 'STRUCTURE' });
  const unreadyMep = makeCandidate({
    fileId: 'file-2',
    name: '福城南-B2-MEP(20261102).ifc',
    disciplineCode: 'GENERAL',
    disciplineName: '综合',
    storeyLabel: 'B2',
    lightweightState: 'NOT_LIGHTWEIGHTED',
    cosReady: false
  });
  const unclassified = makeCandidate({
    fileId: 'file-3',
    name: 'custom-model.ifc',
    disciplineCode: null,
    disciplineName: null,
    lightweightState: 'FAILED',
    cosReady: false
  });

  assert.equal(matchesOverlayCandidate(readyStruct, '', 'STRUCTURE', 'READY'), true);
  assert.equal(matchesOverlayCandidate(readyStruct, '', 'STRUCTURE', 'NEEDS_LIGHTWEIGHT'), false);
  assert.equal(matchesOverlayCandidate(unreadyMep, 'b2mep', 'GENERAL', 'NEEDS_LIGHTWEIGHT'), true);
  assert.equal(matchesOverlayCandidate(unclassified, '', '__UNCLASSIFIED__', 'NEEDS_LIGHTWEIGHT'), true);
  assert.equal(matchesOverlayCandidate(readyStruct, '', '__UNCLASSIFIED__', 'ALL'), false);
});

test('full tooltip includes complete untruncated filename and metadata', () => {
  const item = makeCandidate();
  const tip = formatCandidateFullTooltip(item);
  assert.ok(tip.includes(item.name));
  assert.ok(tip.includes('专业：结构'));
  assert.ok(tip.includes('目录：02-结构'));
  assert.ok(tip.includes('.ifc'));
});

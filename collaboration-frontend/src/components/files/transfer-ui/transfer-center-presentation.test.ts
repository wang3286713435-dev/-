import assert from 'node:assert/strict';
import test from 'node:test';

import { describeUploadRing, downloadStateLabel, isUploadPending } from './transfer-center-presentation';

test('the collapsed upload ring follows the oldest active file and does not show a completed percentage while verifying', () => {
  const queued = { id: 'q', name: '排队.ifc', status: 'QUEUED' as const };
  const first = { id: 'a', name: '首件.ifc', status: 'UPLOADING' as const, progress: 41 };
  const second = { id: 'b', name: '次件.ifc', status: 'UPLOADING' as const, progress: 82 };
  assert.deepEqual(describeUploadRing([queued, first, second]), {
    kind: 'progress', value: 41, label: '首件.ifc 上传 41%'
  });
  assert.deepEqual(describeUploadRing([{ ...first, status: 'VERIFYING', progress: 100 }]), {
    kind: 'pending', label: '首件.ifc 正在确认'
  });
});

test('a native download handoff is named as handoff, never as finished', () => {
  assert.equal(downloadStateLabel('PREPARING'), '准备下载');
  assert.equal(downloadStateLabel('HANDED_OFF'), '已交给浏览器');
  assert.equal(downloadStateLabel('FAILED'), '准备失败');
});

test('non-retriable version readback remains visible without counting as an active upload', () => {
  const row = { id: 'a', name: '报告.pdf' };
  assert.equal(isUploadPending({ ...row, status: 'VERIFY_PENDING' }), false);
  assert.equal(isUploadPending({ ...row, status: 'AWAITING_CONFIRMATION', canRetry: false }), false);
  assert.equal(isUploadPending({ ...row, status: 'AWAITING_CONFIRMATION', canRetry: true }), true);
  assert.equal(isUploadPending({ ...row, status: 'QUEUED' }), true);
});

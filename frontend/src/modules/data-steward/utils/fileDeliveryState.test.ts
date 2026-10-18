import assert from 'node:assert/strict';
import test from 'node:test';

import { describeFileDeliveryPreparation } from './fileDeliveryState.ts';

test('describes a queued cache preparation as a truthful background task', () => {
  assert.deepEqual(
    describeFileDeliveryPreparation({
      state: 'QUEUED',
      cacheHit: false,
      uploadedBytes: 0,
      totalBytes: 10_000,
      progressPercent: 0,
      errorCode: null
    }),
    {
      tone: 'info',
      title: '正在排队准备高速缓存',
      description: '可以关闭窗口，准备完成后再生成安全分享链接。',
      progressPercent: 0,
      ready: false,
      retryable: false
    }
  );
});

test('describes an uploading preparation with bounded progress', () => {
  assert.deepEqual(
    describeFileDeliveryPreparation({
      state: 'UPLOADING',
      cacheHit: false,
      uploadedBytes: 7_000,
      totalBytes: 10_000,
      progressPercent: 70,
      errorCode: null
    }),
    {
      tone: 'info',
      title: '正在上传至高速缓存',
      description: '上传完成后会自动校验文件完整性。',
      progressPercent: 70,
      ready: false,
      retryable: false
    }
  );
});

test('describes a cache hit as immediately shareable', () => {
  assert.deepEqual(
    describeFileDeliveryPreparation({
      state: 'READY',
      cacheHit: true,
      uploadedBytes: 10_000,
      totalBytes: 10_000,
      progressPercent: 100,
      errorCode: null
    }),
    {
      tone: 'success',
      title: '高速缓存已就绪',
      description: '文件已命中云端缓存，可以立即生成分享链接。',
      progressPercent: 100,
      ready: true,
      retryable: false
    }
  );
});

test('turns a failed cache upload into an actionable retry state', () => {
  assert.deepEqual(
    describeFileDeliveryPreparation({
      state: 'FAILED',
      cacheHit: false,
      uploadedBytes: 2_000,
      totalBytes: 10_000,
      progressPercent: 20,
      errorCode: 'CACHE_UPLOAD_FAILED'
    }),
    {
      tone: 'danger',
      title: '高速缓存准备失败',
      description: '云端传输暂时失败，请稍后重试。',
      progressPercent: 20,
      ready: false,
      retryable: true
    }
  );
});

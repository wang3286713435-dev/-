import assert from 'node:assert/strict';
import test from 'node:test';
import { ApiError } from '@/lib/api';
import { waitForOfficePreview } from './office-preview-wait';

test('waits only for an accepted Office job and returns its eventual fixed-revision ticket', async () => {
  let calls = 0;
  const delays: number[] = [];
  const ticket = { revisionId: 'revision-a', contentPath: '/controlled/pdf' };
  const result = await waitForOfficePreview(async () => {
    if (++calls < 3) throw new ApiError('OFFICE_PREVIEW_PROCESSING', '处理中', '', undefined, 202);
    return ticket;
  }, { isCurrent: () => true, sleep: async (milliseconds) => { delays.push(milliseconds); } });
  assert.equal(result, ticket);
  assert.equal(calls, 3);
  assert.deepEqual(delays, [2000, 4000]);
});

test('permission, failed conversion and network errors are never polled', async () => {
  for (const error of [
    new ApiError('FORBIDDEN', '禁止', '', undefined, 403),
    new ApiError('OFFICE_PREVIEW_FAILED', '转换失败', '', undefined, 409),
    new ApiError('OFFICE_PREVIEW_PROCESSING', '异常状态', '', undefined, 503),
    new TypeError('network unavailable')
  ]) {
    let calls = 0;
    await assert.rejects(waitForOfficePreview(async () => { calls += 1; throw error; },
      { isCurrent: () => true }), (actual) => actual === error);
    assert.equal(calls, 1);
  }
});

test('project replacement during a delay or a late ticket invalidates the captured request', async () => {
  let current = true;
  let calls = 0;
  const result = await waitForOfficePreview(async () => {
    calls += 1;
    throw new ApiError('OFFICE_PREVIEW_PROCESSING', '处理中', '', undefined, 202);
  }, { isCurrent: () => current, sleep: async () => { current = false; } });
  assert.equal(result, null);
  assert.equal(calls, 1);
  current = true;
  assert.equal(await waitForOfficePreview(async () => {
    current = false;
    return { contentPath: '/old-project/pdf' };
  }, { isCurrent: () => current }), null);
});

test('unfixed current versions are not retried and pending requests remain bounded', async () => {
  let calls = 0;
  const request = async () => {
    calls += 1;
    throw new ApiError('OFFICE_PREVIEW_PROCESSING', '处理中', '', undefined, 202);
  };
  await assert.rejects(waitForOfficePreview(request, {
    isCurrent: () => true, canRetry: false, sleep: async () => {}
  }), { code: 'OFFICE_PREVIEW_PROCESSING' });
  assert.equal(calls, 1);
  calls = 0;
  await assert.rejects(waitForOfficePreview(request, {
    isCurrent: () => true, sleep: async () => {}
  }), { code: 'OFFICE_PREVIEW_PROCESSING', message: '预览仍在生成，请稍后重新打开。' });
  assert.equal(calls, 20);
});

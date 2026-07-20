import assert from 'node:assert/strict';
import test from 'node:test';

import { ApiError, collaborationHeaders, unwrapApiResponse } from './api';

test('unwrapApiResponse returns data only for an OK response', () => {
  assert.deepEqual(
    unwrapApiResponse<{ projectId: number }>({
      code: 'OK',
      message: 'success',
      data: { projectId: 503 },
      traceId: 'trace-1',
      timestamp: '2026-07-13T00:00:00Z'
    }),
    { projectId: 503 }
  );
});

test('collaborationHeaders uses only the project workspace session header', () => {
  const headers = collaborationHeaders('project-session-503');
  assert.equal(headers.get('X-Collaboration-Session'), 'project-session-503');
  assert.equal(headers.get('Authorization'), null);
  assert.equal(headers.get('Content-Type'), 'application/json');
});

test('unwrapApiResponse preserves the backend error code and trace id', () => {
  assert.throws(
    () =>
      unwrapApiResponse({
        code: 'COLLAB_SESSION_EXPIRED',
        message: '项目会话已过期',
        data: null,
        traceId: 'trace-expired',
        timestamp: '2026-07-13T00:00:00Z'
      }),
    (error: unknown) =>
      error instanceof ApiError &&
      error.code === 'COLLAB_SESSION_EXPIRED' &&
      error.traceId === 'trace-expired' &&
      error.message === '项目会话已过期'
  );
});

test('ApiError preserves optional response data for an atomic 409 conflict', () => {
  const latest = {
    projectId: 503,
    rowVersion: 8,
    budgetAmount: '1200000.00'
  };

  assert.throws(
    () =>
      unwrapApiResponse({
        code: 'COLLAB_BUSINESS_VERSION_CONFLICT',
        message: '经营数据已被其他负责人修改',
        data: latest,
        traceId: 'trace-business-conflict',
        timestamp: '2026-07-20T00:00:00Z'
      }),
    (error: unknown) => {
      assert.ok(error instanceof ApiError);
      assert.deepEqual(
        (error as ApiError & { data?: unknown }).data,
        latest
      );
      return true;
    }
  );
});

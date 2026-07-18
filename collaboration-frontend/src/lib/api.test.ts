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

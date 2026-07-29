import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createFileDownloadTicket,
  createFilePreviewTicket,
  createFileVersionDownloadTicket,
  createFileVersionPreviewTicket,
  listProjectFiles
} from './files';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace: ActiveCollaborationWorkspace = new Proxy({
  projectId: 503,
  projectName: 'C 塔项目',
  roleCode: 'PARTICIPANT',
  roleName: '项目员工',
  targetPath: '/p/503/files',
  expiresAt: '2099-07-20T00:00:00Z'
}, {
  get(target, property, receiver) {
    assert.notEqual(property, 'token');
    assert.notEqual(property, 'sessionToken');
    return Reflect.get(target, property, receiver);
  }
});

test('project file list derives path from public workspace state and uses the Cookie session', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: [{
        fileId: 81,
        originalName: '结构模型.rvt',
        fileKind: 'MODEL',
        mimeType: 'application/octet-stream',
        sizeBytes: 1024,
        currentRevisionId: 1001
      }],
      traceId: 'trace-files',
      timestamp: '2026-07-20T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const files = await listProjectFiles(workspace, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/files');
  assert.equal(capturedInit?.method ?? 'GET', 'GET');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(
    new Headers(capturedInit?.headers).get('X-Collaboration-Session'),
    null
  );
  assert.equal(files[0]?.currentRevisionId, 1001);
});

test('current file preview ticket stays project-scoped and uses Cookie plus client-managed CSRF', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        handle: 'opaque-preview-handle',
        expiresAt: '2026-07-20T00:05:00Z'
      },
      traceId: 'trace-file-preview',
      timestamp: '2026-07-20T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const ticket = await createFilePreviewTicket(workspace, 81, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/files/81/preview-tickets'
  );
  assert.equal(capturedInit?.method, 'POST');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(
    new Headers(capturedInit?.headers).get('X-Collaboration-Session'),
    null
  );
  assert.equal(capturedInit?.body, undefined);
  assert.equal(ticket.handle, 'opaque-preview-handle');
});

test('current file download ticket uses the frozen project and file path', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const fetcher: typeof fetch = async (input) => {
    capturedInput = input;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        handle: 'opaque-download-handle',
        expiresAt: '2026-07-20T00:05:00Z'
      },
      traceId: 'trace-file-download',
      timestamp: '2026-07-20T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await createFileDownloadTicket(workspace, 81, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/files/81/download-tickets'
  );
});

test('historical file preview ticket includes the immutable revision in the path', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const fetcher: typeof fetch = async (input) => {
    capturedInput = input;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        handle: 'opaque-revision-preview',
        expiresAt: '2026-07-20T00:05:00Z'
      },
      traceId: 'trace-revision-preview',
      timestamp: '2026-07-20T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await createFileVersionPreviewTicket(workspace, 81, 1001, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/files/81/versions/1001/preview-tickets'
  );
});

test('historical file download ticket includes the immutable revision in the path', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const fetcher: typeof fetch = async (input) => {
    capturedInput = input;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        handle: 'opaque-revision-download',
        expiresAt: '2026-07-20T00:05:00Z'
      },
      traceId: 'trace-revision-download',
      timestamp: '2026-07-20T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  await createFileVersionDownloadTicket(workspace, 81, 1001, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/files/81/versions/1001/download-tickets'
  );
});

import assert from 'node:assert/strict';
import test from 'node:test';

import { UnifiedFileVersionUploadController } from './file-version-upload-controller';
import type { UnifiedFileCommandPort } from '@/api/unified-file-command-port';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace = {
  projectId: 503,
  projectName: '测试项目',
  roleCode: 'PROJECT_OWNER',
  roleName: '项目负责人',
  targetPath: '/p/503/files',
  expiresAt: '2099-01-01T00:00:00Z'
} satisfies ActiveCollaborationWorkspace;

test('one ordinary file version hashes, prepares, chunks and finalizes through the shared upload session', async () => {
  const requests: unknown[] = [];
  const port = {
    prepareVersionUpload: async (_workspace: unknown, fileId: string, request: unknown) => {
      requests.push({ fileId, request });
      return {
        sessionId: 'ufs_version',
        projectId: '503',
        state: 'UPLOADING',
        expiresAt: '2099-01-01T01:00:00Z',
        entries: [{
          entryOrdinal: 1,
          requestedRelativePath: '',
          originalName: '说明-v2.pdf',
          contentType: 'application/pdf',
          state: 'UPLOADING',
          sizeBytes: 8,
          chunkSizeBytes: 4,
          partCount: 2,
          receivedPartNumbers: [],
          targetDirectoryId: 'ldh_root'
        }]
      };
    },
    uploadPart: async (_workspace: unknown, _sessionId: string, _ordinal: number, part: number, body: Blob) => ({
      partNumber: part,
      receivedBytes: body.size,
      idempotent: false,
      state: 'UPLOADING'
    }),
    finalizeUpload: async () => ({
      entryOrdinal: 1,
      requestedRelativePath: '',
      originalName: '说明-v2.pdf',
      contentType: 'application/pdf',
      state: 'AVAILABLE',
      sizeBytes: 8,
      chunkSizeBytes: 4,
      partCount: 2,
      receivedPartNumbers: [1, 2],
      targetDirectoryId: 'ldh_root'
    })
  } as unknown as UnifiedFileCommandPort;
  const controller = new UnifiedFileVersionUploadController(port, {
    hashBlob: async (blob) => `hash-${blob.size}`,
    createIdempotencyKey: () => 'version-upload-key'
  });

  await controller.start(
    workspace,
    'lfh_file',
    6,
    new File(['12345678'], '说明-v2.pdf', { type: 'application/pdf' })
  );

  assert.deepEqual(requests, [{
    fileId: 'lfh_file',
    request: {
      expectedFileRowVersion: 6,
      contentType: 'application/pdf',
      declaredSizeBytes: 8,
      declaredChecksum: 'hash-8'
    }
  }]);
  assert.equal(controller.state, 'AVAILABLE');
  assert.equal(controller.progress, 100);
});

test('model source versions remain fail-closed in the ordinary version uploader', async () => {
  const controller = new UnifiedFileVersionUploadController({} as UnifiedFileCommandPort);
  await assert.rejects(
    controller.start(
      workspace,
      'lfh_model',
      1,
      new File(['ifc'], '模型.ifc', { type: 'application/octet-stream' })
    ),
    /模型预览/
  );
});

test('temporary model grant allows uploading a new IFC version through the shared upload session', async () => {
  const partOptions: unknown[] = [];
  const port = {
    prepareVersionUpload: async () => ({
      sessionId: 'ufs_ifc_v2',
      projectId: '503',
      state: 'UPLOADING',
      expiresAt: '2099-01-01T01:00:00Z',
      entries: [{
        entryOrdinal: 1,
        requestedRelativePath: '',
        originalName: '模型.ifc',
        contentType: 'application/octet-stream',
        state: 'UPLOADING',
        sizeBytes: 4,
        chunkSizeBytes: 4,
        partCount: 1,
        receivedPartNumbers: [],
        targetDirectoryId: 'ldh_root'
      }]
    }),
    uploadPart: async (
      _w: unknown, _s: unknown, _o: unknown, _p: unknown, body: Blob,
      _c: unknown, _t: unknown, _sig: unknown, _prog: unknown, opts: unknown
    ) => {
      partOptions.push(opts);
      return { partNumber: 1, receivedBytes: body.size, idempotent: false, state: 'UPLOADING' };
    },
    finalizeUpload: async () => ({
      entryOrdinal: 1,
      requestedRelativePath: '',
      originalName: '模型.ifc',
      contentType: 'application/octet-stream',
      state: 'AVAILABLE',
      sizeBytes: 4,
      chunkSizeBytes: 4,
      partCount: 1,
      receivedPartNumbers: [1],
      targetDirectoryId: 'ldh_root'
    })
  } as unknown as UnifiedFileCommandPort;
  const controller = new UnifiedFileVersionUploadController(port, { hashBlob: async () => 'hash-4' });
  await controller.start(
    workspace,
    'lfh_model',
    2,
    new File(['data'], '模型.ifc', { type: 'application/octet-stream' }),
    'ldh_root',
    { projectId: 503, modelUploadFormats: ['IFC'] }
  );
  assert.equal(controller.state, 'AVAILABLE');
  assert.deepEqual(partOptions, [{ requireOfficeRoute: true }]);
});

test('queued version append verifies the prepared destination before transferring bytes', async () => {
  let writes = 0;
  const port: Partial<UnifiedFileCommandPort> = {
    prepareVersionUpload: async () => ({ projectId: '503', sessionId: 'test-session', state: 'PREPARED', expiresAt: null,
      entries: [{ entryOrdinal: 1, targetDirectoryId: 'a-different-directory', originalName: '报告.pdf',
        requestedRelativePath: '', contentType: null, state: 'PREPARED', sizeBytes: 8,
        chunkSizeBytes: 4, partCount: 2, receivedPartNumbers: [], declaredChecksum: null, receivedParts: [] }] }),
    uploadPart: async () => { writes += 1; throw new Error('must not transfer'); }
  };
  const controller = new UnifiedFileVersionUploadController(port as UnifiedFileCommandPort, { hashBlob: async () => 'hash' });
  await assert.rejects(controller.start(workspace, 'lfh_file', 6, new File(['12345678'], '报告.pdf'), 'ldh_root'), /目标目录已变化/);
  assert.equal(writes, 0);
  assert.equal(controller.state, 'FAILED');
});

test('queued version append reports a lost finalize response as uncertain without writing again', async () => {
  let finalizations = 0;
  const port: Partial<UnifiedFileCommandPort> = {
    prepareVersionUpload: async () => ({ projectId: '503', sessionId: 'test-session', state: 'UPLOADING', expiresAt: null,
      entries: [{ entryOrdinal: 1, targetDirectoryId: 'ldh_root', originalName: '报告.pdf',
        requestedRelativePath: '', contentType: null, state: 'UPLOADING', sizeBytes: 8,
        chunkSizeBytes: 8, partCount: 1, receivedPartNumbers: [1], declaredChecksum: null, receivedParts: [] }] }),
    finalizeUpload: async () => { finalizations += 1; throw new TypeError('connection closed after commit'); }
  };
  const controller = new UnifiedFileVersionUploadController(port as UnifiedFileCommandPort, { hashBlob: async () => 'hash' });
  await assert.rejects(controller.start(workspace, 'lfh_file', 6, new File(['12345678'], '报告.pdf'), 'ldh_root'));
  assert.equal(finalizations, 1);
  assert.equal(controller.state, 'AWAITING_CONFIRMATION');
});

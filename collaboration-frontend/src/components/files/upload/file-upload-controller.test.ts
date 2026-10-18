import assert from 'node:assert/strict';
import test from 'node:test';

import { UnifiedFileUploadController } from './file-upload-controller';
import type { UnifiedFileCommandPort } from '@/api/unified-file-command-port';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace = {
  projectId: 503,
  projectName: '测试项目',
  roleCode: 'PROJECT_OWNER',
  roleName: '项目负责人',
  targetPath: '/p/503/files',
  expiresAt: '2099-08-16T00:00:00Z'
} satisfies ActiveCollaborationWorkspace;

function uploadSession(state = 'UPLOADING') {
  return {
    sessionId: 'ufs_test',
    projectId: '503',
    state,
    expiresAt: '2099-08-16T01:00:00Z',
    entries: [{
      entryOrdinal: 1,
      requestedRelativePath: '',
      originalName: '现场记录.pdf',
      contentType: 'application/pdf',
      state,
      sizeBytes: 8,
      chunkSizeBytes: 4,
      partCount: 2,
      receivedPartNumbers: [],
      targetDirectoryId: 'ldh_target'
    }]
  };
}

test('hashes, prepares, chunks and finalizes one file with visible progress', async () => {
  const partCalls: Array<{ part: number; checksum: string; size: number }> = [];
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async (_workspace, request) => {
      assert.deepEqual(request.entries, [{
        targetDirectoryId: 'ldh_target',
        expectedTargetRowVersion: 4,
        requestedRelativePath: '',
        originalName: '现场记录.pdf',
        contentType: 'application/pdf',
        declaredSizeBytes: 8,
        declaredChecksum: 'hash-8'
      }]);
      return uploadSession();
    },
    uploadPart: async (_workspace, _session, _entry, part, blob, checksum) => {
      partCalls.push({ part, checksum, size: blob.size });
      return { partNumber: part, receivedBytes: blob.size, idempotent: false, state: 'UPLOADING' };
    },
    finalizeUpload: async () => ({ ...uploadSession('AVAILABLE').entries[0]!, state: 'AVAILABLE' })
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, {
    hashBlob: async (blob) => `hash-${blob.size}`,
    createIdempotencyKey: () => 'upload-key'
  });
  const file = new File(['12345678'], '现场记录.pdf', { type: 'application/pdf' });

  await controller.start(workspace, 'ldh_target', 4, [file]);

  assert.deepEqual(partCalls, [
    { part: 1, checksum: 'hash-4', size: 4 },
    { part: 2, checksum: 'hash-4', size: 4 }
  ]);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
  assert.equal(controller.tasks[0]?.progress, 100);
  assert.equal(controller.running, false);
  assert.equal(controller.error, null);
});

test('preserves a folder relative path and exposes a conflict for an explicit decision', async () => {
  const decisions: string[] = [];
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async (_workspace, request) => {
      assert.equal(request.entries[0]?.requestedRelativePath, '一层/二层/记录.txt');
      return {
        ...uploadSession(),
        entries: [{
          ...uploadSession().entries[0]!,
          requestedRelativePath: '一层/二层/记录.txt',
          originalName: '记录.txt',
          sizeBytes: 4,
          partCount: 1
        }]
      };
    },
    uploadPart: async () => ({ partNumber: 1, receivedBytes: 4, idempotent: false, state: 'UPLOADING' }),
    finalizeUpload: async () => ({
      ...uploadSession().entries[0]!,
      originalName: '记录.txt',
      requestedRelativePath: '一层/二层/记录.txt',
      state: 'WAITING_FOR_CONFLICT'
    }),
    resolveUploadConflict: async (_workspace, _session, _ordinal, action) => {
      decisions.push(action);
      return {
        ...uploadSession().entries[0]!,
        originalName: '记录.txt',
        state: 'AVAILABLE'
      };
    }
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, {
    hashBlob: async (blob) => `hash-${blob.size}`
  });
  const file = new File(['1234'], '记录.txt', { type: 'text/plain' });
  Object.defineProperty(file, 'webkitRelativePath', { value: '一层/二层/记录.txt' });

  await controller.start(workspace, 'ldh_target', 1, [file]);
  assert.equal(controller.tasks[0]?.state, 'WAITING_FOR_CONFLICT');

  await controller.resolveConflict(1, 'OVERWRITE');
  assert.deepEqual(decisions, ['OVERWRITE']);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
});

test('cancelling aborts the active transfer and keeps stale completion from reviving it', async () => {
  let resolvePart!: () => void;
  const part = new Promise<void>((resolve) => { resolvePart = resolve; });
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => uploadSession(),
    uploadPart: async () => {
      await part;
      return { partNumber: 1, receivedBytes: 4, idempotent: false, state: 'UPLOADING' };
    },
    changeUploadState: async () => ({ ...uploadSession('CANCELLED'), state: 'CANCELLED' })
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, {
    hashBlob: async (blob) => `hash-${blob.size}`
  });
  const running = controller.start(
    workspace,
    'ldh_target',
    4,
    [new File(['12345678'], '现场记录.pdf')]
  );
  await Promise.resolve();
  await Promise.resolve();

  await controller.cancel();
  resolvePart();
  await running;

  assert.equal(controller.tasks[0]?.state, 'CANCELLED');
  assert.equal(controller.running, false);
});

test('pausing invalidates the active transfer without turning paused tasks into failures', async () => {
  let rejectPart!: (error: Error) => void;
  const part = new Promise<void>((_resolve, reject) => { rejectPart = reject; });
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => uploadSession(),
    uploadPart: async () => {
      await part;
      return { partNumber: 1, receivedBytes: 4, idempotent: false, state: 'UPLOADING' };
    },
    changeUploadState: async () => ({ ...uploadSession('PAUSED'), state: 'PAUSED' })
  };
  const controller = new UnifiedFileUploadController(
    port as UnifiedFileCommandPort,
    { hashBlob: async (blob) => `hash-${blob.size}` }
  );
  const running = controller.start(
    workspace,
    'ldh_target',
    4,
    [new File(['12345678'], '现场记录.pdf')]
  );
  await Promise.resolve();
  await Promise.resolve();

  const pausing = controller.pause();
  rejectPart(new DOMException('Aborted', 'AbortError'));
  await Promise.allSettled([running, pausing]);

  assert.equal(controller.tasks[0]?.state, 'PAUSED');
  assert.equal(controller.paused, true);
  assert.equal(controller.running, false);
});

test('a retry after a lost prepare response reuses the same idempotency key', async () => {
  const keys: string[] = [];
  let attempts = 0;
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async (_workspace, _request, key) => {
      keys.push(key);
      attempts += 1;
      if (attempts === 1) throw new TypeError('network interrupted');
      return uploadSession();
    },
    uploadPart: async (_workspace, _session, _entry, part, blob) => ({
      partNumber: part,
      receivedBytes: blob.size,
      idempotent: false,
      state: 'UPLOADING'
    }),
    finalizeUpload: async () => ({
      ...uploadSession('AVAILABLE').entries[0]!,
      state: 'AVAILABLE'
    })
  };
  const controller = new UnifiedFileUploadController(
    port as UnifiedFileCommandPort,
    {
      hashBlob: async (blob) => `hash-${blob.size}`,
      createIdempotencyKey: () => 'stable-upload-key'
    }
  );
  const file = new File(['12345678'], '现场记录.pdf', { type: 'application/pdf' });

  await controller.start(workspace, 'ldh_target', 4, [file]);
  assert.equal(controller.tasks[0]?.state, 'FAILED');

  await controller.retry();

  assert.deepEqual(keys, ['stable-upload-key', 'stable-upload-key']);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
  assert.equal(controller.tasks[0]?.progress, 100);
  assert.equal(controller.error, null);
});

test('BIM source files are routed away before ordinary upload prepare is called', async () => {
  let prepares = 0;
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => {
      prepares += 1;
      return uploadSession();
    }
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort);

  await assert.rejects(
    controller.start(
      workspace,
      'ldh_target',
      4,
      [new File(['ifc'], '机电模型.IFC', { type: 'application/octet-stream' })]
    ),
    /请在“模型预览”中选择模型身份/
  );

  assert.equal(prepares, 0);
  assert.deepEqual(controller.tasks, []);
});

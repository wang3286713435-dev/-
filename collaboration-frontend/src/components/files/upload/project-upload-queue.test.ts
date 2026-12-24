import assert from 'node:assert/strict';
import test from 'node:test';

import { ProjectUploadQueue, selectDropVersionTarget } from './project-upload-queue';
import type { UnifiedFileCommandPort } from '@/api/unified-file-command-port';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { FileBrowserFile, FileBrowserPage } from '@/types/file-manager';

const workspace = {
  projectId: 503,
  projectName: '测试项目',
  roleCode: 'PROJECT_OWNER',
  roleName: '项目负责人',
  targetPath: '/p/503/files',
  expiresAt: '2099-08-16T00:00:00Z'
} satisfies ActiveCollaborationWorkspace;

function queueDraft(name: string) {
  return {
    workspace,
    targetDirectoryId: 'ldh_target',
    targetDirectoryName: '施工图',
    expectedTargetRowVersion: 4,
    files: [new File(['doc'], name)]
  };
}

test('the existing scoped queue treats whole-window drop as one file per session, in drop order', async () => {
  const prepared: string[][] = [];
  const port: Partial<UnifiedFileCommandPort> = {
    async prepareUpload(_scope, request) {
      prepared.push(request.entries.map((entry) => entry.originalName));
      return { sessionId: `session-${prepared.length}`, projectId: '503', state: 'AVAILABLE',
        expiresAt: workspace.expiresAt, entries: request.entries.map((entry, index) => ({
          entryOrdinal: index + 1, originalName: entry.originalName, requestedRelativePath: '', contentType: null,
          state: 'AVAILABLE', sizeBytes: 3, targetDirectoryId: 'ldh_target', chunkSizeBytes: 4, partCount: 1,
          receivedParts: [], receivedPartNumbers: [], declaredChecksum: null
        })) };
    }
  };
  const queue = new ProjectUploadQueue({ port: port as UnifiedFileCommandPort, validateTarget: async () => workspace });
  const draft = { ...queueDraft('a.pdf'), automaticDrop: true, files: [new File(['doc'], 'a.pdf'), new File(['doc'], 'b.pdf')] };
  assert.equal(queue.enqueue(draft).ok, true);
  await queue.whenIdle();
  assert.deepEqual(prepared, [['a.pdf'], ['b.pdf']]);
  assert.deepEqual(queue.items.map(({ state }) => state), ['AVAILABLE', 'AVAILABLE']);
  assert.equal(queue.notices[0]?.available, 2);
});

const currentFile = {
  name: '文档.pdf', fileKind: 'DOCUMENT', access: { projectId: '503', resourceType: 'FILE', lifecycleState: 'ACTIVE',
    allowedActions: ['VIEW', 'DOWNLOAD'], rowVersion: 0,
    identity: { directoryId: 'ldh_target', parentId: 'ldh_ancestor', fileId: 'lfh_doc', revisionId: 'lrv_original' } }
} as FileBrowserFile;

test('the exact same-name match uses the containing directory, a readable file and project append authority, including V1 row 0', () => {
  const page = { projectId: '503', location: { directoryId: 'ldh_target' }, directories: [], total: 1, files: [currentFile],
    currentDirectoryAccess: { projectId: '503', resourceType: 'DIRECTORY', lifecycleState: 'ACTIVE', rowVersion: 4,
      identity: { directoryId: 'ldh_target' }, allowedActions: ['UPLOAD'] } } as unknown as FileBrowserPage;
  const draft = queueDraft('文档.pdf');
  const file = draft.files[0]!;
  assert.deepEqual(selectDropVersionTarget(page, draft, file, true), { fileId: 'lfh_doc', revisionId: 'lrv_original', rowVersion: 0 });
  assert.throws(() => selectDropVersionTarget(page, draft, file, false), /权限/);
  assert.throws(() => selectDropVersionTarget({ ...page, total: 51 }, draft, file, true), /未确认/);
  const wrongFolder = { ...currentFile, access: { ...currentFile.access,
    identity: { ...currentFile.access.identity, directoryId: 'ldh_sibling', parentId: 'ldh_target' } } };
  assert.throws(() => selectDropVersionTarget({ ...page, files: [wrongFolder] }, draft, file, true), /归属/);
  for (const rowVersion of [-1, null]) {
    const invalid = { ...currentFile, access: { ...currentFile.access, rowVersion } };
    assert.throws(() => selectDropVersionTarget({ ...page, files: [invalid] }, draft, file, true), /版本/);
  }
  assert.equal(selectDropVersionTarget({ ...page, files: [{ ...currentFile, name: '副本-文档.pdf' }] }, draft, file, true), null);
  const model = { ...currentFile, name: '模型.ifc', fileKind: 'MODEL' } as FileBrowserFile;
  assert.throws(() => selectDropVersionTarget({ ...page, files: [model] }, draft, new File(['ifc'], model.name), true), /同名模型/);
});

test('an unpinned automatic-drop conflict only permits explicit skip and never calls overwrite', async () => {
  const actions: string[] = [];
  const entry = { entryOrdinal: 1, originalName: '同名.pdf', requestedRelativePath: '', contentType: null,
    state: 'WAITING_FOR_CONFLICT', sizeBytes: 3, targetDirectoryId: 'ldh_target', chunkSizeBytes: 4, partCount: 1,
    receivedParts: [], receivedPartNumbers: [], declaredChecksum: null };
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => ({ sessionId: 'ufs_conflict', projectId: '503', state: 'UPLOADING', expiresAt: workspace.expiresAt, entries: [entry] }),
    resolveUploadConflict: async (_workspace, _session, _ordinal, action) => {
      actions.push(action);
      return { ...entry, state: 'SKIPPED' };
    }
  };
  const queue = new ProjectUploadQueue({ port: port as UnifiedFileCommandPort, validateTarget: async () => workspace });
  const created = queue.enqueue({ ...queueDraft('同名.pdf'), automaticDrop: true });
  assert(created.ok);
  await queue.whenIdle();
  assert.equal(queue.items[0]?.state, 'WAITING_FOR_CONFLICT');
  assert.equal(queue.items[0]?.skipOnly, true);
  await queue.resolveConflict(created.batchId, 1, 'OVERWRITE');
  assert.deepEqual(actions, []);
  await queue.resolveConflict(created.batchId, 1, 'SKIP');
  assert.deepEqual(actions, ['SKIP']);
  assert.equal(queue.items[0]?.state, 'SKIPPED');
});

test('ordinary version appends pin row 0 and distinguish verified, stored without readback and ambiguous finalize', async () => {
  for (const scenario of ['available', 'verify-pending', 'outcome-pending'] as const) {
    let checksum = '';
    let committed = false;
    let prepares = 0;
    let requests = 0;
    const entry = { entryOrdinal: 1, originalName: '文档.pdf', requestedRelativePath: '', contentType: null,
      state: 'PREPARED', sizeBytes: 3, targetDirectoryId: 'ldh_target', chunkSizeBytes: 4, partCount: 1,
      receivedParts: [], receivedPartNumbers: [], declaredChecksum: null as string | null };
    const target = { fileId: 'lfh_doc', revisionId: 'lrv_original', rowVersion: 0 };
    const port: Partial<UnifiedFileCommandPort> = {
      readVersions: async () => ({ projectId: '503', fileId: target.fileId,
        currentRevisionId: committed ? 'lrv_new' : target.revisionId, fileRowVersion: committed ? 1 : 0,
        items: [{ revisionId: committed ? 'lrv_new' : target.revisionId, revisionNumber: committed ? 2 : 1,
          versionLabel: null, originalName: entry.originalName, contentType: null, sizeBytes: 3,
          checksum, status: 'AVAILABLE', uploadedAt: null, processedAt: null, current: true }] }),
      prepareVersionUpload: async (_scope, fileId, request) => {
        prepares++;
        assert.equal(fileId, target.fileId);
        assert.equal(request.expectedFileRowVersion, 0);
        checksum = request.declaredChecksum;
        return { sessionId: 'ufs_version', projectId: '503', state: 'PREPARED', expiresAt: workspace.expiresAt,
          entries: [{ ...entry, declaredChecksum: checksum }] };
      },
      uploadPart: async (_scope, _session, _ordinal, partNumber, body) => {
        requests++;
        return { partNumber, receivedBytes: body.size, state: 'UPLOADING', idempotent: false };
      },
      finalizeUpload: async () => {
        if (scenario === 'outcome-pending') throw new TypeError('network');
        committed = true;
        return { ...entry, state: 'AVAILABLE', declaredChecksum: checksum };
      }
    };
    const queue = new ProjectUploadQueue({ port: port as UnifiedFileCommandPort, validateTarget: async () => workspace,
      canAppendDropVersions: () => true, findDropVersion: async () => target,
      readDropVersionDetail: async () => {
        if (scenario === 'verify-pending') throw new Error('metadata not ready');
        return { ...currentFile, access: { ...currentFile.access,
          identity: { ...currentFile.access.identity, revisionId: 'lrv_new' } } };
      } });
    assert(queue.enqueue({ ...queueDraft('文档.pdf'), automaticDrop: true, canAppendVersions: true }).ok);
    await queue.whenIdle();
    assert.equal(prepares, 1, scenario);
    assert.equal(requests, 1, scenario);
    assert.equal(queue.items[0]?.state, scenario === 'available' ? 'AVAILABLE'
      : scenario === 'verify-pending' ? 'VERIFY_PENDING' : 'AWAITING_CONFIRMATION', scenario);
    assert.equal(queue.items[0]?.canRetry, false, scenario);
  }
});

test('enqueues named files immediately and does not prepare a second batch before the first drains', async () => {
  const prepares: string[] = [];
  let release!: () => void;
  const first = new Promise<void>((resolve) => { release = resolve; });
  let announceFirst!: () => void;
  const began = new Promise<void>((resolve) => { announceFirst = resolve; });
  const port: Partial<UnifiedFileCommandPort> = {
    async prepareUpload(_scope, request) {
      const originalName = request.entries[0]!.originalName;
      prepares.push(originalName);
      if (prepares.length === 1) { announceFirst(); await first; }
      return {
        sessionId: `session:${originalName}`,
        projectId: String(workspace.projectId),
        expiresAt: '2099-08-16T00:15:00Z',
        state: 'AVAILABLE',
        entries: [{
          entryOrdinal: 1, originalName, requestedRelativePath: '', contentType: null,
          state: 'AVAILABLE', sizeBytes: 3, targetDirectoryId: 'ldh_target',
          chunkSizeBytes: 4, partCount: 1, receivedParts: [], receivedPartNumbers: [], declaredChecksum: null
        }]
      };
    }
  };
  const queue = new ProjectUploadQueue({ port: port as UnifiedFileCommandPort, validateTarget: async () => workspace });
  queue.enqueue(queueDraft('第一份.pdf'));
  await began;
  queue.enqueue(queueDraft('第二份.pdf'));
  let premature: string[];
  try {
    assert.deepEqual(queue.items.map((item) => item.name), ['第一份.pdf', '第二份.pdf']);
    assert.equal(queue.items[1]?.state, 'QUEUED');
    premature = [...prepares];
  } finally {
    release();
  }
  await queue.whenIdle();

  assert.deepEqual(premature, ['第一份.pdf']);
  assert.deepEqual(prepares, ['第一份.pdf', '第二份.pdf']);
  assert.deepEqual(queue.items.map((item) => item.state), ['AVAILABLE', 'AVAILABLE']);
  assert.deepEqual(queue.notices.map((notice) => [notice.available, notice.unread]), [[1, true], [1, true]]);
});

test('authority loss hides completed notices before a host watcher can dispose the queue', async () => {
  let current = true;
  const port: Partial<UnifiedFileCommandPort> = {
    async prepareUpload(_scope, request) {
      return {
        sessionId: 'ufs_test', projectId: String(workspace.projectId), state: 'AVAILABLE',
        expiresAt: '2099-08-16T00:15:00Z',
        entries: [{
          entryOrdinal: 1, originalName: request.entries[0]!.originalName, requestedRelativePath: '', contentType: null,
          state: 'AVAILABLE', sizeBytes: 3, targetDirectoryId: 'ldh_target',
          chunkSizeBytes: 4, partCount: 1, receivedParts: [], receivedPartNumbers: [], declaredChecksum: null
        }]
      };
    }
  };
  const queue = new ProjectUploadQueue({
    port: port as UnifiedFileCommandPort, validateTarget: async () => workspace, isCurrent: () => current
  });
  queue.enqueue(queueDraft('项目内记录.pdf'));
  await queue.whenIdle();
  assert.equal(queue.notices.length, 1);

  current = false;
  assert.deepEqual(queue.items, []);
  assert.deepEqual(queue.notices, []);
});

test('a stale destination stays read-only until explicitly reconfirmed at the same directory', async () => {
  const writes: number[] = [];
  const port: Partial<UnifiedFileCommandPort> = {
    async prepareUpload(_scope, request) {
      const entry = request.entries[0]!;
      writes.push(entry.expectedTargetRowVersion);
      return {
        sessionId: 'ufs_test', projectId: String(workspace.projectId), state: 'AVAILABLE',
        expiresAt: '2099-08-16T00:15:00Z',
        entries: [{
          entryOrdinal: 1, originalName: entry.originalName, requestedRelativePath: '', contentType: null,
          state: 'AVAILABLE', sizeBytes: 3, targetDirectoryId: 'ldh_target',
          chunkSizeBytes: 4, partCount: 1, receivedParts: [], receivedPartNumbers: [], declaredChecksum: null
        }]
      };
    }
  };
  const queue = new ProjectUploadQueue({
    port: port as UnifiedFileCommandPort,
    validateTarget: async (draft) => draft.expectedTargetRowVersion === 5 ? workspace : null
  });
  const result = queue.enqueue(queueDraft('旧目标草稿.pdf'));
  assert.ok(result.ok);
  await queue.whenIdle();
  assert.deepEqual(writes, []);
  assert.equal(queue.items[0]?.state, 'TARGET_REQUIRES_CONFIRMATION');
  assert.equal(queue.reconfirm(result.batchId, workspace, 'ldh_other', 5), false);
  assert.equal(queue.reconfirm(result.batchId, workspace, 'ldh_target', 5), true);
  await queue.whenIdle();
  assert.deepEqual(writes, [5]);
});

test('disposing while target validation is pending does not prepare or remotely cancel an upload', async () => {
  let resolveTarget!: (scope: ActiveCollaborationWorkspace) => void;
  const target = new Promise<ActiveCollaborationWorkspace>((resolve) => { resolveTarget = resolve; });
  let writes = 0;
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => { writes += 1; throw new Error('unexpected prepare'); },
    changeUploadState: async () => { writes += 1; throw new Error('unexpected cancel'); }
  };
  const queue = new ProjectUploadQueue({ port: port as UnifiedFileCommandPort, validateTarget: () => target });
  queue.enqueue(queueDraft('不得交接.pdf'));
  await Promise.resolve();
  assert.equal(queue.hasActiveWork, true);
  queue.dispose();
  resolveTarget(workspace);
  await queue.whenIdle();
  assert.equal(writes, 0);
  assert.deepEqual(queue.items, []);
  assert.deepEqual(queue.notices, []);
});

test('an upload plan changed to a different folder never sends a file part', async () => {
  let partWrites = 0;
  const port: Partial<UnifiedFileCommandPort> = {
    async prepareUpload(_scope, request) {
      return {
        sessionId: 'ufs_wrong_folder', projectId: String(workspace.projectId), state: 'UPLOADING',
        expiresAt: '2099-08-16T00:15:00Z',
        entries: [{
          entryOrdinal: 1, originalName: request.entries[0]!.originalName, requestedRelativePath: '', contentType: null,
          state: 'UPLOADING', sizeBytes: 3, targetDirectoryId: 'ldh_wrong',
          chunkSizeBytes: 4, partCount: 1, receivedParts: [], receivedPartNumbers: [], declaredChecksum: null
        }]
      };
    },
    uploadPart: async () => { partWrites += 1; throw new Error('unexpected PUT'); }
  };
  const queue = new ProjectUploadQueue({ port: port as UnifiedFileCommandPort, validateTarget: async () => workspace });
  queue.enqueue(queueDraft('仅原目录.pdf'));
  await queue.whenIdle();
  assert.equal(partWrites, 0);
  assert.equal(queue.items[0]?.state, 'FAILED');
  assert.match(queue.items[0]?.errorMessage ?? '', /绑定不匹配/);
});

test('canonical server file names can confirm upload without hiding the original draft name', async () => {
  const originalName = ' 技术说明.pdf ';
  const item = {
    entryOrdinal: 1, originalName, requestedRelativePath: '', contentType: null,
    state: 'UPLOADING', sizeBytes: 3, targetDirectoryId: 'ldh_target',
    chunkSizeBytes: 4, partCount: 1, receivedParts: [], receivedPartNumbers: [], declaredChecksum: null
  };
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => ({
      sessionId: 'ufs_trim_name', projectId: String(workspace.projectId), state: 'UPLOADING',
      expiresAt: '2099-08-16T00:15:00Z', entries: [item]
    }),
    uploadPart: async () => ({ partNumber: 1, receivedBytes: 3, idempotent: false, state: 'UPLOADING' }),
    finalizeUpload: async () => ({ ...item, state: 'AVAILABLE', originalName: '技术说明.pdf' })
  };
  const queue = new ProjectUploadQueue({ port: port as UnifiedFileCommandPort, validateTarget: async () => workspace });
  queue.enqueue(queueDraft(originalName));
  await queue.whenIdle();
  assert.deepEqual(queue.items.map(({ name, state }) => [name, state]), [[originalName, 'AVAILABLE']]);
});

test('reconfirm sets clearExistingRecovery so a blocked upload recovery hint does not deadlock', async () => {
  let hasRecoveryHint = true;
  const writes: string[] = [];
  const port: Partial<UnifiedFileCommandPort> = {
    async prepareUpload(_scope, request) {
      const entry = request.entries[0]!;
      writes.push(entry.originalName);
      return {
        sessionId: 'ufs_unblocked', projectId: String(workspace.projectId), state: 'AVAILABLE',
        expiresAt: '2099-08-16T00:15:00Z',
        entries: [{
          entryOrdinal: 1, originalName: entry.originalName, requestedRelativePath: '', contentType: null,
          state: 'AVAILABLE', sizeBytes: 3, targetDirectoryId: 'ldh_target',
          chunkSizeBytes: 4, partCount: 1, receivedParts: [], receivedPartNumbers: [], declaredChecksum: null
        }]
      };
    }
  };
  const queue = new ProjectUploadQueue({
    port: port as UnifiedFileCommandPort,
    validateTarget: async (draft) => {
      if (draft.clearExistingRecovery) hasRecoveryHint = false;
      if (hasRecoveryHint) throw new Error('该项目还有可以恢复的上传，请点击「确认目录并继续」忽略旧记录并上传。');
      return workspace;
    }
  });
  const enqueued = queue.enqueue({
    ...queueDraft('model.ifc'),
    modelGrant: { projectId: workspace.projectId, modelUploadFormats: ['IFC'] }
  });
  assert.ok(enqueued.ok);
  await queue.whenIdle();
  assert.equal(queue.items[0]?.state, 'TARGET_REQUIRES_CONFIRMATION');
  assert.equal(queue.reconfirm(enqueued.batchId, workspace, 'ldh_target', 4), true);
  await queue.whenIdle();
  assert.equal(hasRecoveryHint, false);
  assert.deepEqual(writes, ['model.ifc']);
  assert.equal(queue.items[0]?.state, 'AVAILABLE');
});

test('cancel aborts an active upload session and calls server cancel', async () => {
  const actions: string[] = [];
  let resolvePart!: () => void;
  const item = {
    entryOrdinal: 1, originalName: 'slow.pdf', requestedRelativePath: '', contentType: null,
    state: 'UPLOADING', sizeBytes: 3, targetDirectoryId: 'ldh_target',
    chunkSizeBytes: 4, partCount: 1, receivedParts: [], receivedPartNumbers: [], declaredChecksum: null
  };
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => ({
      sessionId: 'ufs_cancel_me', projectId: String(workspace.projectId), state: 'UPLOADING',
      expiresAt: '2099-08-16T00:15:00Z', entries: [item]
    }),
    uploadPart: (_scope, _session, _ord, _part, _body, _hash, _type, signal) => new Promise((resolve, reject) => {
      resolvePart = () => resolve({ partNumber: 1, receivedBytes: 3, idempotent: false, state: 'UPLOADING' });
      signal?.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')));
    }),
    changeUploadState: async (_scope, sessionId, action) => {
      actions.push(`${sessionId}:${action}`);
      return {
        sessionId, projectId: String(workspace.projectId), state: 'CANCELLED',
        expiresAt: '2099-08-16T00:15:00Z', entries: [{ ...item, state: 'CANCELLED' }]
      };
    }
  };
  const queue = new ProjectUploadQueue({ port: port as UnifiedFileCommandPort, validateTarget: async () => workspace });
  const enqueued = queue.enqueue(queueDraft('slow.pdf'));
  assert.ok(enqueued.ok);
  await Promise.resolve();
  await Promise.resolve();
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(await queue.cancel(enqueued.batchId), true);
  await queue.whenIdle();
  resolvePart?.();
  assert.deepEqual(actions, ['ufs_cancel_me:cancel']);
  assert.equal(queue.items[0]?.state, 'CANCELLED');
});

test('findDirectoryDuplicate blocks same-dir duplicates before upload while uploading non-duplicates and supporting retry/dismiss', async () => {
  const uploaded: string[] = [];
  let dupExists = true;
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async (_scope, request) => {
      for (const entry of request.entries) uploaded.push(entry.originalName);
      return {
        sessionId: 'ufs_non_dup', projectId: String(workspace.projectId), state: 'AVAILABLE',
        expiresAt: '2099-08-16T00:15:00Z',
        entries: request.entries.map((entry, idx) => ({
          entryOrdinal: idx + 1, originalName: entry.originalName, requestedRelativePath: '', contentType: null,
          state: 'AVAILABLE', sizeBytes: entry.declaredSizeBytes, targetDirectoryId: entry.targetDirectoryId,
          chunkSizeBytes: 4, partCount: 1, receivedParts: [], receivedPartNumbers: [], declaredChecksum: null
        }))
      };
    }
  };
  const queue = new ProjectUploadQueue({
    port: port as UnifiedFileCommandPort,
    validateTarget: async () => workspace,
    findDirectoryDuplicate: async (_scope, _draft, file) =>
      dupExists && file.name === 'dup.pdf' ? { fileId: 'lfh_dup_1', name: 'dup.pdf' } : null
  });
  const dupFile = new File(['abc'], 'dup.pdf', { type: 'application/pdf' });
  const freshFile = new File(['def'], 'fresh.pdf', { type: 'application/pdf' });
  const enqueued = queue.enqueue({ ...queueDraft('dup.pdf'), files: [dupFile, freshFile] });
  assert.ok(enqueued.ok);
  await queue.whenIdle();

  assert.deepEqual(uploaded, ['fresh.pdf']);
  const dupRow = queue.items.find((row) => row.name === 'dup.pdf');
  assert.ok(dupRow);
  assert.equal(dupRow.state, 'FAILED');
  assert.equal(dupRow.conflictFileId, 'lfh_dup_1');
  assert.equal(dupRow.canRetry, true);
  assert.match(dupRow.errorMessage ?? '', /更新文件版本/);

  // Other folder has no conflict -> retry succeeds once cleared
  dupExists = false;
  assert.equal(queue.retryItem(dupRow.id), true);
  await queue.whenIdle();
  assert.deepEqual(uploaded, ['fresh.pdf', 'dup.pdf']);

  // Dismiss removes a failed row
  dupExists = true;
  const second = queue.enqueue({ ...queueDraft('dup.pdf'), files: [new File(['xyz'], 'dup.pdf')] });
  assert.ok(second.ok);
  await queue.whenIdle();
  const secondDup = queue.items.find((row) => row.state === 'FAILED');
  assert.ok(secondDup);
  assert.equal(queue.dismiss(secondDup.id), true);
  assert.equal(queue.items.some((row) => row.id === secondDup.id), false);
});

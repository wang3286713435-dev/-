import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createUnifiedFileCommandPort,
  type UnifiedFileCommandPort
} from './unified-file-command-port';
import { setCollaborationCsrf } from '@/lib/session';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace = {
  projectId: 503,
  projectName: '测试项目',
  roleCode: 'PROJECT_OWNER',
  roleName: '项目负责人',
  targetPath: '/p/503/files',
  expiresAt: '2099-08-16T00:00:00Z'
} satisfies ActiveCollaborationWorkspace;

function ok<T>(data: T): Response {
  return new Response(JSON.stringify({
    code: 'OK',
    message: 'ok',
    data,
    traceId: 'trace-cfm-command',
    timestamp: '2026-08-16T00:00:00Z'
  }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' }
  });
}

function resource(
  resourceType: 'DIRECTORY' | 'FILE',
  identity: { directoryId?: string; fileId?: string },
  rowVersion: number
) {
  return {
    projectId: '503',
    identity: {
      directoryId: identity.directoryId ?? null,
      parentId: null,
      fileId: identity.fileId ?? null,
      revisionId: null,
      trashEntryId: null,
      copyTaskId: null,
      zipTaskId: null,
      uploadSessionId: null
    },
    resourceType,
    lifecycleState: 'ACTIVE',
    storageState: resourceType === 'FILE' ? 'OBJECT_STORED' : 'NOT_APPLICABLE',
    availabilityReason: 'AVAILABLE',
    allowedActions: ['VIEW', 'RENAME'],
    rowVersion
  } as const;
}

test('create directory sends the opaque parent, row version and idempotency key', async () => {
  setCollaborationCsrf({
    csrfToken: 'csrf-cfm',
    expiresAt: '2099-08-16T00:10:00Z'
  });
  const calls: Array<{ url: string; init: RequestInit }> = [];
  const fetcher: typeof fetch = async (input, init = {}) => {
    calls.push({ url: String(input), init });
    return ok({
      projectId: '503',
      action: 'CREATE_DIR',
      resource: resource('DIRECTORY', { directoryId: 'ldh_created' }, 1),
      name: '现场资料',
      state: 'ACTIVE'
    });
  };
  const port = createUnifiedFileCommandPort(fetcher);

  const result = await port.createDirectory(workspace, {
    parentDirectoryId: 'ldh_root',
    name: '现场资料',
    expectedParentRowVersion: 7
  }, 'cfm-create-1');

  assert.equal(result.resource.identity.directoryId, 'ldh_created');
  assert.equal(calls[0]?.url, '/api/collaboration/projects/503/files-v2/directories');
  assert.equal(calls[0]?.init.method, 'POST');
  const headers = new Headers(calls[0]?.init.headers);
  assert.equal(headers.get('Idempotency-Key'), 'cfm-create-1');
  assert.equal(headers.get('X-CSRF-Token'), 'csrf-cfm');
  assert.deepEqual(JSON.parse(String(calls[0]?.init.body)), {
    parentDirectoryId: 'ldh_root',
    name: '现场资料',
    expectedParentRowVersion: 7
  });
});

test('rename and move keep opaque handles and optimistic row versions intact', async () => {
  const calls: Array<{ url: string; init: RequestInit }> = [];
  const fetcher: typeof fetch = async (input, init = {}) => {
    calls.push({ url: String(input), init });
    return ok({
      projectId: '503',
      action: calls.length === 1 ? 'RENAME' : 'MOVE',
      resource: resource('FILE', { fileId: 'lfh_source' }, calls.length + 4),
      name: '已更新.pdf',
      state: 'ACTIVE'
    });
  };
  const port = createUnifiedFileCommandPort(fetcher);

  await port.renameFile(workspace, 'lfh_source', {
    name: '已更新.pdf',
    expectedRowVersion: 4
  });
  await port.moveFile(workspace, 'lfh_source', {
    targetDirectoryId: 'ldh_target',
    expectedRowVersion: 5,
    expectedTargetRowVersion: 12
  });

  assert.equal(
    calls[0]?.url,
    '/api/collaboration/projects/503/files-v2/files/lfh_source/name'
  );
  assert.equal(calls[0]?.init.method, 'PATCH');
  assert.equal(
    calls[1]?.url,
    '/api/collaboration/projects/503/files-v2/files/lfh_source:move'
  );
  assert.deepEqual(JSON.parse(String(calls[1]?.init.body)), {
    targetDirectoryId: 'ldh_target',
    expectedRowVersion: 5,
    expectedTargetRowVersion: 12
  });
});

test('binary upload part uses Cookie CSRF and checksums without a workspace token', async () => {
  const calls: Array<{ url: string; init: RequestInit }> = [];
  const fetcher: typeof fetch = async (input, init = {}) => {
    calls.push({ url: String(input), init });
    return ok({
      partNumber: 1,
      receivedBytes: 4,
      idempotent: false,
      state: 'UPLOADING'
    });
  };
  const port: UnifiedFileCommandPort = createUnifiedFileCommandPort(fetcher);

  await port.uploadPart(
    workspace,
    'ufs_opaque',
    1,
    1,
    new Blob(['test'], { type: 'application/octet-stream' }),
    'sha256-part',
    'text/plain'
  );

  assert.equal(
    calls[0]?.url,
    '/api/collaboration/projects/503/files-v2/uploads/ufs_opaque/entries/1/parts/1'
  );
  const headers = new Headers(calls[0]?.init.headers);
  assert.equal(headers.get('X-Upload-Part-Checksum'), 'sha256-part');
  assert.equal(headers.get('X-Upload-Content-Type'), 'text/plain');
  assert.equal(headers.get('X-CSRF-Token'), 'csrf-cfm');
  assert.equal(headers.get('X-Collaboration-Session'), null);
  assert.equal(calls[0]?.init.credentials, 'include');
});

test('trash and restore remain scoped to the active project and opaque trash handle', async () => {
  const calls: string[] = [];
  const fetcher: typeof fetch = async (input) => {
    calls.push(String(input));
    return ok(calls.length === 1
      ? {
        items: [{
          trashEntryId: 'trh_opaque',
          targetType: 'FILE',
          displayName: '已删除.pdf',
          state: 'TRASHED',
          reason: null,
          expiresAt: '2026-09-15T00:00:00Z',
          createdAt: '2026-08-16T00:00:00Z',
          rowVersion: 2
        }],
        nextCursor: null,
        hasMore: false
      }
      : {
        projectId: '503',
        action: 'RESTORE',
        resource: resource('FILE', { fileId: 'lfh_restored' }, 3),
        name: '已删除.pdf',
        state: 'ACTIVE'
      });
  };
  const port = createUnifiedFileCommandPort(fetcher);

  const trash = await port.readTrash(workspace, null, 50);
  await port.restore(workspace, 'trh_opaque', { expectedRowVersion: 2 });

  assert.equal(trash.items[0]?.trashEntryId, 'trh_opaque');
  assert.deepEqual(calls, [
    '/api/collaboration/projects/503/files-v2/trash?limit=50',
    '/api/collaboration/projects/503/files-v2/trash/trh_opaque:restore'
  ]);
});

test('ordinary file versions remain bound to the requested project and opaque file', async () => {
  const calls: string[] = [];
  const fetcher: typeof fetch = async (input) => {
    calls.push(String(input));
    return ok({
      projectId: '503',
      fileId: 'lfh_versioned',
      currentRevisionId: 'lrh_v2',
      fileRowVersion: 8,
      items: [{
        revisionId: 'lrh_v2',
        revisionNumber: 2,
        versionLabel: 'V2',
        originalName: '施工说明.pdf',
        contentType: 'application/pdf',
        sizeBytes: 2048,
        checksum: 'sha256-v2',
        status: 'AVAILABLE',
        uploadedAt: '2026-08-16T00:00:00Z',
        processedAt: '2026-08-16T00:00:01Z',
        current: true
      }]
    });
  };

  const page = await createUnifiedFileCommandPort(fetcher)
    .readVersions(workspace, 'lfh_versioned');

  assert.equal(page.currentRevisionId, 'lrh_v2');
  assert.equal(page.items[0]?.revisionId, 'lrh_v2');
  assert.deepEqual(calls, [
    '/api/collaboration/projects/503/files-v2/files/lfh_versioned/versions'
  ]);
});

test('version upload and current switch preserve file row versions and opaque revision identity', async () => {
  const calls: Array<{ url: string; init: RequestInit }> = [];
  const fetcher: typeof fetch = async (input, init = {}) => {
    calls.push({ url: String(input), init });
    return calls.length === 1
      ? ok({
        sessionId: 'ufs_version',
        projectId: '503',
        state: 'UPLOADING',
        expiresAt: '2026-08-16T01:00:00Z',
        entries: []
      })
      : ok({
        projectId: '503',
        action: 'SWITCH_CURRENT',
        resource: resource('FILE', { fileId: 'lfh_versioned' }, 10),
        name: '施工说明.pdf',
        state: 'ACTIVE'
      });
  };
  const port = createUnifiedFileCommandPort(fetcher);

  await port.prepareVersionUpload(workspace, 'lfh_versioned', {
    expectedFileRowVersion: 8,
    contentType: 'application/pdf',
    declaredSizeBytes: 4096,
    declaredChecksum: 'sha256-v3'
  }, 'cfm-version-upload-1');
  await port.switchCurrentVersion(
    workspace,
    'lfh_versioned',
    'lrh_v2',
    { expectedFileRowVersion: 9 }
  );

  assert.equal(
    calls[0]?.url,
    '/api/collaboration/projects/503/files-v2/files/lfh_versioned/versions/uploads'
  );
  assert.equal(new Headers(calls[0]?.init.headers).get('Idempotency-Key'), 'cfm-version-upload-1');
  assert.deepEqual(JSON.parse(String(calls[0]?.init.body)), {
    expectedFileRowVersion: 8,
    contentType: 'application/pdf',
    declaredSizeBytes: 4096,
    declaredChecksum: 'sha256-v3'
  });
  assert.equal(
    calls[1]?.url,
    '/api/collaboration/projects/503/files-v2/files/lfh_versioned/revisions/lrh_v2:switch-current'
  );
  assert.deepEqual(JSON.parse(String(calls[1]?.init.body)), {
    expectedFileRowVersion: 9
  });
});

test('directory copy and batch commands use idempotency keys and per-resource row versions', async () => {
  const calls: Array<{ url: string; init: RequestInit }> = [];
  const fetcher: typeof fetch = async (input, init = {}) => {
    calls.push({ url: String(input), init });
    return calls.length === 1
      ? ok({
        projectId: '503',
        taskId: 'fth_copy',
        taskType: 'DIRECTORY_COPY',
        state: 'PENDING',
        totalItems: 1,
        completedItems: 0,
        failedItems: 0,
        totalBytes: 0,
        completedBytes: 0,
        cancellable: true,
        expiresAt: null,
        rowVersion: 1,
        action: 'COPY',
        items: [],
        failures: []
      })
      : ok({
        projectId: '503',
        taskId: 'fth_batch',
        action: 'MOVE',
        items: []
      });
  };
  const port = createUnifiedFileCommandPort(fetcher);

  await port.copyDirectory(workspace, 'ldh_source', {
    targetDirectoryId: 'ldh_target',
    targetName: '设计资料副本',
    expectedSourceRowVersion: 3,
    expectedTargetRowVersion: 7
  }, 'cfm-directory-copy-1');
  await port.batch(workspace, {
    action: 'MOVE',
    targetDirectoryId: 'ldh_target',
    expectedTargetRowVersion: 7,
    items: [{
      resourceType: 'FILE',
      resourceId: 'lfh_move',
      targetName: null,
      expectedRowVersion: 4
    }]
  }, 'cfm-batch-1');

  assert.equal(calls[0]?.url, '/api/collaboration/projects/503/files-v2/directories/ldh_source:copy');
  assert.equal(new Headers(calls[0]?.init.headers).get('Idempotency-Key'), 'cfm-directory-copy-1');
  assert.equal(calls[1]?.url, '/api/collaboration/projects/503/files-v2/batch');
  assert.equal(new Headers(calls[1]?.init.headers).get('Idempotency-Key'), 'cfm-batch-1');
  assert.deepEqual(JSON.parse(String(calls[1]?.init.body)).items[0], {
    resourceType: 'FILE',
    resourceId: 'lfh_move',
    targetName: null,
    expectedRowVersion: 4
  });
});

test('ZIP and long-task lifecycle stay project-scoped and use opaque task handles', async () => {
  const calls: Array<{ url: string; init: RequestInit }> = [];
  const task = (state: string, rowVersion: number) => ({
    projectId: '503',
    taskId: 'fth_zip',
    taskType: 'ZIP',
    state,
    totalItems: 2,
    completedItems: state === 'SUCCEEDED' ? 2 : 0,
    failedItems: 0,
    totalBytes: 2048,
    completedBytes: state === 'SUCCEEDED' ? 2048 : 0,
    cancellable: state !== 'SUCCEEDED',
    expiresAt: state === 'SUCCEEDED' ? '2026-08-17T00:00:00Z' : null,
    rowVersion,
    action: 'ZIP',
    items: [],
    failures: []
  });
  const fetcher: typeof fetch = async (input, init = {}) => {
    calls.push({ url: String(input), init });
    if (calls.length === 1) return ok(task('PENDING', 1));
    if (calls.length === 2) return ok(task('RUNNING', 2));
    if (calls.length === 3) return ok(task('CANCELLED', 3));
    return ok({
      projectId: '503',
      zipTaskId: 'fth_zip',
      contentPath: '/api/collaboration/projects/503/files-v2/zip-content/fth_zip',
      expiresAt: '2026-08-16T00:05:00Z',
      rangeSupported: true
    });
  };
  const port = createUnifiedFileCommandPort(fetcher);

  await port.prepareZip(workspace, {
    selections: [{
      resourceType: 'FILE',
      resourceId: 'lfh_zip',
      revisionId: 'lrh_fixed',
      expectedRowVersion: 6
    }]
  }, 'cfm-zip-1');
  await port.readTask(workspace, 'fth_zip');
  await port.cancelTask(workspace, 'fth_zip', { expectedRowVersion: 2 });
  const ticket = await port.createZipDownloadTicket(workspace, 'fth_zip');

  assert.deepEqual(calls.map((call) => call.url), [
    '/api/collaboration/projects/503/files-v2/zip-tasks',
    '/api/collaboration/projects/503/files-v2/tasks/fth_zip',
    '/api/collaboration/projects/503/files-v2/tasks/fth_zip:cancel',
    '/api/collaboration/projects/503/files-v2/zip-tasks/fth_zip/download-tickets'
  ]);
  assert.equal(new Headers(calls[0]?.init.headers).get('Idempotency-Key'), 'cfm-zip-1');
  assert.deepEqual(JSON.parse(String(calls[2]?.init.body)), { expectedRowVersion: 2 });
  assert.equal(ticket.rangeSupported, true);
});

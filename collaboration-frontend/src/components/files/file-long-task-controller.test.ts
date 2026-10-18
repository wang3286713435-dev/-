import assert from 'node:assert/strict';
import test from 'node:test';

import type {
  UnifiedFileFileTask,
  UnifiedFileZipDownloadTicket
} from '@zhuoyu/platform-contracts';

import { FileLongTaskController } from './file-long-task-controller';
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

function task(
  state: string,
  rowVersion: number,
  taskId = 'fth_zip',
  projectId = '503'
): UnifiedFileFileTask {
  return {
    projectId,
    taskId,
    taskType: 'ZIP',
    state,
    totalItems: 4,
    completedItems: state === 'SUCCEEDED' ? 4 : 1,
    failedItems: 0,
    totalBytes: 400,
    completedBytes: state === 'SUCCEEDED' ? 400 : 100,
    cancellable: state === 'PENDING' || state === 'RUNNING',
    expiresAt: state === 'SUCCEEDED' ? '2026-08-17T00:00:00Z' : null,
    rowVersion,
    action: 'ZIP',
    items: [],
    failures: []
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((accept) => { resolve = accept; });
  return { promise, resolve };
}

test('task refresh is project-scoped and never moves a task snapshot backwards', async () => {
  const read = deferred<UnifiedFileFileTask>();
  const port = {
    readTask: () => read.promise
  } as unknown as UnifiedFileCommandPort;
  const controller = new FileLongTaskController(workspace, port);
  controller.add(task('RUNNING', 3));

  const pending = controller.refresh('fth_zip');
  controller.add(task('SUCCEEDED', 4));
  read.resolve(task('RUNNING', 2));

  assert.equal(await pending, false);
  assert.equal(controller.tasks[0]?.state, 'SUCCEEDED');

  controller.replaceWorkspace({ ...workspace, projectId: 504 });
  assert.deepEqual(controller.tasks, []);
  assert.equal(controller.add(task('SUCCEEDED', 5)), false);
});

test('cancel uses the latest task row version and terminal tasks stop polling', async () => {
  const calls: number[] = [];
  const port = {
    cancelTask: async (_workspace: unknown, _taskId: string, request: { expectedRowVersion: number }) => {
      calls.push(request.expectedRowVersion);
      return task('CANCELLED', 3);
    }
  } as unknown as UnifiedFileCommandPort;
  const controller = new FileLongTaskController(workspace, port);
  controller.add(task('RUNNING', 2));

  assert.equal(await controller.cancel('fth_zip'), true);
  assert.deepEqual(calls, [2]);
  assert.equal(controller.tasks[0]?.state, 'CANCELLED');
  assert.equal(controller.shouldPoll('fth_zip'), false);
});

test('ZIP download tickets are issued only for a backend SUCCEEDED ZIP task', async () => {
  const expected: UnifiedFileZipDownloadTicket = {
    projectId: '503',
    zipTaskId: 'fth_zip',
    contentPath: '/api/collaboration/projects/503/files-v2/zip-content/fth_zip',
    expiresAt: '2026-08-16T01:00:00Z',
    rangeSupported: true
  };
  const port = {
    createZipDownloadTicket: async () => expected
  } as unknown as UnifiedFileCommandPort;
  const controller = new FileLongTaskController(workspace, port);
  controller.add(task('RUNNING', 2));

  await assert.rejects(() => controller.createZipDownloadTicket('fth_zip'));
  controller.add(task('SUCCEEDED', 3));
  assert.deepEqual(await controller.createZipDownloadTicket('fth_zip'), expected);
});

import assert from 'node:assert/strict';
import test from 'node:test';

import type { ViewerLaunch } from '@zhuoyu/platform-contracts';

import {
  FileModelPreviewController,
  type FileModelPreviewPort
} from './file-model-preview-controller';
import type { ValidFileModelPreviewResult } from '@/api/file-model-preview';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace = {
  projectId: 503,
  projectName: '启航华居项目',
  roleCode: 'PROJECT_MANAGER',
  roleName: '项目负责人',
  targetPath: '/p/503/files',
  expiresAt: '2099-01-01T00:00:00Z'
} satisfies ActiveCollaborationWorkspace;

test('READY opens with the pre-issued launch and never schedules polling', async () => {
  const scheduled: Array<() => void> = [];
  const controller = new FileModelPreviewController({
    open: async () => result('READY', { viewerLaunch: launch() }),
    status: async () => { throw new Error('must not poll'); },
    retry: async () => { throw new Error('must not retry'); }
  }, {
    schedule: (callback) => { scheduled.push(callback); return callback; },
    cancel: () => undefined
  });

  await controller.open(workspace, 'lfh_ifc');

  assert.equal(controller.result?.state, 'READY');
  assert.equal(controller.result?.viewerLaunch?.launchCode, 'launch-once');
  assert.equal(scheduled.length, 0);
});

test('QUEUED polls with the server interval and transitions to READY', async () => {
  const scheduled: Array<{ callback: () => void; delay: number }> = [];
  let statusCalls = 0;
  const controller = new FileModelPreviewController({
    open: async () => result('QUEUED', { pollAfterMs: 2500 }),
    status: async () => {
      statusCalls += 1;
      return result('READY', { viewerLaunch: launch() });
    },
    retry: async () => { throw new Error('must not retry'); }
  }, {
    schedule: (callback, delay) => {
      scheduled.push({ callback, delay });
      return callback;
    },
    cancel: () => undefined
  });

  await controller.open(workspace, 'lfh_ifc');
  assert.equal(scheduled[0]?.delay, 2500);
  scheduled[0]?.callback();
  await Promise.resolve();
  await Promise.resolve();

  assert.equal(statusCalls, 1);
  assert.equal(controller.result?.state, 'READY');
  assert.equal(scheduled.length, 1);
});

test('polling pauses while hidden and resumes with one immediate status read', async () => {
  const scheduled: Array<() => void> = [];
  let statusCalls = 0;
  const controller = new FileModelPreviewController({
    open: async () => result('RUNNING', { pollAfterMs: 2000 }),
    status: async () => {
      statusCalls += 1;
      return result('RUNNING', { pollAfterMs: 2000 });
    },
    retry: async () => { throw new Error('must not retry'); }
  }, {
    schedule: (callback) => { scheduled.push(callback); return callback; },
    cancel: () => undefined
  });

  controller.setVisible(false);
  await controller.open(workspace, 'lfh_ifc');
  assert.equal(scheduled.length, 0);

  controller.setVisible(true);
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(statusCalls, 1);
  assert.equal(scheduled.length, 1);
});

test('FAILED never retries automatically and explicit retry uses only the retry port', async () => {
  let retryCalls = 0;
  let statusCalls = 0;
  const controller = new FileModelPreviewController({
    open: async () => result('FAILED', {
      allowedActions: ['VIEW_MODEL', 'RETRY_LIGHTWEIGHT'],
      failureSummary: '转换失败'
    }),
    status: async () => { statusCalls += 1; return result('FAILED'); },
    retry: async () => {
      retryCalls += 1;
      return result('QUEUED', { pollAfterMs: 2000 });
    }
  }, {
    schedule: () => { throw new Error('FAILED must not poll'); },
    cancel: () => undefined
  });

  await controller.open(workspace, 'lfh_ifc');
  assert.equal(statusCalls, 0);
  await controller.retry();
  assert.equal(retryCalls, 1);
  assert.equal(controller.result?.state, 'QUEUED');
});

test('a late response cannot overwrite a newer project or file', async () => {
  let release: ((value: ValidFileModelPreviewResult) => void) | undefined;
  const pending = new Promise<ValidFileModelPreviewResult>((resolve) => {
    release = resolve;
  });
  const controller = new FileModelPreviewController({
    open: async (_workspace, fileId) => fileId === 'lfh_old'
      ? pending
      : result('QUEUE_PAUSED'),
    status: async () => result('QUEUE_PAUSED'),
    retry: async () => result('QUEUE_PAUSED')
  });

  const oldRequest = controller.open(workspace, 'lfh_old');
  await controller.open(workspace, 'lfh_new');
  release?.(result('READY', {
    fileId: 'lfh_old',
    viewerLaunch: launch()
  }));
  await oldRequest;

  assert.equal(controller.fileId, 'lfh_new');
  assert.equal(controller.result?.state, 'QUEUE_PAUSED');
});

function result(
  state: ValidFileModelPreviewResult['state'],
  overrides: Partial<ValidFileModelPreviewResult> = {}
): ValidFileModelPreviewResult {
  return {
    projectId: '503',
    fileId: 'lfh_ifc',
    state,
    allowedActions: ['VIEW_MODEL', 'SUBMIT_LIGHTWEIGHT'],
    ...overrides
  };
}

function launch(): ViewerLaunch {
  return {
    launchCode: 'launch-once',
    projectId: '503',
    modelId: 'bmm_model',
    revisionId: 'bmr_revision',
    artifactSetDigest: 'sha256:digest',
    expiresAt: '2099-01-01T00:00:00Z',
    allowedActions: ['VIEW_MODEL']
  };
}

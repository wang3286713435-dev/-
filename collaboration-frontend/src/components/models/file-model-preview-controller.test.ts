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
  let openCalls = 0;
  const controller = new FileModelPreviewController({
    open: async () => ++openCalls === 1 ? result('QUEUED', { pollAfterMs: 2500 })
      : result('READY', { viewerLaunch: launch() }),
    status: async () => {
      statusCalls += 1;
      return result('READY');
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
      failureSummary: '转换失败',
      sourceRevisionId: 'lrh_selected', jobId: 'bjb_previous'
    }),
    status: async () => { statusCalls += 1; return result('FAILED'); },
    retry: async (_workspace, _file, revision, job) => {
      assert.equal(revision, 'lrh_selected');
      assert.equal(job, 'bjb_previous');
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

test('a queued version waits through worker unavailability then obtains exactly one matching READY launch', async () => {
  const calls: Array<[string, string | undefined]> = [];
  const timers: Array<() => void> = [];
  const ready = { sourceRevisionId: 'lrh_selected', modelId: 'bmm_model', revisionId: 'bmr_revision' };
  let opens = 0;
  const controller = new FileModelPreviewController({
    open: async (_workspace, _file, version) => {
      calls.push(['open', version]);
      return ++opens === 1 ? result('WORKER_UNAVAILABLE', ready)
        : result('READY', { ...ready, viewerLaunch: launch() });
    },
    status: async (_workspace, _file, version) => {
      calls.push(['status', version]);
      return result('READY', ready);
    },
    retry: async () => { throw new Error('unexpected retry'); }
  }, { schedule: cb => { timers.push(cb); return cb; }, cancel: () => undefined });
  await Promise.all([controller.open(workspace, 'lfh_ifc', 'lrh_selected'),
    controller.open(workspace, 'lfh_ifc', 'lrh_selected')]);
  assert.equal(timers.length, 1);
  timers[0]();
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(calls, [['open', 'lrh_selected'], ['status', 'lrh_selected'], ['open', 'lrh_selected']]);
  assert.equal(controller.result?.viewerLaunch?.revisionId, ready.revisionId);
  assert.equal(timers.length, 1);
});

test('the same source completing under a different published model revision cannot launch its viewer', async () => {
  let count = 0;
  const timers: Array<() => void> = [];
  const source = { sourceRevisionId: 'lrh_selected', modelId: 'model', revisionId: 'mr_old' };
  const controller = new FileModelPreviewController({
    open: async () => ++count === 1 ? result('QUEUED', source) : result('READY', {
      ...source, revisionId: 'mr_new', viewerLaunch: { ...launch(), revisionId: 'mr_new' }
    }),
    status: async () => result('READY', source),
    retry: async () => { throw new Error('unexpected retry'); }
  }, { schedule: cb => { timers.push(cb); return cb; }, cancel: () => undefined });
  await controller.open(workspace, 'lfh_ifc', source.sourceRevisionId);
  timers[0]();
  await new Promise(resolve => setImmediate(resolve));
  assert.equal((controller.error as { code: string }).code, 'BIM_LW_SOURCE_CHANGED');
  assert.equal(controller.result, null);
  assert.equal(timers.length, 1);
});

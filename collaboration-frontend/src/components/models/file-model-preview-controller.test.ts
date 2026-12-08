import assert from 'node:assert/strict';
import test from 'node:test';

import type { ViewerLaunch } from '@zhuoyu/platform-contracts';

import {
  FileModelPreviewController,
  type FileModelPreviewPort
} from './file-model-preview-controller';
import type { ValidFileModelPreviewResult } from '@/api/file-model-preview';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import { ApiError } from '@/lib/api';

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

test('READY status without a launch opens the fixed revision without resubmitting conversion', async () => {
  let openCalls = 0;
  let launchCalls = 0;
  const current = result('READY', {
    sourceRevisionId: 'lrv_current', modelId: 'bmm_model', revisionId: 'bmr_revision', viewerLaunch: null
  });
  const controller = new FileModelPreviewController({
    open: async () => { openCalls += 1; return result('QUEUED', { sourceRevisionId: 'lrv_current' }); },
    status: async () => current,
    retry: async () => { throw new Error('must not retry'); },
    issueReadyLaunch: async (scope, target) => {
      launchCalls += 1;
      assert.equal(scope.projectId, 503);
      assert.equal(target, current);
      return launch();
    }
  }, { schedule: () => null, cancel: () => undefined });

  await controller.open(workspace, 'lfh_ifc');
  await controller.checkStatus();
  assert.equal(openCalls, 1);
  assert.equal(launchCalls, 1);
  assert.equal(controller.result?.viewerLaunch?.launchCode, 'launch-once');
  assert.equal(controller.error, null);
});

test('does not launch a READY result after the source revision changes', async () => {
  let launches = 0;
  const controller = new FileModelPreviewController({
    open: async () => result('QUEUED', { sourceRevisionId: 'lrv_old' }),
    status: async () => result('READY', { sourceRevisionId: 'lrv_new', viewerLaunch: null }),
    retry: async () => { throw new Error('must not retry'); },
    issueReadyLaunch: async () => { launches += 1; return launch(); }
  }, { schedule: () => null, cancel: () => undefined });
  await controller.open(workspace, 'lfh_ifc');
  await controller.checkStatus();
  assert.equal(launches, 0);
  assert.equal(controller.result?.sourceRevisionId, 'lrv_old');
  assert.ok(controller.error instanceof ApiError);
  assert.equal(controller.error.code, 'BIM_LW_SOURCE_CHANGED');
});

test('a pinned READY preview may replace an unfinished ordinary open without another submission', async () => {
  let finish!: (value: ValidFileModelPreviewResult) => void;
  let openCalls = 0;
  let statusCalls = 0;
  let launchCalls = 0;
  const pending = new Promise<ValidFileModelPreviewResult>(resolve => { finish = resolve; });
  const controller = new FileModelPreviewController({
    open: async () => { openCalls += 1; return pending; },
    status: async () => { statusCalls += 1; return result('READY', { sourceRevisionId: 'lrv_exact' }); },
    retry: async () => { assert.fail('the read-only view may not retry conversion'); },
    issueReadyLaunch: async (_scope, target) => {
      launchCalls += 1;
      assert.equal(target.sourceRevisionId, 'lrv_exact');
      return launch();
    }
  }, { schedule: () => null, cancel: () => undefined });

  const ordinary = controller.open(workspace, 'lfh_ifc');
  await controller.openReadyVersion(workspace, 'lfh_ifc', 'lrv_exact');
  finish(result('QUEUED', { sourceRevisionId: 'lrv_stale', jobId: 'obsolete-job' }));
  await ordinary;
  assert.deepEqual({ openCalls, statusCalls, launchCalls }, { openCalls: 1, statusCalls: 1, launchCalls: 1 });
  assert.equal(controller.result?.sourceRevisionId, 'lrv_exact');
  assert.equal(controller.result?.viewerLaunch?.launchCode, 'launch-once');
});

test('WORKER_UNAVAILABLE recovers through status reads without repeating submission', async () => {
  const scheduled: Array<{ callback: () => void; delay: number }> = [];
  let openCalls = 0;
  let statusCalls = 0;
  let retryCalls = 0;
  const controller = new FileModelPreviewController({
    open: async () => {
      openCalls += 1;
      return result('WORKER_UNAVAILABLE');
    },
    status: async () => {
      statusCalls += 1;
      return result('READY', { viewerLaunch: launch() });
    },
    retry: async () => { retryCalls += 1; return result('QUEUED'); }
  }, {
    schedule: (callback, delay) => { scheduled.push({ callback, delay }); return callback; },
    cancel: () => undefined
  });

  await controller.open(workspace, 'lfh_ifc');
  assert.equal(scheduled[0]?.delay, 5000);
  scheduled[0]?.callback();
  await Promise.resolve();
  await Promise.resolve();

  assert.equal(statusCalls, 1);
  assert.equal(openCalls, 1);
  assert.equal(retryCalls, 0);
  assert.equal(controller.result?.state, 'READY');
});

test('WORKER_UNAVAILABLE automatically checks at most twelve times per round', async () => {
  const scheduled: Array<() => void> = [];
  let statusCalls = 0;
  const controller = new FileModelPreviewController({
    open: async () => result('WORKER_UNAVAILABLE'),
    status: async () => { statusCalls += 1; return result('WORKER_UNAVAILABLE'); },
    retry: async () => { throw new Error('must not retry'); }
  }, {
    schedule: (callback) => { scheduled.push(callback); return callback; },
    cancel: () => undefined
  });

  await controller.open(workspace, 'lfh_ifc');
  for (let index = 0; index < 12; index += 1) {
    assert.ok(scheduled[0], `missing check ${index + 1}`);
    scheduled.shift()?.();
    await Promise.resolve();
    await Promise.resolve();
  }

  assert.equal(statusCalls, 12);
  assert.equal(scheduled.length, 0);
});

test('a registered task keeps reading status beyond the initial recovery round and launches its exact READY revision once', async () => {
  const scheduled: Array<{ callback: () => void; delay: number }> = [];
  let openCalls = 0;
  let statusCalls = 0;
  let launchCalls = 0;
  const waiting = result('WORKER_UNAVAILABLE', { jobId: 'lbj_registered', sourceRevisionId: 'lrv_current', pollAfterMs: 2500 });
  const ready = result('READY', { sourceRevisionId: 'lrv_current', modelId: 'bmm_model', revisionId: 'bmr_revision', viewerLaunch: null });
  const controller = new FileModelPreviewController({
    open: async () => { openCalls += 1; return waiting; },
    status: async () => ++statusCalls === 13 ? ready : waiting,
    retry: async () => { assert.fail('background observation must never write the queue'); },
    issueReadyLaunch: async (scope, target) => {
      launchCalls += 1;
      assert.equal(scope.projectId, 503);
      assert.equal(target, ready);
      return launch();
    }
  }, {
    schedule: (callback, delay) => { scheduled.push({ callback, delay }); return callback; },
    cancel: () => undefined
  });

  await controller.open(workspace, 'lfh_ifc');
  const delays = [];
  for (let i = 0; i < 13; i += 1) {
    const next = scheduled.shift();
    assert.ok(next, `registered job must still be observed at check ${i + 1}`);
    delays.push(next.delay);
    next.callback();
    for (let n = 0; n < 5; n += 1) await Promise.resolve();
  }
  assert.deepEqual(new Set(delays), new Set([15000]));
  assert.equal(openCalls, 1);
  assert.equal(statusCalls, 13);
  assert.equal(launchCalls, 1);
  assert.equal(controller.result?.viewerLaunch?.launchCode, 'launch-once');
  assert.equal(scheduled.length, 0);
});

test('registered queue waiting cannot become a rapid loop from a malformed server timer', async () => {
  for (const pollAfterMs of [NaN, Number.MAX_SAFE_INTEGER]) {
    const delays: number[] = [];
    const controller = new FileModelPreviewController({
      open: async () => result('WORKER_UNAVAILABLE', { jobId: 'lbj_registered', pollAfterMs }),
      status: async () => { assert.fail('no status timer is fired by this fixture'); },
      retry: async () => { assert.fail('must not submit'); }
    }, { schedule: (_callback, delay) => { delays.push(delay); return delay; }, cancel: () => undefined });
    await controller.open(workspace, 'lfh_ifc');
    assert.deepEqual(delays, [15000]);
  }
});

test('returning to the foreground starts one new bounded worker recovery round', async () => {
  const scheduled: Array<() => void> = [];
  let statusCalls = 0;
  const controller = new FileModelPreviewController({
    open: async () => result('WORKER_UNAVAILABLE'),
    status: async () => { statusCalls += 1; return result('WORKER_UNAVAILABLE'); },
    retry: async () => { throw new Error('must not retry'); }
  }, {
    schedule: (callback) => { scheduled.push(callback); return callback; },
    cancel: () => undefined
  });

  await controller.open(workspace, 'lfh_ifc');
  for (let index = 0; index < 12; index += 1) {
    scheduled.shift()?.();
    await Promise.resolve();
    await Promise.resolve();
  }
  controller.setVisible(false);
  assert.equal(statusCalls, 12);
  controller.setVisible(true);
  await Promise.resolve();
  await Promise.resolve();

  assert.equal(statusCalls, 13);
  assert.equal(scheduled.length, 1);
});

test('foreground recovery joins an in-flight status read instead of sending another GET', async () => {
  const scheduled: Array<() => void> = [];
  let release: ((value: ValidFileModelPreviewResult) => void) | undefined;
  const pending = new Promise<ValidFileModelPreviewResult>((resolve) => { release = resolve; });
  let statusCalls = 0;
  const controller = new FileModelPreviewController({
    open: async () => result('WORKER_UNAVAILABLE'),
    status: async () => { statusCalls += 1; return pending; },
    retry: async () => { throw new Error('must not retry'); }
  }, {
    schedule: (callback) => { scheduled.push(callback); return callback; },
    cancel: () => undefined
  });

  await controller.open(workspace, 'lfh_ifc');
  scheduled.shift()?.();
  controller.setVisible(false);
  controller.setVisible(true);

  assert.equal(statusCalls, 1);
  release?.(result('READY', { viewerLaunch: launch() }));
  await Promise.resolve();
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(controller.result?.state, 'READY');
});

test('a cancelled timer callback cannot restart status polling after foreground recovery', async () => {
  const scheduled: Array<() => void> = [];
  let statusCalls = 0;
  const controller = new FileModelPreviewController({
    open: async () => result('WORKER_UNAVAILABLE'),
    status: async () => { statusCalls += 1; return result('WORKER_UNAVAILABLE'); },
    retry: async () => { throw new Error('must not retry'); }
  }, {
    schedule: (callback) => { scheduled.push(callback); return callback; },
    cancel: () => undefined
  });

  await controller.open(workspace, 'lfh_ifc');
  const cancelledCallback = scheduled[0]!;
  controller.setVisible(false);
  controller.setVisible(true);
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(statusCalls, 1);

  cancelledCallback();
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(statusCalls, 1);
});

test('authorization failures stop automatic checks and foreground does not unblock them', async () => {
  for (const error of [
    new ApiError('DENIED', '拒绝', '', undefined, 401),
    new ApiError('DENIED', '拒绝', '', undefined, 403),
    new ApiError('HTTP_401', '拒绝'),
    new ApiError('HTTP_403', '拒绝'),
    new ApiError('COLLAB_SESSION_EXPIRED', '会话已失效')
  ]) {
    const scheduled: Array<() => void> = [];
    let statusCalls = 0;
    const controller = new FileModelPreviewController({
      open: async () => result('WORKER_UNAVAILABLE'),
      status: async () => { statusCalls += 1; throw error; },
      retry: async () => { throw new Error('must not retry'); }
    }, {
      schedule: (callback) => { scheduled.push(callback); return callback; },
      cancel: () => undefined
    });

    await controller.open(workspace, 'lfh_ifc');
    scheduled.shift()?.();
    await Promise.resolve();
    await Promise.resolve();
    assert.equal(controller.error, error);
    assert.equal(scheduled.length, 0, `${error.code} must stop automatic checks`);
    controller.setVisible(false);
    controller.setVisible(true);
    await Promise.resolve();
    assert.equal(statusCalls, 1, `${error.code} must not resume on visibility changes`);
  }
});

test('manual recheck reads status only and joins an existing status request', async () => {
  let openCalls = 0;
  let retryCalls = 0;
  let statusCalls = 0;
  let release: ((value: ValidFileModelPreviewResult) => void) | undefined;
  const pending = new Promise<ValidFileModelPreviewResult>((resolve) => { release = resolve; });
  const controller = new FileModelPreviewController({
    open: async () => { openCalls += 1; return result('WORKER_UNAVAILABLE'); },
    status: async () => { statusCalls += 1; return pending; },
    retry: async () => { retryCalls += 1; return result('QUEUED'); }
  }, { schedule: () => null, cancel: () => undefined });

  await controller.open(workspace, 'lfh_ifc');
  const first = controller.checkStatus();
  const second = controller.checkStatus();
  assert.equal(controller.checking, true);
  assert.equal(statusCalls, 1);
  release?.(result('QUEUED'));
  await Promise.all([first, second]);
  assert.equal(controller.checking, false);
  assert.equal(controller.result?.state, 'QUEUED');
  assert.equal(openCalls, 1);
  assert.equal(retryCalls, 0);
});

test('an explicit conversion retry cannot race an in-flight read-only check', async () => {
  let retryCalls = 0;
  let release: ((value: ValidFileModelPreviewResult) => void) | undefined;
  const pending = new Promise<ValidFileModelPreviewResult>((resolve) => { release = resolve; });
  const controller = new FileModelPreviewController({
    open: async () => result('FAILED', { allowedActions: ['VIEW_MODEL', 'RETRY_LIGHTWEIGHT'] }),
    status: () => pending,
    retry: async () => { retryCalls += 1; return result('QUEUED'); }
  }, { schedule: () => null, cancel: () => undefined });

  await controller.open(workspace, 'lfh_ifc');
  const check = controller.checkStatus();
  await controller.retry();
  assert.equal(retryCalls, 0);
  release?.(result('READY', { viewerLaunch: launch() }));
  await check;
  assert.equal(controller.result?.state, 'READY');
});

test('worker recovery respects the five-second floor, longer server intervals and a bounded network-failure budget', async () => {
  for (const [pollAfterMs, expectedDelay] of [[1, 5000], [18000, 18000]]) {
    const scheduled: Array<{ callback: () => void; delay: number }> = [];
    let statusCalls = 0;
    const networkError = new TypeError('fixture offline');
    const controller = new FileModelPreviewController({
      open: async () => result('WORKER_UNAVAILABLE', { pollAfterMs }),
      status: async () => { statusCalls += 1; throw networkError; },
      retry: async () => { throw new Error('must not retry'); }
    }, {
      schedule: (callback, delay) => { scheduled.push({ callback, delay }); return callback; },
      cancel: () => undefined
    });
    await controller.open(workspace, 'lfh_ifc');
    for (let index = 0; index < 12; index += 1) {
      const next = scheduled.shift();
      assert.ok(next);
      assert.equal(next.delay, expectedDelay);
      next.callback();
      await Promise.resolve();
      await Promise.resolve();
    }
    assert.equal(controller.error, networkError);
    assert.equal(controller.result?.state, 'WORKER_UNAVAILABLE');
    assert.equal(statusCalls, 12);
    assert.equal(scheduled.length, 0);
  }
});

test('late status failures cannot block a new project and late finalizers cannot clear its checking state', async () => {
  let rejectOld: ((error: unknown) => void) | undefined;
  let releaseNew: ((value: ValidFileModelPreviewResult) => void) | undefined;
  const old = new Promise<ValidFileModelPreviewResult>((_resolve, reject) => { rejectOld = reject; });
  const fresh = new Promise<ValidFileModelPreviewResult>((resolve) => { releaseNew = resolve; });
  const scopes: Array<[number, string]> = [];
  const controller = new FileModelPreviewController({
    open: async () => result('WORKER_UNAVAILABLE'),
    status: (scope, fileId) => { scopes.push([scope.projectId, fileId]); return fileId === 'lfh_old' ? old : fresh; },
    retry: async () => { throw new Error('must not retry'); }
  }, { schedule: () => null, cancel: () => undefined });
  await controller.open(workspace, 'lfh_old');
  const oldCheck = controller.checkStatus();
  const otherWorkspace = { ...workspace, projectId: 504 };
  await controller.open(otherWorkspace, 'lfh_new');
  const newCheck = controller.checkStatus();
  rejectOld?.(new ApiError('DENIED', 'fixture denied', '', undefined, 403));
  await oldCheck;
  assert.equal(controller.error, null);
  assert.equal(controller.checking, true);
  releaseNew?.(result('READY', { projectId: '504', fileId: 'lfh_new', viewerLaunch: launch() }));
  await newCheck;
  assert.equal(controller.checking, false);
  assert.equal(controller.result?.state, 'READY');
  assert.deepEqual(scopes, [[503, 'lfh_old'], [504, 'lfh_new']]);
});

test('disposed status reads cannot apply a late READY or restart polling', async () => {
  let release: ((value: ValidFileModelPreviewResult) => void) | undefined;
  const pending = new Promise<ValidFileModelPreviewResult>((resolve) => { release = resolve; });
  let schedules = 0;
  const controller = new FileModelPreviewController({
    open: async () => result('WORKER_UNAVAILABLE'), status: () => pending,
    retry: async () => { throw new Error('must not retry'); }
  }, { schedule: () => { schedules += 1; return null; }, cancel: () => undefined });
  await controller.open(workspace, 'lfh_ifc');
  const check = controller.checkStatus();
  controller.dispose();
  release?.(result('READY', { viewerLaunch: launch() }));
  await check;
  assert.equal(controller.workspace, null);
  assert.equal(controller.result?.state, 'WORKER_UNAVAILABLE');
  assert.equal(controller.checking, false);
  assert.equal(schedules, 1);
});

test('manual checks cannot race an initial submission and can recover its error without resubmitting', async () => {
  let rejectOpen: ((error: unknown) => void) | undefined;
  const pending = new Promise<ValidFileModelPreviewResult>((_resolve, reject) => { rejectOpen = reject; });
  let openCalls = 0;
  let statusCalls = 0;
  const controller = new FileModelPreviewController({
    open: () => { openCalls += 1; return pending; },
    status: async () => { statusCalls += 1; return result('READY', { viewerLaunch: launch() }); },
    retry: async () => { throw new Error('must not retry'); }
  }, { schedule: () => null, cancel: () => undefined });
  const open = controller.open(workspace, 'lfh_ifc');
  await controller.checkStatus();
  assert.equal(statusCalls, 0);
  rejectOpen?.(new TypeError('fixture unavailable'));
  await open;
  await controller.checkStatus();
  assert.equal(statusCalls, 1);
  assert.equal(openCalls, 1);
  assert.equal(controller.error, null);
  assert.equal(controller.result?.state, 'READY');
});

test('only a successful explicit status check can resume polling after authorization rejection', async () => {
  const scheduled: Array<() => void> = [];
  let statusCalls = 0;
  const controller = new FileModelPreviewController({
    open: async () => result('WORKER_UNAVAILABLE'),
    status: async () => {
      statusCalls += 1;
      if (statusCalls < 3) throw new ApiError('DENIED', 'fixture forbidden', '', undefined, 403);
      return result('QUEUED');
    },
    retry: async () => { throw new Error('must not retry'); }
  }, { schedule: callback => { scheduled.push(callback); return callback; }, cancel: () => undefined });
  await controller.open(workspace, 'lfh_ifc');
  scheduled.shift()?.();
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(scheduled.length, 0);
  await controller.checkStatus();
  assert.equal(statusCalls, 2);
  assert.equal(scheduled.length, 0);
  controller.setVisible(false);
  controller.setVisible(true);
  assert.equal(statusCalls, 2);
  await controller.checkStatus();
  assert.equal(statusCalls, 3);
  assert.equal(controller.result?.state, 'QUEUED');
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

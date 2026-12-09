import assert from 'node:assert/strict';
import test from 'node:test';
import type { NasInitializationRun, NasProjectCurrentRun } from '../api/nasInitialization';
import { createProjectFileIngestionStatus } from './projectFileIngestionStatus';

const firstProject = 'nsp_11111111-1111-4111-8111-111111111111';
const secondProject = 'nsp_22222222-2222-4222-8222-222222222222';
const runHandle = 'nsr_33333333-3333-4333-8333-333333333333';
function run(overrides: Partial<NasInitializationRun> = {}): NasInitializationRun {
  return {
    projectHandle: firstProject, runHandle, generation: 1, rowVersion: 4,
    mode: 'INITIALIZE', status: 'RUNNING', phase: 'OBJECTIFY', updatedAt: '2026-11-02T08:00:00Z',
    canCancel: true, canResume: false, canPause: false, canRetry: false, projectNavigationPath: null,
    progress: { observed: 10, eligible: 10, objectified: 4, verified: 4, excluded: 0, waiting: 0, problem: 0,
      observedBytes: 100, verifiedBytes: 40, inventoryComplete: true, totalFiles: 10, totalBytes: 100, transferredBytes: null },
    ...overrides
  };
}
function response(currentRun = run()): NasProjectCurrentRun {
  return { projectHandle: currentRun.projectHandle, currentRun, canInitialize: false };
}
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(done => { resolve = done; });
  return { promise, resolve };
}

test('changing projects invalidates the old response and aborts its request', async () => {
  const old = deferred<NasProjectCurrentRun>();
  const signals: AbortSignal[] = [];
  const status = createProjectFileIngestionStatus({ fetch: async (projectId, signal) => {
    signals.push(signal);
    return projectId === 1 ? old.promise : response(run({ projectHandle: secondProject }));
  } });
  const pending = status.select(1);
  await status.select(2);
  old.resolve(response());
  await pending;
  assert.equal(signals[0]?.aborted, true);
  assert.equal(status.state.projectId, 2);
  assert.equal(status.state.currentRun?.projectHandle, secondProject);
});

test('timer and manual refresh share one pending request for the current project', async () => {
  const pending = deferred<NasProjectCurrentRun>();
  let calls = 0;
  const status = createProjectFileIngestionStatus({ fetch: async () => { calls++; return pending.promise; } });
  const selected = status.select(1);
  const refreshed = status.refresh();
  assert.equal(calls, 1);
  pending.resolve(response());
  await Promise.all([selected, refreshed]);
  assert.equal(status.state.loaded, true);
});

test('a failed refresh retains the last trusted progress with a stale marker until recovery', async () => {
  let failure = false;
  const status = createProjectFileIngestionStatus({ fetch: async () => {
    if (failure) throw new Error('连接中断');
    return response();
  } });
  await status.select(1);
  failure = true;
  await status.refresh();
  assert.equal(status.state.snapshot?.verifiedFiles, 4);
  assert.equal(status.state.stale, true);
  assert.equal(status.state.error, '连接中断');
  failure = false;
  await status.refresh();
  assert.equal(status.state.stale, false);
  assert.equal(status.state.error, '');
});

test('an older version cannot replace newer progress for the same run', async () => {
  let current = response();
  const status = createProjectFileIngestionStatus({ fetch: async () => current });
  await status.select(1);
  current = response(run({ rowVersion: 3, progress: { ...run().progress, verified: 2, verifiedBytes: 20 } }));
  await status.refresh();
  assert.equal(status.state.currentRun?.rowVersion, 4);
  assert.equal(status.state.snapshot?.verifiedFiles, 4);
  assert.equal(status.state.stale, true);
});

test('a mismatched project handle never replaces the selected project snapshot', async () => {
  let current = response();
  const status = createProjectFileIngestionStatus({ fetch: async () => current });
  await status.select(1);
  current = { ...response(run({ projectHandle: secondProject })), projectHandle: firstProject };
  await status.refresh();
  assert.equal(status.state.currentRun?.projectHandle, firstProject);
  assert.equal(status.state.stale, true);
  current = response(run({ projectHandle: secondProject }));
  await status.refresh();
  assert.equal(status.state.projectHandle, firstProject);
});

test('invalid progress cannot overwrite the last trusted snapshot', async () => {
  let current = response();
  const status = createProjectFileIngestionStatus({ fetch: async () => current });
  await status.select(1);
  for (const broken of [
    { verified: -1 }, { verified: 11 }, { verifiedBytes: Number.NaN },
    { totalFiles: -1 }, { totalBytes: null }, { transferredBytes: -10 }
  ]) {
    current = response(run({ rowVersion: 5, progress: { ...run().progress, ...broken } }));
    await status.refresh();
    assert.equal(status.state.currentRun?.rowVersion, 4);
    assert.equal(status.state.snapshot?.verifiedFiles, 4);
    assert.equal(status.state.stale, true);
  }
});

test('authentication or project-access rejection clears cached privileged data', async () => {
  for (const code of [401, 403]) {
    let denied = false;
    const status = createProjectFileIngestionStatus({ fetch: async () => {
      if (denied) throw Object.assign(new Error('无权查看接入状态'), { status: code });
      return response();
    } });
    await status.select(1);
    denied = true;
    await status.refresh();
    assert.equal(status.state.currentRun, null);
    assert.equal(status.state.snapshot, null);
    assert.equal(status.state.projectHandle, null);
    assert.equal(status.state.loaded, false);
    assert.equal(status.state.canInitialize, false);
    assert.equal(status.state.error, '无权查看接入状态');
  }
});

test('permission rejection stops automatic reads until an explicit successful retry', async () => {
  for (const code of [401, 403]) {
    let result: 'denied' | 'network' | 'success' = 'denied';
    let calls = 0;
    const status = createProjectFileIngestionStatus({ fetch: async () => {
      calls++;
      if (result === 'denied') throw Object.assign(new Error('无权查看接入状态'), { status: code });
      if (result === 'network') throw new Error('连接中断');
      return response();
    } });
    await status.select(1);
    assert.equal(status.state.permissionDenied, true);
    await status.refresh();
    assert.equal(calls, 1);
    result = 'network';
    await status.refresh({ retryPermission: true });
    assert.equal(calls, 2);
    assert.equal(status.state.permissionDenied, true);
    await status.refresh();
    assert.equal(calls, 2);
    result = 'success';
    await status.refresh({ retryPermission: true });
    assert.equal(calls, 3);
    assert.equal(status.state.permissionDenied, false);
    assert.equal(status.state.snapshot?.verifiedFiles, 4);
    await status.refresh();
    assert.equal(calls, 4);
  }
});

test('selecting another project clears the permission latch and reads its own status', async () => {
  let calls = 0;
  const status = createProjectFileIngestionStatus({ fetch: async projectId => {
    calls++;
    if (projectId === 1) throw Object.assign(new Error('无权查看接入状态'), { status: 403 });
    return response(run({ projectHandle: secondProject }));
  } });
  await status.select(1);
  assert.equal(status.state.permissionDenied, true);
  await status.select(2);
  assert.equal(calls, 2);
  assert.equal(status.state.permissionDenied, false);
  assert.equal(status.state.projectHandle, secondProject);
});

test('disposal aborts an active read and ignores its late response without making further calls', async () => {
  const pending = deferred<NasProjectCurrentRun>();
  let signal: AbortSignal | undefined;
  let calls = 0;
  const status = createProjectFileIngestionStatus({ fetch: async (_projectId, requestSignal) => {
    calls++; signal = requestSignal; return pending.promise;
  } });
  const loading = status.select(1);
  status.dispose();
  pending.resolve(response());
  await loading;
  await status.refresh();
  await status.select(2);
  assert.equal(signal?.aborted, true);
  assert.equal(status.state.loaded, false);
  assert.equal(status.state.currentRun, null);
  assert.equal(calls, 1);
});

test('a later generation is accepted but a replaced generation cannot return through another run handle', async () => {
  let current = response();
  const status = createProjectFileIngestionStatus({ fetch: async () => current });
  await status.select(1);
  current = response(run({ generation: 2, rowVersion: 1, runHandle: 'nsr_44444444-4444-4444-8444-444444444444' }));
  await status.refresh();
  assert.equal(status.state.currentRun?.generation, 2);
  current = response(run({ rowVersion: 100 }));
  await status.refresh();
  assert.equal(status.state.currentRun?.generation, 2);
  assert.equal(status.state.stale, true);
});

test('empty responses cannot erase a trusted run or allow an older foreign run to replace it', async () => {
  const trusted = response(run({ generation: 2 }));
  let current: NasProjectCurrentRun = trusted;
  const status = createProjectFileIngestionStatus({ fetch: async () => current });
  await status.select(1);
  for (const incoming of [
    { projectHandle: firstProject, currentRun: null, canInitialize: true },
    { projectHandle: null, currentRun: null, canInitialize: true },
    response(run({ projectHandle: secondProject, generation: 1 })),
    response(run({ generation: 1 }))
  ]) {
    current = incoming;
    await status.refresh();
    assert.equal(status.state.projectHandle, firstProject);
    assert.equal(status.state.currentRun?.generation, 2);
    assert.equal(status.state.snapshot?.verifiedFiles, 4);
    assert.equal(status.state.canInitialize, false);
    assert.equal(status.state.stale, true);
    assert.notEqual(status.state.error, '');
  }
  current = trusted;
  await status.refresh();
  assert.equal(status.state.stale, false);
  assert.equal(status.state.error, '');
});

test('an established project identity is retained even before its first run exists', async () => {
  let current: NasProjectCurrentRun = { projectHandle: firstProject, currentRun: null, canInitialize: true };
  const status = createProjectFileIngestionStatus({ fetch: async () => current });
  await status.select(1);
  assert.equal(status.state.loaded, true);
  assert.equal(status.state.snapshot, null);
  assert.equal(status.state.error, '');
  for (const projectHandle of [null, secondProject]) {
    current = { projectHandle, currentRun: null, canInitialize: true };
    await status.refresh();
    assert.equal(status.state.projectHandle, firstProject);
    assert.equal(status.state.stale, true);
    assert.notEqual(status.state.error, '');
  }
});

test('the same run handle cannot change its generation', async () => {
  let current = response();
  const status = createProjectFileIngestionStatus({ fetch: async () => current });
  await status.select(1);
  current = response(run({ generation: 2, rowVersion: 5 }));
  await status.refresh();
  assert.equal(status.state.currentRun?.generation, 1);
  assert.equal(status.state.currentRun?.rowVersion, 4);
  assert.equal(status.state.stale, true);
});

test('an invalid project identifier cannot issue a request or keep the previous project visible', async () => {
  let calls = 0;
  const status = createProjectFileIngestionStatus({ fetch: async () => { calls++; return response(); } });
  await status.select(1);
  await status.select(Number.NaN);
  assert.equal(calls, 1);
  assert.equal(status.state.snapshot, null);
  assert.equal(status.state.projectId, null);
  assert.match(status.state.error, /项目/);
});

test('a successful null run is distinguishable from an unavailable endpoint', async () => {
  let unavailable = true;
  const status = createProjectFileIngestionStatus({ fetch: async () => {
    if (unavailable) throw Object.assign(new Error('接入状态暂不可用'), { status: 404 });
    return { projectHandle: null, currentRun: null, canInitialize: true };
  } });
  await status.select(1);
  assert.equal(status.state.loaded, false);
  assert.equal(status.state.stale, true);
  assert.notEqual(status.state.error, '');
  unavailable = false;
  await status.refresh();
  assert.equal(status.state.loaded, true);
  assert.equal(status.state.snapshot, null);
  assert.equal(status.state.error, '');
  assert.equal(status.state.canInitialize, true);
});

test('a hidden-page selection can clear the old project without starting a read', async () => {
  let calls = 0;
  const status = createProjectFileIngestionStatus({ fetch: async () => { calls++; return response(); } });
  await status.select(1);
  await status.select(2, false);
  assert.equal(calls, 1);
  assert.equal(status.state.projectId, 2);
  assert.equal(status.state.snapshot, null);
  assert.equal(status.state.loaded, false);
});

test('an incomplete result cannot masquerade as a project with no ingestion', async () => {
  const status = createProjectFileIngestionStatus({ fetch: async () => ({} as NasProjectCurrentRun) });
  await status.select(1);
  assert.equal(status.state.loaded, false);
  assert.equal(status.state.snapshot, null);
  assert.notEqual(status.state.error, '');
});

test('a synchronous fetch failure releases the request slot so a retry can recover', async () => {
  let calls = 0;
  const status = createProjectFileIngestionStatus({ fetch: () => {
    calls++;
    if (calls === 1) throw new Error('请求尚未发出');
    return Promise.resolve(response());
  } });
  await status.select(1);
  assert.equal(status.state.stale, true);
  await status.refresh();
  assert.equal(calls, 2);
  assert.equal(status.state.loaded, true);
  assert.equal(status.state.stale, false);
});

import assert from 'node:assert/strict';
import test from 'node:test';
import type { NasInitializationRun, NasProjectCurrentRunBatch, NasProjectCurrentRunItem } from '../api/nasInitialization';
import { createProjectIngestionBatch, type ProjectIngestionBatchPort } from './projectIngestionBatch';

const projects = (count: number) => Array.from({ length: count }, (_, index) => ({ projectId: index + 1, projectName: `项目 ${index + 1}` }));
function item(projectId: number, active = false): NasProjectCurrentRunItem {
  const projectHandle = `nsp_11111111-1111-4111-8111-${projectId.toString().padStart(12, '0')}`;
  const run: NasInitializationRun = {
    projectHandle, runHandle: `nsr_22222222-2222-4222-8222-${projectId.toString().padStart(12, '0')}`,
    generation: 1, rowVersion: 1, mode: 'INITIALIZE', status: 'RUNNING', phase: 'OBJECTIFY',
    updatedAt: '2026-11-02T08:00:00Z', canCancel: true, canResume: false, canPause: false, canRetry: false, projectNavigationPath: null,
    progress: { observed: 4, eligible: 4, objectified: 2, verified: 1, excluded: 0,
      waiting: 2, problem: 1, observedBytes: 4000, verifiedBytes: 1000,
      inventoryComplete: true, totalFiles: 4, totalBytes: 4000, transferredBytes: 2000 }
  };
  return { projectId, projectHandle: active ? projectHandle : null, currentRun: active ? run : null, canInitialize: true };
}

function port(fetch: ProjectIngestionBatchPort['fetch']): ProjectIngestionBatchPort {
  return { fetch, setTimer: () => 1, clearTimer: () => undefined };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(done => { resolve = done; });
  return { promise, resolve };
}

test('only one batch for the current page is fetched even when there are more than fifty projects', async () => {
  const calls: number[][] = [];
  const batch = createProjectIngestionBatch(port(async ids => {
    calls.push([...ids]); return { items: ids.map(id => item(id)) };
  }));
  await batch.setProjects(projects(55));
  assert.equal(calls.length, 0);
  await batch.setVisible(true);
  assert.deepEqual(calls, [projects(20).map(project => project.projectId)]);
  assert.equal(batch.state.rows.length, 20);
  assert.equal(batch.state.rows[0].item?.currentRun, null);
  await batch.setPage(3);
  assert.deepEqual(calls[1], Array.from({ length: 15 }, (_, index) => index + 41));
  assert.equal(batch.state.rows.length, 15);
  assert.equal(batch.state.pageCount, 3);
  batch.dispose();
});

test('an incomplete, extra or duplicate project response is rejected atomically and keeps prior facts', async () => {
  let response: NasProjectCurrentRunBatch = { items: [item(1, true), item(2, true)] };
  const batch = createProjectIngestionBatch(port(async () => response));
  await batch.setProjects(projects(2)); await batch.setVisible(true);
  for (const invalid of [[item(1)], [item(1), item(2), item(3)], [item(1), item(1)]]) {
    response = { items: invalid };
    await batch.refresh();
    assert.equal(batch.state.rows[0].snapshot?.verifiedFiles, 1);
    assert.equal(batch.state.rows[1].snapshot?.verifiedFiles, 1);
    assert.equal(batch.state.rows[0].stale, true);
    assert.ok(batch.state.error);
  }
  batch.dispose();
});

test('mismatched handles and invalid progress cannot replace any accepted row in the batch', async () => {
  let response: NasProjectCurrentRunBatch = { items: [item(1, true), item(2, true)] };
  const batch = createProjectIngestionBatch(port(async () => response));
  await batch.setProjects(projects(2)); await batch.setVisible(true);
  const wrongOwner = item(2, true); wrongOwner.currentRun!.projectHandle = item(1, true).projectHandle!;
  const badProgress = item(2, true); badProgress.currentRun!.progress.verified = 99;
  const duplicateHandle = item(1, true); duplicateHandle.projectId = 2;
  for (const invalid of [wrongOwner, badProgress, duplicateHandle]) {
    const validNewer = item(1, true); validNewer.currentRun!.rowVersion = 2;
    validNewer.currentRun!.progress.verified = 2; validNewer.currentRun!.progress.waiting = 1;
    response = { items: [validNewer, invalid] };
    await batch.refresh();
    assert.equal(batch.state.rows[0].snapshot?.verifiedFiles, 1);
    assert.equal(batch.state.rows[1].snapshot?.verifiedFiles, 1);
    assert.equal(batch.state.rows[0].stale, true);
  }
  batch.dispose();
});

test('run generations and row versions never regress or silently lose an existing run', async () => {
  const initial = item(1, true); initial.currentRun!.generation = 2; initial.currentRun!.rowVersion = 3;
  let response: NasProjectCurrentRunBatch = { items: [initial] };
  const batch = createProjectIngestionBatch(port(async () => response));
  await batch.setProjects(projects(1)); await batch.setVisible(true);
  const cases: NasProjectCurrentRunItem[] = [];
  const lowerVersion = structuredClone(initial); lowerVersion.currentRun!.rowVersion = 2; cases.push(lowerVersion);
  const lowerGeneration = structuredClone(initial); lowerGeneration.currentRun!.generation = 1; lowerGeneration.currentRun!.rowVersion = 99; cases.push(lowerGeneration);
  const changedRun = structuredClone(initial); changedRun.currentRun!.runHandle = item(2, true).currentRun!.runHandle; cases.push(changedRun);
  const reusedRun = structuredClone(initial); reusedRun.currentRun!.generation = 3; cases.push(reusedRun);
  cases.push({ ...initial, currentRun: null });
  for (const invalid of cases) {
    response = { items: [invalid] }; await batch.refresh();
    assert.equal(batch.state.rows[0].item?.currentRun?.generation, 2);
    assert.equal(batch.state.rows[0].item?.currentRun?.rowVersion, 3);
    assert.equal(batch.state.rows[0].item?.currentRun?.runHandle, initial.currentRun!.runHandle);
    assert.equal(batch.state.rows[0].stale, true);
  }
  const next = structuredClone(initial); next.currentRun!.generation = 3;
  next.currentRun!.rowVersion = 0; next.currentRun!.runHandle = item(2, true).currentRun!.runHandle;
  response = { items: [next] }; await batch.refresh();
  assert.equal(batch.state.rows[0].item?.currentRun?.generation, 3);
  assert.equal(batch.state.rows[0].stale, false);
  batch.dispose();
});

test('concurrent refresh requests share a single in-flight page request', async () => {
  let calls = 0; const pending = deferred<NasProjectCurrentRunBatch>();
  const batch = createProjectIngestionBatch(port(async () => { calls += 1; return pending.promise; }));
  await batch.setProjects(projects(1));
  const first = batch.setVisible(true); const second = batch.refresh();
  assert.equal(calls, 1);
  pending.resolve({ items: [item(1, true)] }); await Promise.all([first, second]);
  assert.equal(batch.state.loading, false);
  assert.equal(batch.state.rows[0].snapshot?.verifiedFiles, 1);
  batch.dispose();
});

test('changing pages aborts the old request and late responses cannot publish or clear newer loading', async () => {
  const pending: Array<{ ids: number[]; signal: AbortSignal; result: ReturnType<typeof deferred<NasProjectCurrentRunBatch>> }> = [];
  const batch = createProjectIngestionBatch(port(async (ids, signal) => {
    const result = deferred<NasProjectCurrentRunBatch>(); pending.push({ ids, signal, result }); return result.promise;
  }));
  await batch.setProjects(projects(21)); const first = batch.setVisible(true);
  const second = batch.setPage(2);
  assert.equal(pending.length, 2);
  assert.equal(pending[0].signal.aborted, true);
  pending[0].result.resolve({ items: pending[0].ids.map(id => item(id, true)) }); await first;
  assert.equal(batch.state.page, 2);
  assert.equal(batch.state.loading, true);
  assert.equal(batch.state.rows[0].item, null);
  pending[1].result.resolve({ items: [item(21, true)] }); await second;
  const third = batch.setPage(1);
  assert.equal(batch.state.rows[0].item, null);
  pending[2].result.resolve({ items: pending[2].ids.map(id => item(id)) }); await third;
  batch.dispose();
});

test('permission failures clear every cached page and do not pretend that projects have no task', async () => {
  let denied = false;
  const batch = createProjectIngestionBatch(port(async ids => {
    if (denied) throw { response: { status: 403 } };
    return { items: ids.map(id => item(id, true)) };
  }));
  await batch.setProjects(projects(21)); await batch.setVisible(true); await batch.setPage(2);
  denied = true; await batch.refresh();
  assert.equal(batch.state.permissionDenied, true);
  assert.equal(batch.state.rows[0].item, null);
  assert.equal(batch.state.rows[0].snapshot, null);
  assert.ok(batch.state.error);
  await batch.setPage(1);
  assert.equal(batch.state.rows[0].item, null);
  assert.equal(batch.state.rows[0].snapshot, null);
  batch.dispose();
});

test('active pages poll after five seconds and settled pages after thirty seconds without overlapping requests', async () => {
  const timers = new Map<number, { callback: () => void; delay: number }>(); let timerId = 0; let calls = 0;
  let active = true;
  const batch = createProjectIngestionBatch({
    fetch: async ids => { calls += 1; return { items: ids.map(id => item(id, active)) }; },
    setTimer: (callback, delay) => { const id = ++timerId; timers.set(id, { callback, delay }); return id; },
    clearTimer: handle => { timers.delete(Number(handle)); }
  });
  await batch.setProjects(projects(1)); await batch.setVisible(true);
  assert.equal(timers.size, 1);
  assert.equal([...timers.values()][0].delay, 5000);
  active = false;
  // A new project list deliberately starts without an old active task.
  await batch.setProjects([{ projectId: 2, projectName: '项目 2' }]);
  assert.equal(timers.size, 1);
  assert.equal([...timers.values()][0].delay, 30000);
  const [key, timer] = [...timers.entries()][0]; timers.delete(key); timer.callback();
  await batch.refresh();
  assert.equal(calls, 3);
  assert.equal(timers.size, 1);
  batch.dispose(); assert.equal(timers.size, 0);
});

test('hidden and disposed views cancel work and late responses cannot restore cleared state', async () => {
  const pending: Array<{ signal: AbortSignal; result: ReturnType<typeof deferred<NasProjectCurrentRunBatch>> }> = [];
  const batch = createProjectIngestionBatch(port(async (_ids, signal) => {
    const result = deferred<NasProjectCurrentRunBatch>(); pending.push({ signal, result }); return result.promise;
  }));
  await batch.setProjects(projects(1)); const first = batch.setVisible(true);
  await batch.setVisible(false);
  assert.equal(pending[0].signal.aborted, true);
  await batch.refresh(); assert.equal(pending.length, 1);
  pending[0].result.resolve({ items: [item(1, true)] }); await first;
  assert.equal(batch.state.rows[0].item, null);
  const second = batch.setVisible(true); batch.dispose();
  assert.equal(pending[1].signal.aborted, true);
  pending[1].result.resolve({ items: [item(1, true)] }); await second;
  assert.equal(batch.state.rows[0].item, null);
  await batch.refresh(); assert.equal(pending.length, 2);
});

test('changed project access prunes old cache and invalid input never becomes a request', async () => {
  let calls = 0;
  const pending = deferred<NasProjectCurrentRunBatch>(); let wait = false;
  const batch = createProjectIngestionBatch(port(async ids => {
    calls += 1; return wait ? pending.promise : { items: ids.map(id => item(id, true)) };
  }));
  await batch.setProjects(projects(1)); await batch.setVisible(true);
  await batch.setProjects([]);
  wait = true; const returned = batch.setProjects(projects(1));
  assert.equal(batch.state.rows[0].item, null);
  pending.resolve({ items: [item(1, true)] }); await returned;
  const previousCalls = calls;
  await batch.setProjects([{ projectId: 1, projectName: '一' }, { projectId: 1, projectName: '重复' }]);
  assert.equal(calls, previousCalls); assert.ok(batch.state.error);
  await batch.setProjects([{ projectId: 0, projectName: '无效' }]);
  assert.equal(calls, previousCalls); assert.ok(batch.state.error);
  assert.equal(batch.state.rows.length, 0);
  batch.dispose();
});

test('a project on another page cannot reuse an already associated project handle', async () => {
  const batch = createProjectIngestionBatch(port(async ids => ({ items: ids.map(id => {
    if (id !== 21) return item(id, true);
    return { ...item(1, true), projectId: 21 };
  }) })));
  await batch.setProjects(projects(21)); await batch.setVisible(true); await batch.setPage(2);
  assert.equal(batch.state.rows[0].item, null);
  assert.ok(batch.state.error);
  batch.dispose();
});

test('network failures remain distinct from no task and a synchronous transport error does not lock refresh', async () => {
  let calls = 0; let fail = true;
  const batch = createProjectIngestionBatch(port(ids => {
    calls += 1;
    if (fail) throw new Error('offline');
    return Promise.resolve({ items: ids.map(id => item(id, true)) });
  }));
  await batch.setProjects(projects(1)); await batch.setVisible(true);
  assert.equal(batch.state.rows[0].item, null); assert.ok(batch.state.rows[0].error);
  fail = false; await batch.refresh();
  assert.equal(calls, 2); assert.equal(batch.state.rows[0].snapshot?.verifiedFiles, 1);
  fail = true; await batch.refresh();
  assert.equal(batch.state.rows[0].snapshot?.verifiedFiles, 1);
  assert.equal(batch.state.rows[0].stale, true); assert.ok(batch.state.rows[0].error);
  batch.dispose();
});

test('a run handle cannot belong to two project identities in the first batch', async () => {
  const first = item(1, true); const second = item(2, true);
  second.currentRun!.runHandle = first.currentRun!.runHandle;
  const batch = createProjectIngestionBatch(port(async () => ({ items: [first, second] })));
  await batch.setProjects(projects(2)); await batch.setVisible(true);
  assert.equal(batch.state.rows[0].item, null);
  assert.equal(batch.state.rows[1].item, null);
  assert.ok(batch.state.error); batch.dispose();
});

test('a normalized 401 response clears progress and stops automatic polling across visibility changes', async () => {
  let denied = false; let calls = 0; const timers = new Map<number, () => void>(); let timerId = 0;
  const batch = createProjectIngestionBatch({
    fetch: async ids => {
      calls += 1;
      if (denied) throw { status: 401 };
      return { items: ids.map(id => item(id, true)) };
    },
    setTimer: callback => { const id = ++timerId; timers.set(id, callback); return id; },
    clearTimer: handle => { timers.delete(Number(handle)); }
  });
  await batch.setProjects(projects(1)); await batch.setVisible(true);
  denied = true; await batch.refresh();
  assert.equal(batch.state.permissionDenied, true); assert.equal(batch.state.rows[0].snapshot, null);
  assert.equal(timers.size, 0);
  await batch.setVisible(false); await batch.setVisible(true); await batch.refresh();
  assert.equal(calls, 2); assert.equal(timers.size, 0);
  batch.dispose();
});

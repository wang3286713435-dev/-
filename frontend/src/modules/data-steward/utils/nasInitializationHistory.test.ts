import assert from 'node:assert/strict';
import test from 'node:test';
import { createNasInitializationHistory } from './nasInitializationHistory';
import type { NasInitializationRun, NasInitializationRunPage } from '../api/nasInitialization';

const project = 'nsp_11111111-1111-4111-8111-111111111111';

function run(generation: number, owner = project): NasInitializationRun {
  return { projectHandle: owner, runHandle: `nsr_33333333-3333-4333-8333-${generation.toString().padStart(12, '0')}`,
    generation, rowVersion: 1, mode: 'INITIALIZE', status: 'CANCELLED', phase: 'INVENTORY', updatedAt: '2026-10-25T00:00:00Z',
    canCancel: false, canResume: false, canPause: false, canRetry: false, projectNavigationPath: null,
    progress: { observed: 0, eligible: 0, objectified: 0, verified: 0, excluded: 0, waiting: 0, problem: 0, observedBytes: 0, verifiedBytes: 0,
      inventoryComplete: false, totalFiles: null, totalBytes: null, transferredBytes: null } };
}

test('revoked history access removes cached records and pagination', async () => {
  let denied = false;
  const history = createNasInitializationHistory({ list: async () => {
    if (denied) throw Object.assign(new Error('无权访问'), { status: 403 });
    return { items: [run(1)], nextBeforeGeneration: null };
  } });
  await history.select(project);
  assert.equal(history.state.items.length, 1);
  denied = true;
  await history.refresh();
  assert.deepEqual(history.state.items, []);
  assert.equal(history.state.loaded, false);
  assert.equal(history.state.nextBeforeGeneration, null);
});

test('run history loads a bounded independent read without changing the current-run panel', async () => {
  const calls: unknown[][] = [];
  const history = createNasInitializationHistory({ list: async (...args) => {
    calls.push(args); return { items: [], nextBeforeGeneration: null };
  } });
  await history.select(project);
  assert.equal(history.state.project, project);
  assert.equal(history.state.loaded, true);
  assert.equal(history.state.busy, false);
  assert.equal(history.state.error, '');
  assert.deepEqual(history.state.items, []);
  assert.deepEqual(calls[0].slice(0, 3), [project, null, 20]);
  assert(calls[0][3] instanceof AbortSignal);
  assert(!('run' in history.state));
  history.dispose();
});

test('wrong-project, unordered, oversized or impossible history pages never become reliable display data', async () => {
  const invalid = [
    { items: [run(2, 'nsp_22222222-2222-4222-8222-222222222222')], nextBeforeGeneration: null },
    { items: [run(1), run(2)], nextBeforeGeneration: null },
    { items: [run(2), { ...run(1), runHandle: run(2).runHandle }], nextBeforeGeneration: null },
    { items: [], nextBeforeGeneration: 1 },
    { items: [run(2)], nextBeforeGeneration: 3 },
    { items: Array.from({ length: 21 }, (_, i) => run(21 - i)), nextBeforeGeneration: null },
    { items: [{ ...run(2), progress: { ...run(2).progress, verified: 1 } }], nextBeforeGeneration: null }
  ];
  for (const page of invalid) {
    const history = createNasInitializationHistory({ list: async () => page });
    await history.select(project);
    assert.equal(history.state.loaded, false);
    assert.deepEqual(history.state.items, []);
    assert.match(history.state.error, /无法加载|无效/);
    history.dispose();
  }
});

test('older history uses the exact generation keyset and does not replace the first page', async () => {
  const calls: (number | null)[] = [];
  const first = Array.from({ length: 20 }, (_, i) => run(25 - i));
  const history = createNasInitializationHistory({ list: async (_project, before) => {
    calls.push(before);
    return before === null ? { items: first, nextBeforeGeneration: 6 }
      : { items: [run(5), run(4)], nextBeforeGeneration: null };
  } });
  await history.select(project);
  await history.more();
  assert.deepEqual(history.state.items.map(item => item.generation), [...first.map(item => item.generation), 5, 4]);
  assert.equal(history.state.nextBeforeGeneration, null);
  await history.more();
  assert.deepEqual(calls, [null, 6]);
  history.dispose();
});

test('project switches and unmount fence late history without overwriting reliable data', async () => {
  let resolveOld!: (page: NasInitializationRunPage) => void;
  let resolveDisposed!: (page: NasInitializationRunPage) => void;
  const old = new Promise<NasInitializationRunPage>(resolve => { resolveOld = resolve; });
  const afterDispose = new Promise<NasInitializationRunPage>(resolve => { resolveDisposed = resolve; });
  const other = 'nsp_22222222-2222-4222-8222-222222222222';
  const signals: AbortSignal[] = [];
  let calls = 0;
  const history = createNasInitializationHistory({ list: async (_project, _before, _limit, signal) => {
    signals.push(signal); calls++;
    return calls === 1 ? old : calls === 2 ? { items: [run(3, other)], nextBeforeGeneration: null } : afterDispose;
  } });
  const pending = history.select(project);
  await history.select(other);
  assert(signals[0].aborted);
  resolveOld({ items: [run(1)], nextBeforeGeneration: null });
  await pending;
  assert.equal(history.state.project, other);
  assert.equal(history.state.items[0].generation, 3);
  const disposed = history.refresh();
  history.dispose();
  assert(signals[2].aborted);
  resolveDisposed({ items: [run(4, other)], nextBeforeGeneration: null });
  await disposed;
  assert.equal(history.state.items[0].generation, 3);
  assert.equal(history.state.busy, false);
});

test('a failed refresh retains the prior page and never displays private failure text', async () => {
  let fail = false;
  const history = createNasInitializationHistory({ list: async () => {
    if (fail) throw new Error('/Volumes/private/bucket/objectKey');
    return { items: [run(2)], nextBeforeGeneration: null };
  } });
  await history.select(project);
  fail = true;
  await history.refresh();
  assert.equal(history.state.loaded, true);
  assert.equal(history.state.items[0].generation, 2);
  assert.match(history.state.error, /暂时无法加载/);
  assert.doesNotMatch(history.state.error, /Volumes|private|bucket|objectKey/);
  await history.select(null);
  assert.deepEqual(history.state.items, []);
  history.dispose();
});

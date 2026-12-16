import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import { ScriptTarget, transpileModule } from 'typescript';

const source = readFileSync(new URL('./ProjectModelsView.vue', import.meta.url), 'utf8');
const pollDelay = Number(source.match(/const POLL_DELAY_MS = ([\d_]+);/)?.[1]?.replaceAll('_', ''));
const beforeMountCleanup = source.match(/onBeforeUnmount\(\(\) => \{[\s\S]*?\n\}\);/)?.[0];
const start = source.indexOf('function canReadInventory()');
const end = source.indexOf('</script>', start);
assert.ok(start >= 0 && end > start && beforeMountCleanup && pollDelay > 0);
const functions = transpileModule(source.slice(start, end), { compilerOptions: { target: ScriptTarget.ES2022 } }).outputText;

const NOW = Date.parse('2026-11-26T12:00:00Z');
const workspace = (projectId = 505, expiresAt = new Date(NOW + 60_000).toISOString()) => ({ projectId, expiresAt });
const inventory = () => ({
  projectId: 505 as number | null, status: 'ready', refreshing: false, loadingMore: false,
  hasMore: true, query: '', items: [] as string[], error: null as Error | null
});
const ref = <T>(value: T) => ({ value });
const expired = new Error('expired selected workspace');
type Read = () => Promise<boolean>;

function harness(visibilityState = 'visible') {
  const operations: (string | number)[][] = [];
  const timers = new Map<number, { callback: () => void; delay: number }>();
  const removedListeners: string[] = [];
  const state = inventory();
  let nextTimer = 0;
  let disposals = 0;
  let activationResets = 0;
  let clears = 0;
  let now = NOW;
  const view = {
    document: {
      visibilityState,
      removeEventListener(event: string) { removedListeners.push(event); }
    },
    Date: { parse: Date.parse, now: () => now },
    window: {
      sessionStorage: {},
      setTimeout(callback: () => void, delay: number) {
        const handle = ++nextTimer;
        timers.set(handle, { callback, delay });
        return handle;
      },
      clearTimeout(handle: number) { timers.delete(handle); }
    },
    viewDisposed: false, inventoryViewGeneration: 0, hasLoadedMore: false, POLL_DELAY_MS: pollDelay,
    pollHandle: undefined as number | undefined,
    pageState: ref('ready'), projectId: ref(505), context: ref<{ projectId: number } | null>({ projectId: 505 }),
    workspaceSession: ref<ReturnType<typeof workspace> | null>(workspace()), canViewModels: ref(true),
    inventoryState: inventory(), inventoryError: ref('当前项目会话已失效'), errorMessage: ref(''),
    modelActivation: { reset() { activationResets++; } },
    inventoryController: {
      get state() { return state; },
      openProject(projectId: number) {
        operations.push(['open', projectId]); state.projectId = projectId; return Promise.resolve(true);
      },
      refresh() {
        operations.push(['refresh']); state.items = []; return Promise.resolve(true);
      },
      setFilters(query: string, format: string) {
        operations.push(['search', query, format]); state.query = query; return Promise.resolve(true);
      },
      loadMore() {
        operations.push(['more']); state.items = [...state.items, 'second page']; return Promise.resolve(true);
      },
      dispose() { disposals++; Object.assign(state, inventory(), { projectId: null }); }
    },
    isWorkspaceSessionInvalid: (error: unknown) => error === expired,
    recoverWorkspaceSession: async () => false,
    clearActiveProjectSession() { clears++; },
    onBeforeUnmount(callback: () => void) { callback(); },
    schedulePoll: undefined as (() => void) | undefined,
    handleVisibilityChange: undefined as (() => void) | undefined,
    runInventoryRead: undefined as ((read: Read) => Promise<void>) | undefined,
    refreshInventory: undefined as (() => Promise<void>) | undefined,
    searchInventory: undefined as ((query: string) => Promise<void>) | undefined,
    loadMoreInventory: undefined as (() => Promise<void>) | undefined,
  };
  runInNewContext(functions, view);
  function fire() {
    const pending = timers.entries().next().value;
    assert.ok(pending);
    const [key, timer] = pending;
    timers.delete(key);
    timer.callback();
  }
  return { view, state, operations, timers, removedListeners, fire,
    unmount: () => runInNewContext(beforeMountCleanup!, view),
    clearCount: () => clears, disposeCount: () => disposals, activationResetCount: () => activationResets,
    advance: (ms: number) => { now += ms; } };
}

test('an idle visible panel discovers uploaded models on the next inventory-only poll', () => {
  const h = harness();
  h.view.schedulePoll!();
  assert.equal(h.timers.size, 1);
  assert.equal([...h.timers.values()][0]!.delay, pollDelay);
  h.fire();
  assert.deepEqual(h.operations, [['refresh']]);
});

test('hidden panels do no work; returning preserves the list and schedules discovery', () => {
  const h = harness();
  h.state.items = h.view.inventoryState.items = ['current model'];
  h.view.schedulePoll!();
  const previousTimer = [...h.timers.values()][0]!;
  h.view.document.visibilityState = 'hidden';
  h.view.handleVisibilityChange!();
  h.view.schedulePoll!();
  previousTimer.callback();
  assert.equal(h.timers.size, 0);
  assert.deepEqual(h.operations, []);
  h.view.document.visibilityState = 'visible';
  h.view.handleVisibilityChange!();
  assert.equal(h.timers.size, 1);
  assert.deepEqual(h.operations, []);
  assert.deepEqual(h.view.inventoryState.items, ['current model']);
});

test('if initially hidden, the first visible event reads the selected project', () => {
  const h = harness('hidden');
  h.view.inventoryState.projectId = null;
  h.view.handleVisibilityChange!();
  assert.deepEqual(h.operations, []);
  h.view.document.visibilityState = 'visible';
  h.view.handleVisibilityChange!();
  assert.deepEqual(h.operations, [['open', 505]]);
});

test('a scheduled callback rechecks permission, scope, and expiry before any request', () => {
  for (const change of [
    (h: ReturnType<typeof harness>) => { h.view.canViewModels.value = false; },
    (h: ReturnType<typeof harness>) => { h.view.context.value = { projectId: 844 }; },
    (h: ReturnType<typeof harness>) => { h.view.workspaceSession.value = workspace(844); },
    (h: ReturnType<typeof harness>) => { h.view.projectId.value = 844; },
    (h: ReturnType<typeof harness>) => { h.advance(60_000); }
  ]) {
    const h = harness();
    h.view.schedulePoll!();
    change(h);
    h.fire();
    h.view.schedulePoll!();
    h.view.handleVisibilityChange!();
    assert.deepEqual(h.operations, []);
    assert.equal(h.timers.size, 0);
  }
});

test('unmount cancels polling, releases inventory and removes the visibility listener', async () => {
  const h = harness();
  h.view.schedulePoll!();
  const previousTimer = [...h.timers.values()][0]!;
  h.unmount();
  const generation = h.view.inventoryViewGeneration;
  h.view.schedulePoll!();
  h.view.handleVisibilityChange!();
  previousTimer.callback();
  await h.view.refreshInventory!();
  assert.equal(h.view.inventoryViewGeneration, generation);
  assert.equal(h.disposeCount(), 1);
  assert.equal(h.activationResetCount(), 1);
  assert.deepEqual(h.removedListeners, ['visibilitychange']);
  assert.deepEqual(h.operations, []);
  assert.equal(h.timers.size, 0);
});

test('a late session error from a previous workspace, renewal, or unmounted view cannot expire it', async () => {
  for (const abandon of [
    (h: ReturnType<typeof harness>) => {
      h.view.projectId.value = 844;
      h.view.context.value = { projectId: 844 };
      h.view.workspaceSession.value = workspace(844);
    },
    (h: ReturnType<typeof harness>) => { h.view.workspaceSession.value = workspace(); },
    (h: ReturnType<typeof harness>) => h.unmount()
  ]) {
    const h = harness();
    let finish!: (applied: boolean) => void;
    const request = h.view.runInventoryRead!(() => new Promise(resolve => { finish = resolve; }));
    abandon(h);
    h.state.error = expired;
    finish(false);
    await request;
    assert.equal(h.clearCount(), 0);
    assert.equal(h.view.pageState.value, 'ready');
    assert.equal(h.view.inventoryState.error, null);
    assert.equal(h.timers.size, 0);
  }
});

test('the matching workspace explicitly expires and clears state for an invalid-session inventory response', async () => {
  const h = harness();
  let finish!: (applied: boolean) => void;
  const request = h.view.runInventoryRead!(() => new Promise(resolve => { finish = resolve; }));
  h.state.error = expired;
  finish(false);
  await request;
  assert.equal(h.clearCount(), 1);
  assert.equal(h.activationResetCount(), 1);
  assert.equal(h.view.pageState.value, 'expired');
  assert.equal(h.view.workspaceSession.value, null);
  assert.equal(h.view.context.value, null);
  assert.equal(h.view.errorMessage.value, '当前项目会话已失效');
  assert.equal(h.timers.size, 0);
});

test('a recoverable workspace expiry recovered via recoverWorkspaceSession keeps polling without expiring', async () => {
  const h = harness();
  h.view.recoverWorkspaceSession = async () => true;
  let finish!: (applied: boolean) => void;
  const request = h.view.runInventoryRead!(() => new Promise(resolve => { finish = resolve; }));
  h.state.error = expired;
  finish(false);
  await request;
  assert.equal(h.clearCount(), 0);
  assert.equal(h.view.pageState.value, 'ready');
  assert.equal(h.timers.size, 1);
});

test('polling neither replaces loaded pages nor restarts when returning to that list', async () => {
  const h = harness();
  h.view.schedulePoll!();
  await h.view.loadMoreInventory!();
  assert.deepEqual(h.operations, [['more']]);
  assert.equal(h.timers.size, 0);
  h.view.handleVisibilityChange!();
  assert.equal(h.timers.size, 0);
  assert.deepEqual(h.view.inventoryState.items, ['second page']);
  await h.view.searchInventory!('机电');
  assert.deepEqual(h.operations, [['more'], ['search', '机电', '']]);
  assert.equal(h.timers.size, 1, 'a new search resets the additional-page guard');
});

test('a poll cannot supersede an in-flight filter, refresh, or pagination request', async () => {
  for (const busy of [{ status: 'loading' }, { refreshing: true }, { loadingMore: true }]) {
    const h = harness();
    h.view.schedulePoll!();
    Object.assign(h.view.inventoryState, busy);
    h.fire();
    await h.view.refreshInventory!();
    h.view.schedulePoll!();
    assert.deepEqual(h.operations, [], JSON.stringify(busy));
    assert.equal(h.timers.size, 0);
  }
});

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import { transpileModule, ScriptTarget } from 'typescript';
import type { ModelFileInventoryItem } from '@zhuoyu/platform-contracts';
import { createProjectModelFileActivation } from '@/components/models/project-model-file-activation';

const source = readFileSync(new URL('./ProjectModelsView.vue', import.meta.url), 'utf8');
const origin = 'https://collab.zhuoyusmart.top';
const revisionId = 'crh_' + 'a'.repeat(64);
const ref = <T>(value: T) => ({ value });

function harness(ready = true) {
  const item = {
    state: ready ? 'READY' : 'NOT_LIGHTWEIGHTED', sourceFormat: 'IFC', conversionSupported: true,
    file: { name: 'fixture.ifc', access: { projectId: '505', resourceType: 'FILE', lifecycleState: 'ACTIVE',
      identity: { fileId: 'model-fixture', revisionId }, availabilityReason: 'AVAILABLE', allowedActions: ['VIEW'] } },
    conversion: { state: ready ? 'READY' : 'NOT_LIGHTWEIGHTED', sourceFormat: 'IFC', sourceRevisionId: revisionId,
      fileId: 'model-fixture', allowedActions: [ready ? 'VIEW_MODEL' : 'SUBMIT_LIGHTWEIGHT'] },
  } as unknown as ModelFileInventoryItem;
  const scope = ref({ projectId: 505, expiresAt: '2099-12-31T00:00:00Z' });
  const opened: unknown[][] = [];
  const resolved: unknown[] = [];
  const pushed: unknown[] = [];
  const submissions: unknown[][] = [];
  const invalidations: unknown[] = [];
  let refreshes = 0;
  let clears = 0;
  const href = '/p/505/files/model-fixture/model-preview';
  const view = {
    viewDisposed: false,
    pageState: ref('ready'), context: ref({ projectId: 505 }), projectId: ref(505), errorMessage: ref(''),
    workspaceSession: scope, canViewModels: ref(true), createProjectModelFileActivation,
    inventoryState: { projectId: 505, status: 'ready', query: '机电', items: [item] },
    router: {
      push(target: unknown) { pushed.push(target); return Promise.resolve(); },
      resolve(target: unknown) { resolved.push(JSON.parse(JSON.stringify(target))); return { href }; },
    },
    window: {
      sessionStorage: {},
      location: { origin },
      open(...args: unknown[]) { opened.push(args); return null; },
      dispatchEvent(event: CustomEvent) {
        invalidations.push([event.type, JSON.parse(JSON.stringify(event.detail))]);
      },
    },
    URL, CustomEvent, hasLoadedMore: false,
    friendlyCollaborationError: () => '发生错误',
    isWorkspaceSessionInvalid: () => false,
    clearActiveProjectSession() { clears++; },
    resetInventory() { view.activation!.reset(); },
    async refreshInventory() { refreshes++; },
    async openFileModelPreview(...args: unknown[]) {
      submissions.push(args);
      return { projectId: '505', fileId: 'model-fixture', sourceRevisionId: revisionId, jobId: 'job-1', state: 'QUEUED', allowedActions: [] };
    },
    activation: undefined as ReturnType<typeof createProjectModelFileActivation> | undefined,
  };
  const begin = source.indexOf('const modelActivation =');
  const end = source.indexOf('const modelQueueNotice =', begin);
  const read = source.indexOf('function canReadInventory()');
  const beforeRead = source.indexOf('async function runInventoryRead', read);
  const open = source.indexOf('function openReadyInventoryItem(');
  const afterOpen = source.indexOf('\nfunction handleVisibilityChange', open);
  assert.ok(begin >= 0 && end > begin && read >= 0 && beforeRead > read && open >= 0 && afterOpen > open,
    'exercise the actual model list, submission and protected popup wiring');
  const expire = source.indexOf('function expireWorkspace(message:');
  const setup = [source.slice(begin, end), source.slice(read, beforeRead), source.slice(open, afterOpen),
    source.slice(expire, source.indexOf('</script>', expire)),
    'activation = modelActivation;'].join('\n');
  runInNewContext(transpileModule(setup,
    { compilerOptions: { target: ScriptTarget.ES2022 } }).outputText, view);
  return { view, item, opened, resolved, pushed, href, submissions, invalidations, refreshes: () => refreshes, clears: () => clears };
}

test('READY preview opens the fixed source in a new isolated tab without moving the list', () => {
  const { view, item, resolved, opened, pushed, href, submissions, invalidations } = harness();
  view.activation!.activate(item);
  assert.deepEqual(resolved, [{ name: 'project-file-model-preview',
    params: { projectId: 505, fileId: 'model-fixture' },
    query: { from: 'models', expectedSourceRevisionId: revisionId, readyOnly: '1' } }]);
  assert.deepEqual(opened, [[origin + href, '_blank', 'noopener,noreferrer']]);
  assert.deepEqual(pushed, []);
  assert.deepEqual(submissions, []);
  assert.deepEqual(invalidations, []);
  assert.equal(view.inventoryState.query, '机电');
});

test('activating a displayed row after clock-only expiry shows the existing re-entry screen without any model operation', () => {
  for (const ready of [true, false]) {
    const h = harness(ready);
    h.view.workspaceSession.value.expiresAt = '2000-01-01T00:00:00Z';
    h.view.activation!.rowStatus(h.item);
    assert.equal(h.view.pageState.value, 'ready', 'rendering a row does not expire a workspace as a side effect');
    h.view.activation!.activate(h.item);
    assert.equal(h.view.pageState.value, 'expired');
    assert.match(h.view.errorMessage.value, /项目大厅.*重新进入/);
    assert.equal(h.clears(), 1);
    assert.deepEqual([h.opened.length, h.resolved.length, h.pushed.length, h.submissions.length, h.invalidations.length, h.refreshes()], [0, 0, 0, 0, 0, 0]);
  }
});

test('conversion directly submits the fixed source once without opening a tab or navigating the list', async () => {
  const { view, item, resolved, opened, pushed, submissions, invalidations, refreshes } = harness(false);
  const first = view.activation!.activate(item);
  view.activation!.activate(item);
  assert.deepEqual(invalidations, [], 'wait for server acceptance');
  await first;
  assert.equal(submissions.length, 1);
  assert.deepEqual(submissions[0].slice(0, 3), [view.workspaceSession.value, 'model-fixture', undefined]);
  assert.deepEqual(JSON.parse(JSON.stringify(submissions[0][3])), { expectedSourceRevisionId: revisionId });
  assert.deepEqual(resolved, []);
  assert.deepEqual(opened, []);
  assert.deepEqual(pushed, []);
  assert.deepEqual(invalidations, [['collab:ifc-queue-changed', { projectId: 505 }]]);
  assert.equal(refreshes(), 1);
  assert.equal(view.inventoryState.query, '机电');
});

test('expired, stale and unauthorized model rows cannot open a tab or switch to conversion', () => {
  for (const [name, alter] of [
    ['disposed', ({ view }) => { view.viewDisposed = true; }],
    ['loading', ({ view }) => { view.pageState.value = 'loading'; }],
    ['no model permission', ({ view }) => { view.canViewModels.value = false; }],
    ['expired', ({ view }) => { view.workspaceSession.value.expiresAt = '2000-01-01T00:00:00Z'; }],
    ['other project scope', ({ view }) => { view.workspaceSession.value.projectId = 844; }],
    ['other project route', ({ view }) => { view.projectId.value = 844; }],
    ['other context', ({ view }) => { view.context.value.projectId = 844; }],
    ['other inventory', ({ view }) => { view.inventoryState.projectId = 844; }],
    ['inventory loading', ({ view }) => { view.inventoryState.status = 'loading'; }],
    ['revoked file access', ({ item }) => { item.file.access.allowedActions = []; }],
    ['revoked preview access', ({ item }) => { item.conversion!.allowedActions = []; }],
    ['removed row', ({ view }) => { view.inventoryState.items = []; }],
    ['source update', ({ view, item }) => {
      const changed = structuredClone(item);
      changed.file.access.identity.revisionId = changed.conversion!.sourceRevisionId = 'other';
      view.inventoryState.items = [changed];
    }],
    ['changed from READY to unconverted', ({ view }) => { view.inventoryState.items = [harness(false).item]; }],
  ] satisfies Array<[string, (test: ReturnType<typeof harness>) => void]>) {
    const h = harness();
    alter(h);
    h.view.activation!.activate(h.item);
    assert.deepEqual(h.resolved, [], name);
    assert.deepEqual(h.opened, [], name);
    assert.deepEqual(h.pushed, [], name);
    assert.deepEqual(h.submissions, [], name);
    assert.deepEqual(h.invalidations, [], name);
  }
});

test('a preview URL on another origin is not opened', () => {
  const { view, item, opened } = harness();
  view.router.resolve = () => ({ href: 'https://example.test/unexpected' });
  view.activation!.activate(item);
  assert.deepEqual(opened, []);
});

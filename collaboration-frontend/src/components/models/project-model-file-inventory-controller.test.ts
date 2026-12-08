import assert from 'node:assert/strict';
import test from 'node:test';
import type { ValidModelFileInventoryPage } from '@/api/project-model-file-inventory';
import type { ModelFileInventoryItem } from '@zhuoyu/platform-contracts';
import { canPreviewInventoryModel, createProjectModelFileInventoryController, getInventoryModelPreviewAction } from './project-model-file-inventory-controller';

function page(projectId = 700): ValidModelFileInventoryPage {
  return { projectId: String(projectId), summary: { total: 0, ifc: 0, rvt: 0, other: 0, notLightweighted: 0, formats: {}, states: {} }, items: [], nextCursor: null, hasMore: false };
}

test('opens one complete server inventory and retains server summary instead of deriving a page count', async () => {
  const server = page(); server.summary = { ...server.summary, total: 99, other: 99, formats: { OBJ: 99 }, states: { UNSUPPORTED: 99 } };
  let input: unknown;
  const controller = createProjectModelFileInventoryController({ read: async value => { input = value; return server; } });
  assert.equal(await controller.openProject(700), true);
  assert.deepEqual(input, { projectId: 700, cursor: null, limit: 50, query: '', format: '' });
  assert.equal(controller.state.status, 'ready');
  assert.equal(controller.state.summary?.total, 99);
  assert.deepEqual(controller.state.formats, ['OBJ']);
});

test('late previous-project success and failure cannot replace current inventory', async () => {
  for (const fail of [false, true]) {
    let resolve!: (value: ValidModelFileInventoryPage) => void;
    let reject!: (error: Error) => void;
    const pending = new Promise<ValidModelFileInventoryPage>((yes, no) => { resolve = yes; reject = no; });
    const controller = createProjectModelFileInventoryController({ read: input => input.projectId === 700 ? pending : Promise.resolve(page(701)) });
    const old = controller.openProject(700);
    await controller.openProject(701);
    if (fail) reject(new Error('old session expired')); else { const value = page(); value.summary.total = 12; resolve(value); }
    assert.equal(await old, false);
    assert.equal(controller.state.projectId, 701);
    assert.equal(controller.state.summary?.total, 0);
    assert.equal(controller.state.error, null);
  }
});

test('filters reset cursor and ignore the previous filter response', async () => {
  const inputs: unknown[] = [];
  let finish!: (value: ValidModelFileInventoryPage) => void;
  const controller = createProjectModelFileInventoryController({ read: input => {
    inputs.push(input);
    if (input.query === 'old') return new Promise(resolve => { finish = resolve; });
    return Promise.resolve(page());
  } });
  await controller.openProject(700);
  const old = controller.setFilters('old', 'IFC');
  assert.equal(controller.state.summary, null, 'do not label previous-filter totals as current-filter totals');
  assert.equal(await controller.setFilters(' new ', 'OBJ'), true);
  finish(page());
  assert.equal(await old, false);
  assert.equal(controller.state.query, 'new');
  assert.equal(controller.state.format, 'OBJ');
  assert.deepEqual(inputs.at(-1), { projectId: 700, cursor: null, limit: 50, query: 'new', format: 'OBJ' });
});

test('pagination serializes requests and refuses repeated cursors without losing reliable data', async () => {
  let calls = 0;
  let complete!: (value: ValidModelFileInventoryPage) => void;
  const first = page(); first.hasMore = true; first.nextCursor = 'opaque-a';
  const controller = createProjectModelFileInventoryController({ read: async () => {
    calls += 1;
    if (calls === 1) return first;
    return new Promise(resolve => { complete = resolve; });
  } });
  await controller.openProject(700);
  const pending = controller.loadMore();
  assert.equal(await controller.loadMore(), false);
  assert.equal(calls, 2);
  const second = page(); second.hasMore = true; second.nextCursor = 'opaque-a';
  complete(second);
  assert.equal(await pending, false);
  assert.equal(controller.state.status, 'ready');
  assert.equal(controller.state.nextCursor, 'opaque-a');
  assert.ok(controller.state.error);
  assert.equal(controller.state.loadingMore, false);
});

test('refresh preserves reliable rows while pending and disposal rejects late responses and errors', async () => {
  for (const fail of [false, true]) {
    let done!: (value: ValidModelFileInventoryPage) => void;
    let reject!: (error: Error) => void;
    let reads = 0;
    const controller = createProjectModelFileInventoryController({ read: async () => {
      if (++reads === 1) return page();
      return new Promise((yes, no) => { done = yes; reject = no; });
    } });
    await controller.openProject(700);
    const refreshing = controller.refresh();
    assert.equal(controller.state.status, 'ready');
    assert.equal(controller.state.refreshing, true);
    controller.dispose();
    if (fail) reject(new Error('late')); else done(page());
    assert.equal(await refreshing, false);
    assert.equal(controller.state.status, 'idle');
    assert.equal(controller.state.projectId, null);
    assert.equal(controller.state.error, null);
    assert.equal(await controller.refresh(), false);
  }
});

test('preview requires exact project, real READY conversion and both server authorizations', () => {
  const item = { state: 'READY', conversionSupported: true, sourceFormat: 'IFC', file: { access: {
    projectId: '700', resourceType: 'FILE', identity: { fileId: 'file-real' }, availabilityReason: 'AVAILABLE', allowedActions: ['VIEW']
  } }, conversion: { state: 'READY', fileId: 'file-real', allowedActions: ['VIEW_MODEL'] } } as unknown as ModelFileInventoryItem;
  assert.equal(canPreviewInventoryModel(item, 700), true);
  assert.equal(canPreviewInventoryModel(item, 701), false);
  assert.equal(canPreviewInventoryModel({ ...item, state: 'QUEUED' } as never, 700), false);
  assert.equal(canPreviewInventoryModel({ ...item, conversion: null } as never, 700), false);
  assert.equal(canPreviewInventoryModel({ ...item, conversion: { ...item.conversion!, allowedActions: [] } }, 700), false);
});

function modelItem(): ModelFileInventoryItem {
  return { state: 'READY', conversionSupported: true, sourceFormat: 'IFC', file: { access: {
    projectId: '700', resourceType: 'FILE', identity: { fileId: 'file-real', revisionId: 'revision-real' },
    availabilityReason: 'AVAILABLE', allowedActions: ['VIEW']
  } }, conversion: { state: 'READY', fileId: 'file-real', sourceFormat: 'IFC', sourceRevisionId: 'revision-real',
    allowedActions: ['VIEW_MODEL'] } } as unknown as ModelFileInventoryItem;
}

function objectifiedIfc(): ModelFileInventoryItem {
  const item = modelItem();
  Object.assign(item.file.access, {
    lifecycleState: 'ACTIVE', storageState: 'OBJECT_STORED', availabilityReason: 'UNSUPPORTED_PREVIEW',
    contentSafety: { integrityState: 'VERIFIED', scanState: 'NOT_SCANNED', scannedAt: null }
  });
  return item;
}

test('an objectified IFC can open its authorized READY version or explicitly request its first conversion', () => {
  const item = objectifiedIfc();
  assert.deepEqual(getInventoryModelPreviewAction(item, 700), { intent: 'OPEN', label: '打开预览' });
  item.state = item.conversion!.state = 'NOT_LIGHTWEIGHTED';
  item.conversion!.allowedActions = ['SUBMIT_LIGHTWEIGHT'];
  assert.deepEqual(getInventoryModelPreviewAction(item, 700), { intent: 'REQUEST', label: '轻量化并预览' });
});

test('model access requires the matching source and grants even when the base file has no ordinary preview', () => {
  const rejected: Array<[string, (item: ModelFileInventoryItem) => void]> = [
    ['wrong project', item => { item.file.access.projectId = '701'; }],
    ['wrong file', item => { item.conversion!.fileId = 'other'; }],
    ['wrong revision', item => { item.conversion!.sourceRevisionId = 'different'; }],
    ['missing file revision', item => { item.file.access.identity.revisionId = null; }],
    ['missing converted source revision', item => { item.conversion!.sourceRevisionId = null; }],
    ['rejected scan', item => { item.file.access.contentSafety!.scanState = 'REJECTED'; }],
    ['inactive source', item => { item.file.access.lifecycleState = 'TRASHED'; }],
    ['NAS-only source', item => { item.file.access.storageState = 'NAS_READ_ONLY'; }],
    ['revoked access', item => { item.file.access.availabilityReason = 'ACCESS_REVOKED'; }],
    ['no file grant', item => { item.file.access.allowedActions = []; }],
    ['no model grant', item => { item.conversion!.allowedActions = []; }],
    ['other format', item => { item.sourceFormat = item.conversion!.sourceFormat = 'RVT'; }],
  ];
  for (const [reason, alter] of rejected) {
    for (const state of ['READY', 'NOT_LIGHTWEIGHTED'] as const) {
      const item = objectifiedIfc();
      item.state = item.conversion!.state = state;
      item.conversion!.allowedActions = [state === 'READY' ? 'VIEW_MODEL' : 'SUBMIT_LIGHTWEIGHT'];
      alter(item);
      assert.equal(getInventoryModelPreviewAction(item, 700), null, reason);
    }
  }
});

test('a real READY model keeps the open preview action even when conversion is disabled', () => {
  const item = { ...modelItem(), conversionSupported: false };
  assert.deepEqual(getInventoryModelPreviewAction(item, 700), { intent: 'OPEN', label: '打开预览' });
});

test('an unconverted IFC with an exact authorized conversion tuple can request lightweight preview', () => {
  const item = modelItem();
  item.state = 'NOT_LIGHTWEIGHTED';
  item.conversion!.state = 'NOT_LIGHTWEIGHTED';
  item.conversion!.allowedActions = ['SUBMIT_LIGHTWEIGHT'];
  assert.deepEqual(getInventoryModelPreviewAction(item, 700), { intent: 'REQUEST', label: '轻量化并预览' });
});

test('READY actions reject conflicting conversion format or source revision without weakening the original preview predicate', () => {
  for (const conversion of [
    { ...modelItem().conversion!, sourceRevisionId: 'other-revision' },
    { ...modelItem().conversion!, sourceFormat: 'RVT' as const }
  ]) {
    const item = { ...modelItem(), conversion };
    assert.equal(canPreviewInventoryModel(item, 700), true, 'keep the existing predicate contract unchanged');
    assert.equal(getInventoryModelPreviewAction(item, 700), null);
  }
});

test('request preview never infers permission from a file suffix or conversion capability', () => {
  const authorized = modelItem();
  authorized.state = 'NOT_LIGHTWEIGHTED';
  authorized.conversion!.state = 'NOT_LIGHTWEIGHTED';
  authorized.conversion!.allowedActions = ['SUBMIT_LIGHTWEIGHT'];
  const altered = (mutate: (item: ModelFileInventoryItem) => void) => {
    const item = structuredClone(authorized);
    mutate(item);
    return item;
  };
  const denied: [string, ModelFileInventoryItem][] = [
    ['no conversion', altered(item => { item.conversion = null; })],
    ['closed gates', altered(item => { item.conversion!.allowedActions = []; })],
    ['only view-model authorization', altered(item => { item.conversion!.allowedActions = ['VIEW_MODEL']; })],
    ['only retry authorization', altered(item => { item.conversion!.allowedActions = ['RETRY_LIGHTWEIGHT']; })],
    ['wrong project', altered(item => { item.file.access.projectId = '701'; })],
    ['wrong file', altered(item => { item.conversion!.fileId = 'other-file'; })],
    ['wrong revision', altered(item => { item.conversion!.sourceRevisionId = 'other-revision'; })],
    ['missing source revision', altered(item => { item.conversion!.sourceRevisionId = null; })],
    ['missing file revision', altered(item => { item.file.access.identity.revisionId = null; })],
    ['no file view permission', altered(item => { item.file.access.allowedActions = []; })],
    ['unsupported conversion', altered(item => { item.conversionSupported = false; })],
    ['RVT is not enabled', altered(item => { item.sourceFormat = 'RVT'; item.conversion!.sourceFormat = 'RVT'; })],
    ['unsupported state', altered(item => { item.state = 'UNSUPPORTED'; })],
    ['queue paused', altered(item => { item.conversion!.state = 'QUEUE_PAUSED'; })],
    ['queued is not ready', altered(item => { item.state = 'QUEUED'; item.conversion!.state = 'QUEUED'; })],
    ['running is not ready', altered(item => { item.state = 'RUNNING'; item.conversion!.state = 'RUNNING'; })],
    ['source not ready', altered(item => { item.state = 'SOURCE_NOT_READY'; item.conversion!.state = 'SOURCE_NOT_READY'; })],
    ['unavailable file', altered(item => { item.file.access.availabilityReason = 'ACCESS_REVOKED'; })]
  ];
  for (const [reason, item] of denied) assert.equal(getInventoryModelPreviewAction(item, 700), null, reason);
  assert.equal(getInventoryModelPreviewAction(authorized, null), null);
});

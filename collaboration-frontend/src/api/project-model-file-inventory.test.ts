import assert from 'node:assert/strict';
import test from 'node:test';
import type { ModelFileInventoryPage } from '@zhuoyu/platform-contracts';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import { getInventoryModelPreviewAction } from '@/components/models/project-model-file-inventory-controller';
import { readProjectModelFileInventory } from './project-model-file-inventory';

const workspace: ActiveCollaborationWorkspace = { projectId: 700, projectName: '临时项目', roleCode: 'DELIVERY_MEMBER', roleName: '员工', targetPath: '/p/700/models', expiresAt: '2099-01-01T00:00:00Z' };
export function inventoryPage(fileId = 'lfh-model-a'): ModelFileInventoryPage {
  return { projectId: '700', summary: { total: 1, ifc: 0, rvt: 0, other: 1, notLightweighted: 0,
    formats: { OBJ: 1 }, states: { UNSUPPORTED: 1 } }, items: [{ sourceFormat: 'OBJ', conversionSupported: false,
    state: 'UNSUPPORTED', conversion: null, file: { access: { projectId: '700', identity: { directoryId: null, parentId: 'dir-a', fileId, revisionId: 'rev-a', trashEntryId: null, copyTaskId: null, zipTaskId: null, uploadSessionId: null },
      resourceType: 'FILE', lifecycleState: 'ACTIVE', storageState: 'OBJECT_PRIMARY', availabilityReason: 'AVAILABLE', allowedActions: ['VIEW', 'DOWNLOAD'], rowVersion: 1 },
    name: '现场模型.obj', extension: 'obj', mimeType: 'text/plain', sizeBytes: 100, revisionNumber: 1,
    modifiedAt: null, hasChildren: false, locationLabel: '项目文件 / 现场', platformAssetCode: null,
    matchType: null, matchedValue: null, breadcrumbs: [{ directoryId: 'dir-a', name: '现场' }] } }], nextCursor: null, hasMore: false };
}
function response(data: unknown) { return new Response(JSON.stringify({ code: 'OK', message: 'success', data }), { status: 200, headers: { 'Content-Type': 'application/json' } }); }

test('the model-files response grants Mac conversion only for the allowed fixed IFC version', async () => {
  const cases = [
    { state: 'NOT_LIGHTWEIGHTED', conversionState: 'NOT_LIGHTWEIGHTED', actions: ['SUBMIT_LIGHTWEIGHT'], intent: 'REQUEST' },
    { state: 'NOT_LIGHTWEIGHTED', conversionState: 'QUEUE_PAUSED', actions: [], intent: undefined },
    { state: 'NOT_LIGHTWEIGHTED', conversionState: 'NOT_LIGHTWEIGHTED', actions: [], intent: undefined },
    { state: 'READY', conversionState: 'READY', actions: ['VIEW_MODEL'], intent: 'OPEN' }
  ] as const;
  for (const entry of cases) {
    const page = inventoryPage();
    const item = page.items[0]!;
    page.summary = { total: 1, ifc: 1, rvt: 0, other: 0, notLightweighted: entry.state === 'READY' ? 0 : 1,
      formats: { IFC: 1 }, states: { [entry.state]: 1 } };
    item.file.name = '现场模型.ifc';
    item.file.extension = 'ifc';
    item.file.mimeType = 'application/ifc';
    item.file.access.storageState = 'OBJECT_STORED';
    item.file.access.availabilityReason = 'UNSUPPORTED_PREVIEW';
    item.sourceFormat = 'IFC';
    item.conversionSupported = true;
    item.state = entry.state;
    item.conversion = { fileId: 'lfh-model-a', fileName: item.file.name, sourceFormat: 'IFC', sourceSizeBytes: 100,
      sourceRevisionId: 'rev-a', state: entry.conversionState, allowedActions: [...entry.actions] };

    const actual = await readProjectModelFileInventory(workspace,
      { projectId: 700, cursor: null, limit: 50, query: '', format: 'IFC' }, async () => response(page));
    assert.equal(getInventoryModelPreviewAction(actual.items[0]!, workspace.projectId)?.intent, entry.intent);

    if (entry.intent === 'REQUEST') {
      item.file.access.identity.revisionId = 'new-revision';
      await assert.rejects(readProjectModelFileInventory(workspace,
        { projectId: 700, cursor: null, limit: 50, query: '', format: 'IFC' }, async () => response(page)),
      { code: 'MODEL_FILE_INVENTORY_RESPONSE_INVALID' });
    }
  }
});

test('reads the unified content-safety fields returned by the model inventory without treating UNKNOWN as READY', async () => {
  const page = inventoryPage();
  page.items[0]!.file.access.contentSafety = { integrityState: 'UNKNOWN', scanState: 'UNKNOWN', scannedAt: null };
  const result = await readProjectModelFileInventory(workspace,
    { projectId: 700, cursor: null, limit: 50, query: '', format: '' }, async () => response(page));
  assert.deepEqual(result.items[0]!.file.access.contentSafety, page.items[0]!.file.access.contentSafety);
  assert.equal(result.items[0]!.state, 'UNSUPPORTED');
  assert.deepEqual(result.items[0]!.file.access.allowedActions, ['VIEW', 'DOWNLOAD']);
});

test('reads the frozen project model-file route with Cookie and bounded encoded filters', async () => {
  let path = ''; let options: RequestInit | undefined;
  const result = await readProjectModelFileInventory(workspace, { projectId: 700, cursor: 'opaque/下一页', limit: 50, query: ' 模型 & 图 ', format: 'obj' }, async (input, init) => {
    path = String(input); options = init; return response(inventoryPage());
  });
  assert.equal(result.items[0]?.conversion, null);
  assert.equal(path, '/api/collaboration/projects/700/model-files?cursor=opaque%2F%E4%B8%8B%E4%B8%80%E9%A1%B5&limit=50&query=%E6%A8%A1%E5%9E%8B+%26+%E5%9B%BE&format=OBJ');
  assert.equal(options?.method, 'GET');
  assert.equal(options?.credentials, 'include');
  assert.equal(new Headers(options?.headers).get('Authorization'), null);
  assert.equal(new Headers(options?.headers).get('X-Collaboration-Session'), null);
});

test('preserves nullable safety and all frozen safety states without granting file actions', async () => {
  for (const safety of [null,
    { integrityState: 'VERIFIED', scanState: 'SAFE', scannedAt: '2026-11-16T08:41:04.123456Z' },
    { integrityState: 'UNKNOWN', scanState: 'NOT_SCANNED', scannedAt: null },
    { integrityState: 'VERIFIED', scanState: 'REJECTED', scannedAt: '2026-11-16T16:41:04+08:00' }
  ] as const) {
    const page = inventoryPage();
    page.items[0]!.file.access.contentSafety = safety;
    page.items[0]!.file.access.allowedActions = [];
    const result = await readProjectModelFileInventory(workspace,
      { projectId: 700, cursor: null, limit: 50, query: '', format: '' }, async () => response(page));
    assert.deepEqual(result.items[0]!.file.access.contentSafety, safety);
    assert.deepEqual(result.items[0]!.file.access.allowedActions, []);
  }
});

test('still rejects malformed safety, undeclared access fields and altered source identity', async () => {
  const validSafety = { integrityState: 'UNKNOWN', scanState: 'UNKNOWN', scannedAt: null };
  const withSafety = (safety: unknown) => {
    const page = inventoryPage();
    return { ...page, items: [{ ...page.items[0]!, file: { ...page.items[0]!.file,
      access: { ...page.items[0]!.file.access, contentSafety: safety } } }] };
  };
  const extraAccess = inventoryPage();
  const alteredIdentity = inventoryPage(); alteredIdentity.items[0]!.file.access.projectId = '844';
  for (const data of [
    withSafety({ ...validSafety, integrityState: 'TRUSTED' }),
    withSafety({ ...validSafety, scanState: 'CLEAN' }),
    withSafety({ ...validSafety, scannedAt: 'not-a-date' }),
    withSafety({ ...validSafety, scannedAt: '2026-02-30T00:00:00Z' }),
    withSafety({ ...validSafety, skipVerification: true }),
    withSafety({ integrityState: 'UNKNOWN', scanState: 'UNKNOWN' }),
    { ...extraAccess, items: [{ ...extraAccess.items[0]!, file: { ...extraAccess.items[0]!.file,
      access: { ...extraAccess.items[0]!.file.access, trustClient: true } } }] },
    alteredIdentity
  ]) await assert.rejects(readProjectModelFileInventory(workspace,
    { projectId: 700, cursor: null, limit: 50, query: '', format: '' }, async () => response(data)), /模型清单响应无效/);
});

test('rejects invalid or cross-project query scope before making a request', async () => {
  let calls = 0;
  const fetcher: typeof fetch = async () => { calls++; return response(inventoryPage()); };
  for (const input of [
    { projectId: 701, cursor: null, limit: 50, query: '', format: '' },
    { projectId: 700, cursor: null, limit: 101, query: '', format: '' },
    { projectId: 700, cursor: '', limit: 50, query: '', format: '' },
    { projectId: 700, cursor: null, limit: 50, query: 'a'.repeat(101), format: '' },
    { projectId: 700, cursor: null, limit: 50, query: '', format: 'IFC&x=1' }
  ]) await assert.rejects(readProjectModelFileInventory(workspace, input, fetcher), /模型清单查询参数无效/);
  assert.equal(calls, 0);
});

test('rejects cross-project resources, false summary maps and malformed pagination', async () => {
  const wrongFile = inventoryPage(); wrongFile.items[0]!.file.access.projectId = '701';
  for (const data of [
    { ...inventoryPage(), projectId: '701' }, wrongFile,
    { ...inventoryPage(), summary: { ...inventoryPage().summary, total: 4 } },
    { ...inventoryPage(), summary: { ...inventoryPage().summary, formats: { OBJ: -1 } } },
    { ...inventoryPage(), items: [...inventoryPage().items, ...inventoryPage().items] },
    { ...inventoryPage(), hasMore: true, nextCursor: null },
    { ...inventoryPage(), hasMore: true, nextCursor: 'same-cursor' }
  ]) await assert.rejects(readProjectModelFileInventory(workspace, { projectId: 700, cursor: 'same-cursor', limit: 50, query: '', format: '' }, async () => response(data)), /模型清单响应无效/);
});

test('rejects fake READY or conversion identities not bound to the listed fixed file', async () => {
  const fakeReady = inventoryPage(); fakeReady.items[0]!.state = 'READY';
  const foreignConversion = inventoryPage();
  foreignConversion.items[0]!.conversion = { fileId: 'different-file', fileName: 'other.ifc', sourceFormat: 'IFC', sourceSizeBytes: 100, state: 'READY', allowedActions: ['VIEW_MODEL'] };
  for (const data of [fakeReady, foreignConversion]) await assert.rejects(readProjectModelFileInventory(workspace,
    { projectId: 700, cursor: null, limit: 50, query: '', format: '' }, async () => response(data)), /模型清单响应无效/);
});

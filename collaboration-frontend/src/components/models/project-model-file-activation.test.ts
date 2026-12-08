import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import type { ModelFileInventoryItem } from '@zhuoyu/platform-contracts';
import type { ValidFileModelPreviewResult } from '@/api/file-model-preview';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import { createProjectModelFileActivation } from './project-model-file-activation';

function model(): ModelFileInventoryItem {
  return {
    sourceFormat: 'IFC', conversionSupported: true, state: 'NOT_LIGHTWEIGHTED',
    file: {
      name: '机电.ifc', extension: 'ifc', mimeType: 'application/ifc', sizeBytes: 1024, revisionNumber: 7,
      modifiedAt: null, hasChildren: false, locationLabel: null, platformAssetCode: null,
      matchType: null, matchedValue: null, breadcrumbs: null,
      access: {
        projectId: '844', resourceType: 'FILE', rowVersion: 1, lifecycleState: 'ACTIVE',
        storageState: 'OBJECT_STORED', availabilityReason: 'UNSUPPORTED_PREVIEW', allowedActions: ['VIEW'],
        identity: { fileId: 'f1', revisionId: 'r1', directoryId: null, parentId: null, trashEntryId: null,
          copyTaskId: null, zipTaskId: null, uploadSessionId: null }
      }
    },
    conversion: { fileId: 'f1', sourceRevisionId: 'r1', fileName: '机电.ifc', sourceFormat: 'IFC',
      sourceSizeBytes: 1024, state: 'NOT_LIGHTWEIGHTED', allowedActions: ['SUBMIT_LIGHTWEIGHT'] }
  };
}

const workspace: ActiveCollaborationWorkspace = {
  projectId: 844, projectName: 'Test', roleCode: 'MEMBER', roleName: 'Member',
  targetPath: '/p/844/models', expiresAt: '2099-01-01T00:00:00Z'
};
const queued: ValidFileModelPreviewResult = {
  projectId: '844', fileId: 'f1', sourceRevisionId: 'r1', state: 'QUEUED', jobId: 'job-1',
  allowedActions: [], pollAfterMs: 5000
};

function fixture(item = model()) {
  let scope: { workspace: ActiveCollaborationWorkspace; items: ModelFileInventoryItem[] } | null = { workspace, items: [item] };
  const submits: [ActiveCollaborationWorkspace, string, string][] = [];
  const opened: [ActiveCollaborationWorkspace, string, string][] = [];
  const notified: [number, boolean][] = [];
  const pending: { resolve(result: ValidFileModelPreviewResult): void; reject(error: unknown): void }[] = [];
  const modelActivation = createProjectModelFileActivation({
    currentScope: () => scope,
    openReady: (...args) => { opened.push(args); },
    submit: (...args) => { submits.push(args); return new Promise((resolve, reject) => pending.push({ resolve, reject })); },
    refresh: (projectId, accepted) => { notified.push([projectId, accepted]); },
    friendlyError: () => '网络连接失败',
  });
  return { modelActivation, item, submits, opened, pending, notified, setScope(next: typeof scope) { scope = next; } };
}

test('REQUEST submits only this fixed source once and shows success only after a genuine task, without opening a tab', async () => {
  const f = fixture();
  const first = f.modelActivation.activate(f.item);
  await f.modelActivation.activate(f.item);
  assert.deepEqual(f.submits, [[workspace, 'f1', 'r1']]);
  assert.deepEqual(f.opened, []);
  assert.equal(f.modelActivation.rowStatus(f.item), 'submitting');
  assert.equal(Boolean(f.modelActivation.notice.value), false);
  assert.deepEqual(f.notified, []);
  f.pending[0]!.resolve(queued);
  await first;
  assert.equal(f.modelActivation.rowStatus(f.item), 'queued');
  assert.match(f.modelActivation.notice.value?.message ?? '', /已加入/);
  assert.deepEqual(f.notified, [[844, true]]);
  await f.modelActivation.activate(f.item);
  assert.equal(f.submits.length, 1);
  assert.deepEqual(f.opened, []);
});

test('READY opens synchronously at the exact source and never touches the queue', () => {
  const ready = model();
  ready.state = 'READY';
  ready.conversion = { ...ready.conversion!, state: 'READY', allowedActions: ['VIEW_MODEL'] };
  const f = fixture(ready);
  f.modelActivation.activate(ready);
  assert.deepEqual(f.opened, [[workspace, 'f1', 'r1']]);
  assert.deepEqual(f.submits, []);
  assert.deepEqual(f.notified, []);
});

test('if a version is already READY when submission arrives, report that instead of opening or claiming a new job', async () => {
  const f = fixture();
  const sent = f.modelActivation.activate(f.item);
  f.pending[0]!.resolve({ ...queued, state: 'READY', jobId: undefined, allowedActions: ['VIEW_MODEL'] });
  await sent;
  assert.deepEqual(f.opened, []);
  assert.deepEqual(f.notified, [[844, false]]);
  assert.equal(f.modelActivation.rowStatus(f.item), 'ready');
  assert.match(f.modelActivation.notice.value?.message ?? '', /当前版本已有预览/);
});

test('absent job ID, paused queue and network errors never claim acceptance; unchanged revisions can retry', async () => {
  const f = fixture();
  const first = f.modelActivation.activate(f.item);
  f.pending[0]!.resolve({ ...queued, jobId: undefined });
  await first;
  assert.equal(f.modelActivation.notice.value?.kind, 'error');
  assert.equal(f.modelActivation.rowStatus(f.item), undefined);
  const paused = f.modelActivation.activate(f.item);
  f.pending[1]!.resolve({ ...queued, state: 'QUEUE_PAUSED', jobId: undefined });
  await paused;
  assert.match(f.modelActivation.notice.value?.message ?? '', /队列已暂停/);
  const network = f.modelActivation.activate(f.item);
  f.pending[2]!.reject(new TypeError('connection refused'));
  await network;
  assert.match(f.modelActivation.notice.value?.message ?? '', /未能确认入队。网络连接失败/);
  assert.deepEqual(f.notified, []);
  const retry = f.modelActivation.activate(f.item);
  f.pending[3]!.resolve({ ...queued, state: 'RUNNING' });
  await retry;
  assert.deepEqual(f.submits, Array.from({ length: 4 }, () => [workspace, 'f1', 'r1']));
  assert.deepEqual(f.notified, [[844, true]]);
  assert.equal(f.modelActivation.rowStatus(f.item), 'running');
});

test('no admission for denied, rejected, unsupported, foreign, unready or replaced rows', () => {
  const unelectable: ((item: ModelFileInventoryItem) => void)[] = [
    (item) => { item.conversion!.allowedActions = []; },
    (item) => { item.file.access.contentSafety = { scanState: 'REJECTED', integrityState: 'VERIFIED', scannedAt: null }; },
    (item) => { item.sourceFormat = 'RVT'; },
    (item) => { item.file.access.projectId = '845'; },
    (item) => { item.state = 'SOURCE_NOT_READY'; },
    (item) => { item.file.access.identity.revisionId = 'r2'; },
  ];
  for (const change of unelectable) {
    const f = fixture();
    const altered = structuredClone(f.item);
    change(altered);
    f.setScope({ workspace, items: [altered] });
    f.modelActivation.activate(altered);
    f.modelActivation.activate(f.item);
    assert.deepEqual(f.submits, []);
    assert.deepEqual(f.opened, []);
  }
});

test('late result after logout, project switch or rotation never restores a notice or invalidates the wrong queue', async () => {
  const f = fixture();
  const sent = f.modelActivation.activate(f.item);
  f.setScope(null);
  f.modelActivation.reset();
  f.setScope({ workspace: { ...workspace, projectId: 842 }, items: [] });
  f.pending[0]!.resolve(queued);
  await sent;
  f.modelActivation.activate(f.item);
  assert.deepEqual(f.submits, [[workspace, 'f1', 'r1']]);
  assert.deepEqual(f.notified, []);
  assert.equal(f.modelActivation.notice.value, null);
  assert.deepEqual(f.opened, []);
});

test('mismatched revision refuses confirmation and requests a readback, never a different submission', async () => {
  const f = fixture();
  const sent = f.modelActivation.activate(f.item);
  f.pending[0]!.resolve({ ...queued, sourceRevisionId: 'r2' });
  await sent;
  assert.equal(f.modelActivation.notice.value?.kind, 'error');
  assert.equal(f.modelActivation.rowStatus(f.item), undefined);
  assert.deepEqual(f.notified, [[844, false]]);
  assert.deepEqual(f.submits, [[workspace, 'f1', 'r1']]);
});

test('the actual model view connects fixed-source POST, synchronous protected popup, and project-only invalidation', () => {
  const view = readFileSync(new URL('../../views/ProjectModelsView.vue', import.meta.url), 'utf8');
  assert.match(view, /@preview="modelActivation\.activate"/);
  assert.match(view, /openFileModelPreview\(workspace, fileId, undefined, \{ expectedSourceRevisionId: revisionId \}\)/);
  assert.match(view, /openReadyInventoryItem\([^)]*\): void\s*\{[\s\S]*?expectedSourceRevisionId: revisionId, readyOnly: '1'[\s\S]*?window\.open\(url\.href, '_blank', 'noopener,noreferrer'\)/);
  assert.match(view, /if \(accepted\) window\.dispatchEvent\(new CustomEvent\('collab:ifc-queue-changed', \{ detail: \{ projectId \} \}\)\)/);
  assert.equal(view.match(/window\.open\(/g)?.length, 1);
});

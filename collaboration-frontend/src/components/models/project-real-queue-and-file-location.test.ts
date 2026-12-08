import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import ts from 'typescript';

const source = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const dashboard = source('./BimLwProjectDashboard.vue');
const models = source('../../views/ProjectModelsView.vue');
const files = source('../files/UnifiedProjectFilesCandidate.vue');

function handler(text: string, from: string, to: string, scope: Record<string, unknown>, entry: string) {
  const start = text.indexOf(from);
  const end = text.indexOf(to, start + from.length);
  assert.ok(start >= 0 && end > start, entry);
  const body = ts.transpileModule(text.slice(start, end), { compilerOptions: { target: ts.ScriptTarget.ES2022 } }).outputText;
  return new Function(...Object.keys(scope), body + '\nreturn ' + entry)(...Object.values(scope));
}

test('queue table hides only policy-paused files lacking a job and leaves the complete inventory intact', () => {
  const items = [
    {state:'QUEUE_PAUSED', jobId:null}, {state:'QUEUE_PAUSED', jobId:'   '}, {state:'QUEUE_PAUSED', jobId:'job-paused'},
    {state:'QUEUED', jobId:'job-queued'}, {state:'RUNNING', jobId:'job-running'}, {state:'FAILED', jobId:'job-failed'},
    {state:'READY', jobId:'job-ready'}, {state:'NOT_LIGHTWEIGHTED', jobId:null}
  ];
  const project = (queueOnly: boolean) => handler(dashboard, 'const displayedItems =', 'const hasQueueRecords =', {
    props: { queueOnly, items }, computed: (read: () => unknown) => read()
  }, 'displayedItems');
  assert.deepEqual(project(true), items.slice(2, 6));
  assert.equal(project(false), items);
});

const ref = <T>(value: T) => ({ value });
function file(fileId = 'file-a', revisionId = 'r1', projectId = '844', allowedActions = ['VIEW']) {
  return { access: { projectId, resourceType: 'FILE', lifecycleState: 'ACTIVE', allowedActions, identity: {fileId, revisionId} }, searchMatch: 'OPAQUE_FILE_ID', searchBreadcrumbs: [{}] };
}

test('the compact model panel leaves file location to the file manager', () => {
  assert.doesNotMatch(models, /showInventoryFile|locateFile:|@files=/);
});

test('file location selects only an authorized, active, matching file version in its own project; NAS is read like any other file', async () => {
  async function locate(rows: ReturnType<typeof file>[], expect: string) {
    const actions: string[] = [];
    const target = {fileId:'file-a',revisionId:'r1'};
    const controller = {query:{keyword:'file-a'}, page:{files:rows}, search:async (id: string, scope: string, kind: string) => {
      assert.deepEqual([id,scope,kind], ['file-a','PROJECT','']);
      actions.push('read');
    }};
    const browserError = ref<string | null>(null);
    const run = handler(files, 'async function locateOriginalFile', 'function startFileChangePolling', {
      props:{workspace:{projectId:844},originalFileTarget:target}, active:true, searchScope:ref('DIRECTORY'), keywordDraft:ref(''), fileKind:ref(''),
      controller, browserError, locateFile:() => actions.push('locate'), selectFile:() => actions.push('locate')
    }, 'locateOriginalFile');
    await run(target);
    assert.deepEqual(actions, expect === 'ok' ? ['read','locate'] : ['read']);
    if (expect !== 'ok') assert.match(browserError.value ?? '', new RegExp(expect));
  }
  const nas = file(); Object.assign(nas.access, {storageState:'NAS_READ_ONLY'});
  await locate([nas], 'ok');
  await locate([file('file-a','r2')], '版本');
  await locate([file('file-a','r1','843'), file('another','r1'), file('file-a','r1','844',[])], '权限');
  const deleted = file(); deleted.access.lifecycleState = 'TRASHED';
  await locate([deleted], '权限');
});

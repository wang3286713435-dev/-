import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import { ScriptTarget, transpileModule } from 'typescript';
import { activateFileBrowserIfc } from './project-files-ifc-action';

const source = readFileSync(new URL('./ProjectFilesView.vue', import.meta.url), 'utf8');
const setup = source.slice(source.indexOf('const fileModelStatus'), source.indexOf('</script>'));
const compiled = transpileModule(setup, { compilerOptions: { target: ScriptTarget.ES2022 } }).outputText;
function harness() {
  let reads = 0, writes = 0;
  let complete!: (status: unknown) => void;
  const urls: string[] = [];
  const scope = {
    projectId: { value: 971 }, context: { value: { projectId: 971 } }, pageState: { value: 'ready' },
    workspaceSession: { value: { projectId: 971, expiresAt: '2099-01-01T00:00:00Z' } }, canViewFiles: { value: true },
    watch() {}, onScopeDispose() {}, getCollaborationAuthEpoch: () => 1, hasProjectPermission: () => true,
    ref: (value: unknown) => ({ value }), activateFileBrowserIfc, withWorkspaceOperation: (action: () => unknown) => action(),
    readFileModelPreviewStatus: () => { reads++; return new Promise(resolve => { complete = resolve; }); },
    openFileModelPreview: () => { writes++; throw new Error('unexpected submission'); },
    router: { resolve: ({ query }: { query: { expectedSourceRevisionId: string; readyOnly: string } }) => ({
      href: '/fixture?readyOnly=' + query.readyOnly + '&rev=' + query.expectedSourceRevisionId }) },
    window: { open: (url: string) => { urls.push(url); } },
    openModelPreview: undefined as undefined | ((file: string, revision: string, ready?: boolean) => Promise<void>)
  };
  runInNewContext(compiled, scope);
  return { scope, open: scope.openModelPreview!, urls, reads: () => reads, writes: () => writes,
    finish: () => complete({ projectId: '971', fileId: 'file', sourceRevisionId: 'rev', allowedActions: ['VIEW_MODEL', 'SUBMIT_LIGHTWEIGHT'], state: 'SOURCE_NOT_READY' }) };
}
test('an exact READY row opens inside the gesture; an older pending check never opens or submits afterward', async () => {
  const h = harness();
  const old = h.open('file', 'rev');
  assert.equal(h.reads(), 1);
  const ready = h.open('file', 'rev', true);
  assert.deepEqual(h.urls, ['/fixture?readyOnly=1&rev=rev'], 'opened synchronously before awaiting the old or new call');
  h.finish();
  await Promise.all([old, ready]);
  assert.deepEqual([h.reads(), h.writes(), h.urls.length], [1, 0, 1]);
});

test('switching projects invalidates both a READY row and a pending previous-project submit', async () => {
  const h = harness();
  const pending = h.open('file', 'rev');
  h.scope.projectId.value = 972;
  await h.open('file', 'rev', true);
  h.finish();
  await pending;
  assert.deepEqual([h.reads(), h.writes(), h.urls.length], [1, 0, 0]);
});

import assert from 'node:assert/strict';
import test from 'node:test';
import { createRenderer, defineComponent, h, nextTick, onBeforeUnmount, onMounted, type PropType } from 'vue';

import { createUnifiedFileCommandPort } from '@/api/unified-file-command-port';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { createProjectWorkspaceLifecycleStore } from '@/stores/useProjectWorkspaceLifecycleStore';
import type { ActiveCollaborationWorkspace, CollaborationProjectContext, CollaborationProjectSession } from '@/types/collaboration';
import { UnifiedFileUploadController } from './upload/file-upload-controller';

/** Mounted Vue parent/child regression harness, not a browser or ProjectFilesView acceptance. */
type HostNode = { text: string; parent: HostNode | null; children: HostNode[]; props: Record<string, unknown> };
const node = (text = ''): HostNode => ({ text, parent: null, children: [], props: {} });
function remove(child: HostNode): void {
  if (!child.parent) return;
  const siblings = child.parent.children;
  const index = siblings.indexOf(child);
  if (index >= 0) siblings.splice(index, 1);
  child.parent = null;
}
const renderer = createRenderer<HostNode, HostNode>({
  createElement: tag => node(tag),
  createText: text => node(text),
  createComment: text => node(text),
  setText: (target, text) => { target.text = text; },
  setElementText: (target, text) => { target.text = text; target.children = []; },
  parentNode: target => target.parent,
  nextSibling: target => target.parent?.children[target.parent.children.indexOf(target) + 1] ?? null,
  patchProp: (target, key, _previous, value) => { target.props[key] = value; },
  insert: (child, parent, anchor = null) => {
    remove(child);
    const index = anchor ? parent.children.indexOf(anchor) : -1;
    if (index < 0) parent.children.push(child);
    else parent.children.splice(index, 0, child);
    child.parent = parent;
  },
  remove
});

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(accept => { resolve = accept; });
  return { promise, resolve };
}

function storage() {
  const values = new Map<string, string>();
  return {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => { values.set(key, value); },
    removeItem: (key: string) => { values.delete(key); }
  };
}

function ok(data: unknown): Response {
  return new Response(JSON.stringify({ code: 'OK', message: 'ok', data, traceId: 'mounted-upload', timestamp: '2026-11-12T00:00:00Z' }), {
    status: 200, headers: { 'Content-Type': 'application/json' }
  });
}

async function until(check: () => boolean, description: string): Promise<void> {
  for (let index = 0; index < 40; index += 1) {
    await nextTick();
    if (check()) return;
    await new Promise<void>(resolve => setImmediate(resolve));
  }
  assert.fail(`mounted harness did not settle: ${description}`);
}

function mountUploadWorkspace(contextRoleCode = 'PROJECT_OWNER') {
  // Command-port guards use the actual clock; keep transport fixture grants
  // future-dated while the workspace renewal clock remains fully controlled.
  const initialTime = Date.parse('2099-11-12T00:00:00Z');
  let clock = initialTime;
  const initialExpiry = new Date(initialTime + 600_000).toISOString();
  const renewedExpiry = new Date(initialTime + 1_200_000).toISOString();
  const timers = new Map<symbol, () => void>();
  const enterResult = deferred<CollaborationProjectSession>();
  const contextResult = deferred<CollaborationProjectContext>();
  const firstPutResponse = deferred<void>();
  const secondPartHash = deferred<string>();
  const events: string[] = [];
  const puts: string[] = [];
  const file = new File(['12345678'], '现场模型.ifc', { type: 'application/ifc' });
  const acceptedParts: number[] = [];
  let prepares = 0;
  let mounts = 0;
  let unmounts = 0;
  let contextReads = 0;
  let secondHashStarted = false;
  let workspace!: ReturnType<typeof useProjectWorkspace>;
  let controller!: UnifiedFileUploadController;
  let upload: Promise<void> | undefined;

  const initialContext: CollaborationProjectContext = {
    projectId: 503, projectName: '临时模型空间', roleCode: contextRoleCode, roleName: '管理员',
    permissions: ['FILE:VIEW', 'FILE:UPLOAD'], readyModels: [], expiresAt: initialExpiry
  };
  const renewedContext: CollaborationProjectContext = { ...initialContext, expiresAt: renewedExpiry };
  const renewedSession: CollaborationProjectSession = {
    projectId: 503, projectName: initialContext.projectName, roleCode: 'PROJECT_OWNER', roleName: '管理员',
    targetPath: '/p/503/files', expiresAt: renewedExpiry
  };
  const session = () => ({
    sessionId: 'ufs_original_mounted', projectId: '503', state: 'UPLOADING',
    expiresAt: new Date(initialTime + 3_600_000).toISOString(),
    entries: [{
      entryOrdinal: 1, requestedRelativePath: '', originalName: file.name, contentType: file.type,
      state: 'UPLOADING', sizeBytes: file.size, chunkSizeBytes: 4, partCount: 2,
      receivedPartNumbers: [...acceptedParts], targetDirectoryId: 'ldh_temporary'
    }]
  });
  const fetcher: typeof fetch = async (input, init = {}) => {
    const url = String(input);
    const method = init.method ?? 'GET';
    if (method === 'POST' && url.endsWith('/uploads')) {
      prepares += 1;
      events.push('prepare');
      return ok(session());
    }
    if (method === 'GET' && url.endsWith('/uploads/ufs_original_mounted')) {
      events.push('owned-session-read');
      return ok(session());
    }
    if (method === 'PUT' && /\/uploads\/ufs_original_mounted\/entries\/1\/parts\/[12]$/.test(url)) {
      const partNumber = Number(url.at(-1));
      acceptedParts.push(partNumber);
      puts.push(url);
      events.push(`part${partNumber}:accepted`);
      if (partNumber === 1) await firstPutResponse.promise;
      return ok({ partNumber, receivedBytes: 4, idempotent: false, state: 'UPLOADING' });
    }
    if (method === 'POST' && url.endsWith('/uploads/ufs_original_mounted/entries/1:finalize')) {
      events.push('finalize');
      return ok({ ...session().entries[0]!, state: 'AVAILABLE' });
    }
    throw new Error(`unexpected harness transport: ${method} ${url}`);
  };

  const Child = defineComponent({
    props: { workspace: { type: Object as PropType<ActiveCollaborationWorkspace>, required: true } },
    setup(props) {
      mounts += 1;
      const port = createUnifiedFileCommandPort(fetcher, { runOperation: operation => workspace.withWorkspaceOperation(operation) });
      controller = new UnifiedFileUploadController(port, {
        hashBlob: async blob => {
          if (!(blob instanceof File) && await blob.text() === '5678') {
            secondHashStarted = true;
            return secondPartHash.promise;
          }
          return 'a'.repeat(64);
        },
        now: () => clock,
        concurrency: 1,
        createIdempotencyKey: () => 'mounted-original-prepare'
      });
      onMounted(() => {
        upload = controller.start(props.workspace, 'ldh_temporary', 1, [file], {
          projectId: 503, modelUploadFormats: ['IFC']
        });
      });
      onBeforeUnmount(() => { unmounts += 1; controller.reset(); });
      return () => h('section', { 'data-upload-child': 'mounted' }, '上传工作区');
    }
  });
  const Parent = defineComponent({
    setup() {
      workspace = useProjectWorkspace({
        projectId: 503, storage: storage(), now: () => clock,
        lifecycleStore: createProjectWorkspaceLifecycleStore(),
        renewalScheduler: {
          schedule(callback) { const handle = Symbol(); timers.set(handle, callback); return handle; },
          cancel(handle) { timers.delete(handle as symbol); }
        },
        enterProject: async () => { events.push('enter'); return enterResult.promise; },
        fetchContext: async () => {
          contextReads += 1;
          if (contextReads === 1) return initialContext;
          events.push('renewed-context:requested');
          return contextResult.promise;
        }
      });
      return () => workspace.pageState.value === 'ready' && workspace.workspaceSession.value
        ? h(Child, { workspace: workspace.workspaceSession.value })
        : h('p', `工作区 ${workspace.pageState.value}`);
    }
  });
  const app = renderer.createApp(Parent);
  app.mount(node('root'));
  return {
    app, file, events, puts, enterResult, contextResult, firstPutResponse, secondPartHash,
    renewedContext, renewedSession,
    get workspace() { return workspace; },
    get controller() { return controller; },
    get upload() { return upload; },
    get prepares() { return prepares; },
    get mounts() { return mounts; },
    get unmounts() { return unmounts; },
    get secondHashStarted() { return secondHashStarted; },
    dueForRenewal() { clock = initialTime + 480_000; }
  };
}

test('mounted ready workspace keeps its child, original File and upload session while renewal drains part1 and gates part2', async t => {
  const harness = mountUploadWorkspace();
  t.after(() => harness.app.unmount());
  await until(() => harness.puts.length === 1, 'part1 accepted');
  const originalController = harness.controller;
  const originalWorkspace = harness.workspace.workspaceSession.value;
  harness.dueForRenewal();
  const renewal = harness.workspace.renewWorkspace();
  await nextTick();
  assert.equal(harness.workspace.renewing.value, true);
  assert.equal(harness.workspace.pageState.value, 'ready');
  assert.equal(harness.unmounts, 0);
  assert.equal(harness.events.includes('enter'), false, 'renewal waits for the active part transport');

  harness.firstPutResponse.resolve();
  await until(() => harness.secondHashStarted && harness.events.includes('enter'), 'renewal entered with part2 paused');
  harness.secondPartHash.resolve('b'.repeat(64));
  await nextTick();
  assert.equal(harness.puts.length, 1);
  harness.enterResult.resolve(harness.renewedSession);
  await until(() => harness.events.includes('renewed-context:requested'), 'authoritative renewal context');
  assert.equal(harness.puts.length, 1);
  assert.equal(harness.workspace.pageState.value, 'ready');
  harness.contextResult.resolve(harness.renewedContext);
  assert.equal(await renewal, true);
  await harness.upload;
  await nextTick();

  assert.strictEqual(harness.controller, originalController);
  assert.strictEqual(harness.workspace.workspaceSession.value, originalWorkspace);
  assert.strictEqual(harness.controller.tasks[0]?.file, harness.file);
  assert.equal(harness.controller.sessionId, 'ufs_original_mounted');
  assert.equal(harness.controller.tasks[0]?.state, 'AVAILABLE');
  assert.equal(harness.prepares, 1);
  assert.equal(harness.mounts, 1);
  assert.equal(harness.unmounts, 0);
  assert.deepEqual(harness.puts.map(url => url.split('/uploads/')[1]), [
    'ufs_original_mounted/entries/1/parts/1', 'ufs_original_mounted/entries/1/parts/2'
  ]);
  assert.ok(harness.events.indexOf('part2:accepted') > harness.events.indexOf('renewed-context:requested'));
});

test('simple project entry role does not unmount a SUPER_ADMIN context or discard the original File and session', async t => {
  const harness = mountUploadWorkspace('SUPER_ADMIN');
  t.after(() => harness.app.unmount());
  await until(() => harness.puts.length === 1, 'part1 accepted under SUPER_ADMIN context');
  const originalWorkspace = harness.workspace.workspaceSession.value;
  const originalController = harness.controller;
  assert.equal(originalWorkspace?.roleCode, 'SUPER_ADMIN');
  assert.equal(harness.renewedSession.roleCode, 'PROJECT_OWNER');

  harness.dueForRenewal();
  const renewal = harness.workspace.renewWorkspace();
  harness.firstPutResponse.resolve();
  await until(() => harness.secondHashStarted && harness.events.includes('enter'), 'renewal entered with part2 paused');
  harness.secondPartHash.resolve('b'.repeat(64));
  harness.enterResult.resolve(harness.renewedSession);
  await until(() => harness.events.includes('renewed-context:requested'), 'authoritative SUPER_ADMIN context');
  harness.contextResult.resolve(harness.renewedContext);
  assert.equal(await renewal, true);
  await harness.upload;
  await nextTick();

  assert.equal(harness.workspace.pageState.value, 'ready');
  assert.equal(harness.workspace.workspaceSession.value?.roleCode, 'SUPER_ADMIN');
  assert.strictEqual(harness.workspace.workspaceSession.value, originalWorkspace);
  assert.strictEqual(harness.controller, originalController);
  assert.strictEqual(harness.controller.tasks[0]?.file, harness.file);
  assert.equal(harness.controller.sessionId, 'ufs_original_mounted');
  assert.equal(harness.controller.tasks[0]?.state, 'AVAILABLE');
  assert.equal(harness.prepares, 1);
  assert.equal(harness.mounts, 1);
  assert.equal(harness.unmounts, 0);
  assert.equal(harness.puts.length, 2);
  assert.equal(harness.events.filter((event) => event === 'finalize').length, 1);
});

for (const changed of ['permissions', 'role'] as const) {
  test(`mounted ready workspace unmounts and stops queued part2 when renewal changes ${changed}`, async t => {
    const harness = mountUploadWorkspace('SUPER_ADMIN');
    t.after(() => harness.app.unmount());
    await until(() => harness.puts.length === 1, 'part1 accepted');
    const originalController = harness.controller;
    harness.dueForRenewal();
    const renewal = harness.workspace.renewWorkspace();
    harness.firstPutResponse.resolve();
    await until(() => harness.secondHashStarted && harness.events.includes('enter'), 'renewal entered with part2 paused');
    const session = { ...harness.renewedSession };
    const context = { ...harness.renewedContext, permissions: [...harness.renewedContext.permissions!] };
    if (changed === 'permissions') context.permissions = ['FILE:VIEW'];
    // Entry uses the same membership projection; only authoritative context
    // changes define the role/permission drift that must stop this upload.
    else context.roleCode = 'PARTICIPANT';
    harness.enterResult.resolve(session);
    await until(() => harness.events.includes('renewed-context:requested'), 'changed context read');
    harness.contextResult.resolve(context);
    assert.equal(await renewal, false);
    await until(() => harness.unmounts === 1, 'authorization change unmounted child');
    harness.secondPartHash.resolve('b'.repeat(64));
    await harness.upload;
    await nextTick();

    assert.equal(harness.workspace.pageState.value, 'expired');
    assert.equal(harness.mounts, 1);
    assert.equal(harness.unmounts, 1);
    assert.equal(harness.prepares, 1);
    assert.equal(harness.puts.length, 1);
    assert.equal(harness.events.includes('finalize'), false);
    assert.equal(originalController.sessionId, null);
    assert.deepEqual(originalController.tasks, []);
  });
}

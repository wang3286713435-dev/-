import assert from 'node:assert/strict';
import test from 'node:test';
import { canCreateTemporaryWorkspace, createTemporaryWorkspaceCreateController } from './temporary-workspace-create-controller';

const publicWorkspace = {
  projectId: 700, projectName: '临时演示', roleCode: 'DELIVERY_MEMBER', roleName: '管理员',
  targetPath: '/p/700/files', expiresAt: '2099-11-05T10:00:00Z'
};

test('temporary creation requires the real administrator identity and affirmative server capability', () => {
  assert.equal(canCreateTemporaryWorkspace({ identity: 'SUPER_ADMIN', canCreateTemporaryWorkspace: true, modelUploadFormats: [] }), true);
  assert.equal(canCreateTemporaryWorkspace({ identity: 'EMPLOYEE', canCreateTemporaryWorkspace: true, modelUploadFormats: [] }), false);
  assert.equal(canCreateTemporaryWorkspace({ identity: 'UNKNOWN', canCreateTemporaryWorkspace: true, modelUploadFormats: [] }), false);
  assert.equal(canCreateTemporaryWorkspace({ identity: 'SUPER_ADMIN', canCreateTemporaryWorkspace: false, modelUploadFormats: [] }), false);
  assert.equal(canCreateTemporaryWorkspace(null), false);
});

test('creates a named temporary workspace then obtains a fresh project entry session', async () => {
  const calls: unknown[] = [];
  const controller = createTemporaryWorkspaceCreateController({
    createIdempotencyKey: () => 'temporary-workspace:test-1',
    create: async (input) => {
      calls.push(['create', input]);
      return { ok: true, value: { workspace: { projectId: 700, projectType: 'TEMPORARY', name: '临时演示', readiness: 'READY' }, reused: false } };
    },
    enter: async (projectId) => { calls.push(['enter', projectId]); return publicWorkspace; }
  });
  controller.begin();
  const result = await controller.submit('  临时演示  ');
  assert.deepEqual(calls, [
    ['create', { name: '临时演示', idempotencyKey: 'temporary-workspace:test-1' }], ['enter', 700]
  ]);
  assert.equal(result.kind, 'entered');
  assert.equal(controller.state.busy, false);
});

test('a failed create retried with the same name reuses the same idempotency intent key', async () => {
  const keys: string[] = [];
  let sequence = 0;
  const controller = createTemporaryWorkspaceCreateController({
    createIdempotencyKey: () => `temporary-workspace:test-${++sequence}`,
    create: async (input) => {
      keys.push(input.idempotencyKey);
      return { ok: false, error: { code: 'UNAVAILABLE', message: '请重试', recoverable: true } };
    },
    enter: async () => { throw new Error('must not enter failed creation'); }
  });
  controller.begin();
  await controller.submit(' 临时演示 ');
  await controller.submit('临时演示');
  assert.deepEqual(keys, ['temporary-workspace:test-1', 'temporary-workspace:test-1']);
  assert.equal(sequence, 1);
});

test('an enter failure remembers the created project and retries entry without creating it again', async () => {
  let creates = 0;
  let entries = 0;
  const controller = createTemporaryWorkspaceCreateController({
    createIdempotencyKey: () => 'temporary-workspace:test-1',
    create: async () => {
      creates++;
      return { ok: true, value: { workspace: { projectId: 700, projectType: 'TEMPORARY', name: '临时演示', readiness: 'READY' }, reused: false } };
    },
    enter: async () => { if (++entries === 1) throw new Error('entry unavailable'); return publicWorkspace; }
  });
  controller.begin();
  assert.equal((await controller.submit('临时演示')).kind, 'enter-failed');
  assert.equal(controller.state.createdWorkspace?.projectId, 700);
  assert.match(controller.state.errorMessage, /项目已创建，但进入失败/);
  assert.equal((await controller.submit('临时演示')).kind, 'entered');
  assert.equal(creates, 1);
  assert.equal(entries, 2);
});

test('disposing while creation is in flight discards its late result before entering a project', async () => {
  let resolve!: (value: { ok: true; value: { workspace: { projectId: number; projectType: string; name: string; readiness: string }; reused: boolean } }) => void;
  const pending = new Promise<{ ok: true; value: { workspace: { projectId: number; projectType: string; name: string; readiness: string }; reused: boolean } }>((done) => { resolve = done; });
  let entries = 0;
  const controller = createTemporaryWorkspaceCreateController({
    createIdempotencyKey: () => 'temporary-workspace:test-1', create: () => pending,
    enter: async () => { entries++; return publicWorkspace; }
  });
  controller.begin();
  const request = controller.submit('临时演示');
  controller.dispose();
  resolve({ ok: true, value: { workspace: { projectId: 700, projectType: 'TEMPORARY', name: '临时演示', readiness: 'READY' }, reused: false } });
  assert.equal((await request).kind, 'stale');
  assert.equal(entries, 0);
  assert.equal(controller.state.isOpen, false);
  assert.equal(controller.state.createdWorkspace, null);
});

test('a late entry failure cannot overwrite a newly opened creation intent', async () => {
  let reject!: (error: Error) => void;
  let started!: () => void;
  const entering = new Promise<void>((done) => { started = done; });
  const pending = new Promise<typeof publicWorkspace>((_done, fail) => { reject = fail; });
  const controller = createTemporaryWorkspaceCreateController({
    createIdempotencyKey: () => 'temporary-workspace:test-1',
    create: async () => ({ ok: true, value: { workspace: { projectId: 700, projectType: 'TEMPORARY', name: '临时演示', readiness: 'READY' }, reused: false } }),
    enter: () => { started(); return pending; }
  });
  controller.begin();
  const request = controller.submit('临时演示');
  await entering;
  controller.dispose();
  controller.begin();
  reject(new Error('old entry failed'));
  assert.equal((await request).kind, 'stale');
  assert.equal(controller.state.errorMessage, '');
  assert.equal(controller.state.isOpen, true);
});

test('closed and blank creation intents do not call the API or allocate an idempotency key', async () => {
  let creates = 0;
  let keys = 0;
  const controller = createTemporaryWorkspaceCreateController({
    createIdempotencyKey: () => `temporary-workspace:test-${++keys}`,
    create: async () => { creates++; return { ok: false, error: { code: 'UNAVAILABLE', message: '不可用', recoverable: true } }; },
    enter: async () => publicWorkspace
  });
  assert.equal((await controller.submit('临时演示')).kind, 'ignored');
  controller.begin();
  assert.equal((await controller.submit('  ')).kind, 'ignored');
  assert.equal(creates, 0);
  assert.equal(keys, 0);
});

test('a busy controller ignores concurrent submits and cannot begin a competing intent', async () => {
  let resolve!: (value: { ok: false; error: { code: 'UNAVAILABLE'; message: string; recoverable: boolean } }) => void;
  const pending = new Promise<{ ok: false; error: { code: 'UNAVAILABLE'; message: string; recoverable: boolean } }>((done) => { resolve = done; });
  let creates = 0;
  const controller = createTemporaryWorkspaceCreateController({
    createIdempotencyKey: () => 'temporary-workspace:test-1',
    create: () => { creates++; return pending; }, enter: async () => publicWorkspace
  });
  controller.begin();
  const first = controller.submit('临时演示');
  assert.equal((await controller.submit('另一个项目')).kind, 'ignored');
  assert.equal(controller.begin(), false);
  assert.equal(creates, 1);
  resolve({ ok: false, error: { code: 'UNAVAILABLE', message: '不可用', recoverable: true } });
  await first;
});

test('entry for a different project is rejected without replacing the created project identity', async () => {
  const controller = createTemporaryWorkspaceCreateController({
    createIdempotencyKey: () => 'temporary-workspace:test-1',
    create: async () => ({ ok: true, value: { workspace: { projectId: 700, projectType: 'TEMPORARY', name: '临时演示', readiness: 'READY' }, reused: false } }),
    enter: async () => ({ ...publicWorkspace, projectId: 701 })
  });
  controller.begin();
  assert.equal((await controller.submit('临时演示')).kind, 'enter-failed');
  assert.equal(controller.state.createdWorkspace?.projectId, 700);
});

test('renaming or closing and reopening starts a new key rather than reusing the old intent', async () => {
  const keys: string[] = [];
  let sequence = 0;
  const controller = createTemporaryWorkspaceCreateController({
    createIdempotencyKey: () => `temporary-workspace:test-${++sequence}`,
    create: async (input) => { keys.push(input.idempotencyKey); return { ok: false, error: { code: 'UNAVAILABLE', message: '重试', recoverable: true } }; },
    enter: async () => publicWorkspace
  });
  controller.begin();
  await controller.submit('原名称');
  await controller.submit('新名称');
  controller.dispose();
  controller.begin();
  await controller.submit('新名称');
  assert.deepEqual(keys, ['temporary-workspace:test-1', 'temporary-workspace:test-2', 'temporary-workspace:test-3']);
});

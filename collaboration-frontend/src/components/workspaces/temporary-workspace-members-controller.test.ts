import assert from 'node:assert/strict';
import test from 'node:test';
import { createTemporaryWorkspaceMembersController } from './temporary-workspace-members-controller';

test('loads the current temporary project member list without inventing roles', async () => {
  const reads: number[] = [];
  const controller = createTemporaryWorkspaceMembersController({
    async members(projectId) {
      reads.push(projectId);
      return { ok: true, value: [{ userId: 7, displayName: '王工' }] };
    },
    async candidates() { return { ok: true, value: [] }; },
    async setMember() { return { ok: true, value: [] }; }
  });
  assert.equal(await controller.openProject(505, true), true);
  assert.deepEqual(reads, [505]);
  assert.equal(controller.state.projectId, 505);
  assert.equal(controller.state.loading, false);
  assert.deepEqual(controller.state.members, [{ userId: 7, displayName: '王工' }]);
});

test('a readonly employee panel never searches candidates or sends membership writes', async () => {
  let managementCalls = 0;
  const controller = createTemporaryWorkspaceMembersController({
    async members() { return { ok: true, value: [{ userId: 7, displayName: '王工' }] }; },
    async candidates() { managementCalls++; return { ok: true, value: [] }; },
    async setMember() { managementCalls++; return { ok: true, value: [] }; }
  });
  await controller.openProject(505, false);
  assert.equal(await controller.search('王工'), false);
  assert.equal(await controller.assign(8), false);
  assert.equal(await controller.remove(7), false);
  assert.equal(managementCalls, 0);
});

test('an administrator searches existing employees and excludes already assigned members', async () => {
  const requests: unknown[] = [];
  const controller = createTemporaryWorkspaceMembersController({
    async members() { return { ok: true, value: [{ userId: 7, displayName: '王工' }] }; },
    async candidates(input) {
      requests.push(input);
      return { ok: true, value: [{ userId: 7, displayName: '王工' }, { userId: 8, displayName: '李工' }] };
    },
    async setMember() { return { ok: true, value: [] }; }
  });
  await controller.openProject(505, true);
  assert.equal(await controller.search('  工  '), true);
  assert.deepEqual(requests, [{ query: '工', limit: 30 }]);
  assert.deepEqual(controller.state.candidates, [{ userId: 8, displayName: '李工' }]);
});

test('assigns one selected employee to the captured project and rejects duplicate pending writes', async () => {
  const writes: unknown[] = [];
  let complete!: (value: { ok: true; value: { userId: number; displayName: string }[] }) => void;
  const pending = new Promise<{ ok: true; value: { userId: number; displayName: string }[] }>((resolve) => { complete = resolve; });
  const controller = createTemporaryWorkspaceMembersController({
    async members() { return { ok: true, value: [{ userId: 7, displayName: '王工' }] }; },
    async candidates() { return { ok: true, value: [{ userId: 8, displayName: '李工' }] }; },
    async setMember(input) { writes.push(input); return pending; }
  });
  await controller.openProject(505, true);
  await controller.search('李');
  const assignment = controller.assign(8);
  assert.equal(await controller.assign(8), false);
  assert.deepEqual(writes, [{ projectId: 505, userId: 8, assigned: true }]);
  assert.equal(controller.state.mutatingUserId, 8);
  complete({ ok: true, value: [{ userId: 7, displayName: '王工' }, { userId: 8, displayName: '李工' }] });
  assert.equal(await assignment, true);
  assert.equal(controller.state.mutatingUserId, null);
  assert.deepEqual(controller.state.members.map((member) => member.userId), [7, 8]);
  assert.deepEqual(controller.state.candidates, []);
});

test('removes only an assigned member and adopts the complete authoritative list', async () => {
  const writes: unknown[] = [];
  const controller = createTemporaryWorkspaceMembersController({
    async members() { return { ok: true, value: [{ userId: 7, displayName: '王工' }] }; },
    async candidates() { return { ok: true, value: [] }; },
    async setMember(input) { writes.push(input); return { ok: true, value: [] }; }
  });
  await controller.openProject(505, true);
  assert.equal(await controller.remove(999), false);
  assert.equal(await controller.remove(7), true);
  assert.deepEqual(writes, [{ projectId: 505, userId: 7, assigned: false }]);
  assert.deepEqual(controller.state.members, []);
});

test('an old member read cannot replace a newly selected project', async () => {
  let complete!: (value: { ok: true; value: { userId: number; displayName: string }[] }) => void;
  const pending = new Promise<{ ok: true; value: { userId: number; displayName: string }[] }>((resolve) => { complete = resolve; });
  const controller = createTemporaryWorkspaceMembersController({
    async members(projectId) {
      return projectId === 505 ? pending : { ok: true, value: [{ userId: 9, displayName: '新项目成员' }] };
    },
    async candidates() { return { ok: true, value: [] }; },
    async setMember() { return { ok: true, value: [] }; }
  });
  const oldRead = controller.openProject(505, true);
  await controller.openProject(506, true);
  complete({ ok: true, value: [{ userId: 7, displayName: '旧项目成员' }] });
  assert.equal(await oldRead, false);
  assert.equal(controller.state.projectId, 506);
  assert.deepEqual(controller.state.members, [{ userId: 9, displayName: '新项目成员' }]);
});

test('a current auth failure is retained as an error value instead of a successful empty list', async () => {
  const controller = createTemporaryWorkspaceMembersController({
    async members() { return { ok: false, error: { code: 'AUTH_REQUIRED', message: '请重新登录', recoverable: true } }; },
    async candidates() { return { ok: true, value: [] }; },
    async setMember() { return { ok: true, value: [] }; }
  });
  assert.equal(await controller.openProject(505, true), true);
  assert.equal(controller.state.error?.code, 'AUTH_REQUIRED');
  assert.equal(controller.state.ready, false);
});

test('only the newest employee search can publish candidates or auth failure', async () => {
  let complete!: (value: { ok: false; error: { code: 'AUTH_REQUIRED'; message: string; recoverable: boolean } }) => void;
  const pending = new Promise<{ ok: false; error: { code: 'AUTH_REQUIRED'; message: string; recoverable: boolean } }>((resolve) => { complete = resolve; });
  const controller = createTemporaryWorkspaceMembersController({
    async members() { return { ok: true, value: [] }; },
    async candidates(input) {
      return input.query === '旧' ? pending : { ok: true, value: [{ userId: 8, displayName: '新候选' }] };
    },
    async setMember() { return { ok: true, value: [] }; }
  });
  await controller.openProject(505, true);
  const oldSearch = controller.search('旧');
  await controller.search('新');
  complete({ ok: false, error: { code: 'AUTH_REQUIRED', message: '旧请求失效', recoverable: true } });
  assert.equal(await oldSearch, false);
  assert.deepEqual(controller.state.candidates, [{ userId: 8, displayName: '新候选' }]);
  assert.equal(controller.state.error, null);
});

test('a late membership write cannot clear or replace the next project state', async () => {
  let complete!: (value: { ok: false; error: { code: 'AUTH_REQUIRED'; message: string; recoverable: boolean } }) => void;
  const pending = new Promise<{ ok: false; error: { code: 'AUTH_REQUIRED'; message: string; recoverable: boolean } }>((resolve) => { complete = resolve; });
  const controller = createTemporaryWorkspaceMembersController({
    async members(projectId) { return { ok: true, value: [{ userId: projectId, displayName: '当前成员' }] }; },
    async candidates() { return { ok: true, value: [] }; },
    async setMember() { return pending; }
  });
  await controller.openProject(505, true);
  const oldWrite = controller.remove(505);
  await controller.openProject(506, true);
  complete({ ok: false, error: { code: 'AUTH_REQUIRED', message: '旧写入失效', recoverable: true } });
  assert.equal(await oldWrite, false);
  assert.equal(controller.state.projectId, 506);
  assert.deepEqual(controller.state.members.map((member) => member.userId), [506]);
  assert.equal(controller.state.error, null);
});

test('disposal suppresses pending auth failure and clears all member state', async () => {
  let complete!: (value: { ok: false; error: { code: 'AUTH_REQUIRED'; message: string; recoverable: boolean } }) => void;
  const pending = new Promise<{ ok: false; error: { code: 'AUTH_REQUIRED'; message: string; recoverable: boolean } }>((resolve) => { complete = resolve; });
  const controller = createTemporaryWorkspaceMembersController({
    async members() { return pending; },
    async candidates() { return { ok: true, value: [] }; },
    async setMember() { return { ok: true, value: [] }; }
  });
  const read = controller.openProject(505, true);
  controller.dispose();
  complete({ ok: false, error: { code: 'AUTH_REQUIRED', message: '离开后失效', recoverable: true } });
  assert.equal(await read, false);
  assert.equal(controller.state.projectId, null);
  assert.deepEqual(controller.state.members, []);
  assert.equal(controller.state.error, null);
});

test('an unexpected port rejection becomes a recoverable failure value without throwing', async () => {
  const controller = createTemporaryWorkspaceMembersController({
    async members() { throw new Error('internal secret details must not reach the view'); },
    async candidates() { return { ok: true, value: [] }; },
    async setMember() { return { ok: true, value: [] }; }
  });
  assert.equal(await controller.openProject(505, true), true);
  assert.equal(controller.state.loading, false);
  assert.equal(controller.state.error?.code, 'UNAVAILABLE');
  assert.equal(controller.state.error?.recoverable, true);
  assert.doesNotMatch(controller.state.error?.message ?? '', /secret details/);
});

test('closing candidate search invalidates a pending query without clearing current members', async () => {
  let complete!: (value: { ok: false; error: { code: 'AUTH_REQUIRED'; message: string; recoverable: boolean } }) => void;
  const pending = new Promise<{ ok: false; error: { code: 'AUTH_REQUIRED'; message: string; recoverable: boolean } }>((resolve) => { complete = resolve; });
  const controller = createTemporaryWorkspaceMembersController({
    async members() { return { ok: true, value: [{ userId: 7, displayName: '王工' }] }; },
    async candidates() { return pending; },
    async setMember() { return { ok: true, value: [] }; }
  });
  await controller.openProject(505, true);
  const search = controller.search('王');
  controller.closeCandidates();
  complete({ ok: false, error: { code: 'AUTH_REQUIRED', message: '已关闭搜索的旧错误', recoverable: true } });
  assert.equal(await search, false);
  assert.deepEqual(controller.state.members, [{ userId: 7, displayName: '王工' }]);
  assert.equal(controller.state.searching, false);
  assert.equal(controller.state.error, null);
});

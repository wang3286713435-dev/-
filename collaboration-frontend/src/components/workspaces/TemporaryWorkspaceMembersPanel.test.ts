import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';
import type { TemporaryWorkspaceApi } from '@/api/temporary-workspaces';
import { createTemporaryWorkspaceMembersController } from './temporary-workspace-members-controller';

const componentUrl = new URL('./TemporaryWorkspaceMembersPanel.vue', import.meta.url);

function createPanelHarness(
  port: Pick<TemporaryWorkspaceApi, 'members' | 'candidates' | 'setMember'>,
  canManage = true
) {
  const source = readFileSync(componentUrl, 'utf8');
  const script = /<script setup lang="ts">([\s\S]*?)<\/script>/.exec(source)?.[1];
  assert.ok(script);
  const props = { projectId: 505, workspaceName: '临时项目', canManage };
  const events: unknown[][] = [];
  const unmounts: (() => void)[] = [];
  const confirmations: string[] = [];
  const confirmation = { value: true };
  const context = {
    defineProps: () => props,
    defineEmits: () => (...args: unknown[]) => events.push(args),
    ref: <T>(value: T) => ({ value }),
    reactive: <T>(value: T) => value,
    computed: <T>(read: () => T) => ({ get value() { return read(); } }),
    useId: () => 'members-test',
    nextTick: (callback?: () => void) => Promise.resolve().then(callback),
    onMounted() {},
    onBeforeUnmount: (callback: () => void) => unmounts.push(callback),
    watch(_read: unknown, callback: () => void) { callback(); },
    createTemporaryWorkspaceApi: () => port,
    createTemporaryWorkspaceMembersController,
    window: { confirm(message: string) { confirmations.push(message); return confirmation.value; } },
    __membersTest: undefined as unknown
  };
  const compiled = ts.transpile(script, { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ESNext })
    .replace(/^import .* from ['"][^'"]+['"];?\s*$/gm, '')
    .replace(/^export\s*\{\s*};?\s*$/gm, '');
  runInNewContext(`${compiled}\nglobalThis.__membersTest = {
    state, loadMembers, closePanel,
    toggleInvite, searchEmployees, assignEmployee, query, inviteOpen,
    removeEmployee: typeof removeEmployee === 'function' ? removeEmployee : undefined
  };`, context);
  const panel = context.__membersTest as {
    state: { members: { userId: number; displayName: string }[]; error: unknown };
    loadMembers(): Promise<void>;
    closePanel(): void;
    toggleInvite(): Promise<void>;
    searchEmployees(): Promise<void>;
    assignEmployee(userId: number): Promise<void>;
    query: { value: string };
    inviteOpen: { value: boolean };
    removeEmployee?: (employee: { userId: number; displayName: string }) => Promise<void>;
  };
  return {
    props, events, unmounts, confirmations, confirmation, panel,
    async flush() { for (let index = 0; index < 8; index++) await Promise.resolve(); }
  };
}

test('renders an inline current-project members panel backed by the shared Result controller', () => {
  assert.ok(existsSync(componentUrl), 'the actual members panel must exist');
  const source = readFileSync(componentUrl, 'utf8');
  assert.match(source, /<section[^>]*:aria-labelledby="titleId"/);
  assert.match(source, /{{ workspaceName }}.*成员/s);
  assert.match(source, /createTemporaryWorkspaceApi/);
  assert.match(source, /createTemporaryWorkspaceMembersController/);
  assert.match(source, /\(\) => \[props\.projectId, props\.canManage\]/);
  assert.match(source, /onBeforeUnmount[\s\S]*?controller\.dispose\(\)/);
  assert.doesNotMatch(source, /role="dialog"|aria-modal|\bfetch\(|Idempotency-Key|roleIds|roleNames|unitId/);
});

test('management is an explicit capability and the employee search is labelled and bounded', () => {
  const source = readFileSync(componentUrl, 'utf8');
  assert.match(source, /v-if="canManage"[\s\S]*?:aria-expanded="inviteOpen"[\s\S]*?:aria-controls="searchId"/);
  assert.match(source, /<form v-if="canManage && inviteOpen"[\s\S]*?@submit\.prevent="searchEmployees"/);
  assert.match(source, /<label :for="queryId">搜索公司员工<\/label>/);
  assert.match(source, /<input[\s\S]*?v-model="query"[\s\S]*?maxlength="100"/);
  assert.match(source, /state\.candidates[\s\S]*?assignEmployee\(employee\.userId\)/);
  assert.match(source, /if \(!props\.canManage/);
  assert.doesNotMatch(source, /外部注册|新建账号|选择角色|选择单位/);
});

test('removing a member requires explicit confirmation and does not delete files', async () => {
  const writes: unknown[] = [];
  const harness = createPanelHarness({
    async members() { return { ok: true, value: [{ userId: 7, displayName: '王工' }] }; },
    async candidates() { return { ok: true, value: [] }; },
    async setMember(input) { writes.push(input); return { ok: true, value: [] }; }
  });
  await harness.flush();
  assert.equal(typeof harness.panel.removeEmployee, 'function');
  harness.confirmation.value = false;
  await harness.panel.removeEmployee!({ userId: 7, displayName: '王工' });
  assert.deepEqual(writes, []);
  harness.confirmation.value = true;
  await harness.panel.removeEmployee!({ userId: 7, displayName: '王工' });
  assert.deepEqual(writes, [{ projectId: 505, userId: 7, assigned: false }]);
  assert.match(harness.confirmations[0]!, /王工/);
  assert.match(harness.confirmations[0]!, /不删除/);
  assert.equal(harness.panel.state.members.length, 0);
});

test('readonly script paths do not search, invite, confirm or remove employees', async () => {
  let managementCalls = 0;
  const harness = createPanelHarness({
    async members() { return { ok: true, value: [{ userId: 7, displayName: '王工' }] }; },
    async candidates() { managementCalls++; return { ok: true, value: [] }; },
    async setMember() { managementCalls++; return { ok: true, value: [] }; }
  }, false);
  await harness.flush();
  await harness.panel.toggleInvite();
  await harness.panel.searchEmployees();
  await harness.panel.assignEmployee(8);
  await harness.panel.removeEmployee!({ userId: 7, displayName: '王工' });
  assert.equal(managementCalls, 0);
  assert.deepEqual(harness.confirmations, []);
  assert.equal(harness.panel.inviteOpen.value, false);
});

test('an unmounted panel does not emit a pending authentication failure', async () => {
  let complete!: (value: { ok: false; error: { code: 'AUTH_REQUIRED'; message: string; recoverable: boolean } }) => void;
  const pending = new Promise<{ ok: false; error: { code: 'AUTH_REQUIRED'; message: string; recoverable: boolean } }>((resolve) => { complete = resolve; });
  const harness = createPanelHarness({
    async members() { return pending; },
    async candidates() { return { ok: true, value: [] }; },
    async setMember() { return { ok: true, value: [] }; }
  });
  assert.equal(harness.unmounts.length, 1);
  harness.unmounts[0]!();
  complete({ ok: false, error: { code: 'AUTH_REQUIRED', message: '旧读取失效', recoverable: true } });
  await harness.flush();
  assert.deepEqual(harness.events, []);
});

test('only a current authentication failure is announced to the parent', async () => {
  const harness = createPanelHarness({
    async members() { return { ok: false, error: { code: 'AUTH_REQUIRED', message: '请登录', recoverable: true } }; },
    async candidates() { return { ok: true, value: [] }; },
    async setMember() { return { ok: true, value: [] }; }
  });
  await harness.flush();
  assert.deepEqual(harness.events, [['authRequired']]);
});

test('query errors are associated with the search input without intercepting IME Escape', () => {
  const source = readFileSync(componentUrl, 'utf8');
  assert.match(source, /v-if="state.error" :id="errorId"/);
  assert.match(source, /:aria-describedby="searchDescriptionIds"/);
  assert.match(source, /:aria-invalid="state.error\?\.code === 'INVALID_INPUT' \? 'true' : undefined"/);
  assert.doesNotMatch(source, /@keydown(?:\.esc)?/);
});

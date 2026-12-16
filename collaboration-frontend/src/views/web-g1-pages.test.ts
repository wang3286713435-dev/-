import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';
import { canCreateTemporaryWorkspace, createTemporaryWorkspaceCreateController } from '@/lib/temporary-workspace-create-controller';
import type { TemporaryWorkspaceResult } from '@/api/temporary-workspaces';
import type { TemporaryWorkspaceCreateResult } from '@zhuoyu/platform-contracts';

function viewSource(name: string): string {
  return readFileSync(new URL(`./${name}.vue`, import.meta.url), 'utf8');
}

function createLobbyHarness(input: {
  capabilities: { ok: true; value: { identity: string; canCreateTemporaryWorkspace: boolean; modelUploadFormats: string[] } }
    | { ok: false; error: { code: string; message: string; recoverable: boolean } };
  projects?: { projectId: number; projectName: string; roleNames: string[]; projectType?: string }[];
}) {
  const source = viewSource('ProjectLobbyView');
  const script = /<script setup lang="ts">([\s\S]*?)<\/script>/.exec(source)?.[1];
  assert.ok(script);
  const mounted: (() => void)[] = [];
  const unmounted: (() => void)[] = [];
  const saved: unknown[] = [];
  const navigated: unknown[] = [];
  const api = {
    capabilities: async () => input.capabilities,
    create: async (_input: { name: string; idempotencyKey: string }): Promise<TemporaryWorkspaceResult<TemporaryWorkspaceCreateResult>> => ({ ok: false, error: { code: 'UNAVAILABLE', message: '暂不可用', recoverable: true } })
  };
  const context = {
    ref: <T>(value: T) => ({ value }), reactive: <T>(value: T) => value,
    computed: <T>(read: () => T) => ({ get value() { return read(); } }),
    onMounted: (callback: () => void) => mounted.push(callback), onUnmounted: (callback: () => void) => unmounted.push(callback),
    nextTick: (callback?: () => void) => Promise.resolve().then(callback),
    useRouter: () => ({ push: async (value: unknown) => { navigated.push(value); }, replace: async (value: unknown) => { navigated.push(value); } }),
    createTemporaryWorkspaceApi: () => api,
    createTemporaryWorkspaceCreateController,
    canCreateTemporaryWorkspace,
    listMyCollaborationProjects: async () => input.projects ?? [],
    enterCollaborationProject: async (projectId: number) => ({ projectId, projectName: '已授权项目', roleCode: 'DELIVERY_MEMBER', roleName: '员工', targetPath: `/p/${projectId}/files`, expiresAt: '2099-11-05T10:00:00Z' }),
    logoutCollaboration: async () => {},
    friendlyCollaborationError: () => '请求失败',
    requiresCollaborationLogin: (_error: unknown) => false,
    normalizeProjectTargetPath: (path: string) => path,
    clearActiveProjectSession() {}, saveProjectSession: (_storage: unknown, value: unknown) => saved.push(value),
    window: { sessionStorage: {}, crypto: { randomUUID: () => '00000000-0000-4000-8000-000000000001' } },
    __lobby: undefined as unknown
  };
  const compiled = ts.transpile(script, { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ESNext })
    .replace(/^import .* from ['"][^'"]+['"];?\s*$/gm, '')
    .replace(/^export\s*\{\s*\};?\s*$/gm, '');
  runInNewContext(`${compiled}\nglobalThis.__lobby = {
    loadProjects, enterProject, logout,
    canCreateWorkspace: typeof canCreateWorkspace === 'undefined' ? undefined : canCreateWorkspace,
    capabilityWarning: typeof capabilityWarning === 'undefined' ? undefined : capabilityWarning,
    identityLabel: typeof identityLabel === 'undefined' ? undefined : identityLabel,
    openTemporaryCreation: typeof openTemporaryCreation === 'undefined' ? undefined : openTemporaryCreation,
    submitTemporaryWorkspace: typeof submitTemporaryWorkspace === 'undefined' ? undefined : submitTemporaryWorkspace,
    createState: typeof createState === 'undefined' ? undefined : createState,
    membersTarget: typeof membersTarget === 'undefined' ? undefined : membersTarget,
    openMembers: typeof openMembers === 'undefined' ? undefined : openMembers,
    closeMembers: typeof closeMembers === 'undefined' ? undefined : closeMembers,
    pageState, projects, errorMessage
  };`, context);
  const page = context.__lobby as {
    loadProjects(): Promise<void>; enterProject(id: number): Promise<void>; logout(): Promise<void>;
    canCreateWorkspace?: { value: boolean }; capabilityWarning?: { value: string }; identityLabel?: { value: string };
    openTemporaryCreation?: () => void; createState?: { isOpen: boolean; busy: boolean };
    submitTemporaryWorkspace?: (name: string) => Promise<void>;
    membersTarget?: { value: { projectId: number; name: string } | null };
    openMembers?: (project: { projectId: number }, event?: { currentTarget: unknown }) => void;
    closeMembers?: () => Promise<void>;
    pageState: { value: string }; projects: { value: unknown[] };
    errorMessage: { value: string };
  };
  return { source, input, context, api, page, mounted, unmounted, saved, navigated };
}

test('login uses the real cookie login API with labelled fields and no WeCom entry', () => {
  const source = viewSource('LoginView');

  assert.match(source, /passwordLogin\(/);
  assert.match(source, /<label for="login-name">/);
  assert.match(source, /<label for="login-password">/);
  assert.match(source, /aria-describedby="login-error"/);
  assert.match(source, /await passwordLogin\(/);
  assert.match(source, /clearActiveProjectSession\(window\.sessionStorage\)/);
  assert.match(source, /prepareCollaborationLoginReturn\(/);
  assert.match(source, /route\.query\.returnTo/);
  assert.match(source, /saveProjectSession\(window\.sessionStorage, prepared\.value\.workspace\)/);
  assert.match(source, /router\.replace\(prepared\.value\.path\)/);
  assert.doesNotMatch(source, /setCollaborationCsrf|csrfToken|WeCom|企业微信|localStorage/);
  assert.doesNotMatch(source, /外部参建方|邀请账号/);
});

test('launch exchange stores only public workspace metadata while the API owns csrf', () => {
  const source = viewSource('LaunchView');

  assert.match(source, /const session = await exchangeLaunchId\(/);
  assert.match(source, /saveProjectSession\(window\.sessionStorage, session\)/);
  assert.doesNotMatch(source, /setCollaborationCsrf|csrfToken|session\.sessionToken|workspaceToken|X-Collaboration-Session/);
});

test('activation consumes one fragment secret, clears the URL and submits only labelled identity fields', () => {
  const source = viewSource('ActivateView');

  assert.match(source, /consumeActivationFragment\(/);
  assert.match(source, /history\.replaceState\(/);
  assert.match(source, /previewWebInvitation\(/);
  assert.match(source, /activateWebInvitation\(/);
  assert.match(source, /<label for="activation-phone">/);
  assert.match(source, /<label for="activation-name">/);
  assert.match(source, /<label for="activation-password">/);
  assert.match(source, /<label for="activation-password-confirm">/);
  assert.doesNotMatch(source, /localStorage|sessionStorage|console\./);
});

test('activation consumes a replacement fragment in the same tab and removes its listener on unmount', () => {
  const source = viewSource('ActivateView');

  assert.match(source, /window\.addEventListener\(['"]hashchange['"],\s*consumeActivationFromLocation\)/);
  assert.match(source, /window\.removeEventListener\(['"]hashchange['"],\s*consumeActivationFromLocation\)/);
  assert.match(source, /function consumeActivationFromLocation\(\): void/);
  assert.match(source, /preview\.value = null/);
  assert.match(source, /displayName\.value = ''/);
  assert.match(source, /activatedProjectName\.value = ''/);
});

test('project lobby lists cookie-authorized projects and enters one real fixed workspace', () => {
  const source = viewSource('ProjectLobbyView');

  assert.match(source, /listMyCollaborationProjects\(/);
  assert.match(source, /enterCollaborationProject\(/);
  assert.match(source, /saveProjectSession\(window\.sessionStorage, workspace\)/);
  assert.match(source, /normalizeProjectTargetPath\(/);
  assert.match(source, /catch\s*\(error\)[\s\S]*friendlyCollaborationError\(error\)/);
  assert.match(source, /await logoutCollaboration\(\);[\s\S]*router\.replace\(['"]\/login['"]\);\s*\}\s*catch/);
  assert.doesNotMatch(source, /clearCollaborationCsrf|csrfToken|workspaceToken|sessionToken/);
  assert.match(source, /aria-live="polite"/);
  assert.match(source, /暂无可访问项目/);
  assert.doesNotMatch(source, /const\s+projects\s*=\s*\[[^\]]/s);
});

test('an expired lobby session offers same-site login without turning every load error into auth failure', () => {
  const source = viewSource('ProjectLobbyView');

  assert.match(source, /v-else-if="pageState === 'login-required'"/);
  assert.match(source, /name: 'login', query: \{ returnTo: '\/projects' \}/);
  assert.match(source, /if \(requiresCollaborationLogin\(error\)\) \{/);
  assert.match(source, /pageState\.value = 'login-required'/);
  assert.match(source, /clearActiveProjectSession\(window\.sessionStorage\)/);
  assert.match(source, /v-else-if="pageState === 'error'"/);
  assert.doesNotMatch(source, /项目管理平台重新进入|datahub\./);
});

test('lobby invalidates old loads and entries before saving or navigating after a new intent or unmount', () => {
  const source = viewSource('ProjectLobbyView');

  assert.match(source, /onUnmounted\(\(\) => \{ requestVersion \+= 1; createController\.dispose\(\); \}\)/);
  assert.match(source, /const loadedProjects = await listMyCollaborationProjects\(\);\s*if \(version !== requestVersion\) return;\s*projects\.value = loadedProjects/s);
  assert.match(source, /const workspace = await enterCollaborationProject\(projectId\);\s*if \(version !== requestVersion\) return;/s);
  assert.match(source, /await logoutCollaboration\(\);\s*if \(version !== requestVersion\) return;\s*clearActiveProjectSession/s);
  assert.match(source, /if \(enteringProjectId\.value !== null \|\| loggingOut\.value\) return;/);
  assert.match(source, /if \(version === requestVersion\) enteringProjectId\.value = null;/);
});

test('an employee with no assigned projects is directed to an administrator without a create action', () => {
  const source = viewSource('ProjectLobbyView');

  assert.match(source, /请联系管理员为你分配项目/);
  assert.doesNotMatch(source, /项目负责人为你添加|project\.roleNames|createProject/);
  assert.match(source, /v-if="canCreateWorkspace"/);
});

test('an administrator with no projects can create a temporary workspace only after server capability loads', async () => {
  const harness = createLobbyHarness({ capabilities: { ok: true, value: { identity: 'SUPER_ADMIN', canCreateTemporaryWorkspace: true, modelUploadFormats: ['IFC'] } } });
  assert.notEqual(harness.page.canCreateWorkspace?.value, true);
  await harness.page.loadProjects();
  assert.equal(harness.page.pageState.value, 'ready');
  assert.equal(harness.page.projects.value.length, 0);
  assert.equal(harness.page.canCreateWorkspace?.value, true);
  assert.equal(harness.page.identityLabel?.value, '管理员');
});

test('employees, disabled administrator capability and capability failure never grant a create action', async () => {
  for (const capabilities of [
    { ok: true as const, value: { identity: 'EMPLOYEE', canCreateTemporaryWorkspace: false, modelUploadFormats: [] } },
    { ok: true as const, value: { identity: 'SUPER_ADMIN', canCreateTemporaryWorkspace: false, modelUploadFormats: [] } },
    { ok: true as const, value: { identity: 'UNKNOWN', canCreateTemporaryWorkspace: true, modelUploadFormats: [] } },
    { ok: false as const, error: { code: 'UNAVAILABLE', message: '不可用', recoverable: true } }
  ]) {
    const harness = createLobbyHarness({ capabilities, projects: [{ projectId: 700, projectName: '普通项目', roleNames: ['超级管理员'] }] });
    await harness.page.loadProjects();
    assert.equal(harness.page.pageState.value, 'ready');
    assert.equal(harness.page.canCreateWorkspace?.value, false);
    assert.equal(harness.page.projects.value.length, 1);
    if (capabilities.ok && capabilities.value.identity === 'SUPER_ADMIN') assert.equal(harness.page.identityLabel?.value, '管理员');
  }
});

test('lobby capabilities retries once on recoverable failure and exposes a clear warning if still unavailable', async () => {
  let calls = 0;
  const recoverable = createLobbyHarness({
    capabilities: { ok: false, error: { code: 'UNAVAILABLE', message: '暂不可用', recoverable: true } }
  });
  recoverable.api.capabilities = async () => {
    calls += 1;
    if (calls === 1) return { ok: false, error: { code: 'UNAVAILABLE', message: '暂不可用', recoverable: true } };
    return { ok: true, value: { identity: 'SUPER_ADMIN', canCreateTemporaryWorkspace: true, modelUploadFormats: ['IFC'] } };
  };
  await recoverable.page.loadProjects();
  assert.equal(calls, 2);
  assert.equal(recoverable.page.pageState.value, 'ready');
  assert.equal(recoverable.page.canCreateWorkspace?.value, true);
  assert.equal(recoverable.page.capabilityWarning?.value, '');

  const failed = createLobbyHarness({
    capabilities: { ok: false, error: { code: 'UNAVAILABLE', message: '暂不可用', recoverable: true } }
  });
  await failed.page.loadProjects();
  assert.equal(failed.page.pageState.value, 'ready');
  assert.equal(failed.page.canCreateWorkspace?.value, false);
  assert.match(failed.page.capabilityWarning?.value ?? '', /暂时无法确认/);
});

test('lobby creation stays busy through fresh entry before saving public context and navigating', async () => {
  const harness = createLobbyHarness({ capabilities: { ok: true, value: { identity: 'SUPER_ADMIN', canCreateTemporaryWorkspace: true, modelUploadFormats: ['IFC'] } } });
  const created: { name: string; idempotencyKey: string }[] = [];
  harness.api.create = async (input) => {
    created.push(input);
    return { ok: true, value: { workspace: { projectId: 700, projectType: 'TEMPORARY', name: input.name, readiness: 'READY' }, reused: false } };
  };
  await harness.page.loadProjects();
  assert.equal(typeof harness.page.openTemporaryCreation, 'function');
  harness.page.openTemporaryCreation!();
  const request = harness.page.submitTemporaryWorkspace!('临时演示');
  assert.equal(harness.page.createState?.busy, true);
  await request;
  assert.equal(created.length, 1);
  assert.match(created[0]!.idempotencyKey, /^[A-Za-z0-9._:-]{8,128}$/);
  assert.equal(harness.page.createState?.busy, false);
  assert.equal(harness.saved.length, 1);
  assert.deepEqual(harness.navigated, ['/p/700/files']);
});

test('lobby exposes the guarded inline create form and an explicit already-created entry recovery', () => {
  const source = viewSource('ProjectLobbyView');
  assert.match(source, /<button[\s\S]*?v-if="canCreateWorkspace"[\s\S]*?@click="openTemporaryCreation"[\s\S]*?>添加临时项目<\/button>/);
  assert.match(source, /<TemporaryWorkspaceCreateForm[\s\S]*?:busy="creationBusy"[\s\S]*?:error-message="createError"[\s\S]*?@submit="submitTemporaryWorkspace"[\s\S]*?@cancel="closeTemporaryCreation"/);
  assert.match(source, /项目已创建，但进入失败/);
  assert.match(source, /@click="submitTemporaryWorkspace\(creationName\)"/);
  assert.match(source, /@click="refreshAfterCreation"/);
  assert.match(source, /project\.projectType === 'TEMPORARY'/);
  assert.doesNotMatch(source, /project\.roleNames|startsWith\(['"]TMP/);
});

test('creation blocks refresh, logout and competing project entry for the whole request', async () => {
  const capability = { ok: true as const, value: { identity: 'SUPER_ADMIN', canCreateTemporaryWorkspace: true, modelUploadFormats: ['IFC'] } };
  const harness = createLobbyHarness({ capabilities: capability });
  let capabilityCalls = 0;
  let logouts = 0;
  let entries = 0;
  harness.api.capabilities = async () => { capabilityCalls++; return capability; };
  harness.context.logoutCollaboration = async () => { logouts++; };
  harness.context.enterCollaborationProject = async (projectId) => { entries++; return { projectId, projectName: '项目', roleCode: 'DELIVERY_MEMBER', roleName: '管理员', targetPath: `/p/${projectId}/files`, expiresAt: '2099-11-05T10:00:00Z' }; };
  let resolve!: (result: TemporaryWorkspaceResult<TemporaryWorkspaceCreateResult>) => void;
  const pending = new Promise<TemporaryWorkspaceResult<TemporaryWorkspaceCreateResult>>((done) => { resolve = done; });
  harness.api.create = () => pending;
  await harness.page.loadProjects();
  harness.page.openTemporaryCreation!();
  const creating = harness.page.submitTemporaryWorkspace!('临时演示');
  await harness.page.loadProjects();
  await harness.page.logout();
  await harness.page.enterProject(700);
  assert.equal(capabilityCalls, 1);
  assert.equal(logouts, 0);
  assert.equal(entries, 0);
  assert.deepEqual(harness.navigated, []);
  resolve({ ok: false, error: { code: 'UNAVAILABLE', message: '重试', recoverable: true } });
  await creating;
});

test('unmounting during creation prevents a late result from entering or saving a project', async () => {
  const harness = createLobbyHarness({ capabilities: { ok: true, value: { identity: 'SUPER_ADMIN', canCreateTemporaryWorkspace: true, modelUploadFormats: ['IFC'] } } });
  let resolve!: (result: TemporaryWorkspaceResult<TemporaryWorkspaceCreateResult>) => void;
  const pending = new Promise<TemporaryWorkspaceResult<TemporaryWorkspaceCreateResult>>((done) => { resolve = done; });
  let entries = 0;
  harness.api.create = () => pending;
  harness.context.enterCollaborationProject = async (projectId) => { entries++; return { projectId, projectName: '项目', roleCode: 'DELIVERY_MEMBER', roleName: '管理员', targetPath: `/p/${projectId}/files`, expiresAt: '2099-11-05T10:00:00Z' }; };
  await harness.page.loadProjects();
  harness.page.openTemporaryCreation!();
  const creating = harness.page.submitTemporaryWorkspace!('临时演示');
  harness.unmounted.forEach((callback) => callback());
  resolve({ ok: true, value: { workspace: { projectId: 700, projectType: 'TEMPORARY', name: '临时演示', readiness: 'READY' }, reused: false } });
  await creating;
  assert.equal(entries, 0);
  assert.deepEqual(harness.saved, []);
  assert.deepEqual(harness.navigated, []);
});

test('temporary member management is server-gated, uses the exact project type and stays exclusive with creation', async () => {
  const temporary = { projectId: 700, projectName: '临时空间', roleNames: [], projectType: 'TEMPORARY' };
  const ordinary = { projectId: 701, projectName: 'TMP-只是名称', roleNames: [], projectType: 'PROJECT' };
  const harness = createLobbyHarness({ capabilities: { ok: true, value: { identity: 'SUPER_ADMIN', canCreateTemporaryWorkspace: true, modelUploadFormats: [] } }, projects: [temporary, ordinary] });
  const currentMembersTarget = () => harness.page.membersTarget?.value;
  await harness.page.loadProjects();
  assert.equal(typeof harness.page.openMembers, 'function');
  harness.page.openMembers!(ordinary);
  assert.equal(currentMembersTarget(), null);
  harness.page.openMembers!(temporary);
  assert.equal(currentMembersTarget()?.projectId, 700);
  harness.page.openTemporaryCreation!();
  assert.equal(harness.page.createState?.isOpen, true);
  assert.equal(currentMembersTarget(), null);
  harness.page.openMembers!(temporary);
  assert.equal(harness.page.createState?.isOpen, false);
  assert.equal(currentMembersTarget()?.projectId, 700);
});

test('an expired entry session still tells the user the temporary project was already created', async () => {
  const harness = createLobbyHarness({ capabilities: { ok: true, value: { identity: 'SUPER_ADMIN', canCreateTemporaryWorkspace: true, modelUploadFormats: [] } } });
  const expired = new Error('expired');
  harness.context.requiresCollaborationLogin = (error) => error === expired;
  harness.context.enterCollaborationProject = async () => { throw expired; };
  harness.api.create = async (input) => ({ ok: true, value: { workspace: { projectId: 700, projectType: 'TEMPORARY', name: input.name, readiness: 'READY' }, reused: false } });
  await harness.page.loadProjects();
  harness.page.openTemporaryCreation!();
  await harness.page.submitTemporaryWorkspace!('临时演示');
  assert.equal(harness.page.pageState.value, 'login-required');
  assert.match(harness.page.errorMessage.value, /项目已创建，但进入失败/);
  assert.deepEqual(harness.saved, []);
});

test('closing member management restores the connected trigger and ignores an obsolete focus return', async () => {
  const first = { projectId: 700, projectName: '临时空间一', roleNames: [], projectType: 'TEMPORARY' };
  const second = { projectId: 701, projectName: '临时空间二', roleNames: [], projectType: 'TEMPORARY' };
  const harness = createLobbyHarness({ capabilities: { ok: true, value: { identity: 'SUPER_ADMIN', canCreateTemporaryWorkspace: true, modelUploadFormats: [] } }, projects: [first, second] });
  await harness.page.loadProjects();
  let focusCount = 0;
  const trigger = { isConnected: true, focus() { focusCount++; } };
  harness.page.openMembers!(first, { currentTarget: trigger });
  await harness.page.closeMembers!();
  assert.equal(focusCount, 1);
  harness.page.openMembers!(first, { currentTarget: trigger });
  const closing = harness.page.closeMembers!();
  harness.page.openMembers!(second);
  await closing;
  assert.equal(focusCount, 1);
  assert.equal(harness.page.membersTarget?.value?.projectId, 701);
});

test('member panel wiring is keyed by project and connected to its accessible trigger', () => {
  const source = viewSource('ProjectLobbyView');
  assert.ok(/<TemporaryWorkspaceMembersPanel[\s\S]*?:key="membersTarget\.projectId"[\s\S]*?:project-id="membersTarget\.projectId"[\s\S]*?:workspace-name="membersTarget\.name"[\s\S]*?:can-manage="canCreateWorkspace"[\s\S]*?@auth-required="handleMembersAuthRequired"[\s\S]*?@close="closeMembers"/.test(source), 'consume the fixed panel props/events and remount for another project');
  assert.ok(/<TemporaryWorkspaceMembersPanel[\s\S]*?id="temporary-workspace-members-panel"/.test(source), 'panel must expose the controlled element id');
  assert.ok(/aria-controls="temporary-workspace-members-panel"/.test(source), 'member trigger must name its controlled panel');
});

test('overview restores real server context through the shared cookie workspace composable', () => {
  const source = viewSource('ProjectOverviewView');

  assert.match(source, /<WorkspaceShell/);
  assert.match(source, /useProjectWorkspace\(\)/);
  assert.doesNotMatch(source, /readProjectSession|fetchCollaborationProjectContext|workspace\.token/);
  assert.match(source, /VITE_ENABLE_BIM_LW_V2_VIEWER/);
  assert.doesNotMatch(source, /今日待办|47\.2%|任务完成率/);
});

test('overview hides the team entry unless the context grants project-wide team directory access', () => {
  const source = viewSource('ProjectOverviewView');

  assert.match(source, /const canViewTeam = computed\(\(\) => hasProjectPermission\(context\.value\?\.permissions,\s*['"]TEAM['"],\s*['"]VIEW['"]\)\)/);
  assert.match(source, /<RouterLink\s+v-if="canViewTeam"\s+:to="\{ name: 'project-team'/);
});

test('overview exposes V2 model navigation only behind the build flag and BIM permission', () => {
  const overview = viewSource('ProjectOverviewView');
  const bim = viewSource('ProjectBimView');

  assert.match(overview, /bimLwV2ViewerEnabled && canViewBim/);
  assert.match(overview, /name: ['"]project-models['"]/);
  assert.doesNotMatch(overview, /name: ['"]project-bim['"]/);
  assert.match(bim, /useProjectWorkspace\(\)/);
  assert.match(bim, /模型预览尚未开放/);
  assert.doesNotMatch(bim, /createViewerSession|GlandarCollaborationViewer|viewerTicket|workspace\.token/);
});

test('team composes the authoritative project contacts directory and direct handoff', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(source, /<TeamTabs/);
  assert.match(source, /<TeamMembersPanel/);
  assert.match(source, /<TeamUnitsPanel/);
  assert.match(source, /<TeamRolesPanel/);
  assert.match(source, /useProjectWorkspace\(\)/);
  assert.match(source, /:show-invitations="false"/);
  assert.match(source, /:can-manage="false"/);
  assert.match(source, /<h1>项目通讯录<\/h1>/);
  assert.match(source, /当前项目内的员工/);
  assert.match(source, /@start-direct="handleStartDirectConversation"/);
  assert.match(source, /createMemberDirectConversationController/);
  assert.match(source, /startDirectConversation\([\s\S]*\{\s*signal\s*\}/s);
  assert.match(source, /directConversationHandoffStore\.write\(/);
  assert.match(source, /name:\s*'project-messages'[\s\S]*query:\s*\{\s*directTarget\s*\}/s);
  assert.match(source, /clearActiveProjectSession\(window\.sessionStorage\)/);
  assert.match(source, /router\.replace\('\/projects'\)/);
  assert.doesNotMatch(source, /readProjectSession|fetchCollaborationProjectContext|workspace\.token/);
  assert.doesNotMatch(source, /TeamInvitationsPanel|TEAM['"],\s*['"]MANAGE|roleCode\s*===\s*['"]PROJECT_(?:OWNER|ADMIN)['"]|createWebInvitation|localStorage|console\./);
});

test('team clears only its matching handoff version when message navigation fails', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(
    source,
    /const handoffVersion = directConversationHandoffStore\.write\([\s\S]*const navigationFailure = await router\.push\(/s
  );
  assert.match(
    source,
    /if \(navigationFailure\) \{\s*clearPreparedHandoff\(handoffVersion\);\s*\}/s
  );
  assert.match(
    source,
    /catch \(error\) \{\s*clearPreparedHandoff\(handoffVersion\);\s*throw error/s
  );
  assert.match(
    source,
    /function clearPreparedHandoff\(\s*version: DirectConversationHandoffVersion\s*\): void \{\s*directConversationHandoffStore\.clear\(version\);\s*if \(pendingHandoffVersion === version\) \{\s*pendingHandoffVersion = null;\s*\}\s*\}/s
  );
});

test('team preserves a prepared target handoff on navigation unmount and clears an ordinary unmount', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(
    source,
    /const handoffVersion = directConversationHandoffStore\.write\([\s\S]*pendingHandoffVersion = handoffVersion;\s*try \{/s
  );
  assert.match(
    source,
    /onUnmounted\(\(\) => \{\s*directController\.invalidate\(\);\s*if \(pendingHandoffVersion === null\) \{\s*directConversationHandoffStore\.clear\(\);\s*\}\s*\}\)/s
  );
});

test('new intent and workspace changes clear only the currently pending handoff version', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(
    source,
    /function clearPendingHandoff\(\): void \{\s*const version = pendingHandoffVersion;\s*if \(version === null\) \{\s*directConversationHandoffStore\.clear\(\);\s*return;\s*\}\s*clearPreparedHandoff\(version\);\s*\}/s
  );
  assert.match(
    source,
    /function handleStartDirectConversation\([\s\S]*clearPendingHandoff\(\);\s*void directController\.start\(/s
  );
  assert.match(
    source,
    /\(nextSession, previousSession\) => \{[\s\S]*if \(nextSession === previousSession\) return;\s*directController\.invalidate\(\);\s*clearPendingHandoff\(\);/s
  );
  assert.match(
    source,
    /onUnauthorized: async \(\) => \{\s*clearActiveProjectSession\(window\.sessionStorage\);\s*clearPendingHandoff\(\);/s
  );
});

test('a direct-message 403 refreshes context and then forces the member directory to reload', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(
    source,
    /onForbidden: async \(\) => \{\s*await loadTeam\(\);\s*if \(workspacePageState\.value === 'ready'\) \{\s*panelRevision\.value \+= 1;\s*\}\s*\}/s
  );
});

test('direct team access checks project-wide directory permission before mounting any team panel', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(source, /workspacePageState\.value === ['"]ready['"][\s\S]*!hasProjectPermission\(context\.value\?\.permissions,\s*['"]TEAM['"],\s*['"]VIEW['"]\)[\s\S]*\? ['"]forbidden['"]/);
  assert.match(source, /v-else-if="pageState === 'forbidden'"[\s\S]*团队功能未开通[\s\S]*name: 'project-overview'/);
  assert.match(source, /v-else-if="pageState === 'ready' && workspaceSession && context"/);
});

test('team passes one public workspace identity to all read-only panels', () => {
  const source = viewSource('ProjectTeamView');

  assert.match(source, /<TeamMembersPanel[\s\S]*:workspace="workspaceSession"[\s\S]*:can-manage="false"/s);
  assert.match(source, /<TeamUnitsPanel[\s\S]*:workspace="workspaceSession"[\s\S]*:can-manage="false"/s);
  assert.match(source, /<TeamRolesPanel[\s\S]*:workspace="workspaceSession"[\s\S]*:can-manage="false"/s);
});

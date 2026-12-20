<template>
  <div ref="lobbyRootRef" class="lobby-page">
    <header class="lobby-header">
      <div class="lobby-brand">
        <ZhuoyuBrandMark class="brand-mark--small" />
        <span><small>卓羽智能</small><strong>项目协同</strong></span>
      </div>
      <div class="lobby-header__actions">
        <span v-if="pageState === 'ready' && identityLabel" class="role-badge">当前身份：{{ identityLabel }}</span>
        <button v-if="pageState === 'ready'" class="text-button" type="button" :disabled="lobbyBusy" @click="logout">
          {{ loggingOut ? '正在退出…' : '退出登录' }}
        </button>
      </div>
    </header>

    <main class="lobby-main">
      <header class="page-heading page-heading--lobby">
        <div>
          <p class="eyebrow">项目大厅</p>
          <h1>选择要进入的项目</h1>
          <p>只展示当前账号已获授权的项目。进入后，该标签页将锁定到所选项目。</p>
        </div>
        <div class="page-heading__actions">
          <button
            v-if="canCreateWorkspace"
            ref="createTrigger"
            class="primary-button"
            type="button"
            :disabled="lobbyBusy || createState.isOpen"
            :aria-expanded="createState.isOpen"
            aria-controls="temporary-workspace-create-panel"
            @click="openTemporaryCreation"
          >添加临时项目</button>
          <button v-if="pageState !== 'login-required'" class="secondary-button" type="button" :disabled="pageState === 'loading' || lobbyBusy || createState.isOpen" @click="loadProjects">刷新项目</button>
        </div>
      </header>

      <div v-if="canCreateWorkspace && createState.isOpen" id="temporary-workspace-create-panel">
        <TemporaryWorkspaceCreateForm
          v-if="!createState.createdWorkspace"
          :busy="creationBusy"
          :error-message="createError"
          @submit="submitTemporaryWorkspace"
          @cancel="closeTemporaryCreation"
        />
        <section v-else class="inline-state inline-state--bordered creation-recovery" :aria-busy="creationBusy" role="status">
          <h2>{{ creationBusy ? '正在进入新项目' : '项目已创建，但进入失败' }}</h2>
          <p>“{{ createState.createdWorkspace.name }}”已保留，不需要重复创建。</p>
          <p v-if="createError" class="form-message form-message--error" role="alert">{{ createError }}</p>
          <div class="page-heading__actions">
            <button class="primary-button" type="button" :disabled="creationBusy" @click="submitTemporaryWorkspace(creationName)">重新进入项目</button>
            <button class="secondary-button" type="button" :disabled="creationBusy" @click="refreshAfterCreation">刷新项目列表</button>
          </div>
        </section>
      </div>

      <TemporaryWorkspaceMembersPanel
        v-if="canCreateWorkspace && membersTarget"
        id="temporary-workspace-members-panel"
        :key="membersTarget.projectId"
        :project-id="membersTarget.projectId"
        :workspace-name="membersTarget.name"
        :can-manage="canCreateWorkspace"
        @auth-required="handleMembersAuthRequired"
        @close="closeMembers"
      />

      <section class="lobby-content" aria-live="polite" :aria-busy="pageState === 'loading'">
        <p v-if="pageState === 'ready' && capabilityWarning" class="inline-state inline-state--bordered lobby-capability-warning" role="status">
          <span>{{ capabilityWarning }}</span>
          <button class="secondary-button" type="button" :disabled="lobbyBusy" @click="loadProjects">重新检查权限</button>
        </p>
        <div v-if="pageState === 'loading'" class="project-list project-list--loading" role="status">
          <article v-for="index in 3" :key="index" class="project-row project-row--skeleton"><span /><span /><span /></article>
          <p class="sr-only">正在读取项目列表…</p>
        </div>

        <div v-else-if="pageState === 'login-required'" class="inline-state inline-state--bordered">
          <h2>请登录项目协同</h2>
          <p>{{ errorMessage }}</p>
          <RouterLink class="primary-button" :to="{ name: 'login', query: { returnTo: '/projects' } }">在协同平台登录</RouterLink>
        </div>

        <div v-else-if="pageState === 'error'" class="inline-state inline-state--bordered">
          <h2>项目列表加载失败</h2>
          <p>{{ errorMessage }}</p>
          <button class="primary-button" type="button" @click="loadProjects">重新加载</button>
        </div>

        <div v-else-if="projects.length === 0" class="inline-state inline-state--bordered">
          <h2>暂无可访问项目</h2>
          <p v-if="canCreateWorkspace">可使用上方“添加临时项目”建立文件工作区。</p>
          <p v-else-if="capabilities?.identity === 'SUPER_ADMIN'">当前暂无项目；临时项目创建功能尚未开放，可稍后刷新。</p>
          <p v-else>请联系管理员为你分配项目；加入后，项目会出现在这里。</p>
          <button class="secondary-button" type="button" :disabled="lobbyBusy || createState.isOpen" @click="loadProjects">重新检查</button>
        </div>

        <template v-else>
          <div class="lobby-filter-bar" role="search" aria-label="筛选项目">
            <label class="lobby-search-field">
              <span class="sr-only">搜索项目</span>
              <input
                v-model="searchQuery"
                type="search"
                autocomplete="off"
                placeholder="搜索项目名称或编码…"
              />
            </label>
            <div class="lobby-type-filters" role="group" aria-label="按项目类型筛选">
              <span ref="typePillRef" class="lobby-type-filters__pill" aria-hidden="true" />
              <button
                v-for="(tab, index) in projectTypeTabs"
                :key="tab.value"
                :ref="(el) => setTypeButtonRef(el, index)"
                type="button"
                class="lobby-type-pill"
                :class="{ 'is-active': projectTypeFilter === tab.value }"
                :aria-pressed="projectTypeFilter === tab.value"
                @click="projectTypeFilter = tab.value"
              >
                {{ tab.label }}
              </button>
            </div>
          </div>

          <div v-if="filteredProjects.length === 0" class="inline-state inline-state--bordered">
            <h2>未找到匹配项目</h2>
            <p>请调整搜索关键词或切换项目类型筛选。</p>
            <button class="secondary-button" type="button" @click="resetLobbyFilters">清除筛选</button>
          </div>

          <ul v-else ref="listRef" class="project-list" aria-label="已授权项目">
            <li v-for="project in filteredProjects" :key="project.projectId">
              <article class="project-row">
                <div class="project-row__identity">
                  <span class="project-monogram" aria-hidden="true">{{ project.projectName.slice(0, 1) }}</span>
                  <div>
                    <p v-if="project.projectCode">{{ project.projectCode }}</p>
                    <div class="project-row__name">
                      <h2>{{ project.projectName }}</h2>
                      <span v-if="project.projectType === 'TEMPORARY'" class="role-badge">临时</span>
                    </div>
                  </div>
                </div>
                <div class="project-row__roles">
                  <span v-if="identityLabel">{{ identityLabel }}</span>
                  <span v-else>已授权项目</span>
                </div>
                <div class="project-row__actions">
                  <button
                    v-if="canCreateWorkspace && project.projectType === 'TEMPORARY'"
                    class="secondary-button"
                    type="button"
                    :disabled="lobbyBusy"
                    :aria-label="`管理成员：${project.projectName}`"
                    :aria-expanded="membersTarget?.projectId === project.projectId"
                    aria-controls="temporary-workspace-members-panel"
                    @click="openMembers(project, $event)"
                  >成员</button>
                  <button
                    class="primary-button"
                    type="button"
                    :disabled="lobbyBusy"
                    :aria-label="`进入项目：${project.projectName}`"
                    @click="enterProject(project.projectId)"
                  >
                    {{ enteringProjectId === project.projectId ? '正在进入…' : '进入项目' }}
                  </button>
                </div>
              </article>
            </li>
          </ul>
        </template>

        <p v-if="enterError" class="form-message form-message--error lobby-enter-error" role="alert">{{ enterError }}</p>
      </section>
    </main>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch, type ComponentPublicInstance } from 'vue';
import { RouterLink, useRouter } from 'vue-router';

import { friendlyCollaborationError } from '@/api/collaboration';
import { logoutCollaboration } from '@/api/auth';
import { enterCollaborationProject, listMyCollaborationProjects } from '@/api/projects';
import { createTemporaryWorkspaceApi } from '@/api/temporary-workspaces';
import ZhuoyuBrandMark from '@/components/ZhuoyuBrandMark.vue';
import TemporaryWorkspaceCreateForm from '@/components/workspaces/TemporaryWorkspaceCreateForm.vue';
import TemporaryWorkspaceMembersPanel from '@/components/workspaces/TemporaryWorkspaceMembersPanel.vue';
import {
  animateSegmentedPill,
  animateStaggerReveal,
  bindTactilePress
} from '@/lib/apple-motion';
import { requiresCollaborationLogin } from '@/lib/collaboration-login-recovery';
import { canCreateTemporaryWorkspace, createTemporaryWorkspaceCreateController } from '@/lib/temporary-workspace-create-controller';
import { normalizeProjectTargetPath } from '@/lib/launch';
import { clearActiveProjectSession, saveProjectSession } from '@/lib/session';
import type { CollaborationProjectSummary } from '@/types/collaboration';
import type { TemporaryWorkspaceCapabilities } from '@zhuoyu/platform-contracts';

const router = useRouter();
const lobbyRootRef = ref<HTMLElement | null>(null);
const listRef = ref<HTMLElement | null>(null);
const typePillRef = ref<HTMLElement | null>(null);
const typeButtonRefs = ref<(HTMLButtonElement | null)[]>([]);
let stopPill: (() => void) | null = null;
let stopListReveal: (() => void) | null = null;
let stopTactilePress: (() => void) | null = null;
const pageState = ref<'loading' | 'ready' | 'error' | 'login-required'>('loading');
const projects = ref<CollaborationProjectSummary[]>([]);
const searchQuery = ref('');
const projectTypeFilter = ref<'ALL' | 'STANDARD' | 'TEMPORARY'>('ALL');
const projectTypeTabs: ReadonlyArray<{ value: 'ALL' | 'STANDARD' | 'TEMPORARY'; label: string }> = [
  { value: 'ALL', label: '全部' },
  { value: 'STANDARD', label: '正式项目' },
  { value: 'TEMPORARY', label: '临时项目' }
];

function setTypeButtonRef(el: Element | ComponentPublicInstance | null, index: number): void {
  typeButtonRefs.value[index] = el instanceof HTMLButtonElement ? el : null;
}

function updateTypePill(immediate = false): void {
  const index = projectTypeTabs.findIndex((tab) => tab.value === projectTypeFilter.value);
  const activeButton = index >= 0 ? typeButtonRefs.value[index] ?? null : null;
  stopPill?.();
  stopPill = animateSegmentedPill(typePillRef.value, activeButton, immediate);
}

function revealProjectRows(): void {
  stopListReveal?.();
  stopListReveal = animateStaggerReveal(listRef.value, ':scope > li', {
    y: 12,
    scale: 0.992,
    duration: 0.42,
    stagger: 0.04,
    maxItems: 12
  });
}

function handleLobbyResize(): void {
  updateTypePill(true);
}
const filteredProjects = computed(() => {
  const keyword = searchQuery.value.trim().toLocaleLowerCase();
  return projects.value.filter((project) => {
    const isTemporary = project.projectType === 'TEMPORARY';
    if (projectTypeFilter.value === 'TEMPORARY' && !isTemporary) return false;
    if (projectTypeFilter.value === 'STANDARD' && isTemporary) return false;
    if (!keyword) return true;
    return [project.projectName, project.projectCode ?? '']
      .join(' ')
      .toLocaleLowerCase()
      .includes(keyword);
  });
});

function resetLobbyFilters(): void {
  searchQuery.value = '';
  projectTypeFilter.value = 'ALL';
}
const errorMessage = ref('');
const enterError = ref('');
const enteringProjectId = ref<number | null>(null);
const loggingOut = ref(false);
const workspaceApi = createTemporaryWorkspaceApi();
const capabilities = ref<TemporaryWorkspaceCapabilities | null>(null);
const capabilityWarning = ref('');
const canCreateWorkspace = computed(() => pageState.value === 'ready' && canCreateTemporaryWorkspace(capabilities.value));
const identityLabel = computed(() => capabilities.value?.identity === 'SUPER_ADMIN' ? '管理员'
  : capabilities.value?.identity === 'EMPLOYEE' ? '员工' : '');
const createController = createTemporaryWorkspaceCreateController({
  create: (input) => workspaceApi.create(input),
  enter: (projectId) => enterCollaborationProject(projectId),
  createIdempotencyKey: () => `temporary-workspace:${window.crypto.randomUUID()}`
});
const createState = reactive({ ...createController.state });
const creating = ref(false);
const creationName = ref('');
const creationNavigationError = ref('');
const createTrigger = ref<HTMLButtonElement | null>(null);
const creationBusy = computed(() => creating.value || createState.busy);
const lobbyBusy = computed(() => loggingOut.value || enteringProjectId.value !== null || creationBusy.value);
const createError = computed(() => creationNavigationError.value || createState.errorMessage);
const membersTarget = ref<{ projectId: number; name: string } | null>(null);
const membersTrigger = ref<HTMLButtonElement | null>(null);
let requestVersion = 0;

onMounted(() => {
  void loadProjects();
  stopTactilePress = bindTactilePress(lobbyRootRef.value);
  window.addEventListener('resize', handleLobbyResize);
});

watch(projectTypeFilter, async () => {
  await nextTick();
  updateTypePill(false);
  revealProjectRows();
});

watch(pageState, async (state) => {
  if (state !== 'ready') return;
  await nextTick();
  updateTypePill(true);
  revealProjectRows();
});

onUnmounted(() => {
  requestVersion += 1;
  createController.dispose();
  window.removeEventListener('resize', handleLobbyResize);
  stopPill?.();
  stopListReveal?.();
  stopTactilePress?.();
  stopPill = null;
  stopListReveal = null;
  stopTactilePress = null;
});

function syncCreationState(): void {
  Object.assign(createState, createController.state);
}

function openTemporaryCreation(): void {
  if (!canCreateWorkspace.value || lobbyBusy.value) return;
  requestVersion++;
  membersTarget.value = null;
  membersTrigger.value = null;
  createController.begin();
  syncCreationState();
  creationName.value = '';
  creationNavigationError.value = '';
  enterError.value = '';
}

async function closeTemporaryCreation(): Promise<void> {
  if (creationBusy.value) return;
  const version = requestVersion;
  createController.dispose();
  syncCreationState();
  creationName.value = '';
  creationNavigationError.value = '';
  await nextTick();
  if (version === requestVersion && !membersTarget.value) createTrigger.value?.focus({ preventScroll: true });
}

function openMembers(project: CollaborationProjectSummary, event?: MouseEvent): void {
  if (!canCreateWorkspace.value || lobbyBusy.value) return;
  const current = projects.value.find((candidate) => candidate.projectId === project.projectId);
  if (!current || current.projectType !== 'TEMPORARY') return;
  requestVersion++;
  createController.dispose();
  syncCreationState();
  creationName.value = '';
  creationNavigationError.value = '';
  membersTrigger.value = (event?.currentTarget as HTMLButtonElement | null) ?? null;
  membersTarget.value = { projectId: current.projectId, name: current.projectName };
}

async function closeMembers(): Promise<void> {
  const trigger = membersTrigger.value;
  const version = requestVersion;
  membersTarget.value = null;
  membersTrigger.value = null;
  await nextTick();
  if (version === requestVersion && !membersTarget.value && trigger?.isConnected) trigger.focus({ preventScroll: true });
}

function handleMembersAuthRequired(): void {
  if (!membersTarget.value) return;
  requestVersion++;
  membersTarget.value = null;
  membersTrigger.value = null;
  createController.dispose();
  syncCreationState();
  capabilities.value = null;
  projects.value = [];
  clearActiveProjectSession(window.sessionStorage);
  errorMessage.value = '登录状态已失效，请在协同平台重新登录。';
  pageState.value = 'login-required';
}

async function refreshAfterCreation(): Promise<void> {
  if (creationBusy.value) return;
  await closeTemporaryCreation();
  await loadProjects();
}

async function submitTemporaryWorkspace(name: string): Promise<void> {
  if (!canCreateWorkspace.value || !createState.isOpen || lobbyBusy.value) return;
  const version = ++requestVersion;
  creationName.value = name;
  creationNavigationError.value = '';
  creating.value = true;
  try {
    const request = createController.submit(name);
    syncCreationState();
    const result = await request;
    if (version !== requestVersion) return;
    syncCreationState();
    if (result.kind === 'create-failed' && result.error.code === 'AUTH_REQUIRED') {
      clearActiveProjectSession(window.sessionStorage);
      capabilities.value = null;
      projects.value = [];
      pageState.value = 'login-required';
      errorMessage.value = result.error.message;
      createController.dispose();
      syncCreationState();
      return;
    }
    if (result.kind === 'enter-failed' && requiresCollaborationLogin(result.cause)) {
      clearActiveProjectSession(window.sessionStorage);
      capabilities.value = null;
      projects.value = [];
      pageState.value = 'login-required';
      errorMessage.value = `项目已创建，但进入失败。${friendlyCollaborationError(result.cause)}`;
      return;
    }
    if (result.kind !== 'entered') return;
    const workspace = result.workspace;
    saveProjectSession(window.sessionStorage, workspace);
    const failure = await router.push(normalizeProjectTargetPath(workspace.targetPath, workspace.projectId));
    if (failure && version === requestVersion) {
      creationNavigationError.value = '项目已创建，但进入页面失败。请从项目列表重新进入。';
    }
  } catch (error) {
    if (version !== requestVersion) return;
    creationNavigationError.value = createState.createdWorkspace
      ? '项目已创建，但进入页面失败。请从项目列表重新进入。'
      : friendlyCollaborationError(error);
  } finally {
    if (version === requestVersion) creating.value = false;
  }
}

async function loadProjects() {
  if (enteringProjectId.value !== null || loggingOut.value) return;
  if (creationBusy.value) return;
  const version = ++requestVersion;
  membersTarget.value = null;
  membersTrigger.value = null;
  pageState.value = 'loading';
  capabilities.value = null;
  capabilityWarning.value = '';
  errorMessage.value = '';
  enterError.value = '';
  try {
    const loadedProjects = await listMyCollaborationProjects();
    if (version !== requestVersion) return;
    projects.value = loadedProjects;
    let capabilityResult = await workspaceApi.capabilities();
    if (version !== requestVersion) return;
    if (!capabilityResult.ok && capabilityResult.error.recoverable) {
      capabilityResult = await workspaceApi.capabilities();
      if (version !== requestVersion) return;
    }
    if (capabilityResult.ok) {
      capabilities.value = capabilityResult.value;
    } else if (capabilityResult.error.code === 'AUTH_REQUIRED') {
      clearActiveProjectSession(window.sessionStorage);
      pageState.value = 'login-required';
      errorMessage.value = capabilityResult.error.message;
      return;
    } else {
      capabilityWarning.value = '暂时无法确认临时项目创建权限，请点击重新检查。';
    }
    pageState.value = 'ready';
  } catch (error) {
    if (version !== requestVersion) return;
    projects.value = [];
    if (requiresCollaborationLogin(error)) {
      clearActiveProjectSession(window.sessionStorage);
      pageState.value = 'login-required';
    } else {
      pageState.value = 'error';
    }
    errorMessage.value = friendlyCollaborationError(error);
  }
}

async function enterProject(projectId: number) {
  if (pageState.value !== 'ready' || enteringProjectId.value !== null || loggingOut.value) return;
  if (creationBusy.value) return;
  createController.dispose();
  syncCreationState();
  creationName.value = '';
  creationNavigationError.value = '';
  membersTarget.value = null;
  membersTrigger.value = null;
  const version = ++requestVersion;
  enteringProjectId.value = projectId;
  enterError.value = '';
  try {
    const workspace = await enterCollaborationProject(projectId);
    if (version !== requestVersion) return;
    if (workspace.projectId !== projectId) {
      throw new Error('服务返回的项目与当前选择不一致。');
    }
    saveProjectSession(window.sessionStorage, workspace);
    await router.push(normalizeProjectTargetPath(workspace.targetPath, projectId));
  } catch (error) {
    if (version !== requestVersion) return;
    if (requiresCollaborationLogin(error)) {
      projects.value = [];
      clearActiveProjectSession(window.sessionStorage);
      pageState.value = 'login-required';
      errorMessage.value = friendlyCollaborationError(error);
      return;
    }
    enterError.value = friendlyCollaborationError(error);
  } finally {
    if (version === requestVersion) enteringProjectId.value = null;
  }
}

async function logout() {
  if (loggingOut.value || enteringProjectId.value !== null) return;
  if (creationBusy.value) return;
  createController.dispose();
  syncCreationState();
  membersTarget.value = null;
  membersTrigger.value = null;
  const version = ++requestVersion;
  loggingOut.value = true;
  enterError.value = '';
  try {
    await logoutCollaboration();
    if (version !== requestVersion) return;
    clearActiveProjectSession(window.sessionStorage);
    await router.replace('/login');
  } catch (error) {
    if (version !== requestVersion) return;
    enterError.value = `退出失败：${friendlyCollaborationError(error)}`;
  } finally {
    if (version === requestVersion) loggingOut.value = false;
  }
}
</script>

<style scoped>
.lobby-header__actions {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.lobby-capability-warning {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  justify-content: space-between;
  margin-bottom: 16px;
}

.creation-recovery {
  margin-bottom: 24px;
}

.project-row__name {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.project-row__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  justify-content: flex-end;
}

.lobby-filter-bar {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 10px 14px;
  justify-content: space-between;
  margin-bottom: 16px;
}

.lobby-search-field {
  flex: 1 1 240px;
  max-width: 380px;
}

.lobby-search-field input {
  backdrop-filter: saturate(180%) blur(12px);
  -webkit-backdrop-filter: saturate(180%) blur(12px);
  background: rgba(255, 255, 255, 0.88);
  border: 1px solid var(--zy-line-strong);
  border-radius: 11px;
  box-shadow: var(--zy-shadow-xs);
  color: var(--zy-ink);
  font: inherit;
  min-height: 40px;
  padding: 6px 14px;
  transition: border-color 180ms var(--zy-ease-apple), box-shadow 180ms var(--zy-ease-apple), background 180ms var(--zy-ease-apple);
  width: 100%;
}

.lobby-search-field input:focus {
  background: #ffffff;
  border-color: var(--zy-blue);
  box-shadow: 0 0 0 3.5px rgba(0, 113, 227, 0.16);
  outline: none;
}

.lobby-type-filters {
  background: rgba(15, 23, 42, 0.06);
  border-radius: 11px;
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  position: relative;
}

.lobby-type-filters__pill {
  background: #ffffff;
  border-radius: 8px;
  bottom: 3px;
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.08), 0 1px 2px rgba(15, 23, 42, 0.04);
  left: 0;
  opacity: 0;
  pointer-events: none;
  position: absolute;
  top: 3px;
  z-index: 0;
}

.lobby-type-pill {
  background: transparent;
  border: 0;
  border-radius: 8px;
  color: var(--zy-muted);
  cursor: pointer;
  font: inherit;
  font-size: 13px;
  font-weight: 600;
  min-height: 34px;
  padding: 0 15px;
  position: relative;
  transition: color 180ms var(--zy-ease-apple);
  z-index: 1;
}

.lobby-type-pill:hover {
  color: var(--zy-navy);
}

.lobby-type-pill.is-active {
  color: var(--zy-navy);
}
</style>

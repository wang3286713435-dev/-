<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
  >
    <section class="workspace-view project-models-view" :aria-busy="pageState === 'loading'">
      <header class="page-heading">
        <h1>轻量化模型</h1>
        <button
          v-if="overlayWorkspace && overlayReceiver && !isTemporaryWorkspace"
          class="secondary-button"
          type="button"
          :aria-expanded="overlayOpen"
          @click="overlayOpen = !overlayOpen"
        >{{ overlayOpen ? '收起多模型叠图' : '多模型叠图' }}</button>
      </header>

      <div v-if="pageState === 'loading'" class="inline-state" role="status">正在读取项目模型…</div>
      <div v-else-if="pageState === 'expired'" class="inline-state inline-state--bordered" role="alert">
        <h2>{{ requiresLogin ? '登录状态已失效' : '项目会话已失效' }}</h2>
        <p>{{ errorMessage }}</p>
        <div class="state-actions">
          <RouterLink
            :class="requiresLogin ? 'primary-button' : 'secondary-button'"
            :to="loginLocation"
          >重新登录</RouterLink>
          <RouterLink
            :class="requiresLogin ? 'secondary-button' : 'primary-button'"
            to="/projects"
          >返回项目大厅</RouterLink>
        </div>
      </div>
      <div v-else-if="pageState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目加载失败</h2>
        <p>{{ errorMessage }}</p>
        <button class="primary-button" type="button" @click="loadWorkspace">重新加载</button>
      </div>
      <div v-else-if="!canViewModels" class="inline-state inline-state--bordered" role="status">
        <h2>没有查看该项目模型的权限</h2>
        <RouterLink class="secondary-button" :to="{ name: 'project-files', params: { projectId } }">
          返回项目文件
        </RouterLink>
      </div>
      <template v-else-if="pageState === 'ready'">
        <div role="status">
          <p v-if="modelQueueNotice?.kind === 'status'">{{ modelQueueNotice.message }}</p>
        </div>
        <div role="alert">
          <p v-if="modelQueueNotice?.kind === 'error'">{{ modelQueueNotice.message }}</p>
        </div>
        <TemporaryProjectPublicationsPanel
          v-if="isTemporaryWorkspace"
          :project-id="projectId"
          @session-invalid="expireWorkspace"
        />
        <ProjectModelFilesInventory
          v-else
          :state="inventoryState"
          :error-message="inventoryError"
          :queue-status="modelActivation.rowStatus"
          @search="searchInventory"
          @retry="refreshInventory"
          @load-more="loadMoreInventory"
          @preview="modelActivation.activate"
        />
        <ProjectOverlayWorkspace
          v-if="overlayOpen && overlayWorkspace && overlayReceiver"
          :workspace="overlayWorkspace"
          :attested-receiver="overlayReceiver"
        />
      </template>
    </section>
  </WorkspaceShell>

  <main v-else class="auth-page auth-page--compact">
    <section class="auth-panel inline-state" role="alert">
      <h1>项目地址无效</h1>
      <RouterLink class="primary-button" to="/projects">返回项目大厅</RouterLink>
    </section>
  </main>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { friendlyCollaborationError } from '@/api/collaboration';
import { openFileModelPreview } from '@/api/file-model-preview';
import { readProjectModelFileInventory } from '@/api/project-model-file-inventory';
import { createTemporaryWorkspaceApi } from '@/api/temporary-workspaces';
import ProjectModelFilesInventory from '@/components/models/ProjectModelFilesInventory.vue';
import TemporaryProjectPublicationsPanel from '@/components/models/TemporaryProjectPublicationsPanel.vue';
import { useProjectOverlayReceiver } from '@/components/models/project-overlay-receiver';
import { createProjectModelFileActivation } from '@/components/models/project-model-file-activation';
import { createProjectModelFileInventoryController } from '@/components/models/project-model-file-inventory-controller';
import { useProjectTransfers } from '@/components/files/project-transfer-scope';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { ApiError } from '@/lib/api';
import { readReleasedEmployeeViewer } from '@/lib/employee-viewer-release';
import { hasProjectPermission } from '@/lib/project-roles';
import { clearActiveProjectSession, isWorkspaceSessionInvalid } from '@/lib/session';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const POLL_DELAY_MS = 15_000;
const router = useRouter();
const {
  projectId,
  validProjectId,
  pageState,
  workspaceSession,
  context,
  errorMessage,
  renewalError,
  requiresLogin,
  loginLocation,
  loadWorkspace,
  recoverWorkspaceSession
} = useProjectTransfers()?.authority ?? useProjectWorkspace();
const canViewModels = computed(() => hasProjectPermission(context.value?.permissions, 'BIM', 'VIEW'));
const inventoryController = createProjectModelFileInventoryController({
  read(input) {
    const workspace = workspaceSession.value;
    if (!workspace || workspace.projectId !== input.projectId || projectId.value !== input.projectId) {
      throw new Error('项目会话已失效');
    }
    return readProjectModelFileInventory(workspace, input);
  }
});
const inventoryState = reactive(inventoryController.state);
const inventoryError = computed(() => inventoryState.error ? friendlyCollaborationError(inventoryState.error) : '');
let viewDisposed = false;
let inventoryViewGeneration = 0;
let pollHandle: number | undefined;
let hasLoadedMore = false;

const temporaryWorkspaceApi = createTemporaryWorkspaceApi();
const isTemporaryWorkspace = ref(false);
let temporaryProbeGeneration = 0;

watch(
  [projectId, pageState],
  async ([currentProjectId, state]) => {
    const generation = ++temporaryProbeGeneration;
    if (!currentProjectId || state !== 'ready') {
      isTemporaryWorkspace.value = false;
      return;
    }
    const result = await temporaryWorkspaceApi.read(currentProjectId);
    if (viewDisposed || generation !== temporaryProbeGeneration || projectId.value !== currentProjectId) {
      return;
    }
    isTemporaryWorkspace.value = result.ok && result.value.projectType === 'TEMPORARY';
  },
  { immediate: true }
);

const modelActivation = createProjectModelFileActivation({
  currentScope(action) {
    const workspace = currentInventoryWorkspace(action);
    if (!workspace) return null;
    return { workspace, items: inventoryState.status === 'ready' && inventoryState.projectId === workspace.projectId
      ? inventoryState.items : [] };
  },
  openReady: openReadyInventoryItem,
  submit: (workspace, fileId, revisionId) => openFileModelPreview(workspace, fileId, undefined, { expectedSourceRevisionId: revisionId }),
  refresh(projectId, accepted) {
    if (accepted) window.dispatchEvent(new CustomEvent('collab:ifc-queue-changed', { detail: { projectId } }));
    // Keep pages explicitly loaded by the user. Their acted-on row already shows
    // the fixed-source receipt; a first-page refresh would discard those pages.
    if (!hasLoadedMore || !accepted) void refreshInventory();
  },
  friendlyError: friendlyCollaborationError,
  expireWorkspace(error) {
    if (!isWorkspaceSessionInvalid(error)) return false;
    void recoverWorkspaceSession(error, friendlyCollaborationError(error));
    return true;
  }
});
const modelQueueNotice = modelActivation.notice;

const ProjectOverlayWorkspace = defineAsyncComponent(() => import('@/components/models/ProjectOverlayWorkspace.vue'));
const overlayOpen = ref(false);
const overlayWorkspace = computed(() => {
  const session = workspaceSession.value;
  return canViewModels.value && pageState.value === 'ready'
    && context.value?.projectId === projectId.value && session?.projectId === projectId.value
    && Date.parse(session.expiresAt) > Date.now() ? session : null;
});
const overlayReceiver = useProjectOverlayReceiver(computed(() => overlayWorkspace.value
  ? readReleasedEmployeeViewer(overlayWorkspace.value.projectId, 'overlay') : null));

watch(
  () => [pageState.value, projectId.value, context.value?.projectId, workspaceSession.value, canViewModels.value] as const,
  () => {
    overlayOpen.value = false;
    resetInventory();
    if (pageState.value === 'ready') void openInventory();
  },
  { immediate: true }
);

onMounted(() => document.addEventListener('visibilitychange', handleVisibilityChange));
onBeforeUnmount(() => {
  viewDisposed = true;
  document.removeEventListener('visibilitychange', handleVisibilityChange);
  resetInventory();
});

function canReadInventory(): boolean {
  return currentInventoryWorkspace() !== null;
}

function currentInventoryWorkspace(action?: 'activate'): ActiveCollaborationWorkspace | null {
  const session = workspaceSession.value;
  if (viewDisposed || pageState.value !== 'ready' || !canViewModels.value
    || context.value?.projectId !== projectId.value || session?.projectId !== projectId.value) return null;
  if (Date.parse(session.expiresAt) > Date.now()) return session;
  if (action === 'activate') {
    if (typeof recoverWorkspaceSession === 'function') {
      void recoverWorkspaceSession(
        new ApiError('COLLAB_SESSION_EXPIRED', '项目工作区会话已过期', '', undefined, 401),
        '项目会话已失效，请返回项目大厅重新进入。'
      );
    } else {
      expireWorkspace('项目会话已失效，请返回项目大厅重新进入。');
    }
  }
  return null;
}

async function runInventoryRead(read: () => Promise<boolean>): Promise<void> {
  if (!canReadInventory() || document.visibilityState === 'hidden') return;
  const workspace = workspaceSession.value;
  const requestedProjectId = projectId.value;
  const generation = ++inventoryViewGeneration;
  cancelPoll();
  const request = read();
  syncInventory();
  await request;
  if (!canReadInventory() || generation !== inventoryViewGeneration
    || projectId.value !== requestedProjectId || workspaceSession.value !== workspace) return;
  syncInventory();
  if (isWorkspaceSessionInvalid(inventoryState.error)) {
    const recovered = await recoverWorkspaceSession(inventoryState.error, inventoryError.value);
    if (viewDisposed || generation !== inventoryViewGeneration
      || projectId.value !== requestedProjectId) return;
    if (recovered && canReadInventory()) {
      schedulePoll();
      return;
    }
    if (pageState.value !== 'expired' && pageState.value !== 'ready') return;
    if (pageState.value !== 'expired' && (typeof renewalError === 'undefined' || !renewalError.value)) {
      expireWorkspace(inventoryError.value);
    }
    return;
  }
  schedulePoll();
}

function openInventory(): Promise<void> {
  const requestedProjectId = projectId.value;
  return runInventoryRead(() => inventoryController.openProject(requestedProjectId));
}

function refreshInventory(): Promise<void> {
  if (inventoryState.status === 'loading' || inventoryState.refreshing || inventoryState.loadingMore) return Promise.resolve();
  return inventoryState.projectId === projectId.value
    ? runInventoryRead(() => inventoryController.refresh()) : openInventory();
}

function searchInventory(query: string): Promise<void> {
  if (!canReadInventory() || document.visibilityState === 'hidden') return Promise.resolve();
  hasLoadedMore = false;
  return runInventoryRead(() => inventoryController.setFilters(query, ''));
}

function loadMoreInventory(): Promise<void> {
  if (inventoryState.status !== 'ready' || inventoryState.loadingMore || inventoryState.refreshing
    || !inventoryState.hasMore || !canReadInventory() || document.visibilityState === 'hidden') return Promise.resolve();
  // A background refresh replaces the first page; don't discard pages the user asked to see.
  hasLoadedMore = true;
  return runInventoryRead(() => inventoryController.loadMore());
}

function openReadyInventoryItem(workspace: ActiveCollaborationWorkspace, fileId: string, revisionId: string): void {
  const { href } = router.resolve({
    name: 'project-file-model-preview',
    params: { projectId: workspace.projectId, fileId },
    query: { from: 'models', expectedSourceRevisionId: revisionId, readyOnly: '1' },
  });
  const url = new URL(href, window.location.origin);
  if (url.origin !== window.location.origin || url.username || url.password) return;
  // Stay synchronous with the click and leave the current workspace in place.
  window.open(url.href, '_blank', 'noopener,noreferrer');
}

function handleVisibilityChange(): void {
  cancelPoll();
  if (document.visibilityState !== 'hidden' && canReadInventory()) {
    if (inventoryState.projectId !== projectId.value) void openInventory();
    else schedulePoll();
  }
}

function schedulePoll(): void {
  cancelPoll();
  if (hasLoadedMore || !canReadInventory() || document.visibilityState === 'hidden'
    || inventoryState.status === 'loading' || inventoryState.refreshing || inventoryState.loadingMore) return;
  pollHandle = window.setTimeout(() => {
    pollHandle = undefined;
    if (!hasLoadedMore && document.visibilityState !== 'hidden' && canReadInventory()) void refreshInventory();
  }, POLL_DELAY_MS);
}

function cancelPoll(): void {
  if (pollHandle !== undefined) window.clearTimeout(pollHandle);
  pollHandle = undefined;
}

function syncInventory(): void {
  Object.assign(inventoryState, inventoryController.state);
}

function resetInventory(): void {
  cancelPoll();
  inventoryViewGeneration += 1;
  hasLoadedMore = false;
  modelActivation.reset();
  inventoryController.dispose();
  syncInventory();
}

function expireWorkspace(message: string): void {
  clearActiveProjectSession(window.sessionStorage);
  resetInventory();
  workspaceSession.value = null;
  context.value = null;
  errorMessage.value = message;
  pageState.value = 'expired';
}
</script>

<style scoped>
.project-models-view { min-width: 0; }
.project-models-view .page-heading h1 { margin: 0; }
</style>

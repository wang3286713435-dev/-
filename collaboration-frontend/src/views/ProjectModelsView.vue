<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="(dashboardState.summary?.ready ?? 0) > 0"
  >
    <section
      class="workspace-view project-models-view"
      :aria-busy="pageState === 'loading' || dashboardPageState === 'loading'"
    >
      <header class="page-heading">
        <div>
          <p class="eyebrow">当前项目</p>
          <h1>轻量化模型</h1>
          <p>查看项目 IFC、RVT 的轻量化状态、真实转换进度和可预览模型。</p>
        </div>
        <div v-if="dashboardPageState === 'ready'" class="page-heading__actions">
          <button
            class="secondary-button"
            type="button"
            :disabled="dashboardState.refreshing"
            @click="refreshDashboard(false)"
          >{{ dashboardState.refreshing ? '刷新中…' : '刷新状态' }}</button>
        </div>
      </header>

      <div
        v-if="pageState === 'loading' || dashboardPageState === 'loading'"
        class="models-skeleton"
        role="status"
        aria-live="polite"
      >
        <span aria-hidden="true" />
        <span aria-hidden="true" />
        <p>正在读取项目模型与轻量化队列…</p>
      </div>

      <div v-else-if="pageState === 'expired'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目会话已失效</h2>
        <p>{{ errorMessage }}</p>
        <RouterLink class="primary-button" to="/projects">返回项目大厅</RouterLink>
      </div>

      <div v-else-if="pageState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目加载失败</h2>
        <p>{{ errorMessage }}</p>
        <button class="primary-button" type="button" @click="loadWorkspace">重新加载</button>
      </div>

      <div v-else-if="dashboardPageState === 'forbidden'" class="inline-state inline-state--bordered" role="status">
        <h2>轻量化模型不可访问</h2>
        <p>当前角色没有查看该项目 BIM 模型的权限。</p>
        <RouterLink class="primary-button" :to="{ name: 'project-overview', params: { projectId } }">
          返回项目概览
        </RouterLink>
      </div>

      <div v-else-if="dashboardPageState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>轻量化面板加载失败</h2>
        <p>{{ dashboardError }}</p>
        <button class="primary-button" type="button" @click="loadDashboard">重新加载</button>
      </div>

      <template v-else-if="dashboardPageState === 'ready' && dashboardState.summary">
        <p
          v-if="actionFeedback"
          class="models-feedback"
          :class="{ 'models-feedback--error': actionFeedbackTone === 'error' }"
          :role="actionFeedbackTone === 'error' ? 'alert' : 'status'"
        >{{ actionFeedback }}</p>
        <BimLwProjectDashboard
          :summary="dashboardState.summary"
          :items="dashboardState.items"
          :has-more="dashboardState.hasMore"
          :loading-more="dashboardState.loadingMore"
          @activate="activateItem"
          @open="openItem"
          @submit="submitItem"
          @retry="retryItem"
          @load-more="loadMore"
        />
      </template>
    </section>
  </WorkspaceShell>

  <main v-else class="auth-page auth-page--compact">
    <section class="auth-panel inline-state" role="alert">
      <h1>项目地址无效</h1>
      <p>请返回项目大厅，重新选择一个已授权项目。</p>
      <RouterLink class="primary-button" to="/projects">返回项目大厅</RouterLink>
    </section>
  </main>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { useRouter } from 'vue-router';

import { readProjectBimLwDashboard } from '@/api/bim-lw-dashboard';
import { friendlyCollaborationError } from '@/api/collaboration';
import { retryFileModelPreview } from '@/api/file-model-preview';
import BimLwProjectDashboard from '@/components/models/BimLwProjectDashboard.vue';
import {
  createBimLwProjectDashboardController,
  type BimLwProjectDashboardState,
  type BimLwProjectItemView
} from '@/components/models/bim-lw-project-dashboard-controller';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { hasProjectPermission } from '@/lib/project-roles';
import {
  clearActiveProjectSession,
  isWorkspaceSessionInvalid
} from '@/lib/session';

type DashboardPageState = 'idle' | 'loading' | 'ready' | 'forbidden' | 'error';

const POLL_DELAY_MS = 10_000;
const router = useRouter();
const {
  projectId,
  validProjectId,
  pageState,
  workspaceSession,
  context,
  errorMessage,
  loadWorkspace
} = useProjectWorkspace();
const controller = createBimLwProjectDashboardController({
  async read(input) {
    const workspace = workspaceSession.value;
    if (!workspace || workspace.projectId !== input.projectId) {
      throw new Error('项目会话已失效');
    }
    return readProjectBimLwDashboard(workspace, input);
  }
});
const dashboardState = reactive<BimLwProjectDashboardState>({
  ...controller.state,
  items: []
});
const dashboardPageState = ref<DashboardPageState>('idle');
const dashboardError = ref('');
const actionFeedback = ref('');
const actionFeedbackTone = ref<'success' | 'error'>('success');
const retryingJobs = new Set<string>();
let viewDisposed = false;
let pollHandle: number | null = null;

const canViewModels = computed(() =>
  hasProjectPermission(context.value?.permissions, 'BIM', 'VIEW')
);
const hasActiveWork = computed(() =>
  (dashboardState.summary?.queued ?? 0) > 0
  || (dashboardState.summary?.running ?? 0) > 0
  || dashboardState.items.some((item) =>
      item.state === 'QUEUED' || item.state === 'RUNNING'
    )
);

watch(
  () => [pageState.value, projectId.value, context.value?.projectId] as const,
  () => {
    cancelPoll();
    if (pageState.value === 'ready') {
      void loadDashboard();
      return;
    }
    controller.dispose();
    syncControllerState();
    dashboardPageState.value = 'idle';
  },
  { immediate: true }
);

onMounted(() => {
  document.addEventListener('visibilitychange', handleVisibilityChange);
});

onBeforeUnmount(() => {
  viewDisposed = true;
  document.removeEventListener('visibilitychange', handleVisibilityChange);
  cancelPoll();
  controller.dispose();
});

async function loadDashboard(): Promise<void> {
  const workspace = workspaceSession.value;
  const requestedProjectId = projectId.value;
  dashboardError.value = '';
  actionFeedback.value = '';
  cancelPoll();
  if (!workspace || workspace.projectId !== requestedProjectId || !context.value) return;
  if (!canViewModels.value) {
    controller.dispose();
    syncControllerState();
    dashboardPageState.value = 'forbidden';
    return;
  }
  dashboardPageState.value = 'loading';
  try {
    const request = controller.openProject(requestedProjectId);
    syncControllerState();
    const applied = await request;
    syncControllerState();
    if (!applied || projectId.value !== requestedProjectId) return;
    dashboardPageState.value = 'ready';
    schedulePoll();
  } catch (error) {
    syncControllerState();
    if (handleWorkspaceFailure(error)) return;
    dashboardError.value = friendlyCollaborationError(error);
    dashboardPageState.value = 'error';
  }
}

async function refreshDashboard(background: boolean): Promise<void> {
  if (dashboardPageState.value !== 'ready') return;
  cancelPoll();
  try {
    const request = controller.refresh();
    syncControllerState();
    await request;
    syncControllerState();
    if (!background) actionFeedback.value = '';
  } catch (error) {
    syncControllerState();
    if (handleWorkspaceFailure(error)) return;
    if (!background) {
      actionFeedbackTone.value = 'error';
      actionFeedback.value = friendlyCollaborationError(error);
    }
  } finally {
    schedulePoll();
  }
}

async function loadMore(): Promise<void> {
  try {
    const request = controller.loadMore();
    syncControllerState();
    await request;
    syncControllerState();
  } catch (error) {
    syncControllerState();
    if (handleWorkspaceFailure(error)) return;
    actionFeedbackTone.value = 'error';
    actionFeedback.value = friendlyCollaborationError(error);
  }
}

function activateItem(item: BimLwProjectItemView): void {
  if (
    (item.state === 'READY' && item.allowedActions.includes('VIEW_MODEL'))
    || (item.state === 'NOT_LIGHTWEIGHTED' && item.sourceRevisionId && item.allowedActions.includes('SUBMIT_LIGHTWEIGHT'))
  ) navigateToPreview(item);
}

function openItem(item: BimLwProjectItemView): void {
  if (item.state === 'READY' && item.allowedActions.includes('VIEW_MODEL')) navigateToPreview(item);
}

function submitItem(item: BimLwProjectItemView): void {
  if (item.state === 'NOT_LIGHTWEIGHTED' && item.sourceRevisionId && item.allowedActions.includes('SUBMIT_LIGHTWEIGHT')) navigateToPreview(item);
}

async function retryItem(item: BimLwProjectItemView): Promise<void> {
  const workspace = workspaceSession.value;
  if (!workspace || workspace.projectId !== projectId.value || !canViewModels.value || item.state !== 'FAILED'
    || !item.sourceRevisionId || !item.jobId || !item.allowedActions.includes('RETRY_LIGHTWEIGHT')) return;
  const key = JSON.stringify([workspace.projectId, item.fileId, item.sourceRevisionId, item.jobId]);
  if (retryingJobs.has(key)) return;
  retryingJobs.add(key);
  try {
    await retryFileModelPreview(workspace, item.fileId, undefined, item.sourceRevisionId, item.jobId);
    if (viewDisposed || workspace !== workspaceSession.value) return;
    actionFeedbackTone.value = 'success';
    actionFeedback.value = '已重新提交轻量化任务。';
    await refreshDashboard(true);
  } catch (error) {
    if (viewDisposed || workspace !== workspaceSession.value || handleWorkspaceFailure(error)) return;
    actionFeedbackTone.value = 'error';
    actionFeedback.value = friendlyCollaborationError(error);
  } finally {
    retryingJobs.delete(key);
  }
}

function navigateToPreview(item: BimLwProjectItemView): void {
  void router.push({
    name: 'project-file-model-preview',
    params: { projectId: projectId.value, fileId: item.fileId },
    query: { from: 'models', expectedSourceRevisionId: item.sourceRevisionId ?? undefined }
  });
}

function handleVisibilityChange(): void {
  cancelPoll();
  if (
    document.visibilityState !== 'hidden'
    && hasActiveWork.value
  ) void refreshDashboard(true);
}

function schedulePoll(): void {
  cancelPoll();
  if (
    document.visibilityState === 'hidden'
    || !hasActiveWork.value
    || dashboardPageState.value !== 'ready'
  ) return;
  pollHandle = window.setTimeout(() => {
    pollHandle = null;
    void refreshDashboard(true);
  }, POLL_DELAY_MS);
}

function cancelPoll(): void {
  if (pollHandle === null) return;
  window.clearTimeout(pollHandle);
  pollHandle = null;
}

function syncControllerState(): void {
  Object.assign(dashboardState, controller.state, {
    items: [...controller.state.items]
  });
}

function handleWorkspaceFailure(error: unknown): boolean {
  if (!isWorkspaceSessionInvalid(error)) return false;
  clearActiveProjectSession(window.sessionStorage);
  cancelPoll();
  controller.dispose();
  syncControllerState();
  workspaceSession.value = null;
  context.value = null;
  dashboardPageState.value = 'idle';
  errorMessage.value = friendlyCollaborationError(error);
  pageState.value = 'expired';
  return true;
}
</script>

<style scoped>
.project-models-view {
  min-width: 0;
}

.models-skeleton {
  display: grid;
  gap: 12px;
}

.models-skeleton span {
  background: linear-gradient(90deg, #edf2f8 25%, #f7f9fc 50%, #edf2f8 75%);
  background-size: 220% 100%;
  border: 1px solid var(--zy-line);
  border-radius: 10px;
  height: 82px;
  animation: models-loading 1.2s ease-in-out infinite;
}

.models-skeleton p {
  color: var(--zy-muted);
  font-size: 13px;
  margin: 0;
}

.models-feedback {
  background: #e8f7ef;
  border: 1px solid #b9e2cc;
  border-radius: 8px;
  color: var(--zy-success);
  font-size: 13px;
  line-height: 1.55;
  margin: 0 0 14px;
  padding: 10px 12px;
}

.models-feedback--error {
  background: #fff1f1;
  border-color: #f0c7c7;
  color: var(--zy-danger);
}

@keyframes models-loading {
  from { background-position: 100% 0; }
  to { background-position: -100% 0; }
}

@media (prefers-reduced-motion: reduce) {
  .models-skeleton span { animation: none; }
}

@media (max-width: 640px) {
  .project-models-view .page-heading__actions {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
  }

  .project-models-view .page-heading__actions > button {
    width: 100%;
  }

  .models-skeleton span {
    height: 112px;
  }
}
</style>

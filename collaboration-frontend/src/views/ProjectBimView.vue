<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="Boolean(bootstrap)"
  >
    <section class="workspace-view workspace-view--bim" :aria-busy="pageState === 'loading'">
      <header class="page-heading page-heading--compact">
        <div>
          <p class="eyebrow">BIM 协同</p>
          <h1>项目模型</h1>
          <p>模型会话与当前项目和当前成员授权绑定。</p>
        </div>
        <div class="page-heading__actions">
          <p class="project-lock project-lock--heading"><span aria-hidden="true" />已锁定当前项目</p>
          <button v-if="pageState === 'ready'" type="button" class="secondary-button" @click="loadWorkspace">刷新模型</button>
        </div>
      </header>

      <section v-if="pageState !== 'ready'" class="workspace-state" aria-live="polite">
        <div v-if="pageState === 'loading'" class="spinner spinner--blue" aria-hidden="true" />
        <div v-else class="state-icon" aria-hidden="true">!</div>
        <h2>{{ pageState === 'loading' ? '正在准备项目模型' : errorTitle }}</h2>
        <p>{{ pageState === 'loading' ? '正在验证项目权限并建立安全模型会话。' : errorMessage }}</p>
        <div v-if="pageState === 'error'" class="state-actions">
          <button type="button" class="primary-button" @click="loadWorkspace">重新加载</button>
          <RouterLink class="secondary-button" :to="{ name: 'project-overview', params: { projectId } }">返回项目概览</RouterLink>
        </div>
        <RouterLink v-if="pageState === 'expired'" class="primary-button" to="/projects">返回项目大厅</RouterLink>
      </section>

      <GlandarCollaborationViewer
        v-else-if="bootstrap"
        :key="bootstrap.handle"
        :bootstrap="bootstrap"
        @failed="handleViewerFailure"
      />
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
import { computed, onMounted, ref } from 'vue';
import { useRoute } from 'vue-router';

import {
  createViewerSession,
  friendlyCollaborationError,
  type ViewerSessionBootstrap
} from '@/api/collaboration';
import { fetchCollaborationProjectContext } from '@/api/projects';
import GlandarCollaborationViewer from '@/components/GlandarCollaborationViewer.vue';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { ApiError } from '@/lib/api';
import { isWorkspaceSessionInvalid, projectSessionKey, readProjectSession } from '@/lib/session';
import { parsePositiveJobId, validateViewerBootstrapUrls } from '@/lib/viewer-bootstrap';
import type {
  CollaborationProjectContext,
  CollaborationProjectSession
} from '@/types/collaboration';

const route = useRoute();
const pageState = ref<'loading' | 'ready' | 'error' | 'expired'>('loading');
const errorTitle = ref('无法打开模型');
const errorMessage = ref('');
const workspaceSession = ref<CollaborationProjectSession | null>(null);
const context = ref<CollaborationProjectContext | null>(null);
const bootstrap = ref<ViewerSessionBootstrap | null>(null);
const projectId = computed(() => Number(route.params.projectId));
const validProjectId = computed(() => Number.isSafeInteger(projectId.value) && projectId.value > 0);

onMounted(loadWorkspace);

async function loadWorkspace() {
  if (!validProjectId.value) return;
  pageState.value = 'loading';
  bootstrap.value = null;
  errorMessage.value = '';
  errorTitle.value = '无法打开模型';

  const workspace = readProjectSession(window.sessionStorage, projectId.value);
  if (!workspace) {
    showExpired('项目会话不存在或已过期，请从项目大厅重新进入。');
    return;
  }
  workspaceSession.value = workspace;

  try {
    const nextContext = await fetchCollaborationProjectContext(workspace);
    if (nextContext.projectId !== projectId.value) {
      window.sessionStorage.removeItem(projectSessionKey(projectId.value));
      throw new ApiError('COLLAB_PROJECT_CONTEXT_MISMATCH', '服务返回的项目与当前工作区不一致');
    }
    context.value = nextContext;
    const jobId = resolveJobId(nextContext);
    if (!jobId) {
      errorTitle.value = '暂无可查看的模型';
      throw new Error('当前项目还没有已就绪的 BIM 轻量化模型。');
    }
    const nextBootstrap = await createViewerSession(projectId.value, jobId, workspace.token);
    if (parsePositiveJobId(nextBootstrap.jobId) !== jobId || !nextBootstrap.handle) {
      throw new ApiError('COLLAB_VIEWER_CONTEXT_MISMATCH', '模型会话与当前项目不匹配');
    }
    validateViewerBootstrapUrls(nextBootstrap, window.location.href);
    bootstrap.value = nextBootstrap;
    pageState.value = 'ready';
  } catch (error) {
    if (isWorkspaceSessionInvalid(error)) {
      window.sessionStorage.removeItem(projectSessionKey(projectId.value));
      showExpired(friendlyCollaborationError(error));
      return;
    }
    errorMessage.value = friendlyCollaborationError(error);
    pageState.value = 'error';
  }
}

function resolveJobId(nextContext: CollaborationProjectContext): number | null {
  return parsePositiveJobId(route.query.jobId)
    ?? parsePositiveJobId(nextContext.defaultViewerJobId)
    ?? parsePositiveJobId(nextContext.readyModels?.[0]?.jobId);
}

function showExpired(message: string) {
  errorTitle.value = '项目会话已失效';
  errorMessage.value = message;
  pageState.value = 'expired';
}

function handleViewerFailure(message: string) {
  errorTitle.value = '模型加载失败';
  errorMessage.value = message;
  pageState.value = 'error';
}
</script>

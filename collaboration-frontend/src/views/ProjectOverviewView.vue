<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="readyModels.length > 0"
  >
    <section class="workspace-view" :aria-busy="pageState === 'loading'">
      <header class="page-heading">
        <div>
          <p class="eyebrow">当前项目</p>
          <h1>{{ context?.projectName || workspaceSession?.projectName || '项目概览' }}</h1>
          <p>这个工作区只读取当前项目的成员、角色与 BIM 资源。</p>
        </div>
        <p class="project-lock project-lock--heading"><span aria-hidden="true" />当前标签页已锁定项目</p>
      </header>

      <div v-if="pageState === 'loading'" class="overview-skeleton" role="status" aria-live="polite">
        <span /><span /><span />
        <p class="sr-only">正在读取项目上下文…</p>
      </div>

      <div v-else-if="pageState === 'expired'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目会话已失效</h2>
        <p>{{ errorMessage }}</p>
        <RouterLink class="primary-button" to="/projects">返回项目大厅</RouterLink>
      </div>

      <div v-else-if="pageState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目上下文加载失败</h2>
        <p>{{ errorMessage }}</p>
        <button class="primary-button" type="button" @click="loadOverview">重新加载</button>
      </div>

      <template v-else-if="context">
        <section class="overview-section" aria-labelledby="identity-heading">
          <div class="section-heading">
            <div><p class="eyebrow">我的身份</p><h2 id="identity-heading">项目访问范围</h2></div>
          </div>
          <dl class="project-facts">
            <div><dt>项目名称</dt><dd>{{ context.projectName }}</dd></div>
            <div v-if="context.projectCode"><dt>项目编码</dt><dd class="tabular-nums">{{ context.projectCode }}</dd></div>
            <div><dt>当前角色</dt><dd>{{ context.roleName || workspaceSession?.roleName || '项目成员' }}</dd></div>
            <div><dt>数据边界</dt><dd>仅当前项目</dd></div>
          </dl>
        </section>

        <section class="overview-section" aria-labelledby="available-heading">
          <div class="section-heading">
            <div><p class="eyebrow">WEB-G1</p><h2 id="available-heading">已开通的工作区</h2></div>
            <p>只展示已接通真实接口的功能。</p>
          </div>
          <div class="workspace-entry-list">
            <RouterLink
              v-if="canViewTeam"
              :to="{ name: 'project-team', params: { projectId } }"
            >
              <span><strong>项目团队</strong><small>查看成员、单位和项目角色</small></span>
              <span aria-hidden="true">进入</span>
            </RouterLink>
            <RouterLink
              v-if="readyModels.length > 0"
              :to="{ name: 'project-bim', params: { projectId }, query: { jobId: readyModels[0].jobId } }"
            >
              <span><strong>BIM 协同</strong><small>打开当前项目已就绪的轻量化模型</small></span>
              <span aria-hidden="true">进入</span>
            </RouterLink>
            <div v-else class="workspace-entry-list__empty">
              <span><strong>BIM 协同</strong><small>暂无可用的 BIM 模型</small></span>
              <span>未就绪</span>
            </div>
          </div>
        </section>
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
import { computed, onMounted, ref } from 'vue';
import { useRoute } from 'vue-router';

import { friendlyCollaborationError } from '@/api/collaboration';
import { fetchCollaborationProjectContext } from '@/api/projects';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { ApiError } from '@/lib/api';
import { hasProjectPermission } from '@/lib/project-roles';
import { isWorkspaceSessionInvalid, projectSessionKey, readProjectSession } from '@/lib/session';
import type {
  CollaborationProjectContext,
  CollaborationProjectSession,
  ProjectReadyModel
} from '@/types/collaboration';

const route = useRoute();
const pageState = ref<'loading' | 'ready' | 'error' | 'expired'>('loading');
const context = ref<CollaborationProjectContext | null>(null);
const workspaceSession = ref<CollaborationProjectSession | null>(null);
const errorMessage = ref('');
const projectId = computed(() => Number(route.params.projectId));
const validProjectId = computed(() => Number.isSafeInteger(projectId.value) && projectId.value > 0);
const canViewTeam = computed(() => hasProjectPermission(context.value?.permissions, 'TEAM', 'VIEW'));
const readyModels = computed<ProjectReadyModel[]>(() => {
  if (context.value?.readyModels?.length) return context.value.readyModels;
  return context.value?.defaultViewerJobId
    ? [{ jobId: context.value.defaultViewerJobId }]
    : [];
});

onMounted(loadOverview);

async function loadOverview() {
  if (!validProjectId.value) return;
  pageState.value = 'loading';
  context.value = null;
  errorMessage.value = '';
  const workspace = readProjectSession(window.sessionStorage, projectId.value);
  if (!workspace) {
    pageState.value = 'expired';
    errorMessage.value = '当前标签页没有可用的项目会话，请从项目大厅重新进入。';
    return;
  }
  workspaceSession.value = workspace;
  try {
    const nextContext = await fetchCollaborationProjectContext(workspace);
    if (nextContext.projectId !== projectId.value) {
      window.sessionStorage.removeItem(projectSessionKey(projectId.value));
      throw new ApiError('COLLAB_PROJECT_CONTEXT_MISMATCH', '项目上下文不一致');
    }
    context.value = nextContext;
    pageState.value = 'ready';
  } catch (error) {
    if (isWorkspaceSessionInvalid(error)) {
      window.sessionStorage.removeItem(projectSessionKey(projectId.value));
      pageState.value = 'expired';
    } else {
      pageState.value = 'error';
    }
    errorMessage.value = friendlyCollaborationError(error);
  }
}

</script>

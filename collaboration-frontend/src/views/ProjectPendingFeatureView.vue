<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
  >
    <section class="workspace-view" :aria-busy="pageState === 'loading'">
      <header class="page-heading page-heading--compact">
        <div>
          <p class="eyebrow">项目协同</p>
          <h1>{{ feature.title }}</h1>
          <p>{{ feature.summary }}</p>
        </div>
        <p class="project-lock project-lock--heading"><span aria-hidden="true" />已锁定当前项目</p>
      </header>

      <section v-if="pageState === 'loading'" class="workspace-state" aria-live="polite">
        <div class="spinner spinner--blue" aria-hidden="true" />
        <h2>正在确认项目权限</h2>
        <p>页面每次进入都会向服务器重新校验。</p>
      </section>

      <section v-else-if="pageState === 'ready'" class="workspace-state" role="status">
        <div class="state-icon" aria-hidden="true">i</div>
        <h2>{{ feature.pendingTitle }}</h2>
        <p>{{ feature.pendingCopy }}</p>
        <RouterLink class="primary-button" :to="{ name: 'project-overview', params: { projectId } }">
          返回项目概览
        </RouterLink>
      </section>

      <section v-else class="workspace-state" role="alert">
        <div class="state-icon" aria-hidden="true">!</div>
        <h2>{{ pageState === 'expired' ? (requiresLogin ? '登录状态已失效' : '项目会话已失效') : '项目权限校验失败' }}</h2>
        <p>{{ errorMessage }}</p>
        <button v-if="pageState === 'error'" type="button" class="primary-button" @click="loadWorkspace">
          重新校验
        </button>
        <div v-else class="state-actions">
          <RouterLink
            v-if="pageState === 'expired'"
            :class="requiresLogin ? 'primary-button' : 'secondary-button'"
            :to="loginLocation"
          >重新登录</RouterLink>
          <RouterLink
            :class="pageState === 'expired' && requiresLogin ? 'secondary-button' : 'primary-button'"
            to="/projects"
          >返回项目大厅</RouterLink>
        </div>
      </section>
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
import { computed } from 'vue';
import { useRoute } from 'vue-router';

import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';

const route = useRoute();
const feature = computed(() => route.name === 'project-messages'
  ? {
      title: '消息',
      summary: '项目讨论、一对一对话和 @ 提及。',
      pendingTitle: '消息能力正在接入',
      pendingCopy: '当前仅开放统一身份和项目隔离，不会保存或伪造聊天消息。'
    }
  : {
      title: '资源',
      summary: '从 DataHub 共享有权查看的文件和模型引用。',
      pendingTitle: '资源引用正在接入',
      pendingCopy: '当前不开放旧文件下载、模型上传或 Viewer，避免绕过 DataHub 权限。'
    });

const {
  projectId,
  validProjectId,
  pageState,
  workspaceSession,
  context,
  errorMessage,
  requiresLogin,
  loginLocation,
  loadWorkspace
} = useProjectWorkspace();
</script>

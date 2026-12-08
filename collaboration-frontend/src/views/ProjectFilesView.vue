<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="false"
    layout-mode="file-workspace"
  >
    <section
      class="workspace-view project-files-view"
      :aria-busy="pageState === 'loading'"
    >
      <header class="page-heading">
        <div>
          <p class="eyebrow">当前项目</p>
          <h1>项目文件</h1>
          <p>按项目目录浏览、搜索、预览和下载你有权访问的文件。</p>
        </div>
      </header>

      <div
        v-if="pageState === 'loading'"
        class="files-skeleton"
        role="status"
        aria-live="polite"
      >
        <span v-for="index in 4" :key="index" />
        <p class="sr-only">正在读取项目文件…</p>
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

      <div
        v-else-if="pageState === 'ready' && !canViewFiles"
        class="inline-state inline-state--bordered"
        role="status"
      >
        <h2>项目文件不可访问</h2>
        <p>当前角色没有查看项目文件的权限。</p>
        <RouterLink class="primary-button" :to="{ name: 'project-overview', params: { projectId } }">
          返回项目概览
        </RouterLink>
      </div>

      <UnifiedProjectFilesCandidate
        v-else-if="pageState === 'ready' && workspaceSession"
        :workspace="workspaceSession"
        :can-view-model="hasProjectPermission(context?.permissions, 'BIM', 'VIEW')"
        @session-invalid="expireCurrentWorkspace($event)"
        @open-model-preview="openModelPreview"
      />

      <div v-else class="inline-state inline-state--bordered" role="alert">
        <h2>项目文件加载失败</h2>
        <p>没有取得有效的项目工作区，请重新加载。</p>
        <button class="primary-button" type="button" @click="loadWorkspace">重新加载</button>
      </div>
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
import { useRouter } from 'vue-router';

import UnifiedProjectFilesCandidate from '@/components/files/UnifiedProjectFilesCandidate.vue';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { hasProjectPermission } from '@/lib/project-roles';
import { clearActiveProjectSession } from '@/lib/session';

const {
  projectId,
  validProjectId,
  pageState,
  workspaceSession,
  context,
  errorMessage,
  loadWorkspace
} = useProjectWorkspace();
const router = useRouter();

const canViewFiles = computed(() =>
  hasProjectPermission(context.value?.permissions, 'FILE', 'VIEW')
);

function expireCurrentWorkspace(message: string): void {
  clearActiveProjectSession(window.sessionStorage);
  workspaceSession.value = null;
  context.value = null;
  errorMessage.value = message;
  pageState.value = 'expired';
}

let openingFileModel = false;

async function openModelPreview(fileId: string, expectedSourceRevisionId: string): Promise<void> {
  if (openingFileModel || !expectedSourceRevisionId || !canViewFiles.value
    || !hasProjectPermission(context.value?.permissions, 'BIM', 'VIEW')) return;
  openingFileModel = true;
  try {
    await router.push({
      name: 'project-file-model-preview',
      params: { projectId: projectId.value, fileId },
      query: { expectedSourceRevisionId }
    });
  } finally {
    openingFileModel = false;
  }
}
</script>

<style scoped>
.project-files-view {
  min-width: 0;
}

.files-skeleton {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  display: grid;
  gap: 1px;
  overflow: hidden;
}

.files-skeleton span {
  animation: files-pulse 1.2s ease-in-out infinite;
  background: #e8eef6;
  height: 70px;
}

@keyframes files-pulse {
  50% { opacity: 0.52; }
}

@media (max-width: 640px) {
  .files-skeleton {
    border-radius: 10px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .files-skeleton span {
    animation: none;
  }
}
</style>

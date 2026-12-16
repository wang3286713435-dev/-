<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="false"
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
              v-if="bimLwV2ViewerEnabled && canViewBim"
              :to="{ name: 'project-models', params: { projectId } }"
            >
              <span>
                <strong>BIM 协同</strong>
                <small>查看平台已发布的轻量化模型</small>
              </span>
              <span aria-hidden="true">进入</span>
            </RouterLink>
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
import { computed } from 'vue';

import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { hasProjectPermission } from '@/lib/project-roles';

const {
  projectId,
  validProjectId,
  pageState,
  workspaceSession,
  context,
  errorMessage,
  requiresLogin,
  loginLocation,
  loadWorkspace: loadOverview
} = useProjectWorkspace();
const canViewTeam = computed(() => hasProjectPermission(context.value?.permissions, 'TEAM', 'VIEW'));
const canViewBim = computed(() => hasProjectPermission(context.value?.permissions, 'BIM', 'VIEW'));
const bimLwV2ViewerEnabled = import.meta.env.VITE_ENABLE_BIM_LW_V2_VIEWER === 'true';

</script>

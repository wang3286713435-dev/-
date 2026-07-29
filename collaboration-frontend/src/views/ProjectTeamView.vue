<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="Boolean(context?.readyModels?.length)"
  >
    <section class="workspace-view team-workspace" :aria-busy="pageState === 'loading'">
      <header v-if="pageState !== 'forbidden'" class="page-heading">
        <div>
          <p class="eyebrow">当前项目</p>
          <h1>项目团队</h1>
          <p>成员、单位和项目角色由项目管理平台统一维护，本页只读展示。</p>
        </div>
        <div class="page-heading__actions">
          <button
            class="secondary-button"
            type="button"
            :disabled="pageState === 'loading'"
            @click="loadTeam"
          >
            刷新
          </button>
        </div>
      </header>

      <div v-if="pageState === 'loading'" class="team-skeleton" role="status" aria-live="polite">
        <span v-for="index in 4" :key="index" />
        <p class="sr-only">正在读取项目团队…</p>
      </div>

      <div v-else-if="pageState === 'expired'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目会话已失效</h2>
        <p>{{ errorMessage }}</p>
        <RouterLink class="primary-button" to="/projects">返回项目大厅</RouterLink>
      </div>

      <div v-else-if="pageState === 'forbidden'" class="inline-state inline-state--bordered" role="status">
        <h1>团队功能未开通</h1>
        <p>当前角色不包含项目团队目录权限。</p>
        <RouterLink
          class="primary-button"
          :to="{ name: 'project-overview', params: { projectId } }"
        >
          返回项目概览
        </RouterLink>
      </div>

      <div v-else-if="pageState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>团队信息加载失败</h2>
        <p>{{ errorMessage }}</p>
        <button class="primary-button" type="button" @click="loadTeam">重新加载</button>
      </div>

      <div v-else-if="pageState === 'ready' && workspaceSession && context" class="team-workspace__content">
        <TeamTabs v-model="activeTab" :show-invitations="false" />

        <div class="team-workspace__panels">
          <TeamMembersPanel
            v-show="activeTab === 'members'"
            :key="`members-${panelRevision}`"
            :workspace="workspaceSession"
            :can-manage="false"
            @request-error="handlePanelError"
          />
          <TeamUnitsPanel
            v-show="activeTab === 'units'"
            :key="`units-${panelRevision}`"
            :workspace="workspaceSession"
            :can-manage="false"
            @request-error="handlePanelError"
          />
          <TeamRolesPanel
            v-show="activeTab === 'roles'"
            :key="`roles-${panelRevision}`"
            :workspace="workspaceSession"
            :can-manage="false"
            @request-error="handlePanelError"
          />
        </div>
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
import { computed, ref, watch } from 'vue';

import WorkspaceShell from '@/components/WorkspaceShell.vue';
import TeamMembersPanel from '@/components/team/TeamMembersPanel.vue';
import TeamRolesPanel from '@/components/team/TeamRolesPanel.vue';
import TeamTabs from '@/components/team/TeamTabs.vue';
import TeamUnitsPanel from '@/components/team/TeamUnitsPanel.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { hasProjectPermission } from '@/lib/project-roles';
import { isWorkspaceSessionInvalid } from '@/lib/session';

type TeamTabId = 'members' | 'units' | 'roles';

const activeTab = ref<TeamTabId>('members');
const panelRevision = ref(0);
const workspace = useProjectWorkspace();
const {
  projectId,
  validProjectId,
  pageState: workspacePageState,
  workspaceSession,
  context,
  errorMessage,
  loadWorkspace: loadTeam
} = workspace;
const pageState = computed(() => (
  workspacePageState.value === 'ready'
  && !hasProjectPermission(context.value?.permissions, 'TEAM', 'VIEW')
    ? 'forbidden'
    : workspacePageState.value
));

watch(
  () => [workspacePageState.value, context.value?.projectId, context.value?.expiresAt],
  ([state]) => {
    if (state === 'ready') panelRevision.value += 1;
  }
);

function handlePanelError(error: unknown): void {
  if (isWorkspaceSessionInvalid(error)) {
    void loadTeam();
  }
}
</script>

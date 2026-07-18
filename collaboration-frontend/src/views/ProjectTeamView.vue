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
          <p>查看成员分工；项目负责人可维护本项目的单位、角色和外部邀请。</p>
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
        <TeamTabs v-model="activeTab" :show-invitations="canManageTeam" />

        <div class="team-workspace__panels">
          <TeamMembersPanel
            v-show="activeTab === 'members'"
            :key="`members-${panelRevision}-${catalogRevision}`"
            :workspace="workspaceSession"
            :can-manage="canManageTeam"
            @open-invitations="openInvitations"
            @request-error="handlePanelError"
          />
          <TeamUnitsPanel
            v-show="activeTab === 'units'"
            :key="`units-${panelRevision}`"
            :workspace="workspaceSession"
            :can-manage="canManageTeam"
            @catalog-changed="refreshCatalogDependants"
            @request-error="handlePanelError"
          />
          <TeamRolesPanel
            v-show="activeTab === 'roles'"
            :key="`roles-${panelRevision}`"
            :workspace="workspaceSession"
            :can-manage="canManageTeam"
            @catalog-changed="refreshCatalogDependants"
            @request-error="handlePanelError"
          />
          <TeamInvitationsPanel
            v-if="canManageTeam"
            v-show="activeTab === 'invitations'"
            :key="`invitations-${panelRevision}-${catalogRevision}`"
            :workspace="workspaceSession"
            :can-manage="canManageTeam"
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
import { useRoute } from 'vue-router';

import { friendlyCollaborationError } from '@/api/collaboration';
import { fetchCollaborationProjectContext } from '@/api/projects';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import TeamInvitationsPanel from '@/components/team/TeamInvitationsPanel.vue';
import TeamMembersPanel from '@/components/team/TeamMembersPanel.vue';
import TeamRolesPanel from '@/components/team/TeamRolesPanel.vue';
import TeamTabs from '@/components/team/TeamTabs.vue';
import TeamUnitsPanel from '@/components/team/TeamUnitsPanel.vue';
import { ApiError } from '@/lib/api';
import { hasProjectPermission } from '@/lib/project-roles';
import { isWorkspaceSessionInvalid, projectSessionKey, readProjectSession } from '@/lib/session';
import type {
  CollaborationProjectContext,
  CollaborationProjectSession
} from '@/types/collaboration';

type TeamTabId = 'members' | 'units' | 'roles' | 'invitations';

const route = useRoute();
const pageState = ref<'loading' | 'ready' | 'forbidden' | 'error' | 'expired'>('loading');
const workspaceSession = ref<CollaborationProjectSession | null>(null);
const context = ref<CollaborationProjectContext | null>(null);
const errorMessage = ref('');
const activeTab = ref<TeamTabId>('members');
const panelRevision = ref(0);
const catalogRevision = ref(0);
let loadRequestId = 0;
const projectId = computed(() => Number(route.params.projectId));
const validProjectId = computed(() => Number.isSafeInteger(projectId.value) && projectId.value > 0);
const canManageTeam = computed(() => hasProjectPermission(context.value?.permissions, 'TEAM', 'MANAGE'));

watch(projectId, () => {
  void loadTeam();
}, { immediate: true });

async function loadTeam(): Promise<void> {
  const requestedProjectId = projectId.value;
  const requestId = ++loadRequestId;
  pageState.value = 'loading';
  errorMessage.value = '';
  workspaceSession.value = null;
  context.value = null;
  if (!Number.isSafeInteger(requestedProjectId) || requestedProjectId <= 0) return;
  const workspace = readProjectSession(window.sessionStorage, requestedProjectId);
  if (!workspace) {
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId) return;
    expireWorkspace('当前标签页没有可用的项目会话，请从项目大厅重新进入。', requestedProjectId);
    return;
  }
  workspaceSession.value = workspace;
  try {
    const nextContext = await fetchCollaborationProjectContext(workspace);
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId) return;
    if (nextContext.projectId !== requestedProjectId) {
      throw new ApiError('COLLAB_PROJECT_CONTEXT_MISMATCH', '项目上下文不一致');
    }
    context.value = nextContext;
    if (!hasProjectPermission(nextContext.permissions, 'TEAM', 'VIEW')) {
      pageState.value = 'forbidden';
      return;
    }
    if (!hasProjectPermission(nextContext.permissions, 'TEAM', 'MANAGE') && activeTab.value === 'invitations') {
      activeTab.value = 'members';
    }
    panelRevision.value += 1;
    pageState.value = 'ready';
  } catch (error) {
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId) return;
    handlePageError(error, requestedProjectId);
  }
}

function openInvitations(): void {
  if (canManageTeam.value) activeTab.value = 'invitations';
}

function refreshCatalogDependants(): void {
  catalogRevision.value += 1;
}

function handlePanelError(error: unknown): void {
  if (isWorkspaceSessionInvalid(error)) handlePageError(error);
}

function handlePageError(error: unknown, affectedProjectId = projectId.value): void {
  errorMessage.value = friendlyCollaborationError(error);
  if (isWorkspaceSessionInvalid(error)) {
    expireWorkspace(errorMessage.value, affectedProjectId);
    return;
  }
  pageState.value = 'error';
}

function expireWorkspace(message: string, affectedProjectId = projectId.value): void {
  window.sessionStorage.removeItem(projectSessionKey(affectedProjectId));
  workspaceSession.value = null;
  context.value = null;
  errorMessage.value = message;
  pageState.value = 'expired';
}
</script>

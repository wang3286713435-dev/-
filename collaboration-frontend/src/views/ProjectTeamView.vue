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
          <h1>项目通讯录</h1>
          <p>查看项目成员、单位和角色；可直接向内部成员发起私信。</p>
        </div>
        <div class="page-heading__actions">
          <button
            v-if="canManageTemporaryMembers"
            class="primary-button"
            type="button"
            :aria-expanded="tempMembersOpen"
            @click="tempMembersOpen = !tempMembersOpen"
          >
            {{ tempMembersOpen ? '收起临时成员管理' : '管理临时成员' }}
          </button>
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

      <TemporaryWorkspaceMembersPanel
        v-if="canManageTemporaryMembers && tempMembersOpen && context"
        :key="`temp-members-${projectId}`"
        :project-id="projectId"
        :workspace-name="context.projectName"
        :can-manage="true"
        @auth-required="handleTempMembersAuthRequired"
        @close="tempMembersOpen = false; panelRevision += 1"
      />

      <div v-if="pageState === 'loading'" class="team-skeleton" role="status" aria-live="polite">
        <span v-for="index in 4" :key="index" />
        <p class="sr-only">正在读取项目团队…</p>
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

      <div v-else-if="pageState === 'forbidden'" class="inline-state inline-state--bordered" role="status">
        <h1>团队功能未开通</h1>
        <p>当前角色不包含项目团队目录权限。</p>
        <RouterLink
          class="primary-button"
          :to="{ name: 'project-files', params: { projectId } }"
        >
          返回项目文件
        </RouterLink>
      </div>

      <div v-else-if="pageState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>团队信息加载失败</h2>
        <p>{{ errorMessage }}</p>
        <button class="primary-button" type="button" @click="loadTeam">重新加载</button>
      </div>

      <div v-else-if="pageState === 'ready' && workspaceSession && context" class="team-workspace__content">
        <TeamTabs v-model="activeTab" />

        <div class="team-workspace__panels">
          <TeamMembersPanel
            v-show="activeTab === 'members'"
            :key="`members-${panelRevision}`"
            :workspace="workspaceSession"
            :direct-action-state="directActionState"
            @start-direct="handleStartDirectConversation"
            @request-error="handlePanelError"
          />
          <TeamUnitsPanel
            v-show="activeTab === 'units'"
            :key="`units-${panelRevision}`"
            :workspace="workspaceSession"
            @request-error="handlePanelError"
          />
          <TeamRolesPanel
            v-show="activeTab === 'roles'"
            :key="`roles-${panelRevision}`"
            :workspace="workspaceSession"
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
import { computed, onUnmounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';

import { startDirectConversation } from '@/api/messages';
import { createTemporaryWorkspaceApi } from '@/api/temporary-workspaces';
import { useProjectTransfers } from '@/components/files/project-transfer-scope';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import TeamMembersPanel from '@/components/team/TeamMembersPanel.vue';
import TeamRolesPanel from '@/components/team/TeamRolesPanel.vue';
import TeamTabs, { type TeamTabId } from '@/components/team/TeamTabs.vue';
import TeamUnitsPanel from '@/components/team/TeamUnitsPanel.vue';
import TemporaryWorkspaceMembersPanel from '@/components/workspaces/TemporaryWorkspaceMembersPanel.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import {
  createMemberDirectConversationController,
  type DirectConversationControllerState
} from '@/domain/member-direct-conversation-controller';
import { memberDirectoryAction } from '@/domain/member-directory-state';
import { hasProjectPermission } from '@/lib/project-roles';
import {
  clearActiveProjectSession,
  isWorkspaceSessionInvalid
} from '@/lib/session';
import { canCreateTemporaryWorkspace } from '@/lib/temporary-workspace-create-controller';
import {
  directConversationHandoffStore,
  type DirectConversationHandoffVersion
} from '@/stores/direct-conversation-handoff';
import type { CollaborationProjectMember } from '@/types/collaboration';

const activeTab = ref<TeamTabId>('members');
const panelRevision = ref(0);
const tempMembersOpen = ref(false);
const canManageTemporaryMembers = ref(false);
const router = useRouter();
const workspace = useProjectTransfers()?.authority ?? useProjectWorkspace();
const temporaryWorkspaceApi = createTemporaryWorkspaceApi();
const {
  projectId,
  validProjectId,
  pageState: workspacePageState,
  workspaceSession,
  context,
  errorMessage,
  requiresLogin,
  loginLocation,
  loadWorkspace: loadTeam
} = workspace;

const pageState = computed(() => (
  workspacePageState.value === 'ready'
  && !hasProjectPermission(context.value?.permissions, 'TEAM', 'VIEW')
    ? 'forbidden'
    : workspacePageState.value
));

const directActionState = ref<DirectConversationControllerState>({
  busyTarget: null,
  errorTarget: null,
  errorMessage: '',
  retryable: false
});
let pendingHandoffVersion: DirectConversationHandoffVersion | null = null;
let tempProbeGeneration = 0;

const directController = createMemberDirectConversationController({
  startRequest: (activeWorkspace, directTarget, signal) =>
    startDirectConversation(
      activeWorkspace,
      { memberId: directTarget },
      { signal }
    ),
  onSuccess: async ({ projectId: responseProjectId, directTarget, response }) => {
    const handoffVersion = directConversationHandoffStore.write({
      projectId: responseProjectId,
      directTarget,
      conversation: response.conversation
    });
    pendingHandoffVersion = handoffVersion;
    try {
      const navigationFailure = await router.push({
        name: 'project-messages',
        params: { projectId: responseProjectId },
        query: { directTarget }
      });
      if (navigationFailure) {
        clearPreparedHandoff(handoffVersion);
      }
    } catch (error) {
      clearPreparedHandoff(handoffVersion);
      throw error;
    }
  },
  onUnauthorized: async () => {
    clearActiveProjectSession(window.sessionStorage);
    clearPendingHandoff();
    await router.replace('/projects');
  },
  onForbidden: async () => {
    await loadTeam();
    if (workspacePageState.value === 'ready') {
      panelRevision.value += 1;
    }
  },
  onNotFound: async () => {
    panelRevision.value += 1;
  },
  onStateChange: (nextState) => {
    directActionState.value = nextState;
  }
});

watch(
  () => [workspacePageState.value, context.value?.projectId, context.value?.expiresAt] as const,
  async ([state, currentProjectId]) => {
    if (state === 'ready') panelRevision.value += 1;
    tempMembersOpen.value = false;
    const gen = ++tempProbeGeneration;
    if (state !== 'ready' || !currentProjectId) {
      canManageTemporaryMembers.value = false;
      return;
    }
    const [capResult, wsResult] = await Promise.all([
      temporaryWorkspaceApi.capabilities(),
      temporaryWorkspaceApi.read(currentProjectId)
    ]);
    if (gen !== tempProbeGeneration || projectId.value !== currentProjectId) return;
    canManageTemporaryMembers.value = capResult.ok
      && canCreateTemporaryWorkspace(capResult.value)
      && wsResult.ok
      && wsResult.value.projectType === 'TEMPORARY';
  },
  { immediate: true }
);

watch(
  () => workspaceSession.value,
  (nextSession, previousSession) => {
    if (nextSession === previousSession) return;
    directController.invalidate();
    clearPendingHandoff();
  },
  { flush: 'sync' }
);

onUnmounted(() => {
  tempProbeGeneration += 1;
  directController.invalidate();
  if (pendingHandoffVersion === null) {
    directConversationHandoffStore.clear();
  }
});

function clearPreparedHandoff(version: DirectConversationHandoffVersion): void {
  directConversationHandoffStore.clear(version);
  if (pendingHandoffVersion === version) {
    pendingHandoffVersion = null;
  }
}

function clearPendingHandoff(): void {
  const version = pendingHandoffVersion;
  if (version === null) {
    directConversationHandoffStore.clear();
    return;
  }
  clearPreparedHandoff(version);
}

function handleStartDirectConversation(member: CollaborationProjectMember): void {
  const action = memberDirectoryAction(member);
  if (
    !workspaceSession.value
    || !action.canStartDirectConversation
    || !member.directConversationTargetId
  ) return;
  clearPendingHandoff();
  void directController.start(
    workspaceSession.value,
    member.directConversationTargetId
  );
}

function handlePanelError(error: unknown): void {
  if (isWorkspaceSessionInvalid(error)) {
    void loadTeam();
  }
}

function handleTempMembersAuthRequired(): void {
  tempMembersOpen.value = false;
  clearActiveProjectSession(window.sessionStorage);
  void router.replace('/projects');
}
</script>

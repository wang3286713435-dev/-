<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="bimReady"
  >
    <section class="workspace-view" :aria-busy="pageState === 'loading' || businessState === 'loading'">
      <header class="page-heading">
        <div>
          <p class="eyebrow">项目负责人</p>
          <h1>项目经营</h1>
          <p>{{ context?.projectName || workspaceSession?.projectName || '当前项目' }}</p>
        </div>
        <p class="project-lock project-lock--heading"><span aria-hidden="true" />已锁定当前项目</p>
      </header>

      <div v-if="pageState === 'loading' || businessState === 'loading'" class="business-skeleton" role="status">
        <span /><span /><span />
        <p class="sr-only">正在读取项目经营数据…</p>
      </div>

      <div v-else-if="pageState === 'expired'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目会话已失效</h2>
        <p>{{ errorMessage }}</p>
        <RouterLink class="primary-button" to="/projects">返回项目大厅</RouterLink>
      </div>

      <div v-else-if="pageState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目上下文加载失败</h2>
        <p>{{ errorMessage }}</p>
        <button class="primary-button" type="button" @click="loadWorkspace">重新加载</button>
      </div>

      <div v-else-if="businessState === 'forbidden'" class="inline-state inline-state--bordered" role="status">
        <h2>经营信息不可访问</h2>
        <p>该页面仅向当前项目负责人开放。</p>
        <RouterLink class="primary-button" :to="{ name: 'project-overview', params: { projectId } }">
          返回项目概览
        </RouterLink>
      </div>

      <div v-else-if="businessState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>经营信息加载失败</h2>
        <p>{{ businessError }}</p>
        <button class="primary-button" type="button" @click="loadBusinessProfile">重新加载</button>
      </div>

      <BusinessProfileEditor
        v-else-if="businessState === 'ready' && profile"
        :profile="profile"
        :latest-profile="latestProfile"
        :saving="saving"
        :feedback-message="feedbackMessage"
        @submit="saveBusinessProfile"
        @use-latest="useLatestProfile"
        @dismiss-conflict="dismissConflict"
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
import { computed, onBeforeUnmount, ref, watch } from 'vue';

import { friendlyCollaborationError } from '@/api/collaboration';
import {
  getProjectBusinessProfile,
  updateProjectBusinessProfile
} from '@/api/business';
import BusinessProfileEditor from '@/components/business/BusinessProfileEditor.vue';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { ApiError } from '@/lib/api';
import { hasProjectPermission } from '@/lib/project-roles';
import {
  activeProjectSessionWasReplaced,
  clearActiveProjectSession,
  isWorkspaceSessionInvalid
} from '@/lib/session';
import type {
  CollaborationProjectBusinessProfile,
  UpdateProjectBusinessProfileRequest
} from '@/types/business';
import { COLLABORATION_BUSINESS_VERSION_CONFLICT } from '@/types/protocol';

type BusinessPageState = 'idle' | 'loading' | 'ready' | 'forbidden' | 'error';

const {
  projectId,
  validProjectId,
  pageState,
  workspaceSession,
  context,
  errorMessage,
  loadWorkspace
} = useProjectWorkspace();

const businessState = ref<BusinessPageState>('idle');
const businessError = ref('');
const profile = ref<CollaborationProjectBusinessProfile | null>(null);
const latestProfile = ref<CollaborationProjectBusinessProfile | null>(null);
const saving = ref(false);
const feedbackMessage = ref('');
const bimReady = computed(() => Boolean(
  context.value?.readyModels?.length || context.value?.defaultViewerJobId
));
let loadRequestId = 0;
let saveRequestId = 0;

watch(
  () => [pageState.value, workspaceSession.value?.token, context.value?.projectId] as const,
  () => {
    if (pageState.value === 'ready') void loadBusinessProfile();
  },
  { immediate: true }
);

onBeforeUnmount(() => {
  loadRequestId += 1;
  saveRequestId += 1;
});

async function loadBusinessProfile(): Promise<void> {
  const session = workspaceSession.value;
  const requestedProjectId = projectId.value;
  const requestId = ++loadRequestId;
  latestProfile.value = null;
  profile.value = null;
  feedbackMessage.value = '';
  businessError.value = '';
  if (!session || session.projectId !== requestedProjectId || !context.value) return;

  const canView = hasProjectPermission(context.value.permissions, 'BUSINESS', 'VIEW');
  const canEdit = hasProjectPermission(context.value.permissions, 'BUSINESS', 'EDIT');
  if (!canView || !canEdit) {
    businessState.value = 'forbidden';
    return;
  }

  businessState.value = 'loading';
  try {
    const nextProfile = await getProjectBusinessProfile(session);
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId) return;
    if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
      await loadWorkspace();
      return;
    }
    if (nextProfile.projectId !== requestedProjectId) {
      expireCurrentWorkspace(session, '服务返回的项目与当前工作区不一致，请重新进入。');
      return;
    }
    profile.value = nextProfile;
    businessState.value = 'ready';
  } catch (error) {
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId) return;
    if (handleWorkspaceFailure(error, session)) return;
    businessError.value = friendlyCollaborationError(error);
    businessState.value = 'error';
  }
}

async function saveBusinessProfile(request: UpdateProjectBusinessProfileRequest): Promise<void> {
  const session = workspaceSession.value;
  const requestedProjectId = projectId.value;
  if (!session || !profile.value || saving.value) return;
  const requestId = ++saveRequestId;
  saving.value = true;
  businessError.value = '';
  feedbackMessage.value = '';
  latestProfile.value = null;
  try {
    const updated = await updateProjectBusinessProfile(session, request);
    if (requestId !== saveRequestId || projectId.value !== requestedProjectId) return;
    if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
      await loadWorkspace();
      return;
    }
    if (updated.projectId !== requestedProjectId) {
      expireCurrentWorkspace(session, '保存结果与当前项目不一致，请重新进入。');
      return;
    }
    profile.value = updated;
    feedbackMessage.value = '经营信息已保存。';
  } catch (error) {
    if (requestId !== saveRequestId || projectId.value !== requestedProjectId) return;
    if (handleWorkspaceFailure(error, session)) return;
    if (
      error instanceof ApiError
      && error.code === COLLABORATION_BUSINESS_VERSION_CONFLICT
      && isBusinessProfile(error.data, requestedProjectId)
    ) {
      latestProfile.value = error.data;
      businessError.value = '经营数据已由其他人更新。';
      return;
    }
    businessError.value = friendlyCollaborationError(error);
    feedbackMessage.value = businessError.value;
  } finally {
    if (requestId === saveRequestId) saving.value = false;
  }
}

function handleWorkspaceFailure(error: unknown, session: NonNullable<typeof workspaceSession.value>): boolean {
  if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
    void loadWorkspace();
    return true;
  }
  if (!isWorkspaceSessionInvalid(error)) return false;
  expireCurrentWorkspace(session, friendlyCollaborationError(error));
  return true;
}

function expireCurrentWorkspace(
  session: NonNullable<typeof workspaceSession.value>,
  message: string
): void {
  if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
    void loadWorkspace();
    return;
  }
  clearActiveProjectSession(window.sessionStorage);
  workspaceSession.value = null;
  context.value = null;
  profile.value = null;
  latestProfile.value = null;
  errorMessage.value = message;
  pageState.value = 'expired';
}

function useLatestProfile(latest: CollaborationProjectBusinessProfile): void {
  if (latest.projectId !== projectId.value) return;
  profile.value = latest;
  latestProfile.value = null;
  feedbackMessage.value = '已采用最新数据。';
}

function dismissConflict(): void {
  latestProfile.value = null;
  feedbackMessage.value = '请再次确认后保存。';
}

function isBusinessProfile(
  value: unknown,
  expectedProjectId: number
): value is CollaborationProjectBusinessProfile {
  if (!value || typeof value !== 'object') return false;
  const candidate = value as Partial<CollaborationProjectBusinessProfile>;
  return candidate.projectId === expectedProjectId
    && Number.isSafeInteger(candidate.rowVersion)
    && Number(candidate.rowVersion) >= 0
    && typeof candidate.outstandingAmount === 'string'
    && typeof candidate.paymentProgressPercent === 'number';
}
</script>

<style scoped>
.business-skeleton {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  display: grid;
  gap: 14px;
  padding: 24px;
}

.business-skeleton span {
  animation: business-pulse 1.2s ease-in-out infinite;
  background: #e8eef6;
  border-radius: 6px;
  height: 44px;
}

.business-skeleton span:first-child {
  max-width: 260px;
}

@keyframes business-pulse {
  50% { opacity: 0.55; }
}

@media (max-width: 640px) {
  .business-skeleton {
    border-radius: 10px;
    padding: 18px 16px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .business-skeleton span {
    animation: none;
  }
}
</style>

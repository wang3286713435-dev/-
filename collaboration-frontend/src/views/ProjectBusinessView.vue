<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="false"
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
        <button class="primary-button" type="button" @click="loadBusinessProfile()">重新加载</button>
      </div>

      <section
        v-else-if="businessState === 'ready' && profile"
        class="business-readonly"
        aria-labelledby="business-readonly-heading"
      >
        <header>
          <div>
            <p class="eyebrow">经营台账</p>
            <h2 id="business-readonly-heading">项目经营信息</h2>
          </div>
          <p>首批只读</p>
        </header>
        <dl>
          <div><dt>项目预算</dt><dd>{{ moneyText(profile.budgetAmount) }}</dd></div>
          <div><dt>合同额</dt><dd>{{ moneyText(profile.contractAmount) }}</dd></div>
          <div><dt>已回款</dt><dd>{{ moneyText(profile.receivedAmount) }}</dd></div>
          <div><dt>未回款</dt><dd>{{ moneyText(profile.outstandingAmount) }}</dd></div>
          <div><dt>回款进度</dt><dd>{{ percentText(profile.paymentProgressPercent) }}</dd></div>
          <div><dt>项目进度</dt><dd>{{ optionalPercentText(profile.projectProgressPercent) }}</dd></div>
          <div><dt>合同甲方</dt><dd>{{ textValue(profile.contractClientName) }}</dd></div>
          <div><dt>付款状态</dt><dd>{{ textValue(profile.paymentStatus) }}</dd></div>
          <div><dt>预计回款日</dt><dd>{{ textValue(profile.expectedPaymentDate) }}</dd></div>
          <div><dt>计划交付日</dt><dd>{{ textValue(profile.plannedDeliveryDate) }}</dd></div>
          <div class="business-readonly__wide">
            <dt>经营备注</dt><dd>{{ textValue(profile.businessRemark) }}</dd>
          </div>
        </dl>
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
import { onBeforeUnmount, ref, watch } from 'vue';

import { friendlyCollaborationError } from '@/api/collaboration';
import { getProjectBusinessProfile } from '@/api/business';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { hasProjectPermission } from '@/lib/project-roles';
import {
  clearActiveProjectSession,
  isWorkspaceSessionInvalid
} from '@/lib/session';
import type { CollaborationProjectBusinessProfile } from '@/types/business';

type BusinessPageState = 'idle' | 'loading' | 'ready' | 'forbidden' | 'error';

const {
  projectId,
  validProjectId,
  pageState,
  workspaceSession,
  context,
  errorMessage,
  requiresLogin,
  loginLocation,
  loadWorkspace,
  recoverWorkspaceSession
} = useProjectWorkspace();

const businessState = ref<BusinessPageState>('idle');
const businessError = ref('');
const profile = ref<CollaborationProjectBusinessProfile | null>(null);
let loadRequestId = 0;

watch(
  () => [pageState.value, projectId.value, context.value?.projectId] as const,
  () => {
    if (pageState.value === 'ready') void loadBusinessProfile();
  },
  { immediate: true }
);

onBeforeUnmount(() => {
  loadRequestId += 1;
});

async function loadBusinessProfile(retriedAfterRecovery = false): Promise<void> {
  const workspace = workspaceSession.value;
  const requestedProjectId = projectId.value;
  const requestId = ++loadRequestId;
  profile.value = null;
  businessError.value = '';
  if (!workspace || workspace.projectId !== requestedProjectId || !context.value) return;

  const canView = hasProjectPermission(context.value.permissions, 'BUSINESS', 'VIEW');
  if (!canView) {
    businessState.value = 'forbidden';
    return;
  }

  businessState.value = 'loading';
  try {
    const nextProfile = await getProjectBusinessProfile(workspace);
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId) return;
    if (nextProfile.projectId !== requestedProjectId) {
      expireCurrentWorkspace('服务返回的项目与当前工作区不一致，请重新进入。');
      return;
    }
    profile.value = nextProfile;
    businessState.value = 'ready';
  } catch (error) {
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId) return;
    if (await handleWorkspaceFailure(error, retriedAfterRecovery)) return;
    businessError.value = friendlyCollaborationError(error);
    businessState.value = 'error';
  }
}

async function handleWorkspaceFailure(
  error: unknown,
  retriedAfterRecovery: boolean
): Promise<boolean> {
  if (!isWorkspaceSessionInvalid(error)) return false;
  const recovered = await recoverWorkspaceSession(error, friendlyCollaborationError(error));
  if (recovered && !retriedAfterRecovery && pageState.value === 'ready') {
    await loadBusinessProfile(true);
    return true;
  }
  return pageState.value === 'expired';
}

function expireCurrentWorkspace(message: string): void {
  clearActiveProjectSession(window.sessionStorage);
  workspaceSession.value = null;
  context.value = null;
  profile.value = null;
  errorMessage.value = message;
  pageState.value = 'expired';
}

function moneyText(value: string | null): string {
  return value ? `¥${value}` : '未填写';
}

function percentText(value: number): string {
  return `${value}%`;
}

function optionalPercentText(value: number | null): string {
  return value == null ? '未填写' : percentText(value);
}

function textValue(value: string | null): string {
  return value || '未填写';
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

.business-readonly {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  padding: 24px;
}

.business-readonly > header {
  align-items: end;
  display: flex;
  justify-content: space-between;
}

.business-readonly > header h2,
.business-readonly > header p {
  margin: 0;
}

.business-readonly > header > p {
  color: var(--zy-muted);
  font-size: 12px;
}

.business-readonly dl {
  display: grid;
  gap: 1px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  margin: 20px 0 0;
}

.business-readonly dl > div {
  background: #f7f9fc;
  min-width: 0;
  padding: 14px 16px;
}

.business-readonly dt {
  color: var(--zy-muted);
  font-size: 12px;
}

.business-readonly dd {
  color: var(--zy-navy);
  font-size: 15px;
  margin: 6px 0 0;
  overflow-wrap: anywhere;
}

.business-readonly__wide {
  grid-column: 1 / -1;
}

@keyframes business-pulse {
  50% { opacity: 0.55; }
}

@media (max-width: 640px) {
  .business-skeleton {
    border-radius: 10px;
    padding: 18px 16px;
  }

  .business-readonly {
    border-radius: 10px;
    padding: 18px 16px;
  }

  .business-readonly dl {
    grid-template-columns: minmax(0, 1fr);
  }

  .business-readonly__wide {
    grid-column: auto;
  }
}

@media (prefers-reduced-motion: reduce) {
  .business-skeleton span {
    animation: none;
  }
}
</style>

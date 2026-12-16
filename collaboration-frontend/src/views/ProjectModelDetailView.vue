<template>
  <WorkspaceShell
    v-if="validProjectId && validModelId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="false"
  >
    <section class="workspace-view model-detail" :aria-busy="isLoading">
      <header class="page-heading">
        <div>
          <p class="eyebrow">模型协同</p>
          <h1>{{ model?.modelName || '模型详情' }}</h1>
          <p v-if="model">
            {{ model.archived ? '已归档' : '协同中' }}
            <span v-if="model.sectionNodeId">· 已关联工程节点</span>
          </p>
        </div>
        <div class="page-heading__actions">
          <RouterLink
            v-if="selectedRevision?.status === 'READY'"
            class="primary-button"
            target="_blank"
            rel="noopener noreferrer"
            :to="{
              name: 'project-model-shared-viewer',
              params: { projectId, modelId, revisionId: selectedRevision.revisionId }
            }"
          >在新标签页打开模型</RouterLink>
          <RouterLink class="secondary-button" :to="{ name: 'project-models', params: { projectId } }">
            返回模型列表
          </RouterLink>
        </div>
      </header>

      <section v-if="pageState !== 'ready' || modelState !== 'ready'" class="workspace-state" aria-live="polite">
        <div v-if="isLoading" class="spinner spinner--blue" aria-hidden="true" />
        <div v-else class="state-icon" aria-hidden="true">!</div>
        <h2>{{ stateTitle }}</h2>
        <p>{{ stateMessage }}</p>
        <div v-if="pageState === 'error' || modelState === 'error'" class="state-actions">
          <button type="button" class="primary-button" @click="reloadPage">重新加载</button>
          <RouterLink class="secondary-button" :to="{ name: 'project-models', params: { projectId } }">
            返回模型列表
          </RouterLink>
        </div>
        <div v-if="pageState === 'expired'" class="state-actions">
          <RouterLink
            :class="requiresLogin ? 'primary-button' : 'secondary-button'"
            :to="loginLocation"
          >重新登录</RouterLink>
          <RouterLink
            :class="requiresLogin ? 'secondary-button' : 'primary-button'"
            to="/projects"
          >返回项目大厅</RouterLink>
        </div>
      </section>

      <template v-else-if="model">
        <BimLwV2Viewer
          v-if="bimLwV2ViewerEnabled && selectedRevision && workspaceSession"
          :workspace="workspaceSession"
          :model-id="modelId"
          :revision="selectedRevision"
        />

        <div class="model-detail__grid">
          <ModelVersionTimeline
            :revisions="revisions"
            :selected-revision-id="selectedRevisionId"
            @select="selectRevision"
          />
          <aside v-if="selectedRevision" class="model-version-readonly" aria-label="选中版本详情">
            <p class="eyebrow">选中版本</p>
            <h2>{{ selectedRevision.versionLabel }}</h2>
            <dl>
              <div><dt>处理状态</dt><dd>{{ selectedRevision.status }}</dd></div>
              <div><dt>上传时间</dt><dd>{{ selectedRevision.uploadedAt }}</dd></div>
              <div><dt>备注</dt><dd>{{ selectedRevision.remark || '暂无备注' }}</dd></div>
            </dl>
          </aside>
        </div>
        <CollaborationBimLwViewerPanel
          v-if="workspaceSession"
          :project-id="projectId"
          :model-id="modelId"
        />
      </template>
    </section>
  </WorkspaceShell>

  <main v-else class="auth-page auth-page--compact">
    <section class="auth-panel inline-state" role="alert">
      <h1>模型地址无效</h1>
      <p>请返回当前项目的模型列表重新选择。</p>
      <RouterLink class="primary-button" to="/projects">返回项目大厅</RouterLink>
    </section>
  </main>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { useRoute } from 'vue-router';

import { friendlyCollaborationError } from '@/api/collaboration';
import { getProjectModel, listModelVersions } from '@/api/models';
import CollaborationBimLwViewerPanel from '@/components/models/CollaborationBimLwViewerPanel.vue';
import BimLwV2Viewer from '@/components/models/BimLwV2Viewer.vue';
import ModelVersionTimeline from '@/components/models/ModelVersionTimeline.vue';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { hasProjectPermission } from '@/lib/project-roles';
import {
  clearActiveProjectSession,
  isWorkspaceSessionInvalid
} from '@/lib/session';
import type {
  CollaborationModelRevision,
  CollaborationModelSummary
} from '@/types/assets';

type ModelPageState = 'idle' | 'loading' | 'ready' | 'forbidden' | 'error';

const bimLwV2ViewerEnabled = import.meta.env.VITE_ENABLE_BIM_LW_V2_VIEWER === 'true';

const route = useRoute();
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

const modelId = computed(() => Number(route.params.modelId));
const validModelId = computed(() => Number.isSafeInteger(modelId.value) && modelId.value > 0);
const modelState = ref<ModelPageState>('idle');
const modelError = ref('');
const model = ref<CollaborationModelSummary | null>(null);
const revisions = ref<CollaborationModelRevision[]>([]);
const selectedRevisionId = ref<number | null>(null);
let loadRequestId = 0;

const selectedRevision = computed(() => revisions.value.find(
  (revision) => revision.revisionId === selectedRevisionId.value
) ?? null);
const isLoading = computed(() => pageState.value === 'loading' || modelState.value === 'loading');
const stateTitle = computed(() => {
  if (isLoading.value) return '正在读取模型版本';
  if (pageState.value === 'expired') return requiresLogin.value ? '登录状态已失效' : '项目会话已失效';
  if (modelState.value === 'forbidden') return '无法查看模型';
  return '模型加载失败';
});
const stateMessage = computed(() => {
  if (isLoading.value) return '正在读取模型和版本记录。';
  if (pageState.value !== 'ready') return errorMessage.value;
  if (modelState.value === 'forbidden') return '当前项目角色没有模型查看权限。';
  return modelError.value || '模型暂时无法读取。';
});

watch(
  () => [pageState.value, projectId.value, context.value?.projectId, modelId.value] as const,
  () => {
    if (pageState.value === 'ready') void loadModel();
  },
  { immediate: true }
);

onBeforeUnmount(() => {
  loadRequestId += 1;
});

async function loadModel(retriedAfterRecovery = false): Promise<void> {
  const workspace = workspaceSession.value;
  const requestedProjectId = projectId.value;
  const requestedModelId = modelId.value;
  const requestId = ++loadRequestId;
  model.value = null;
  revisions.value = [];
  selectedRevisionId.value = null;
  modelError.value = '';
  if (!workspace || workspace.projectId !== requestedProjectId
    || !context.value || !validModelId.value) return;
  if (!hasProjectPermission(context.value.permissions, 'BIM', 'VIEW')) {
    modelState.value = 'forbidden';
    return;
  }

  modelState.value = 'loading';
  try {
    const [nextModel, nextRevisions] = await Promise.all([
      getProjectModel(workspace, requestedModelId),
      listModelVersions(workspace, requestedModelId)
    ]);
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId
      || modelId.value !== requestedModelId) return;
    if (nextModel.modelId !== requestedModelId) {
      expireCurrentWorkspace('服务返回的模型与当前路径不一致，请重新进入。');
      return;
    }
    model.value = nextModel;
    revisions.value = [...nextRevisions].sort((left, right) => right.revisionNo - left.revisionNo);
    const currentReady = revisions.value.find(
      (revision) => revision.revisionId === nextModel.currentReadyRevisionId
        && revision.status === 'READY'
    );
    selectedRevisionId.value = currentReady?.revisionId ?? null;
    if (selectedRevisionId.value === null) {
      selectedRevisionId.value = revisions.value[0]?.revisionId ?? null;
    }
    modelState.value = 'ready';
  } catch (error) {
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId) return;
    if (await handleWorkspaceFailure(error, retriedAfterRecovery)) return;
    modelError.value = friendlyCollaborationError(error);
    modelState.value = 'error';
  }
}

function selectRevision(revision: CollaborationModelRevision): void {
  selectedRevisionId.value = revision.revisionId;
}

async function handleWorkspaceFailure(
  error: unknown,
  retriedAfterRecovery: boolean
): Promise<boolean> {
  if (!isWorkspaceSessionInvalid(error)) return false;
  const recovered = await recoverWorkspaceSession(error, friendlyCollaborationError(error));
  if (recovered && !retriedAfterRecovery && pageState.value === 'ready') {
    await loadModel(true);
    return true;
  }
  return pageState.value === 'expired';
}

function expireCurrentWorkspace(message: string): void {
  clearActiveProjectSession(window.sessionStorage);
  workspaceSession.value = null;
  context.value = null;
  model.value = null;
  revisions.value = [];
  errorMessage.value = message;
  pageState.value = 'expired';
}

async function reloadPage(): Promise<void> {
  if (pageState.value !== 'ready') {
    await loadWorkspace();
    return;
  }
  await loadModel();
}
</script>

<style scoped>
.model-detail {
  min-width: 0;
}

.model-preview-disabled {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 14px;
  margin-bottom: 18px;
  padding: 24px;
}

.model-preview-disabled h2,
.model-version-readonly h2 {
  font-size: 20px;
  margin: 0;
}

.model-preview-disabled > p:last-child {
  color: var(--zy-muted);
  margin: 10px 0 0;
}

.model-detail__grid {
  align-items: start;
  display: grid;
  gap: 18px;
  grid-template-columns: minmax(0, 1.1fr) minmax(300px, 0.9fr);
}

.model-version-readonly {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 14px;
  padding: 22px;
}

.model-version-readonly dl {
  display: grid;
  gap: 12px;
  margin: 18px 0 0;
}

.model-version-readonly dt {
  color: var(--zy-muted);
  font-size: 12px;
}

.model-version-readonly dd {
  margin: 4px 0 0;
  overflow-wrap: anywhere;
}

@media (max-width: 900px) {
  .model-detail__grid { grid-template-columns: minmax(0, 1fr); }
}

@media (max-width: 640px) {
  .model-preview-disabled { border-radius: 10px; margin-bottom: 12px; padding: 18px 16px; }
  .model-detail__grid { gap: 12px; }
  .model-version-readonly { border-radius: 10px; padding: 18px 16px; }
}
</style>

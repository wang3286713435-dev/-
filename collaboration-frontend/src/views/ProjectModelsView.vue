<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="bimReady"
  >
    <section
      class="workspace-view project-models-view"
      :aria-busy="pageState === 'loading' || modelsState === 'loading'"
    >
      <header class="page-heading">
        <div>
          <p class="eyebrow">当前项目</p>
          <h1>模型协同</h1>
          <p>查看当前可用版本，新增模型或上传新版本。</p>
        </div>
        <div v-if="modelsState === 'ready'" class="page-heading__actions">
          <button
            class="secondary-button"
            type="button"
            :disabled="Boolean(uploadIntent)"
            @click="loadProjectModels"
          >
            刷新模型
          </button>
          <button
            v-if="canCreateModels"
            ref="newModelTrigger"
            class="primary-button"
            type="button"
            :disabled="Boolean(uploadIntent)"
            @click="openNewModel"
          >
            新增模型
          </button>
        </div>
      </header>

      <div
        v-if="pageState === 'loading' || modelsState === 'loading'"
        class="models-skeleton"
        role="status"
        aria-live="polite"
      >
        <span v-for="index in 3" :key="index" aria-hidden="true" />
        <p class="sr-only">正在读取项目模型…</p>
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

      <div v-else-if="modelsState === 'forbidden'" class="inline-state inline-state--bordered" role="status">
        <h2>模型协同不可访问</h2>
        <p>当前角色没有查看该项目模型的权限。</p>
        <RouterLink class="primary-button" :to="{ name: 'project-overview', params: { projectId } }">
          返回项目概览
        </RouterLink>
      </div>

      <div v-else-if="modelsState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目模型加载失败</h2>
        <p>{{ modelsError }}</p>
        <button class="primary-button" type="button" @click="loadProjectModels">重新加载</button>
      </div>

      <template v-else-if="modelsState === 'ready'">
        <p
          v-if="uploadFeedback"
          class="models-feedback"
          role="status"
          aria-live="polite"
        >
          {{ uploadFeedback }}
        </p>

        <ModelFilters
          v-model:keyword="keyword"
          v-model:archive-filter="archiveFilter"
          :result-count="filteredModels.length"
        />

        <ModelList
          :models="filteredModels"
          :project-id="projectId"
          :node-labels="nodeLabels"
          :can-create="canCreateModels"
          :can-upload-version="canUploadVersions"
          :has-filters="hasFilters"
          :busy="Boolean(uploadIntent)"
          @upload-version="openVersionUpload"
          @create-model="openNewModel"
          @clear-filters="clearFilters"
        />
      </template>
    </section>

    <ModelUploadDialog
      v-if="uploadIntent && workspaceSession"
      :key="`${uploadIntent.mode}-${uploadIntent.targetModel?.modelId ?? 'new'}`"
      :workspace="workspaceSession"
      :mode="uploadIntent.mode"
      :target-model="uploadIntent.targetModel"
      :engineering-nodes="engineeringTree"
      @close="closeUploadDialog"
      @completed="handleUploadCompleted"
      @request-error="handleUploadRequestError"
    />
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
import { listProjectEngineeringTree } from '@/api/engineeringTree';
import { listProjectModels } from '@/api/models';
import ModelFilters from '@/components/models/ModelFilters.vue';
import ModelList from '@/components/models/ModelList.vue';
import ModelUploadDialog from '@/components/models/ModelUploadDialog.vue';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { hasProjectPermission } from '@/lib/project-roles';
import {
  activeProjectSessionWasReplaced,
  clearActiveProjectSession,
  isWorkspaceSessionInvalid
} from '@/lib/session';
import type { CollaborationModelSummary, FinalizedModelUpload } from '@/types/assets';
import type { CollaborationProjectSession } from '@/types/collaboration';
import type { CollaborationEngineeringNode } from '@/types/engineering';

type ModelsPageState = 'idle' | 'loading' | 'ready' | 'forbidden' | 'error';
type ModelArchiveFilter = 'active' | 'archived' | 'all';
type UploadIntent =
  | { mode: 'new'; targetModel: null }
  | { mode: 'version'; targetModel: CollaborationModelSummary };

const {
  projectId,
  validProjectId,
  pageState,
  workspaceSession,
  context,
  errorMessage,
  loadWorkspace
} = useProjectWorkspace();

const modelsState = ref<ModelsPageState>('idle');
const models = ref<CollaborationModelSummary[]>([]);
const engineeringTree = ref<CollaborationEngineeringNode[]>([]);
const modelsError = ref('');
const uploadFeedback = ref('');
const keyword = ref('');
const archiveFilter = ref<ModelArchiveFilter>('active');
const uploadIntent = ref<UploadIntent | null>(null);
const newModelTrigger = ref<HTMLButtonElement | null>(null);
let loadRequestId = 0;

const canViewModels = computed(() =>
  hasProjectPermission(context.value?.permissions, 'BIM', 'VIEW')
);
const canCreateModels = computed(() =>
  hasProjectPermission(context.value?.permissions, 'BIM', 'CREATE')
);
const canUploadVersions = computed(() =>
  hasProjectPermission(context.value?.permissions, 'BIM', 'UPLOAD_VERSION')
);
const bimReady = computed(() => Boolean(
  context.value?.readyModels?.length
  || context.value?.defaultViewerJobId
  || models.value.some((model) => !model.archived && model.currentReadyRevisionId != null)
));
const hasFilters = computed(() => Boolean(keyword.value.trim()) || archiveFilter.value !== 'active');
const filteredModels = computed(() => {
  const normalizedKeyword = keyword.value.trim().toLocaleLowerCase('zh-CN');
  return models.value.filter((model) => {
    const matchesKeyword = !normalizedKeyword
      || model.modelName.toLocaleLowerCase('zh-CN').includes(normalizedKeyword);
    const matchesArchive = archiveFilter.value === 'all'
      || (archiveFilter.value === 'archived' ? model.archived : !model.archived);
    return matchesKeyword && matchesArchive;
  });
});
const nodeLabels = computed(() => collectNodeLabels(engineeringTree.value));

watch(
  () => [pageState.value, workspaceSession.value?.token, context.value?.projectId] as const,
  () => {
    uploadIntent.value = null;
    uploadFeedback.value = '';
    if (pageState.value === 'ready') {
      void loadProjectModels();
      return;
    }
    models.value = [];
    engineeringTree.value = [];
    modelsState.value = 'idle';
  },
  { immediate: true }
);

onBeforeUnmount(() => {
  loadRequestId += 1;
});

async function loadProjectModels(): Promise<void> {
  const session = workspaceSession.value;
  const requestedProjectId = projectId.value;
  const requestId = ++loadRequestId;
  modelsError.value = '';
  uploadFeedback.value = '';
  if (!session || session.projectId !== requestedProjectId || !context.value) return;

  if (!canViewModels.value) {
    models.value = [];
    engineeringTree.value = [];
    modelsState.value = 'forbidden';
    return;
  }

  modelsState.value = 'loading';
  try {
    const [nextModels, nextEngineeringTree] = await Promise.all([
      listProjectModels(session),
      listProjectEngineeringTree(session)
    ]);
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId) return;
    if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
      await loadWorkspace();
      return;
    }
    models.value = nextModels;
    engineeringTree.value = nextEngineeringTree;
    modelsState.value = 'ready';
  } catch (error) {
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId) return;
    if (handleWorkspaceFailure(error, session)) return;
    modelsError.value = friendlyCollaborationError(error);
    modelsState.value = 'error';
  }
}

function openNewModel(): void {
  if (!canCreateModels.value || uploadIntent.value) return;
  uploadFeedback.value = '';
  uploadIntent.value = { mode: 'new', targetModel: null };
}

function openVersionUpload(model: CollaborationModelSummary): void {
  if (!canUploadVersions.value || model.archived || uploadIntent.value) return;
  uploadFeedback.value = '';
  uploadIntent.value = { mode: 'version', targetModel: model };
}

function closeUploadDialog(): void {
  uploadIntent.value = null;
}

function handleUploadCompleted(result: FinalizedModelUpload): void {
  const completedMode = uploadIntent.value?.mode;
  void refreshAfterUpload(completedMode, result);
}

async function refreshAfterUpload(
  completedMode: UploadIntent['mode'] | undefined,
  result: FinalizedModelUpload
): Promise<void> {
  await loadProjectModels();
  if (modelsState.value !== 'ready') return;
  const createdModelExists = models.value.some((model) => model.modelId === result.modelId);
  uploadFeedback.value = completedMode === 'new'
    ? (createdModelExists ? '新模型已创建，V1 正在处理。' : '新模型已提交，列表同步中。')
    : '新版本已创建，当前可用版本会保留到处理成功。';
}

function handleUploadRequestError(error: unknown): void {
  const session = workspaceSession.value;
  if (!session || !isWorkspaceSessionInvalid(error)) return;
  uploadIntent.value = null;
  handleWorkspaceFailure(error, session);
}

function handleWorkspaceFailure(
  error: unknown,
  session: CollaborationProjectSession
): boolean {
  if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
    void loadWorkspace();
    return true;
  }
  if (!isWorkspaceSessionInvalid(error)) return false;
  expireCurrentWorkspace(session, friendlyCollaborationError(error));
  return true;
}

function expireCurrentWorkspace(
  session: CollaborationProjectSession,
  message: string
): void {
  if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
    void loadWorkspace();
    return;
  }
  clearActiveProjectSession(window.sessionStorage);
  workspaceSession.value = null;
  context.value = null;
  models.value = [];
  engineeringTree.value = [];
  uploadIntent.value = null;
  modelsState.value = 'idle';
  errorMessage.value = message;
  pageState.value = 'expired';
}

function clearFilters(): void {
  keyword.value = '';
  archiveFilter.value = 'active';
}

function collectNodeLabels(nodes: CollaborationEngineeringNode[]): Record<number, string> {
  const labels: Record<number, string> = {};
  const visit = (node: CollaborationEngineeringNode): void => {
    if (node.code.toUpperCase() !== 'ROOT') labels[node.id] = node.pathLabel;
    node.children.forEach(visit);
  };
  nodes.forEach(visit);
  return labels;
}
</script>

<style scoped>
.project-models-view {
  min-width: 0;
}

.models-skeleton {
  display: grid;
  gap: 12px;
}

.models-skeleton span {
  background: #e8eef6;
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  height: 104px;
}

.models-feedback {
  background: #e8f7ef;
  border: 1px solid #b9e2cc;
  border-radius: 8px;
  color: var(--zy-success);
  font-size: 13px;
  line-height: 1.55;
  margin: 0 0 16px;
  padding: 11px 13px;
}

@media (max-width: 640px) {
  .project-models-view .page-heading__actions {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
  }

  .project-models-view .page-heading__actions > button {
    width: 100%;
  }

  .models-skeleton span {
    height: 168px;
  }
}
</style>

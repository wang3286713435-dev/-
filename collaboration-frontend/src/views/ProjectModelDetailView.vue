<template>
  <WorkspaceShell
    v-if="validProjectId && validModelId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="Boolean(model?.currentReadyRevisionId)"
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
        <RouterLink v-if="pageState === 'expired'" class="primary-button" to="/projects">返回项目大厅</RouterLink>
      </section>

      <template v-else-if="model">
        <div class="model-detail__viewer">
          <ModelViewerPanel
            v-if="viewerRevision"
            :key="`revision-${viewerRevision.revisionId}`"
            :revision="viewerRevision"
            :ticket="viewerTicket"
            :loading="viewerLoading"
            :error-message="viewerError"
            @failed="handleViewerFailure"
          />
          <section v-else class="model-viewer-empty" aria-labelledby="model-viewer-empty-title">
            <p class="eyebrow">三维查看</p>
            <h2 id="model-viewer-empty-title">暂无可用三维版本</h2>
            <p>版本处理成功后，可在这里查看模型。</p>
          </section>
        </div>

        <div class="model-detail__grid">
          <ModelVersionTimeline
            :revisions="revisions"
            :selected-revision-id="selectedRevisionId"
            @select="selectRevision"
          />
          <ModelVersionActions
            v-if="selectedRevision"
            :revision="selectedRevision"
            :can-download="canDownload"
            :can-retry="canUploadVersion"
            :busy="actionBusy"
            :feedback="actionFeedback"
            :feedback-tone="actionFeedbackTone"
            :note-save-version="noteSaveVersion"
            @view="openViewer(selectedRevision)"
            @download="downloadRevision(selectedRevision)"
            @retry="retryRevision(selectedRevision)"
            @add-note="appendRevisionNote(selectedRevision, $event)"
          />
        </div>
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
import {
  addModelRevisionNote,
  createModelDownloadTicket,
  createModelViewerTicket,
  getProjectModel,
  listModelVersions,
  retryModelVersionProcessing
} from '@/api/models';
import ModelVersionActions from '@/components/models/ModelVersionActions.vue';
import ModelVersionTimeline from '@/components/models/ModelVersionTimeline.vue';
import ModelViewerPanel from '@/components/models/ModelViewerPanel.vue';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { hasProjectPermission } from '@/lib/project-roles';
import {
  activeProjectSessionWasReplaced,
  clearActiveProjectSession,
  isWorkspaceSessionInvalid
} from '@/lib/session';
import type {
  CollaborationModelRevision,
  CollaborationModelSummary,
  CollaborationViewerAccessTicket
} from '@/types/assets';

type ModelPageState = 'idle' | 'loading' | 'ready' | 'forbidden' | 'error';
type RevisionActionTarget = {
  requestId: number;
  projectId: number;
  modelId: number;
  revisionId: number;
  sessionToken: string;
};

const route = useRoute();
const {
  projectId,
  validProjectId,
  pageState,
  workspaceSession,
  context,
  errorMessage,
  loadWorkspace
} = useProjectWorkspace();

const modelId = computed(() => Number(route.params.modelId));
const validModelId = computed(() => Number.isSafeInteger(modelId.value) && modelId.value > 0);
const modelState = ref<ModelPageState>('idle');
const modelError = ref('');
const model = ref<CollaborationModelSummary | null>(null);
const revisions = ref<CollaborationModelRevision[]>([]);
const selectedRevisionId = ref<number | null>(null);
const viewerRevisionId = ref<number | null>(null);
const viewerTicket = ref<CollaborationViewerAccessTicket | null>(null);
const viewerLoading = ref(false);
const viewerError = ref('');
const actionBusy = ref(false);
const actionFeedback = ref('');
const actionFeedbackTone = ref<'success' | 'error'>('success');
const noteSaveVersion = ref(0);
let loadRequestId = 0;
let viewerRequestId = 0;
let actionRequestId = 0;

const selectedRevision = computed(() => revisions.value.find(
  (revision) => revision.revisionId === selectedRevisionId.value
) ?? null);
const viewerRevision = computed(() => revisions.value.find(
  (revision) => revision.revisionId === viewerRevisionId.value
) ?? null);
const canDownload = computed(() => hasProjectPermission(context.value?.permissions, 'BIM', 'DOWNLOAD'));
const canUploadVersion = computed(() => hasProjectPermission(
  context.value?.permissions,
  'BIM',
  'UPLOAD_VERSION'
));
const isLoading = computed(() => pageState.value === 'loading' || modelState.value === 'loading');
const stateTitle = computed(() => {
  if (isLoading.value) return '正在读取模型版本';
  if (pageState.value === 'expired') return '项目会话已失效';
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
  () => [pageState.value, workspaceSession.value?.token, context.value?.projectId, modelId.value] as const,
  () => {
    if (pageState.value === 'ready') void loadModel();
  },
  { immediate: true }
);

onBeforeUnmount(() => {
  loadRequestId += 1;
  viewerRequestId += 1;
  actionRequestId += 1;
});

async function loadModel(): Promise<void> {
  const session = workspaceSession.value;
  const requestedProjectId = projectId.value;
  const requestedModelId = modelId.value;
  const requestId = ++loadRequestId;
  viewerRequestId += 1;
  actionRequestId += 1;
  actionBusy.value = false;
  model.value = null;
  revisions.value = [];
  selectedRevisionId.value = null;
  viewerRevisionId.value = null;
  viewerTicket.value = null;
  viewerError.value = '';
  modelError.value = '';
  actionFeedback.value = '';
  actionFeedbackTone.value = 'success';
  if (!session || !context.value || !validModelId.value) return;
  if (!hasProjectPermission(context.value.permissions, 'BIM', 'VIEW')) {
    modelState.value = 'forbidden';
    return;
  }

  modelState.value = 'loading';
  try {
    const [nextModel, nextRevisions] = await Promise.all([
      getProjectModel(session, requestedModelId),
      listModelVersions(session, requestedModelId)
    ]);
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId
      || modelId.value !== requestedModelId) return;
    if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
      await loadWorkspace();
      return;
    }
    if (nextModel.modelId !== requestedModelId) {
      expireCurrentWorkspace(session, '服务返回的模型与当前路径不一致，请重新进入。');
      return;
    }
    model.value = nextModel;
    revisions.value = [...nextRevisions].sort((left, right) => right.revisionNo - left.revisionNo);
    const currentReady = revisions.value.find(
      (revision) => revision.revisionId === nextModel.currentReadyRevisionId
        && revision.status === 'READY'
    );
    viewerRevisionId.value = currentReady?.revisionId ?? null;
    selectedRevisionId.value = currentReady?.revisionId ?? null;
    if (selectedRevisionId.value === null) {
      selectedRevisionId.value = revisions.value[0]?.revisionId ?? null;
    }
    modelState.value = 'ready';
    if (currentReady) void openViewer(currentReady);
  } catch (error) {
    if (requestId !== loadRequestId || projectId.value !== requestedProjectId) return;
    if (handleWorkspaceFailure(error, session)) return;
    modelError.value = friendlyCollaborationError(error);
    modelState.value = 'error';
  }
}

function selectRevision(revision: CollaborationModelRevision): void {
  selectedRevisionId.value = revision.revisionId;
  actionRequestId += 1;
  actionBusy.value = false;
  actionFeedback.value = '';
  actionFeedbackTone.value = 'success';
}

async function openViewer(revision: CollaborationModelRevision): Promise<void> {
  if (revision.status !== 'READY') return;
  const session = workspaceSession.value;
  const requestedProjectId = projectId.value;
  const requestedModelId = modelId.value;
  const requestedRevisionId = revision.revisionId;
  const requestedSessionToken = session?.token;
  if (!session) return;
  const requestId = ++viewerRequestId;
  viewerLoading.value = true;
  viewerError.value = '';
  try {
    const ticket = await createModelViewerTicket(
      session,
      requestedModelId,
      requestedRevisionId
    );
    if (requestId !== viewerRequestId || projectId.value !== requestedProjectId
      || modelId.value !== requestedModelId
      || workspaceSession.value?.token !== requestedSessionToken) return;
    if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
      await loadWorkspace();
      return;
    }
    if (ticket.revisionId !== requestedRevisionId) {
      throw new Error('模型会话与选中版本不一致');
    }
    viewerRevisionId.value = requestedRevisionId;
    viewerTicket.value = ticket;
    viewerError.value = '';
  } catch (error) {
    if (requestId !== viewerRequestId) return;
    if (handleWorkspaceFailure(error, session)) return;
    if (viewerRevisionId.value !== requestedRevisionId) {
      actionFeedbackTone.value = 'error';
      actionFeedback.value = friendlyCollaborationError(error);
      return;
    }
    viewerError.value = friendlyCollaborationError(error);
  } finally {
    if (requestId === viewerRequestId) viewerLoading.value = false;
  }
}

async function downloadRevision(revision: CollaborationModelRevision): Promise<void> {
  const session = workspaceSession.value;
  if (!session || actionBusy.value) return;
  const target = beginRevisionAction(revision, session);
  try {
    const ticket = await createModelDownloadTicket(session, target.modelId, target.revisionId);
    if (!isCurrentRevisionAction(target)) return;
    if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
      await loadWorkspace();
      return;
    }
    window.location.assign(`/api/collaboration/asset-content/${encodeURIComponent(ticket.handle)}`);
  } catch (error) {
    if (!isCurrentRevisionAction(target)) return;
    if (handleWorkspaceFailure(error, session)) return;
    actionFeedbackTone.value = 'error';
    actionFeedback.value = friendlyCollaborationError(error);
  } finally {
    if (target.requestId === actionRequestId) actionBusy.value = false;
  }
}

async function retryRevision(revision: CollaborationModelRevision): Promise<void> {
  if (revision.status !== 'FAILED') return;
  const session = workspaceSession.value;
  if (!session || actionBusy.value) return;
  const target = beginRevisionAction(revision, session);
  try {
    const updated = await retryModelVersionProcessing(session, target.modelId, target.revisionId);
    if (!isCurrentRevisionAction(target)) return;
    if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
      await loadWorkspace();
      return;
    }
    if (updated.revisionId !== target.revisionId) throw new Error('服务返回了其他模型版本');
    revisions.value = revisions.value.map((item) => item.revisionId === updated.revisionId ? updated : item);
    selectedRevisionId.value = updated.revisionId;
    actionFeedbackTone.value = 'success';
    actionFeedback.value = '已提交重试，处理完成前仍使用原可用版本。';
  } catch (error) {
    if (!isCurrentRevisionAction(target)) return;
    if (handleWorkspaceFailure(error, session)) return;
    actionFeedbackTone.value = 'error';
    actionFeedback.value = friendlyCollaborationError(error);
  } finally {
    if (target.requestId === actionRequestId) actionBusy.value = false;
  }
}

async function appendRevisionNote(
  revision: CollaborationModelRevision,
  content: string
): Promise<void> {
  const session = workspaceSession.value;
  if (!session || actionBusy.value) return;
  const target = beginRevisionAction(revision, session);
  try {
    await addModelRevisionNote(session, target.modelId, target.revisionId, { content });
    if (!isCurrentRevisionAction(target)) return;
    if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
      await loadWorkspace();
      return;
    }
    actionFeedbackTone.value = 'success';
    actionFeedback.value = '补充说明已保存。';
    noteSaveVersion.value += 1;
  } catch (error) {
    if (!isCurrentRevisionAction(target)) return;
    if (handleWorkspaceFailure(error, session)) return;
    actionFeedbackTone.value = 'error';
    actionFeedback.value = friendlyCollaborationError(error);
  } finally {
    if (target.requestId === actionRequestId) actionBusy.value = false;
  }
}

function beginRevisionAction(
  revision: CollaborationModelRevision,
  session: NonNullable<typeof workspaceSession.value>
): RevisionActionTarget {
  const target = {
    requestId: ++actionRequestId,
    projectId: projectId.value,
    modelId: modelId.value,
    revisionId: revision.revisionId,
    sessionToken: session.token
  };
  actionBusy.value = true;
  actionFeedback.value = '';
  actionFeedbackTone.value = 'success';
  return target;
}

function isCurrentRevisionAction(target: RevisionActionTarget): boolean {
  return target.requestId === actionRequestId
    && target.projectId === projectId.value
    && target.modelId === modelId.value
    && target.revisionId === selectedRevisionId.value
    && target.sessionToken === workspaceSession.value?.token;
}

function handleWorkspaceFailure(
  error: unknown,
  session: NonNullable<typeof workspaceSession.value>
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
  model.value = null;
  revisions.value = [];
  errorMessage.value = message;
  pageState.value = 'expired';
}

function handleViewerFailure(revisionId: number, message: string): void {
  if (revisionId !== viewerRevisionId.value || viewerLoading.value) return;
  viewerError.value = message;
  viewerTicket.value = null;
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

.model-detail__viewer {
  margin-bottom: 18px;
  min-width: 0;
}

.model-viewer-empty {
  align-content: center;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 14px;
  display: grid;
  justify-items: center;
  min-height: 420px;
  padding: 32px;
  text-align: center;
}

.model-viewer-empty h2 {
  font-size: 20px;
  margin: 0;
}

.model-viewer-empty > p:last-child {
  color: var(--zy-muted);
  margin: 10px 0 0;
}

.model-detail__grid {
  align-items: start;
  display: grid;
  gap: 18px;
  grid-template-columns: minmax(0, 1.1fr) minmax(300px, 0.9fr);
}

@media (max-width: 900px) {
  .model-detail__grid { grid-template-columns: minmax(0, 1fr); }
}

@media (max-width: 640px) {
  .model-detail__viewer { margin-bottom: 12px; }
  .model-detail__grid { gap: 12px; }
  .model-viewer-empty { border-radius: 10px; min-height: 300px; padding: 24px 16px; }
}
</style>

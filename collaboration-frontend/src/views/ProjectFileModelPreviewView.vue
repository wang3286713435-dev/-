<template>
  <main class="file-model-preview-page">
    <header class="file-model-preview-bar">
      <button class="secondary-button" type="button" @click="returnToSource">
        ← {{ returnLabel }}
      </button>
      <div>
        <p class="eyebrow">IFC 轻量化预览</p>
        <h1>{{ previewTitle }}</h1>
      </div>
      <span class="file-model-preview-state" :data-state="displayState">
        <i aria-hidden="true" />{{ stateLabel }}
      </span>
    </header>

    <section
      v-if="pageState !== 'ready' || !canViewModel || !controller.result || controller.error"
      class="file-model-preview-feedback"
      :role="controller.error || pageState === 'error' ? 'alert' : 'status'"
      aria-live="polite"
    >
      <div v-if="isLoading" class="spinner spinner--blue" aria-hidden="true" />
      <div v-else class="file-model-preview-feedback__icon" aria-hidden="true">!</div>
      <h2>{{ stateTitle }}</h2>
      <p>{{ stateMessage }}</p>
      <div class="file-model-preview-actions">
        <button
          v-if="controller.error && !versionChanged && pageState === 'ready' && canViewModel"
          class="primary-button"
          type="button"
          @click="openPreview"
        >重新检查</button>
        <button class="secondary-button" type="button" @click="returnToSource">
          {{ returnLabel }}
        </button>
      </div>
    </section>

    <BimLwV2Viewer
      v-else-if="controller.result.state === 'READY' && controller.result.viewerLaunch && workspaceSession"
      class="file-model-preview-viewer"
      :workspace="workspaceSession"
      :initial-launch="controller.result.viewerLaunch"
      :reissue-launch="reissueViewerLaunch"
      :title="previewTitle"
      presentation="FULLSCREEN"
    />

    <section
      v-else
      class="file-model-preview-feedback"
      :class="{ 'is-processing': isProcessing }"
      role="status"
      aria-live="polite"
    >
      <div v-if="controller.busy && !isProcessing" class="spinner spinner--blue" aria-hidden="true" />
      <div v-else-if="!isProcessing" class="file-model-preview-feedback__icon" aria-hidden="true">!</div>
      <h2>{{ stateTitle }}</h2>
      <p>{{ stateMessage }}</p>
      <BimProgressStrip
        v-if="isProcessing && controller.result"
        :progress="controller.result"
      />
      <p v-if="isProcessing" class="file-model-preview-note">
        可以返回文件目录继续工作；转换任务会在后台保留。
      </p>
      <div class="file-model-preview-actions">
        <RouterLink
          v-if="isProcessing || controller.result.state === 'WORKER_UNAVAILABLE'"
          class="secondary-button"
          :to="{ name: 'project-models', params: { projectId } }"
        >查看项目队列</RouterLink>
        <button
          v-if="canRetry"
          class="primary-button"
          type="button"
          :disabled="controller.busy"
          @click="controller.retry()"
        >{{ controller.busy ? '正在提交…' : '重新轻量化' }}</button>
        <button class="secondary-button" type="button" @click="returnToSource">
          {{ returnLabel }}
        </button>
      </div>
    </section>
  </main>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, shallowReactive, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import type { ViewerLaunch } from '@zhuoyu/platform-contracts';

import {
  openFileModelPreview,
  readFileModelPreviewStatus,
  retryFileModelPreview
} from '@/api/file-model-preview';
import { ApiError } from '@/lib/api';
import { friendlyCollaborationError } from '@/api/collaboration';
import BimProgressStrip from '@/components/models/BimProgressStrip.vue';
import BimLwV2Viewer from '@/components/models/BimLwV2Viewer.vue';
import { FileModelPreviewController } from '@/components/models/file-model-preview-controller';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { hasProjectPermission } from '@/lib/project-roles';
import {
  clearActiveProjectSession,
  isWorkspaceSessionInvalid
} from '@/lib/session';
import { readFileModelPreviewReturnState } from '@/components/files/file-model-preview-return-state';

const route = useRoute();
const router = useRouter();
const {
  projectId,
  validProjectId,
  pageState,
  workspaceSession,
  context,
  errorMessage
} = useProjectWorkspace();
const controller = shallowReactive(new FileModelPreviewController({
  open: (workspace, file, revision) => openFileModelPreview(workspace, file, undefined, revision),
  status: (workspace, file, revision) => readFileModelPreviewStatus(workspace, file, undefined, revision),
  retry: (workspace, file, revision, job) => retryFileModelPreview(workspace, file, undefined, revision, job)
}));
const fileId = computed(() => String(route.params.fileId ?? '').trim());
const routeRevision = computed(() => route.query.expectedSourceRevisionId);
const validFileId = computed(() => fileId.value.length > 0
  && (routeRevision.value === undefined || typeof routeRevision.value === 'string' && !!routeRevision.value.trim()));
const expectedSourceRevisionId = computed(() => typeof routeRevision.value === 'string' ? routeRevision.value : undefined);
const versionChanged = computed(() => controller.error instanceof ApiError && controller.error.code === 'BIM_LW_SOURCE_CHANGED');
const canViewModel = computed(() =>
  hasProjectPermission(context.value?.permissions, 'BIM', 'VIEW')
);
const isProcessing = computed(() =>
  controller.result?.state === 'QUEUED' || controller.result?.state === 'RUNNING'
);
const isLoading = computed(() =>
  pageState.value === 'loading' || controller.busy
);
const canRetry = computed(() =>
  controller.result?.state === 'FAILED'
  && Boolean(controller.result.jobId && controller.result.sourceRevisionId)
  && controller.result.allowedActions.includes('RETRY_LIGHTWEIGHT')
);
const returnState = computed(() =>
  readFileModelPreviewReturnState(
    window.sessionStorage,
    projectId.value
  )
);
const fromDashboard = computed(() => route.query.from === 'models');
const returnLabel = computed(() =>
  fromDashboard.value ? '返回轻量化模型' : '返回文件目录'
);
const previewTitle = computed(() =>
  returnState.value?.fileId === fileId.value ? returnState.value.fileName : '当前 IFC 模型'
);
const displayState = computed(() => controller.result?.state ?? pageState.value);
const stateLabel = computed(() => ({
  WORKER_UNAVAILABLE: '等待转换服务',
  READY: '可预览',
  QUEUED: '等待轻量化',
  RUNNING: '正在轻量化',
  FAILED: '轻量化失败',
  SOURCE_NOT_READY: '源文件未就绪',
  UNSUPPORTED: '暂不支持',
  QUEUE_PAUSED: '队列已暂停'
} as Record<string, string>)[controller.result?.state ?? '']
  ?? (isLoading.value ? '正在确认' : '不可用'));
const stateTitle = computed(() => {
  if (!validProjectId.value || !validFileId.value) return '模型地址无效';
  if (pageState.value === 'expired') return '项目会话已失效';
  if (pageState.value === 'error') return '项目加载失败';
  if (!canViewModel.value && pageState.value === 'ready') return '没有模型查看权限';
  if (versionChanged.value) return '文件版本已变化';
  if (controller.error) return '模型预览暂时无法访问';
  return ({
    WORKER_UNAVAILABLE: '正在等待可用的转换服务',
    READY: '正在打开模型',
    QUEUED: '模型已加入轻量化队列',
    RUNNING: '模型正在生成轻量化包',
    FAILED: '模型轻量化失败',
    SOURCE_NOT_READY: '模型源文件尚未就绪',
    UNSUPPORTED: '当前文件暂不支持轻量化',
    QUEUE_PAUSED: '轻量化提交当前暂停'
  } as Record<string, string>)[controller.result?.state ?? '']
    ?? '正在确认模型状态';
});
const stateMessage = computed(() => {
  if (pageState.value !== 'ready') return errorMessage.value || '正在读取项目权限。';
  if (!canViewModel.value) return '当前角色没有查看 BIM 轻量化模型的权限。';
  if (versionChanged.value) return '请返回文件目录，刷新后重新选择要打开的版本。';
  if (controller.error) return friendlyCollaborationError(controller.error);
  if (controller.result?.state === 'FAILED') {
    return controller.result.failureSummary || '转换任务失败，请由有权限的员工明确重试。';
  }
  return ({
    WORKER_UNAVAILABLE: '当前没有可用的转换服务。页面会自动检查状态。',
    QUEUED: '任务已安全登记，等待可用的轻量化 Worker 领取。',
    RUNNING: 'Worker 正在转换当前精确文件版本，完成后页面会自动进入 Viewer。',
    SOURCE_NOT_READY: '当前版本尚未完成对象化，平台不会提交不完整的源文件。',
    UNSUPPORTED: '只有已对象化并通过校验的 IFC 模型可以进入本预览流程。',
    QUEUE_PAUSED: '平台当前关闭了新任务提交，已有 READY 模型不受影响。'
  } as Record<string, string>)[controller.result?.state ?? '']
    ?? '正在核对当前模型版本和轻量化产物。';
});

watch(
  () => [pageState.value, workspaceSession.value?.projectId, fileId.value, routeRevision.value, canViewModel.value] as const,
  () => {
    controller.dispose();
    if (pageState.value === 'ready') void openPreview();
  },
  { immediate: true }
);

watch(
  () => controller.error,
  (error) => {
    if (!error || !isWorkspaceSessionInvalid(error)) return;
    clearActiveProjectSession(window.sessionStorage);
    controller.dispose();
    workspaceSession.value = null;
    context.value = null;
    errorMessage.value = friendlyCollaborationError(error);
    pageState.value = 'expired';
  }
);

onMounted(() => {
  document.addEventListener('visibilitychange', handleVisibilityChange);
  controller.setVisible(document.visibilityState !== 'hidden');
});

onBeforeUnmount(() => {
  document.removeEventListener('visibilitychange', handleVisibilityChange);
  controller.dispose();
});

async function openPreview(): Promise<void> {
  const workspace = workspaceSession.value;
  if (!workspace || !validFileId.value || !canViewModel.value) return;
  await controller.open(workspace, fileId.value, expectedSourceRevisionId.value ?? controller.sourceRevisionId);
}

async function reissueViewerLaunch(): Promise<ViewerLaunch> {
  const workspace = workspaceSession.value;
  if (!workspace || !validFileId.value || !canViewModel.value) {
    throw new Error('模型预览身份不完整');
  }
  const opened = controller.result;
  if (!opened?.sourceRevisionId || !opened.viewerLaunch) throw new Error('当前模型版本不可用');
  const result = await openFileModelPreview(workspace, fileId.value, undefined, opened.sourceRevisionId);
  if (result.state !== 'READY' || !result.viewerLaunch) {
    throw new Error('当前模型尚未具备可用的 Viewer 会话');
  }
  if (controller.result !== opened || result.modelId !== opened.modelId || result.revisionId !== opened.revisionId
    || result.viewerLaunch.artifactSetDigest !== opened.viewerLaunch.artifactSetDigest) {
    throw new Error('模型版本已变化，请返回目录重新选择。');
  }
  return result.viewerLaunch;
}

function handleVisibilityChange(): void {
  controller.setVisible(document.visibilityState !== 'hidden');
}

function returnToSource(): void {
  if (fromDashboard.value) {
    void router.replace({ name: 'project-models', params: { projectId: projectId.value } });
    return;
  }
  if (returnState.value && window.history.length > 1) {
    router.back();
    return;
  }
  void router.replace({ name: 'project-files', params: { projectId: projectId.value } });
}
</script>

<style scoped>
.file-model-preview-page {
  background: #e8eef5;
  display: grid;
  grid-template-rows: auto minmax(0, 1fr);
  height: 100dvh;
  min-height: 520px;
  overflow: hidden;
}

.file-model-preview-bar {
  align-items: center;
  background: var(--zy-surface);
  border-bottom: 1px solid var(--zy-line);
  display: grid;
  gap: 16px;
  grid-template-columns: auto minmax(0, 1fr) auto;
  min-height: 64px;
  padding: 10px 18px;
  position: relative;
  z-index: 2;
}

.file-model-preview-bar h1 { font-size: 18px; line-height: 1.3; margin: 0; }
.file-model-preview-bar .eyebrow { margin: 0 0 2px; }
.file-model-preview-state {
  align-items: center;
  color: var(--zy-muted);
  display: inline-flex;
  font-size: 13px;
  gap: 7px;
}
.file-model-preview-state i {
  background: #64748b;
  border-radius: 50%;
  height: 8px;
  width: 8px;
}
.file-model-preview-state[data-state='READY'] i { background: #16835a; }
.file-model-preview-state[data-state='QUEUED'] i,
.file-model-preview-state[data-state='RUNNING'] i { background: var(--zy-blue); }
.file-model-preview-state[data-state='FAILED'] i { background: #c2413a; }
.file-model-preview-viewer { height: 100%; min-height: 0; }
.file-model-preview-feedback {
  align-items: center;
  align-self: center;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  justify-self: center;
  max-width: 560px;
  padding: 32px;
  text-align: center;
  width: calc(100% - 32px);
}
.file-model-preview-feedback h2,
.file-model-preview-feedback p { margin: 0; }
.file-model-preview-feedback p { color: var(--zy-muted); line-height: 1.65; }
.file-model-preview-feedback__icon {
  align-items: center;
  background: #f1f5f9;
  border-radius: 50%;
  color: #475569;
  display: flex;
  font-weight: 700;
  height: 42px;
  justify-content: center;
  width: 42px;
}
.file-model-preview-note { font-size: 13px; }
.file-model-preview-actions { display: flex; flex-wrap: wrap; gap: 10px; justify-content: center; }

@media (max-width: 640px) {
  .file-model-preview-bar {
    gap: 10px;
    grid-template-columns: auto minmax(0, 1fr);
    padding: 8px 10px;
  }
  .file-model-preview-bar .secondary-button { min-height: 44px; }
  .file-model-preview-state { display: none; }
  .file-model-preview-feedback { border-radius: 0; }
}
</style>

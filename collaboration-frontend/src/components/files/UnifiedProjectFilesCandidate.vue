<template>
  <div v-if="detail.failedOfficePreview.value" class="office-preview-retry" role="status">
    <span>此版本的 Office 预览生成失败。</span>
    <button
      type="button"
      :disabled="Boolean(detail.actionKey.value) || detail.versionBusy.value"
      @click="detail.retryOfficePreview"
    >
      重新生成预览
    </button>
  </div>
  <p v-if="uploadStatus" class="workspace-drop-upload-status" role="status">{{ uploadStatus }}</p>

  <FileManagerWorkspace
    :workspace="workspace"
    :page="browser.controller.page"
    :query="browser.controller.query"
    :keyword-draft="browser.keywordDraft.value"
    :tree="browser.controller.tree"
    :selected-file="detail.selectedFile.value"
    :thumbnail-src="detail.thumbnailSrc.value"
    :thumbnail-loading="detail.thumbnailLoading.value"
    :selected-key="detail.selectedKey.value"
    :action-key="detail.actionKey.value"
    :download-preparing="detail.isDownloadPreparing"
    :version-preview-revision="detail.versionPreviewRevision.value"
    :expanded-directory-ids="browser.controller.expandedDirectoryIds"
    :loading-directory-ids="browser.controller.loadingDirectoryIds"
    :can-back="browser.controller.canBack"
    :can-forward="browser.controller.canForward"
    :loading="browser.controller.loading"
    :error-message="browser.browserError.value"
    :status-message="highlightGuideMessage || detail.filePreviewStatus.value || detail.versionPreviewStatus.value || detail.downloadStatusMessage.value"
    :directory-drawer-open="browser.directoryDrawerOpen.value"
    :detail-drawer-open="detail.detailDrawerOpen.value"
    :can-create-directory="browser.canCreateDirectory.value"
    :can-upload="browser.canUpload.value"
    :can-select="commands.canSelect.value"
    :selection-mode="commands.selectionMode.value"
    :selected-keys="commands.selectedKeys.value"
    :selection-actions="commands.selectionActions.value"
    :batch-busy="commands.batchBusy.value"
    :version-page="detail.versionPage.value"
    :version-loading="detail.versionLoading.value"
    :version-busy="detail.versionBusy.value || detail.versionUploadController.running"
    :version-upload-state="detail.versionUploadController.state"
    :version-upload-progress="detail.versionUploadController.progress"
    :version-error-message="detail.versionError.value"
    :model-preview-enabled="modelPreviewEnabled"
    :temporary-lightweight-enabled="tempLightweight.enabled.value"
    :temporary-model-version-enabled="temporaryModelVersionEnabled"
    :highlighted-file-id="highlightedFileId"
    @update:keyword-draft="browser.keywordDraft.value = $event"
    @update:file-kind="browser.fileKind.value = $event"
    @update:page-size="browser.run(() => browser.controller.setPageSize($event))"
    @search="browser.runSearch"
    @refresh="browser.run(() => browser.controller.loadPage())"
    @open-directory-drawer="browser.directoryDrawerOpen.value = true"
    @close-directory-drawer="browser.directoryDrawerOpen.value = false"
    @close-detail="detail.closeDetail"
    @thumbnail-error="detail.clearThumbnail"
    @back="browser.run(() => browser.controller.back())"
    @forward="browser.run(() => browser.controller.forward())"
    @navigate-breadcrumb="browser.run(() => browser.controller.navigateBreadcrumb($event))"
    @expand-directory="browser.run(() => browser.controller.toggleDirectory($event.directoryId))"
    @open-tree-directory="browser.openTreeDirectory"
    @open-page-directory="browser.openPageDirectory"
    @open-root="browser.openRoot"
    @select-file="browser.revealAndSelectFile"
    @preview="detail.previewFile"
    @open-model-preview="openModelPreview"
    @start-temporary-lightweight="tempLightweight.openDialog"
    @update-version="promptUpdateFileVersion"
    @download="detail.downloadFile"
    @create-directory="commands.openCreateDirectory"
    @upload-files="enqueuePickedFiles"
    @drop-files="enqueueDroppedFiles"
    @drop-rejected="rejectUpload"
    @open-trash="commands.openTrash"
    @manage="commands.openCommand"
    @page="browser.changePage"
    @toggle-selection-mode="commands.toggleSelectionMode"
    @toggle-resource-selection="commands.toggleResourceSelection"
    @select-page="commands.selectCurrentPage"
    @clear-selection="commands.clearBatchSelection"
    @batch="commands.openBatchCommand"
    @upload-version="detail.uploadVersion"
    @preview-version="detail.previewVersion"
    @download-version="detail.downloadVersion"
    @switch-version="detail.switchVersion"
  />

  <FileCommandDialog
    v-if="commands.commandAction.value"
    :action="commands.commandAction.value"
    :resource="commands.commandResource.value"
    :tree="browser.controller.tree"
    :expanded-directory-ids="browser.controller.expandedDirectoryIds"
    :loading-directory-ids="browser.controller.loadingDirectoryIds"
    :target-directory-id="commands.commandTargetDirectoryId.value"
    :target-directory-name="commands.commandTargetDirectoryName.value"
    :busy="commands.commandBusy.value"
    :error-message="commands.commandError.value"
    @close="commands.closeCommand"
    @submit="commands.executeCommand"
    @select-target="commands.selectCommandTarget"
    @expand-directory="browser.run(() => browser.controller.toggleDirectory($event.directoryId))"
  />

  <FileTrashDrawer
    v-if="commands.trashOpen.value"
    :items="commands.trashItems.value"
    :loading="commands.trashLoading.value"
    :has-more="commands.trashHasMore.value"
    :busy-key="commands.trashBusyKey.value"
    :error-message="commands.trashError.value"
    @close="commands.trashOpen.value = false"
    @refresh="commands.loadTrash(true)"
    @load-more="commands.loadTrash(false)"
    @restore="commands.restoreTrashEntry"
  />

  <FileBatchCommandDialog
    v-if="commands.batchAction.value"
    :action="commands.batchAction.value"
    :selected-count="commands.selectedKeys.value.length"
    :tree="browser.controller.tree"
    :expanded-directory-ids="browser.controller.expandedDirectoryIds"
    :loading-directory-ids="browser.controller.loadingDirectoryIds"
    :target-directory-id="commands.batchTargetDirectoryId.value"
    :target-directory-name="commands.batchTargetDirectoryName.value"
    :busy="commands.batchBusy.value"
    :error-message="commands.batchError.value"
    @close="commands.closeBatchCommand"
    @submit="commands.executeBatchCommand"
    @select-target="commands.selectBatchTarget"
    @expand-directory="browser.run(() => browser.controller.toggleDirectory($event.directoryId))"
  />

  <FileBatchResultDialog
    v-if="commands.batchResult.value"
    :result="commands.batchResult.value"
    @close="commands.batchResult.value = null"
  />

  <TemporaryModelLightweightDialog
    v-if="tempLightweight.target.value"
    :file-name="tempLightweight.target.value.fileName"
    :version-label="tempLightweight.target.value.versionLabel"
    mode="create"
    :submitting="tempLightweight.submitting.value"
    :error-message="tempLightweight.errorMessage.value"
    @close="tempLightweight.closeDialog"
    @confirm="tempLightweight.submit"
  />
  <input
    ref="quickVersionInputRef"
    type="file"
    hidden
    @change="onQuickVersionFileSelected"
  />
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import type { UnifiedFileFileTask } from '@zhuoyu/platform-contracts';

import { createUnifiedFileCommandPort } from '@/api/unified-file-command-port';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { FileBrowserFile } from '@/types/file-manager';
import FileBatchCommandDialog from './FileBatchCommandDialog.vue';
import FileBatchResultDialog from './FileBatchResultDialog.vue';
import FileCommandDialog from './FileCommandDialog.vue';
import FileManagerWorkspace from './FileManagerWorkspace.vue';
import FileTrashDrawer from './FileTrashDrawer.vue';
import TemporaryModelLightweightDialog from './TemporaryModelLightweightDialog.vue';
import { useFileBrowserState } from './composables/useFileBrowserState';
import { useFileCommandsAndTrash } from './composables/useFileCommandsAndTrash';
import { useFileDetailAndPreview } from './composables/useFileDetailAndPreview';
import { useTemporaryLightweight } from './composables/useTemporaryLightweight';
import { useProjectTransfers } from './project-transfer-scope';

const props = defineProps<{
  workspace: ActiveCollaborationWorkspace;
  canViewModel: boolean;
  runWorkspaceOperation?: <T>(operation: () => Promise<T>) => Promise<T>;
  originalFileTarget?: { fileId: string; revisionId: string } | null;
  transferDirectoryId?: string | null;
  canAppendVersions?: boolean;
}>();

const emit = defineEmits<{
  sessionInvalid: [message: string];
  openModelPreview: [fileId: string, expectedSourceRevisionId: string, isReady: boolean];
}>();

let active = true;
const uploadStatus = ref('');
const highlightedFileId = ref<string | null>(null);
const highlightGuideMessage = ref<string | null>(null);
const quickVersionInputRef = ref<HTMLInputElement | null>(null);
const quickVersionTarget = ref<FileBrowserFile | null>(null);
let highlightClearTimer: number | null = null;
const transferScope = useProjectTransfers();
const scopedTransfers = computed(() => transferScope?.transfers.value ?? null);
const modelPreviewEnabled = computed(
  () => props.canViewModel && import.meta.env.VITE_ENABLE_BIM_LW_V2_VIEWER === 'true'
);
const commandPort = createUnifiedFileCommandPort(undefined, {
  runOperation: props.runWorkspaceOperation
});

const browser = useFileBrowserState({
  getWorkspace: () => props.workspace,
  commandPort,
  isActive: () => active,
  onSessionInvalid: (message) => emit('sessionInvalid', message),
  onBeforeDirectoryChange: () => {
    clearFileHighlight();
    commands.clearBatchSelection();
    detail.closeDetail();
  },
  onClearBatchSelection: () => commands.clearBatchSelection(),
  onRevealFileDetail: (file) => detail.openFileDetail(file),
  onCloseDetail: () => detail.closeDetail(),
  getOriginalFileTarget: () => props.originalFileTarget,
  getTransferDirectoryId: () => props.transferDirectoryId
});

const detail = useFileDetailAndPreview({
  getWorkspace: () => props.workspace,
  commandPort,
  scopedTransfers,
  isActive: () => active,
  browserError: browser.browserError,
  onSessionInvalid: (message) => emit('sessionInvalid', message),
  onRefreshBrowser: () => browser.controller.refreshAll(),
  getModelUploadGrant: () => tempLightweight.grantFor(props.workspace)
});

const temporaryModelVersionEnabled = computed(() =>
  Boolean(tempLightweight.grantFor(props.workspace))
);

const commands = useFileCommandsAndTrash({
  getWorkspace: () => props.workspace,
  commandPort,
  isActive: () => active,
  getPage: () => browser.controller.page,
  getCurrentDirectoryName: () => browser.currentDirectoryName.value,
  canCreateDirectory: browser.canCreateDirectory,
  accessForDirectory: (directoryId) => browser.controller.accessForDirectory(directoryId),
  onRefreshBrowser: () => browser.controller.refreshAll(),
  onResetDetail: () => detail.closeDetail(),
  onLongTaskCreated: handleLongTaskCreated
});

const tempLightweight = useTemporaryLightweight({
  getWorkspace: () => props.workspace,
  canViewModel: () => props.canViewModel,
  isActive: () => active,
  runWorkspaceOperation: props.runWorkspaceOperation,
  browserError: browser.browserError,
  statusMessage: detail.downloadStatusMessage,
  onSessionInvalid: (message) => emit('sessionInvalid', message)
});

watch(browser.transferUploadDirectory, (directory) => {
  if (transferScope?.directoryBinding) {
    transferScope.directoryBinding.value = {
      directory,
      locateDirectory: browser.locateTransferDirectory,
      highlightFile: highlightConflictFile
    };
  }
}, { immediate: true });

const lastConfirmedUpload = computed(() =>
  scopedTransfers.value?.uploads.notices.filter((notice) => notice.available > 0).at(-1)?.id ?? null
);
watch(lastConfirmedUpload, (value) => {
  if (value && !browser.controller.loading) {
    browser.run(() => browser.controller.refreshAll());
  }
});

watch(
  () => [props.workspace, props.workspace.projectId] as const,
  ([workspace]) => {
    uploadStatus.value = '';
    detail.resetForWorkspace();
    void tempLightweight.resetAndLoadForWorkspace(workspace);
  },
  { immediate: true, flush: 'sync' }
);

watch(
  () => props.workspace.projectId,
  (projectId, previousProjectId) => {
    if (previousProjectId === undefined || projectId === previousProjectId) return;
    commands.resetForProjectSwitch(projectId);
    detail.resetForProjectSwitch();
    void browser.replaceWorkspace(props.workspace);
  }
);

onMounted(() => {
  document.addEventListener('visibilitychange', browser.handleVisibilityChange);
  window.addEventListener('collab:ifc-queue-changed', tempLightweight.onQueueChanged);
  void browser.initialize();
});

onBeforeUnmount(() => {
  active = false;
  clearFileHighlight();
  document.removeEventListener('visibilitychange', browser.handleVisibilityChange);
  window.removeEventListener('collab:ifc-queue-changed', tempLightweight.onQueueChanged);
  if (transferScope?.directoryBinding) transferScope.directoryBinding.value = null;
  tempLightweight.dispose();
  browser.dispose();
  detail.dispose();
  commands.dispose();
});

function handleLongTaskCreated(task: UnifiedFileFileTask, openQueue: boolean): void {
  scopedTransfers.value?.longTasks?.add(task);
  if (openQueue && typeof window !== 'undefined') {
    window.dispatchEvent(new CustomEvent('collab:open-activity-queue', {
      detail: { projectId: props.workspace.projectId }
    }));
  }
}

function openModelPreview(file: FileBrowserFile): void {
  if (tempLightweight.openPublishedPreviewIfAvailable(file)) return;
  const { fileId, revisionId } = file.access.identity;
  if (!modelPreviewEnabled.value || !fileId || file.access.projectId !== String(props.workspace.projectId)) return;
  if (!revisionId?.trim()) {
    browser.browserError.value = '暂时无法确认文件版本，请刷新文件列表后重新打开。';
    return;
  }
  emit('openModelPreview', fileId, revisionId, file.bimPreviewReadyRevisionId === revisionId);
}

function enqueueFiles(files: File[], automaticDrop: boolean): void {
  uploadStatus.value = '';
  const target = browser.captureUploadTarget();
  if (!target || !files.length) {
    rejectUpload('请退出搜索，再打开有上传权限的目录。');
    return;
  }
  if (detail.versionUploadController.running) {
    rejectUpload('正在上传文件版本，请稍后再上传新文件。');
    return;
  }
  const outcome = scopedTransfers.value?.uploads.enqueue({
    workspace: target.workspace,
    targetDirectoryId: target.directoryId,
    targetDirectoryName: target.name,
    browserDirectoryId: target.browserDirectoryId,
    expectedTargetRowVersion: target.rowVersion,
    files,
    modelGrant: tempLightweight.grantFor(target.workspace),
    automaticDrop,
    canAppendVersions: props.canAppendVersions === true
  });
  if (!outcome?.ok) {
    rejectUpload(outcome?.message ?? '项目连接正在核验，请稍后再试。');
    return;
  }
  browser.browserError.value = null;
  uploadStatus.value = `已将 ${files.length} 个文件加入顶栏「队列」（目标目录：${target.name}）。`;
  if (typeof window !== 'undefined') {
    window.dispatchEvent(new CustomEvent('collab:open-activity-queue', {
      detail: { projectId: target.workspace.projectId }
    }));
  }
}

function enqueuePickedFiles(files: File[]): void {
  enqueueFiles(files, false);
}

function enqueueDroppedFiles(files: File[]): void {
  enqueueFiles(files, true);
}

function clearFileHighlight(): void {
  if (highlightClearTimer !== null) {
    window.clearTimeout(highlightClearTimer);
    highlightClearTimer = null;
  }
  highlightedFileId.value = null;
  highlightGuideMessage.value = null;
}

function highlightConflictFile(target: { fileId: string; directoryId?: string; fileName: string }): void {
  clearFileHighlight();
  const applyHighlight = () => {
    if (!active) return;
    highlightedFileId.value = target.fileId;
    highlightGuideMessage.value = `已高亮当前目录同名文件「${target.fileName}」：请点击该行「更多（…）」或右键菜单中的「更新文件版本」进行迭代。`;
    highlightClearTimer = window.setTimeout(() => {
      if (highlightedFileId.value === target.fileId) {
        clearFileHighlight();
      }
    }, 8_000);
  };
  const currentDirId = browser.controller.page.currentDirectoryAccess.identity.directoryId;
  const needsNavigate = Boolean(
    target.directoryId
    && (browser.controller.query.keyword.trim() || currentDirId !== target.directoryId)
  );
  if (needsNavigate && target.directoryId) {
    browser.keywordDraft.value = '';
    browser.fileKind.value = '';
    void browser.controller.locateDirectory(target.directoryId)
      .then(applyHighlight)
      .catch((error) => browser.handleBrowserError(error));
    return;
  }
  applyHighlight();
}

function promptUpdateFileVersion(file: FileBrowserFile): void {
  quickVersionTarget.value = file;
  const input = quickVersionInputRef.value;
  if (!input) return;
  input.value = '';
  const match = file.name.trim().match(/\.(ifc|obj)$/i);
  input.accept = match ? `.${match[1]!.toLowerCase()}` : '';
  input.click();
}

function onQuickVersionFileSelected(event: Event): void {
  const input = event.target as HTMLInputElement;
  const replacement = input.files?.[0];
  const target = quickVersionTarget.value;
  quickVersionTarget.value = null;
  input.value = '';
  if (target && replacement) {
    clearFileHighlight();
    void detail.uploadVersionForFile(target, replacement);
  }
}

function rejectUpload(message: string): void {
  uploadStatus.value = '';
  browser.browserError.value = message;
}
</script>

<style scoped>
.workspace-drop-upload-status {
  margin: 0 0 8px;
  color: var(--zy-muted);
  font-size: .875rem;
  overflow-wrap: anywhere;
}
.office-preview-retry {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  padding: 12px;
  color: var(--zy-muted);
}
.office-preview-retry button {
  min-height: 40px;
  border: 1px solid var(--zy-line);
  border-radius: 6px;
  padding: 6px 14px;
  background: transparent;
  color: inherit;
  cursor: pointer;
}
.office-preview-retry button:disabled { opacity: .6; cursor: wait; }
.office-preview-retry button:focus-visible { outline: 2px solid var(--zy-blue); outline-offset: 2px; }
</style>

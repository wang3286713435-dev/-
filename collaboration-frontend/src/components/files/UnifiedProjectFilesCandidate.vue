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
    :display-files="displayFiles"
    :disciplines="disciplines"
    :discipline-filter="disciplineFilter"
    :classification-busy="classificationBusy"
    :selected-ifc-count="selectedIfcFileIds.length"
    :query="browser.controller.query"
    :keyword-draft="browser.keywordDraft.value"
    :tree="browser.controller.tree"
    :selected-file="decoratedSelectedFile"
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
    :status-message="classificationNotice || highlightGuideMessage || detail.filePreviewStatus.value || detail.versionPreviewStatus.value || detail.downloadStatusMessage.value"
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
    @update:discipline-filter="disciplineFilter = $event"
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
    @set-discipline="openSingleDisciplineDialog"
    @update-classification="saveInlineClassification"
    @batch-classify="openBatchDisciplineDialog"
    @create-overlay="overlayDialogOpen = true"
    @update-version="promptUpdateFileVersion"
    @download="detail.downloadFile"
    @create-directory="commands.openCreateDirectory"
    @create-preset-directories="createPresetDirectories"
    @upload-files="enqueuePickedFiles"
    @drop-files="enqueueDroppedFiles"
    @drop-rejected="rejectUpload"
    @move-dropped-files="handleMoveDroppedFiles"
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
  <FileDisciplineDialog
    v-if="disciplineDialog"
    :title="disciplineDialog.mode === 'batch' ? '批量设置专业' : `设置专业：${disciplineDialog.fileName}`"
    :target-count="disciplineDialog.fileIds.length"
    :disciplines="disciplines"
    :initial-discipline-code="disciplineDialog.initialDisciplineCode"
    :initial-storey-label="disciplineDialog.initialStoreyLabel"
    :allow-storey-toggle="disciplineDialog.mode === 'batch'"
    :busy="classificationBusy"
    :error-message="disciplineDialogError"
    @close="disciplineDialog = null"
    @submit="submitDisciplineDialog"
  />
  <OverlayCreateDialog
    v-if="overlayDialogOpen"
    :project-id="workspace.projectId"
    :workspace="workspace"
    :is-temporary="Boolean(tempLightweight.grantFor(workspace))"
    :preselected-file-ids="selectedIfcFileIds"
    @close="overlayDialogOpen = false"
    @created="onOverlayCreated"
    @queued="onOverlayQueued"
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
import type { UnifiedFileFileTask, UnifiedFileResourceAccess } from '@zhuoyu/platform-contracts';

import { friendlyCollaborationError } from '@/api/collaboration';
import {
  batchUpdateFileClassification,
  createPresetDisciplineDirectories,
  readFileClassifications,
  readProjectDisciplines,
  updateFileClassification,
  type DisciplineOption,
  type FileClassificationItem
} from '@/api/file-classifications';
import type { OverlayDetail, OverlayJob } from '@/api/project-overlays';
import { createUnifiedFileCommandPort } from '@/api/unified-file-command-port';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { FileBrowserFile } from '@/types/file-manager';
import OverlayCreateDialog from '@/components/models/OverlayCreateDialog.vue';
import FileBatchCommandDialog from './FileBatchCommandDialog.vue';
import FileBatchResultDialog from './FileBatchResultDialog.vue';
import FileCommandDialog from './FileCommandDialog.vue';
import FileDisciplineDialog from './FileDisciplineDialog.vue';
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

// --- File discipline classification & multi-select overlay ---
const disciplines = ref<DisciplineOption[]>([]);
const disciplineFilter = ref('');
const classificationMap = ref<Record<string, FileClassificationItem>>({});
const classificationBusy = ref(false);
const classificationNotice = ref<string | null>(null);
const disciplineDialog = ref<{
  mode: 'single' | 'batch';
  fileIds: string[];
  fileName: string;
  initialDisciplineCode: string | null;
  initialStoreyLabel: string | null;
} | null>(null);
const disciplineDialogError = ref<string | null>(null);
const overlayDialogOpen = ref(false);
let classificationLoadGen = 0;

function decorateFile(file: FileBrowserFile): FileBrowserFile {
  const fid = file.access.identity.fileId;
  const info = fid ? classificationMap.value[fid] : undefined;
  if (!info) return file;
  return {
    ...file,
    disciplineCode: info.disciplineCode ?? file.disciplineCode ?? null,
    disciplineName: info.disciplineName ?? file.disciplineName ?? null,
    storeyLabel: info.storeyLabel ?? file.storeyLabel ?? null
  };
}

const decoratedFiles = computed<FileBrowserFile[]>(() =>
  browser.controller.page.files.map(decorateFile)
);

const displayFiles = computed<FileBrowserFile[]>(() => {
  const filter = disciplineFilter.value;
  if (!filter) return decoratedFiles.value;
  if (filter === '__UNCLASSIFIED__') {
    return decoratedFiles.value.filter((f) => !f.disciplineCode);
  }
  return decoratedFiles.value.filter((f) => f.disciplineCode === filter);
});

const decoratedSelectedFile = computed<FileBrowserFile | null>(() =>
  detail.selectedFile.value ? decorateFile(detail.selectedFile.value) : null
);

const selectedIfcFileIds = computed<string[]>(() => {
  const keySet = new Set(commands.selectedKeys.value);
  return decoratedFiles.value
    .filter((f) => {
      const fid = f.access.identity.fileId;
      return fid && keySet.has(`file:${fid}`) && /\.ifc$/i.test(f.name);
    })
    .map((f) => f.access.identity.fileId!)
    .slice(0, 12);
});

async function loadDisciplines(workspace: ActiveCollaborationWorkspace): Promise<void> {
  try {
    const list = await readProjectDisciplines(workspace);
    if (active && props.workspace.projectId === workspace.projectId) {
      disciplines.value = list;
    }
  } catch {
    if (active) disciplines.value = [];
  }
}

async function hydrateClassifications(workspace: ActiveCollaborationWorkspace, files: FileBrowserFile[]): Promise<void> {
  const fileIds = files.map((f) => f.access.identity.fileId).filter((id): id is string => Boolean(id));
  if (!fileIds.length) return;
  const gen = ++classificationLoadGen;
  try {
    const snapshot = await readFileClassifications(workspace, fileIds);
    if (!active || gen !== classificationLoadGen || props.workspace.projectId !== workspace.projectId) return;
    const next = { ...classificationMap.value };
    for (const [fid, item] of snapshot.files.entries()) {
      next[fid] = item;
    }
    classificationMap.value = next;
  } catch {
    // Non-fatal metadata enrichment.
  }
}

function showClassificationNotice(message: string): void {
  classificationNotice.value = message;
  window.setTimeout(() => {
    if (classificationNotice.value === message) classificationNotice.value = null;
  }, 4500);
}

function openSingleDisciplineDialog(file: FileBrowserFile): void {
  const fid = file.access.identity.fileId;
  if (!fid) return;
  const current = decorateFile(file);
  disciplineDialogError.value = null;
  disciplineDialog.value = {
    mode: 'single',
    fileIds: [fid],
    fileName: file.name,
    initialDisciplineCode: current.disciplineCode ?? null,
    initialStoreyLabel: current.storeyLabel ?? null
  };
}

function openBatchDisciplineDialog(): void {
  const keySet = new Set(commands.selectedKeys.value);
  const fileIds = browser.controller.page.files
    .map((f) => f.access.identity.fileId)
    .filter((fid): fid is string => Boolean(fid && keySet.has(`file:${fid}`)));
  if (!fileIds.length) return;
  disciplineDialogError.value = null;
  disciplineDialog.value = {
    mode: 'batch',
    fileIds,
    fileName: '',
    initialDisciplineCode: null,
    initialStoreyLabel: null
  };
}

async function saveInlineClassification(
  file: FileBrowserFile,
  payload: { disciplineCode: string | null; storeyLabel: string | null }
): Promise<void> {
  const fid = file.access.identity.fileId;
  if (!fid || classificationBusy.value) return;
  classificationBusy.value = true;
  try {
    const updated = await updateFileClassification(props.workspace, fid, payload);
    classificationMap.value = { ...classificationMap.value, [fid]: updated };
    showClassificationNotice(`已更新「${file.name}」的专业分类。`);
  } catch (error) {
    browser.browserError.value = friendlyCollaborationError(error);
  } finally {
    classificationBusy.value = false;
  }
}

async function submitDisciplineDialog(payload: {
  disciplineCode: string | null;
  storeyLabel: string | null;
  updateStorey: boolean;
}): Promise<void> {
  const state = disciplineDialog.value;
  if (!state || classificationBusy.value) return;
  classificationBusy.value = true;
  disciplineDialogError.value = null;
  try {
    if (state.mode === 'single') {
      const fid = state.fileIds[0]!;
      const updated = await updateFileClassification(props.workspace, fid, {
        disciplineCode: payload.disciplineCode,
        storeyLabel: payload.storeyLabel
      });
      classificationMap.value = { ...classificationMap.value, [fid]: updated };
      showClassificationNotice(`已更新「${state.fileName}」的专业分类。`);
    } else {
      const res = await batchUpdateFileClassification(props.workspace, {
        fileIds: state.fileIds,
        disciplineCode: payload.disciplineCode,
        storeyLabel: payload.storeyLabel,
        updateStorey: payload.updateStorey
      });
      const next = { ...classificationMap.value };
      for (const fid of state.fileIds) {
        next[fid] = {
          fileId: fid,
          disciplineCode: res.disciplineCode,
          disciplineName: res.disciplineName,
          storeyLabel: payload.updateStorey ? payload.storeyLabel : (next[fid]?.storeyLabel ?? null)
        };
      }
      classificationMap.value = next;
      showClassificationNotice(`已批量更新 ${res.updatedCount} 个文件的专业分类。`);
    }
    disciplineDialog.value = null;
  } catch (error) {
    disciplineDialogError.value = friendlyCollaborationError(error);
  } finally {
    classificationBusy.value = false;
  }
}

async function createPresetDirectories(): Promise<void> {
  try {
    const res = await createPresetDisciplineDirectories(
      props.workspace,
      browser.controller.page.location.directoryId
    );
    showClassificationNotice(
      res.createdDirectoryNames.length
        ? `已创建 ${res.createdDirectoryNames.length} 个标准专业目录。`
        : '标准专业目录已存在，无需重复创建。'
    );
    await browser.controller.refreshAll();
  } catch (error) {
    browser.browserError.value = friendlyCollaborationError(error);
  }
}

async function handleMoveDroppedFiles(payload: {
  files: FileBrowserFile[];
  targetDirectoryId: string | null;
  targetDirectoryName: string;
  targetAccess?: UnifiedFileResourceAccess;
}): Promise<void> {
  try {
    const moved = await commands.moveFilesDirect(payload);
    if (!moved) return;
    const targetLabel = payload.targetDirectoryName || '目标目录';
    showClassificationNotice(
      moved.movedCount === 1
        ? `已将「${moved.firstFileName}」移入「${targetLabel}」。`
        : `已将 ${moved.movedCount} 个文件移入「${targetLabel}」。`
    );
  } catch (error) {
    browser.browserError.value = friendlyCollaborationError(error);
  }
}

function onOverlayCreated(detailOverlay: OverlayDetail): void {
  overlayDialogOpen.value = false;
  commands.clearBatchSelection();
  showClassificationNotice(`已创建叠图「${detailOverlay.name}」，可前往「轻量化模型」查看或打开。`);
}

function onOverlayQueued(job: OverlayJob): void {
  overlayDialogOpen.value = false;
  commands.clearBatchSelection();
  showClassificationNotice(
    `已启动「${job.name}」自动轻量化编排（${job.readyMemberCount}/${job.totalMemberCount} 就绪），完成后将在「轻量化模型」自动生成叠图链接。`
  );
}

watch(
  () => [
    browser.controller.page.files,
    browser.controller.page.files.map((f) => f.access.identity.fileId ?? '').join(',')
  ] as const,
  ([files]) => {
    void hydrateClassifications(props.workspace, files);
  },
  { immediate: true }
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
  () => {
    classificationMap.value = {};
    disciplineFilter.value = '';
    void loadDisciplines(props.workspace);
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

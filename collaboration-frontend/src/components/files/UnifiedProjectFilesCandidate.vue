<template>
  <div v-if="recoveryLoading" role="status" aria-live="polite">正在检查未完成的原上传…</div>
  <FileUploadRecoveryPanel
    v-if="recoverySessionId && recoveryEntries.length"
    :session-id="recoverySessionId"
    :entries="recoveryEntries"
    :busy="recoveryBusy"
    :error-message="recoveryError"
    :status-message="recoveryStatus"
    @continue="continueOriginalUpload"
    @close="dismissUploadRecovery"
  />
  <div v-else-if="recoveryError || recoveryStatus" class="office-preview-retry" role="status" aria-live="polite">
    <span>{{ recoveryError || recoveryStatus }}</span>
    <button v-if="recoverySessionId && !recoveryLoading" type="button" @click="loadOriginalUpload(recoverySessionId)">重新检查原上传</button>
    <button type="button" @click="dismissUploadRecovery">收起</button>
  </div>
  <div v-if="failedOfficePreview" class="office-preview-retry" role="status">
    <span>此版本的 Office 预览生成失败。</span>
    <button type="button" :disabled="Boolean(actionKey) || versionBusy" @click="retryOfficePreview">重新生成预览</button>
  </div>
  <p v-if="dropUploadStatus" class="workspace-drop-upload-status" role="status">{{ dropUploadStatus }}</p>
  <FileManagerWorkspace
    :workspace="workspace"
    :page="controller.page"
    :query="controller.query"
    :keyword-draft="keywordDraft"
    :tree="controller.tree"
    :selected-file="selectedFile"
    :thumbnail-src="thumbnailSrc"
    :thumbnail-loading="thumbnailLoading"
    :selected-key="selectedKey"
    :action-key="actionKey"
    :download-preparing="isDownloadPreparing"
    :version-preview-revision="versionPreviewRevision"
    :expanded-directory-ids="controller.expandedDirectoryIds"
    :loading-directory-ids="controller.loadingDirectoryIds"
    :can-back="controller.canBack"
    :can-forward="controller.canForward"
    :loading="controller.loading"
    :error-message="browserError"
    :status-message="filePreviewStatus || versionPreviewStatus || downloadStatusMessage"
    :directory-drawer-open="directoryDrawerOpen"
    :detail-drawer-open="detailDrawerOpen"
    :can-create-directory="canCreateDirectory"
    :can-upload="canUpload"
    :can-select="canSelect"
    :selection-mode="selectionMode"
    :selected-keys="selectedKeys"
    :selection-actions="selectionActions"
    :batch-busy="batchBusy"
    :task-count="longTasks.length"
    :version-page="versionPage"
    :version-loading="versionLoading"
    :version-busy="versionBusy || versionUploadController.running"
    :version-upload-state="versionUploadController.state"
    :version-upload-progress="versionUploadController.progress"
    :version-error-message="versionError"
    :model-preview-enabled="modelPreviewEnabled"
    :temporary-lightweight-enabled="temporaryLightweightEnabled"
    @update:keyword-draft="keywordDraft = $event"
    @update:file-kind="fileKind = $event"
    @update:page-size="run(() => controller.setPageSize($event))"
    @search="runSearch"
    @refresh="run(() => controller.loadPage())"
    @open-directory-drawer="directoryDrawerOpen = true"
    @close-directory-drawer="directoryDrawerOpen = false"
    @close-detail="closeDetail"
    @thumbnail-error="clearThumbnail"
    @back="run(() => controller.back())"
    @forward="run(() => controller.forward())"
    @navigate-breadcrumb="run(() => controller.navigateBreadcrumb($event))"
    @expand-directory="run(() => controller.toggleDirectory($event.directoryId))"
    @open-tree-directory="openTreeDirectory"
    @open-page-directory="openPageDirectory"
    @open-root="openRoot"
    @select-file="selectFile"
    @preview="previewFile"
    @open-model-preview="openModelPreview"
    @start-temporary-lightweight="openTemporaryLightweightDialog"
    @download="downloadFile"
    @create-directory="openCreateDirectory"
    @upload="openUpload"
    @drop-files="openDroppedFiles"
    @drop-rejected="rejectDroppedFiles"
    @open-trash="openTrash"
    @manage="openCommand"
    @page="changePage"
    @toggle-selection-mode="toggleSelectionMode"
    @toggle-resource-selection="toggleResourceSelection"
    @select-page="selectCurrentPage"
    @clear-selection="clearBatchSelection"
    @batch="openBatchCommand"
    @open-tasks="taskDrawerOpen = true"
    @upload-version="uploadVersion"
    @preview-version="previewVersion"
    @download-version="downloadVersion"
    @switch-version="switchVersion"
  />

  <FileCommandDialog
    v-if="commandAction"
    :action="commandAction"
    :resource="commandResource"
    :tree="controller.tree"
    :expanded-directory-ids="controller.expandedDirectoryIds"
    :loading-directory-ids="controller.loadingDirectoryIds"
    :target-directory-id="commandTargetDirectoryId"
    :target-directory-name="commandTargetDirectoryName"
    :busy="commandBusy"
    :error-message="commandError"
    @close="closeCommand"
    @submit="executeCommand"
    @select-target="selectCommandTarget"
    @expand-directory="run(() => controller.toggleDirectory($event.directoryId))"
  />

  <FileUploadDialog
    v-if="uploadOpen"
    :target-name="uploadTarget?.name ?? currentDirectoryName"
    :project-name="workspace.projectName"
    :confirm-disabled="!sameUploadTarget()"
    :confirm-reset-key="uploadConfirmReset"
    :tasks="uploadController.tasks"
    :running="uploadController.running"
    :paused="uploadController.paused"
    :error-message="uploadError"
    :model-upload-formats="modelUploadFormats"
    :model-upload-loading="temporaryModelUploadPolicy.loading"
    @close="closeUpload"
    @start="startUpload"
    @pause="runUpload(() => uploadController.pause())"
    @resume="runUpload(() => uploadController.resume())"
    @cancel="cancelUpload"
    @retry="retryUpload"
    @resolve-conflict="(ordinal, action) => runUpload(() => uploadController.resolveConflict(ordinal, action))"
  />

  <FileTrashDrawer
    v-if="trashOpen"
    :items="trashItems"
    :loading="trashLoading"
    :has-more="trashHasMore"
    :busy-key="trashBusyKey"
    :error-message="trashError"
    @close="trashOpen = false"
    @refresh="loadTrash(true)"
    @load-more="loadTrash(false)"
    @restore="restoreTrashEntry"
  />

  <FileBatchCommandDialog
    v-if="batchAction"
    :action="batchAction"
    :selected-count="selectedKeys.length"
    :tree="controller.tree"
    :expanded-directory-ids="controller.expandedDirectoryIds"
    :loading-directory-ids="controller.loadingDirectoryIds"
    :target-directory-id="batchTargetDirectoryId"
    :target-directory-name="batchTargetDirectoryName"
    :busy="batchBusy"
    :error-message="batchError"
    @close="closeBatchCommand"
    @submit="executeBatchCommand"
    @select-target="selectBatchTarget"
    @expand-directory="run(() => controller.toggleDirectory($event.directoryId))"
  />

  <FileBatchResultDialog
    v-if="batchResult"
    :result="batchResult"
    @close="batchResult = null"
  />

  <FileLongTaskDrawer
    v-if="taskDrawerOpen"
    :tasks="longTasks"
    :busy-task-id="taskBusyId"
    :error-message="taskError"
    @close="taskDrawerOpen = false"
    @refresh="refreshLongTask"
    @cancel="cancelLongTask"
    @download="downloadZipTask"
  />
  <TemporaryModelLightweightDialog
    v-if="temporaryLightweightTarget"
    :file-name="temporaryLightweightTarget.fileName"
    :version-label="temporaryLightweightTarget.versionLabel"
    mode="create"
    :submitting="temporaryLightweightSubmitting"
    :error-message="temporaryLightweightError"
    @close="closeTemporaryLightweightDialog"
    @confirm="submitTemporaryLightweight"
  />
</template>

<script setup lang="ts">
import {
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  shallowReactive,
  shallowRef,
  watch
} from 'vue';
import type {
  FileAction,
  UnifiedFileBatchCommandResult,
  UnifiedFileFileTask,
  UnifiedFileFileVersion,
  UnifiedFileFileVersionPage,
  UnifiedFileTrashEntry
} from '@zhuoyu/platform-contracts';

import {
  createUnifiedFileBrowserReadPort,
  currentNasFileDownloadPath,
  currentNasFilePreviewPath,
  issueCollaborationFileDownloadDecision,
  issueUnifiedFileAccessTicket,
  issueUnifiedFileRevisionAccessTicket,
  retryUnifiedFileOfficePreview,
  issueUnifiedFileThumbnailTicket,
  readUnifiedFileDetail
} from '@/api/unified-file-browser-read-port';
import { ApiError } from '@/lib/api';
import { friendlyCollaborationError } from '@/api/collaboration';
import { createUnifiedFileCommandPort } from '@/api/unified-file-command-port';
import { createTemporaryWorkspaceApi } from '@/api/temporary-workspaces';
import { FileBrowserController } from './file-browser-controller';
import FileBatchCommandDialog from './FileBatchCommandDialog.vue';
import FileBatchResultDialog from './FileBatchResultDialog.vue';
import { FileActionRequestGate } from './file-action-request-gate';
import { dispatchFileReadAction } from './file-read-action-dispatch';
import { waitForOfficePreview } from './office-preview-wait';
import {
  FileDetailRequestGate,
  type FileDetailRequest
} from './file-detail-request-gate';
import {
  fileBrowserActions,
  fileBrowserAvailability,
  fileBrowserCanPreview,
  fileBrowserReadOnlyNasActions
} from './file-browser-resource';
import { isControlledPreviewSupported } from './file-list';
import { takeFileModelPreviewReturnState } from './file-model-preview-return-state';
import { UnifiedFileChangePoller } from './file-change-poller';
import FileManagerWorkspace from './FileManagerWorkspace.vue';
import { useProjectTransfers } from './project-transfer-scope';
import { browserDownloadDecision, handoffFileDownload, ProjectDownloadQueue } from './transfer-download';
import FileLongTaskDrawer from './FileLongTaskDrawer.vue';
import FileCommandDialog from './FileCommandDialog.vue';
import FileTrashDrawer from './FileTrashDrawer.vue';
import FileUploadDialog from './FileUploadDialog.vue';
import TemporaryModelLightweightDialog from './TemporaryModelLightweightDialog.vue';
import {
  createTemporaryPublication,
  listTemporaryPublications,
  type TemporaryPublicationItem
} from '@/api/temporary-publications';
import { resolveSafePublicViewerUrl } from '@/components/models/temporary-publications-panel';
import FileUploadRecoveryPanel from './FileUploadRecoveryPanel.vue';
import type { RecoveryEntryView, RecoveryFileSelection } from './file-upload-recovery-view';
import {
  createUploadRecoveryReceipt,
  saveUploadRecoveryReceipt,
  readUploadRecoveryReceipt,
  clearUploadRecoveryReceipt
} from './upload/file-upload-recovery';
import { isExpiredOrCancelledUploadSession } from './upload/project-transfer-receipt';
import { uploadRecoveryPanelRecord } from '@/lib/upload-recovery-navigation';
import { UnifiedFileUploadController } from './upload/file-upload-controller';
import { TemporaryModelUploadPolicy } from './upload/temporary-model-upload-policy';
import { UnifiedFileVersionUploadController } from './upload/file-version-upload-controller';
import { FileLongTaskController } from './file-long-task-controller';
import { isReadableFileVersion } from './file-version-status';
import {
  FileSelectionController,
  selectableActions,
  type FileBatchAction,
  type FileSelectableResource
} from './file-selection-state';
import type { FileDirectoryNode } from './file-browser-state';
import type {
  FileBrowserDirectory,
  FileBrowserFile,
  FileBrowserPage
} from '@/types/file-manager';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import { isWorkspaceSessionInvalid } from '@/lib/session';

const props = defineProps<{
  workspace: ActiveCollaborationWorkspace;
  canViewModel: boolean;
  runWorkspaceOperation?: <T>(operation: () => Promise<T>) => Promise<T>;
  resumeUploadSessionId?: string | null;
  originalFileTarget?: { fileId: string; revisionId: string } | null;
  transferDirectoryId?: string | null;
  canAppendVersions?: boolean;
}>();

const emit = defineEmits<{
  sessionInvalid: [message: string];
  openModelPreview: [fileId: string, expectedSourceRevisionId: string, isReady: boolean];
}>();

const modelPreviewEnabled = computed(() => props.canViewModel && import.meta.env.VITE_ENABLE_BIM_LW_V2_VIEWER === 'true');
const transferScope = useProjectTransfers();

const controller = shallowReactive(
  new FileBrowserController(
    props.workspace,
    createUnifiedFileBrowserReadPort()
  )
);
const commandPort = createUnifiedFileCommandPort(undefined, {
  runOperation: props.runWorkspaceOperation
});
const uploadController = shallowReactive(
  new UnifiedFileUploadController(commandPort)
);
const temporaryModelUploadPolicy = shallowReactive(
  new TemporaryModelUploadPolicy(createTemporaryWorkspaceApi())
);
const versionUploadController = shallowReactive(
  new UnifiedFileVersionUploadController(commandPort)
);
const selectionController = new FileSelectionController(props.workspace.projectId);
const longTaskController = shallowReactive(
  new FileLongTaskController(props.workspace, commandPort)
);
const keywordDraft = ref('');
const fileKind = ref('');
const browserError = ref<string | null>(null);
const downloadStatusMessage = ref<string | null>(null);
const selectedFile = ref<FileBrowserFile | null>(null);
const directoryDrawerOpen = ref(false);
const detailDrawerOpen = ref(false);
type CommandAction = 'CREATE_DIR' | 'RENAME' | 'MOVE' | 'COPY' | 'TRASH';
const commandAction = ref<CommandAction | null>(null);
const commandResource = ref<FileBrowserDirectory | FileBrowserFile | null>(null);
const commandTargetDirectoryId = ref<string | null>(null);
const commandTargetDirectoryName = ref('项目文件');
const commandBusy = ref(false);
const commandError = ref<string | null>(null);
const uploadOpen = ref(false);
const uploadConfirmReset = ref(0);
const dropUploadStatus = ref('');
const uploadTarget = shallowRef<{ workspace: ActiveCollaborationWorkspace; directoryId: string;
  browserDirectoryId: string | null; rowVersion: number; name: string } | null>(null);
const uploadError = ref<string | null>(null);
const recoverySessionId = ref<string | null>(null);
const recoveryEntries = ref<RecoveryEntryView[]>([]);
const recoveryLoading = ref(false);
const recoveryBusy = ref(false);
const recoveryError = ref<string | null>(null);
const recoveryStatus = ref('');
let recoveryGeneration = 0;
let receiptRequestGeneration = 0;
const trashOpen = ref(false);
const trashItems = ref<UnifiedFileTrashEntry[]>([]);
const trashCursor = ref<string | null>(null);
const trashHasMore = ref(false);
const trashLoading = ref(false);
const trashBusyKey = ref<string | null>(null);
const trashError = ref<string | null>(null);
const selectionMode = ref(false);
const selectedKeys = ref<string[]>([]);
const selectedResources = ref<FileSelectableResource[]>([]);
const selectionActions = ref<FileBatchAction[]>([]);
const batchAction = ref<FileBatchAction | null>(null);
const batchTargetDirectoryId = ref<string | null>(null);
const batchTargetDirectoryName = ref('项目文件');
const batchBusy = ref(false);
const batchError = ref<string | null>(null);
const batchResult = ref<UnifiedFileBatchCommandResult | null>(null);
const taskDrawerOpen = ref(false);
const taskBusyId = ref<string | null>(null);
const taskError = ref<string | null>(null);
const taskRevision = ref(0);
const versionPage = ref<UnifiedFileFileVersionPage | null>(null);
const versionLoading = ref(false);
const versionBusy = ref(false);
const versionError = ref<string | null>(null);
const thumbnailSrc = ref<string | null>(null);
const thumbnailLoading = ref(false);
let versionGeneration = 0;
let uploadGeneration = 0;
let taskPollTimer: number | null = null;
let commandGeneration = 0;
let searchRevealGeneration = 0;
let searchRevealFileId: string | null = null;
let changePoller: UnifiedFileChangePoller | null = null;
const actionKey = ref<string | null>(null);
const versionPreviewRevision = ref<string | null>(null);
const filePreviewStatus = ref<string | null>(null);
const versionPreviewStatus = ref<string | null>(null);
const failedOfficePreview = ref<{ projectId: number; fileId: string; revisionId: string } | null>(null);
const actionRequestGate = new FileActionRequestGate();
const detailRequestGate = new FileDetailRequestGate();
let active = true;
const fallbackDownloads = shallowReactive(new ProjectDownloadQueue({
  issue: async (target, key) => browserDownloadDecision(await issueCollaborationFileDownloadDecision(
    props.workspace, target.fileId, target.requestRevisionId ?? null, key
  )),
  handoff: handoffFileDownload,
  isCurrent: () => active,
  errorText: error => {
    handleFileActionError(error);
    return friendlyCollaborationError(error);
  }
}));
const scopedTransfers = computed(() => transferScope?.transfers.value ?? null);
const downloads = computed(() => scopedTransfers.value?.downloads ?? fallbackDownloads);

const selectedKey = computed(() => {
  const fileId = selectedFile.value?.access.identity.fileId;
  return fileId ? `file:${fileId}` : null;
});
const canCreateDirectory = computed(() =>
  !controller.query.keyword
  && controller.page.currentDirectoryAccess.allowedActions.includes('CREATE_DIR')
  && Number.isSafeInteger(controller.page.currentDirectoryAccess.rowVersion)
);
const currentDirectoryName = computed(() =>
  controller.page.location.breadcrumbs.at(-1)?.name ?? '项目文件'
);
const canUpload = computed(() => !!captureUploadTarget());
const transferUploadDirectory = computed(() => {
  const access = controller.page.currentDirectoryAccess;
  return canUpload.value && access.identity.directoryId && typeof access.rowVersion === 'number'
    ? { id: access.identity.directoryId, rowVersion: access.rowVersion } : null;
});
watch(transferUploadDirectory, (directory) => {
  if (transferScope?.directoryBinding) {
    transferScope.directoryBinding.value = { directory, locateDirectory: locateTransferDirectory };
  }
}, { immediate: true });
const lastConfirmedUpload = computed(() => scopedTransfers.value?.uploads.notices.filter(notice => notice.available > 0).at(-1)?.id ?? null);
watch(lastConfirmedUpload, (value) => {
  if (value && !controller.loading) run(() => controller.refreshAll());
});
const currentPageResources = computed<FileSelectableResource[]>(() => [
  ...controller.page.directories,
  ...controller.page.files
]);
const canSelect = computed(() =>
  currentPageResources.value.some((resource) => selectableActions(resource).length > 0)
);
const longTasks = computed(() => {
  taskRevision.value;
  return longTaskController.tasks;
});
const modelUploadFormats = computed(() =>
  temporaryModelUploadPolicy.grantFor(props.workspace)?.modelUploadFormats ?? []
);
const isTemporaryWorkspace = computed(() =>
  temporaryModelUploadPolicy.grantFor(props.workspace) !== null
);
const temporaryLightweightEnabled = computed(() =>
  props.canViewModel && isTemporaryWorkspace.value
);

const temporaryLightweightTarget = ref<{
  projectId: number;
  fileId: string;
  fileName: string;
  expectedSourceRevisionId: string;
  versionLabel: string;
} | null>(null);
const temporaryLightweightSubmitting = ref(false);
const temporaryLightweightError = ref<string | null>(null);
const temporaryPublications = ref<TemporaryPublicationItem[]>([]);
let temporaryLightweightGeneration = 0;
let temporaryPublicationsGeneration = 0;
let temporaryPublicationsAbort: AbortController | null = null;

watch(
  () => [props.workspace, props.workspace.projectId] as const,
  ([workspace]) => {
    actionRequestGate.invalidate();
    fallbackDownloads.reset();
    actionKey.value = null;
    filePreviewStatus.value = null;
    failedOfficePreview.value = null;
    resetVersionState();
    ++uploadGeneration;
    dropUploadStatus.value = '';
    uploadController.reset();
    ++receiptRequestGeneration;
    resetUploadRecovery();
    uploadOpen.value = false;
    uploadError.value = null;
    ++temporaryLightweightGeneration;
    temporaryLightweightTarget.value = null;
    temporaryLightweightSubmitting.value = false;
    temporaryLightweightError.value = null;
    ++temporaryPublicationsGeneration;
    temporaryPublicationsAbort?.abort();
    temporaryPublicationsAbort = null;
    temporaryPublications.value = [];
    temporaryModelUploadPolicy.reset();
    void loadTemporaryModelUploadPolicy(workspace);
  },
  { immediate: true, flush: 'sync' }
);

watch(
  () => props.workspace.projectId,
  (projectId, previousProjectId) => {
    if (previousProjectId === undefined || projectId === previousProjectId) return;
    fallbackDownloads.reset();
    searchRevealGeneration += 1;
    searchRevealFileId = null;
    commandGeneration += 1;
    resetCommandState();
    uploadController.reset();
    uploadOpen.value = false;
    resetTrashState();
    resetVersionState();
    versionUploadController.reset();
    selectionController.replaceProject(projectId);
    syncBatchSelection();
    selectionMode.value = false;
    closeBatchCommand(true);
    longTaskController.replaceWorkspace(props.workspace);
    taskRevision.value += 1;
    taskError.value = null;
    taskDrawerOpen.value = false;
    stopTaskPolling();
    actionRequestGate.invalidate();
    actionKey.value = null;
    downloadStatusMessage.value = null;
    resetSelection();
    stopFileChangePolling();
    void replaceWorkspaceAndResumePolling(props.workspace);
  }
);

onMounted(() => {
  document.addEventListener('visibilitychange', handleVisibilityChange);
  window.addEventListener('collab:ifc-queue-changed', onTemporaryQueueChanged);
  void initializeAndStartPolling();
});

onBeforeUnmount(() => {
  active = false;
  ++recoveryGeneration;
  ++uploadGeneration;
  ++temporaryPublicationsGeneration;
  temporaryPublicationsAbort?.abort();
  temporaryPublicationsAbort = null;
  temporaryModelUploadPolicy.dispose();
  searchRevealGeneration += 1;
  searchRevealFileId = null;
  fallbackDownloads.reset();
  actionRequestGate.invalidate();
  detailRequestGate.invalidate();
  controller.invalidate();
  stopFileChangePolling();
  if (transferScope?.directoryBinding) transferScope.directoryBinding.value = null;
  document.removeEventListener('visibilitychange', handleVisibilityChange);
  window.removeEventListener('collab:ifc-queue-changed', onTemporaryQueueChanged);
  uploadController.reset();
  versionUploadController.reset();
  resetVersionState();
  selectionController.clear();
  longTaskController.clear();
  stopTaskPolling();
  commandGeneration += 1;
  resetCommandState();
  resetTrashState();
});

function run(operation: () => Promise<void>): void {
  browserError.value = null;
  void operation().catch((error) => {
    if (!active) return;
    const message = friendlyCollaborationError(error);
    if (isWorkspaceSessionInvalid(error)) {
      emit('sessionInvalid', message);
      return;
    }
    browserError.value = message;
  });
}

async function initializeAndStartPolling(): Promise<void> {
  try {
    const returnState = takeFileModelPreviewReturnState(
      window.sessionStorage,
      props.workspace.projectId
    );
    if (props.originalFileTarget && !props.transferDirectoryId) {
      const projectId = props.workspace.projectId;
      await controller.initialize();
      if (active && projectId === props.workspace.projectId && props.originalFileTarget) {
        await locateOriginalFile(props.originalFileTarget);
      }
    } else if (returnState && !props.transferDirectoryId) {
      keywordDraft.value = returnState.query.keyword;
      fileKind.value = returnState.query.fileKind;
      await controller.restore(returnState);
      await nextTick();
      window.scrollTo({ top: returnState.scrollY, behavior: 'auto' });
    } else {
      await controller.initialize();
      if (props.transferDirectoryId && active) await controller.locateDirectory(props.transferDirectoryId);
    }
    if (active) {
      startFileChangePolling(props.workspace);
      await discoverOriginalUpload();
    }
  } catch (error) {
    handleBrowserError(error);
  }
}

async function replaceWorkspaceAndResumePolling(
  workspace: ActiveCollaborationWorkspace
): Promise<void> {
  try {
    await controller.replaceWorkspace(workspace);
    if (active && props.workspace.projectId === workspace.projectId && props.originalFileTarget && !props.transferDirectoryId) {
      await locateOriginalFile(props.originalFileTarget);
    }
    if (active && props.workspace.projectId === workspace.projectId) {
      startFileChangePolling(workspace);
    }
  } catch (error) {
    handleBrowserError(error);
  }
}

async function locateOriginalFile(target: { fileId: string; revisionId: string }): Promise<void> {
  const projectId = props.workspace.projectId;
  keywordDraft.value = target.fileId;
  fileKind.value = '';
  await controller.search(target.fileId, 'PROJECT', '');
  if (!active || props.workspace.projectId !== projectId || controller.query.keyword !== target.fileId
    || props.originalFileTarget?.fileId !== target.fileId || props.originalFileTarget?.revisionId !== target.revisionId) return;
  const file = controller.page.files.find(row => row.access.projectId === String(projectId)
    && row.access.resourceType === 'FILE' && row.access.lifecycleState === 'ACTIVE'
    && row.access.identity.fileId === target.fileId && row.access.allowedActions.includes('VIEW'));
  if (!file) {
    browserError.value = '未找到原文件，或你已没有查看权限。';
  } else if (file.access.identity.revisionId !== target.revisionId) {
    browserError.value = '原文件版本已变化，请返回模型清单刷新后定位。';
  } else {
    selectFile(file);
  }
}

function startFileChangePolling(workspace: ActiveCollaborationWorkspace): void {
  stopFileChangePolling();
  const projectId = workspace.projectId;
  const poller = new UnifiedFileChangePoller({
    readChanges: (cursor) => commandPort.readChanges(workspace, cursor, 100),
    refresh: async () => {
      if (!active || props.workspace.projectId !== projectId) return;
      await controller.refreshAll();
    },
    onError: (error) => {
      if (!active || props.workspace.projectId !== projectId) return;
      if (isWorkspaceSessionInvalid(error)) {
        emit('sessionInvalid', friendlyCollaborationError(error));
        stopFileChangePolling();
        return;
      }
      browserError.value = `自动同步暂时不可用，已保留当前文件列表。${friendlyCollaborationError(error)}`;
    }
  });
  poller.setVisible(document.visibilityState !== 'hidden');
  changePoller = poller;
  poller.start();
}

function stopFileChangePolling(): void {
  changePoller?.stop();
  changePoller = null;
}

function handleVisibilityChange(): void {
  changePoller?.setVisible(document.visibilityState !== 'hidden');
}

function handleBrowserError(error: unknown): void {
  if (!active) return;
  const message = friendlyCollaborationError(error);
  if (isWorkspaceSessionInvalid(error)) {
    emit('sessionInvalid', message);
    return;
  }
  browserError.value = message;
}

function runSearch(): void {
  clearBatchSelection();
  run(() => controller.search(
    keywordDraft.value,
    'PROJECT',
    fileKind.value
  ));
}

function changePage(page: number): void {
  clearBatchSelection();
  run(() => controller.setPage(page));
}

function openTreeDirectory(directory: FileDirectoryNode): void {
  directoryDrawerOpen.value = false;
  resetSelection();
  run(() => controller.openTreeDirectory(directory));
}

function openPageDirectory(directory: FileBrowserDirectory): void {
  resetSelection();
  run(() => controller.openDirectory(directory));
}

function openRoot(): void {
  directoryDrawerOpen.value = false;
  resetSelection();
  run(() => controller.openRoot());
}

function selectFile(file: FileBrowserFile): void {
  const fileId = file.access.identity.fileId;
  if (file.searchMatch && file.searchBreadcrumbs && fileId) {
    if (searchRevealFileId === fileId) return;
    const projectId = props.workspace.projectId;
    const generation = ++searchRevealGeneration;
    searchRevealFileId = fileId;
    closeDetail();
    browserError.value = null;
    void controller.revealSearchResult(file)
      .then(() => {
        if (
          !active
          || generation !== searchRevealGeneration
          || projectId !== props.workspace.projectId
        ) return;
        keywordDraft.value = '';
        fileKind.value = '';
        selectFileDetail(file);
      })
      .catch((error) => {
        if (
          !active
          || generation !== searchRevealGeneration
          || projectId !== props.workspace.projectId
        ) return;
        handleBrowserError(error);
      })
      .finally(() => {
        if (generation === searchRevealGeneration) {
          searchRevealFileId = null;
        }
      });
    return;
  }
  searchRevealGeneration += 1;
  searchRevealFileId = null;
  selectFileDetail(file);
}

function selectFileDetail(file: FileBrowserFile): void {
  const requestedProjectId = props.workspace.projectId;
  clearThumbnail();
  selectedFile.value = file;
  detailDrawerOpen.value = window.matchMedia('(max-width: 960px)').matches;
  const fileId = file.access.identity.fileId;
  if (!fileId) return;
  void loadVersions(fileId);
  const detailRequest = detailRequestGate.begin(requestedProjectId, fileId);
  void readUnifiedFileDetail(props.workspace, fileId)
    .then((detail) => {
      if (
        !active
        || !detailRequestGate.isCurrent(
          detailRequest,
          props.workspace.projectId,
          selectedFile.value?.access.identity.fileId
        )
      ) {
        return;
      }
      selectedFile.value = detail;
      void loadThumbnail(detail, detailRequest);
    })
    .catch((error) => {
      if (
        !active
        || !detailRequestGate.isCurrent(
          detailRequest,
          props.workspace.projectId,
          selectedFile.value?.access.identity.fileId
        )
      ) {
        return;
      }
      const message = friendlyCollaborationError(error);
      if (isWorkspaceSessionInvalid(error)) {
        emit('sessionInvalid', message);
        return;
      }
      browserError.value = message;
    });
}

function openModelPreview(file: FileBrowserFile): void {
  if (typeof openTemporaryPublishedPreviewIfAvailable === 'function' && openTemporaryPublishedPreviewIfAvailable(file)) {
    return;
  }
  const { fileId, revisionId } = file.access.identity;
  if (!modelPreviewEnabled.value || !fileId || file.access.projectId !== String(props.workspace.projectId)) return;
  if (!revisionId?.trim()) {
    browserError.value = '暂时无法确认文件版本，请刷新文件列表后重新打开。';
    return;
  }
  emit('openModelPreview', fileId, revisionId, file.bimPreviewReadyRevisionId === revisionId);
}

function openTemporaryLightweightDialog(file: FileBrowserFile): void {
  const { fileId, revisionId } = file.access.identity;
  if (!temporaryLightweightEnabled.value || !fileId || file.access.projectId !== String(props.workspace.projectId)) {
    return;
  }
  if (!revisionId?.trim()) {
    browserError.value = '暂时无法确认文件版本，请刷新文件列表后重新发起轻量化。';
    return;
  }
  temporaryLightweightError.value = null;
  temporaryLightweightTarget.value = {
    projectId: props.workspace.projectId,
    fileId,
    fileName: file.name,
    expectedSourceRevisionId: revisionId,
    versionLabel: Number.isSafeInteger(file.currentRevisionNumber) ? `v${file.currentRevisionNumber}` : 'v1'
  };
}

function closeTemporaryLightweightDialog(): void {
  if (temporaryLightweightSubmitting.value) return;
  temporaryLightweightTarget.value = null;
  temporaryLightweightError.value = null;
}

async function submitTemporaryLightweight(payload: { expiryDays: number; generateQr: boolean }): Promise<void> {
  const target = temporaryLightweightTarget.value;
  if (!target || temporaryLightweightSubmitting.value) return;
  const workspace = props.workspace;
  const generation = ++temporaryLightweightGeneration;
  temporaryLightweightSubmitting.value = true;
  temporaryLightweightError.value = null;
  try {
    const runOp = props.runWorkspaceOperation ?? (<T>(operation: () => Promise<T>) => operation());
    await runOp(() => createTemporaryPublication(target.projectId, {
      fileId: target.fileId,
      expectedSourceRevisionId: target.expectedSourceRevisionId,
      expiryDays: payload.expiryDays,
      generateQr: payload.generateQr
    }));
    if (!active || generation !== temporaryLightweightGeneration || props.workspace !== workspace || props.workspace.projectId !== target.projectId) {
      return;
    }
    temporaryLightweightTarget.value = null;
    temporaryLightweightError.value = null;
    browserError.value = null;
    downloadStatusMessage.value = `已将「${target.fileName}」加入轻量化队列（链接有效期 ${payload.expiryDays} 天），可在顶栏「队列」查看进度。`;
    if (typeof window !== 'undefined') {
      window.dispatchEvent(new CustomEvent('collab:ifc-queue-changed', {
        detail: { projectId: target.projectId }
      }));
    }
  } catch (error) {
    if (!active || generation !== temporaryLightweightGeneration || props.workspace !== workspace || props.workspace.projectId !== target.projectId) {
      return;
    }
    const message = friendlyCollaborationError(error);
    if (isWorkspaceSessionInvalid(error)) {
      temporaryLightweightTarget.value = null;
      emit('sessionInvalid', message);
      return;
    }
    temporaryLightweightError.value = message;
  } finally {
    if (generation === temporaryLightweightGeneration) {
      temporaryLightweightSubmitting.value = false;
    }
  }
}

async function loadThumbnail(
  file: FileBrowserFile,
  detailRequest: FileDetailRequest
): Promise<void> {
  const fileId = file.access.identity.fileId;
  const thumbnail = file.thumbnail;
  if (!fileId || !thumbnail) return;
  thumbnailLoading.value = true;
  try {
    const ticket = await issueUnifiedFileThumbnailTicket(
      props.workspace,
      fileId,
      thumbnail.revisionId,
      thumbnail.contentType
    );
    if (
      !active
      || !detailRequestGate.isCurrent(
        detailRequest,
        props.workspace.projectId,
        selectedFile.value?.access.identity.fileId
      )
      || selectedFile.value?.thumbnail?.revisionId !== ticket.revisionId
    ) return;
    thumbnailSrc.value = ticket.contentPath;
  } catch (error) {
    if (
      isWorkspaceSessionInvalid(error)
      && detailRequestGate.isCurrent(
        detailRequest,
        props.workspace.projectId,
        selectedFile.value?.access.identity.fileId
      )
    ) {
      emit('sessionInvalid', friendlyCollaborationError(error));
    }
  } finally {
    if (detailRequestGate.isCurrent(
      detailRequest,
      props.workspace.projectId,
      selectedFile.value?.access.identity.fileId
    )) {
      thumbnailLoading.value = false;
    }
  }
}

function openTemporaryPublishedPreviewIfAvailable(file: FileBrowserFile): boolean {
  if (!isTemporaryWorkspace.value) {
    return false;
  }
  const { fileId, revisionId } = file.access.identity;
  if (!fileId || file.access.projectId !== String(props.workspace.projectId)) {
    return true;
  }
  if (!revisionId?.trim()) {
    browserError.value = '暂时无法确认文件版本，请刷新文件列表后重试。';
    return true;
  }
  const published = temporaryPublications.value.find(
    (item) => item.active && item.fileId === fileId && item.revisionId === revisionId && item.viewerUrl
  );
  if (published) {
    const resolved = resolveSafePublicViewerUrl(published.viewerUrl);
    if (resolved.ok) {
      browserError.value = null;
      window.open(resolved.url, '_blank', 'noopener,noreferrer');
      downloadStatusMessage.value = `已通过 COS 加速通道在新标签页打开「${file.name}」公开预览。`;
      return true;
    }
  }
  if (temporaryLightweightEnabled.value) {
    openTemporaryLightweightDialog(file);
    return true;
  }
  return false;
}

async function refreshTemporaryPublications(workspace: ActiveCollaborationWorkspace): Promise<void> {
  if (!active || props.workspace !== workspace) return;
  const generation = ++temporaryPublicationsGeneration;
  temporaryPublicationsAbort?.abort();
  const controller = new AbortController();
  temporaryPublicationsAbort = controller;
  try {
    const list = await listTemporaryPublications(workspace.projectId, controller.signal);
    if (!active || controller.signal.aborted || generation !== temporaryPublicationsGeneration || props.workspace !== workspace) {
      return;
    }
    temporaryPublications.value = [...list.activeItems, ...list.inProgressItems, ...list.expiredItems];
  } catch {
    // 临时发布列表读取失败不影响文件列表基础浏览
  }
}

function onTemporaryQueueChanged(event: Event): void {
  const detail = (event as CustomEvent<{ projectId?: number }>).detail;
  if (!isTemporaryWorkspace.value) return;
  if (!detail?.projectId || detail.projectId === props.workspace.projectId) {
    void refreshTemporaryPublications(props.workspace);
  }
}

function clearThumbnail(): void {
  thumbnailSrc.value = null;
  thumbnailLoading.value = false;
}

async function loadVersions(fileId: string): Promise<void> {
  const generation = ++versionGeneration;
  const projectId = props.workspace.projectId;
  versionPage.value = null;
  versionLoading.value = true;
  versionError.value = null;
  try {
    const page = await commandPort.readVersions(props.workspace, fileId);
    if (!isVersionCurrent(generation, projectId, fileId)) return;
    versionPage.value = page;
  } catch (error) {
    if (!isVersionCurrent(generation, projectId, fileId)) return;
    const message = friendlyCollaborationError(error);
    if (isWorkspaceSessionInvalid(error)) {
      emit('sessionInvalid', message);
      return;
    }
    versionError.value = message;
  } finally {
    if (isVersionCurrent(generation, projectId, fileId)) {
      versionLoading.value = false;
    }
  }
}

function isVersionCurrent(
  generation: number,
  projectId: number,
  fileId: string
): boolean {
  return active
    && generation === versionGeneration
    && projectId === props.workspace.projectId
    && fileId === selectedFile.value?.access.identity.fileId;
}

function resetVersionState(): void {
  failedOfficePreview.value = null;
  versionGeneration += 1;
  versionPage.value = null;
  versionLoading.value = false;
  versionBusy.value = false;
  versionPreviewRevision.value = null;
  versionError.value = null;
  versionPreviewStatus.value = null;
}

async function previewFile(file: FileBrowserFile): Promise<void> {
  if (fileBrowserAvailability(file) === 'NAS_READ_ONLY') {
    const fileId = file.access.identity.fileId;
    if (!fileId || actionKey.value || !fileBrowserReadOnlyNasActions(file).includes('PREVIEW')) return;
    const nasPreviewUrl = currentNasFilePreviewPath(props.workspace, fileId);
    const popup = window.open('about:blank', '_blank');
    if (popup) {
      try {
        popup.opener = null;
      } catch {
        // Some browsers protect the opener property; the controlled URL stays same-origin.
      }
      popup.location.href = nasPreviewUrl;
    } else {
      window.location.assign(nasPreviewUrl);
    }
    return;
  }
  if (!fileBrowserCanPreview(file)) return;
  failedOfficePreview.value = null;
  const fileId = file.access.identity.fileId;
  if (!fileId || actionKey.value) return;
  const projectId = props.workspace.projectId;
  const workspace = props.workspace;
  const revisionId = file.access.identity.revisionId;
  const requestedActionKey = `preview:${fileId}`;
  const popup = window.open('about:blank', '_blank');
  if (popup) {
    try {
      popup.opener = null;
    } catch {
      // Some browsers protect the opener property; the controlled URL stays same-origin.
    }
  }
  actionKey.value = requestedActionKey;
  const actionRequest = actionRequestGate.begin(projectId, requestedActionKey);
  browserError.value = null;
  try {
    const previewResult = await dispatchFileReadAction(
      'PREVIEW',
      {
        preview: () => waitForOfficePreview(
          () => revisionId
            ? issueUnifiedFileRevisionAccessTicket(workspace, fileId, revisionId, 'PREVIEW')
            : issueUnifiedFileAccessTicket(workspace, fileId, 'PREVIEW'),
          {
            canRetry: Boolean(revisionId),
            isCurrent: () => active && props.workspace === workspace && !popup?.closed
              && actionRequestGate.isCurrent(actionRequest, props.workspace.projectId, actionKey.value),
            onPending: () => {
              filePreviewStatus.value = '正在生成预览，完成后将自动打开。';
              showPreviewPending(popup);
            }
          }
        ),
        download: async () => {
          throw new Error('预览动作不得调用下载决策');
        }
      }
    );
    const ticket = previewResult.value;
    if (
      !ticket || !active || props.workspace !== workspace
      || !actionRequestGate.isCurrent(
        actionRequest,
        props.workspace.projectId,
        actionKey.value
      )
    ) {
      popup?.close();
      return;
    }
    if (popup) {
      popup.location.href = ticket.contentPath;
    } else {
      window.location.assign(ticket.contentPath);
    }
  } catch (error) {
    popup?.close();
    if (
      active
      && actionRequestGate.isCurrent(
        actionRequest,
        props.workspace.projectId,
        actionKey.value
      )
    ) {
      if (error instanceof ApiError && error.code === 'OFFICE_PREVIEW_FAILED' && revisionId) {
        failedOfficePreview.value = { projectId, fileId, revisionId };
      }
      handleFileActionError(error);
    }
  } finally {
    if (actionRequestGate.isCurrent(
      actionRequest,
      props.workspace.projectId,
      actionKey.value
    )) {
      actionKey.value = null;
      filePreviewStatus.value = null;
    }
  }
}

async function downloadFile(file: FileBrowserFile): Promise<void> {
  const fileId = file.access.identity.fileId;
  if (!fileId) return;
  if (fileBrowserAvailability(file) === 'NAS_READ_ONLY') {
    if (!fileBrowserReadOnlyNasActions(file).includes('DOWNLOAD')) return;
    handoffFileDownload(currentNasFileDownloadPath(props.workspace, fileId));
    if (active) downloadStatusMessage.value = '已交给浏览器，请在浏览器下载列表查看。';
    return;
  }
  if (!fileBrowserActions(file).includes('DOWNLOAD')) return;
  const handedOff = await downloads.value.request({ fileId, name: file.name, revisionId: file.access.identity.revisionId });
  if (active && handedOff) downloadStatusMessage.value = '已交给浏览器，请在浏览器下载列表查看。';
}

function isDownloadPreparing(file: FileBrowserFile, revisionId?: string): boolean {
  const fileId = file.access.identity.fileId;
  return !!fileId && downloads.value.isPreparing({ fileId, revisionId: revisionId ?? file.access.identity.revisionId });
}

async function previewVersion(version: UnifiedFileFileVersion): Promise<void> {
  await openFixedVersion(version, 'PREVIEW');
}

async function downloadVersion(version: UnifiedFileFileVersion): Promise<void> {
  const file = selectedFile.value;
  const fileId = file?.access.identity.fileId;
  if (!fileId || !file || !isReadableFileVersion(version.status) || !fileBrowserActions(file).includes('DOWNLOAD')) return;
  const handedOff = await downloads.value.request({ fileId, name: version.originalName,
    revisionId: version.revisionId, requestRevisionId: version.revisionId });
  if (active && handedOff) downloadStatusMessage.value = '已交给浏览器，请在浏览器下载列表查看。';
}

async function openFixedVersion(
  version: UnifiedFileFileVersion,
  action: 'PREVIEW'
): Promise<void> {
  const fileId = selectedFile.value?.access.identity.fileId;
  if (!fileId || versionPreviewRevision.value || !isReadableFileVersion(version.status)) return;
  if (!selectedFile.value || !fileBrowserActions(selectedFile.value).includes('PREVIEW')
    || !isControlledPreviewSupported(version.contentType, version.originalName)) return;
  const generation = versionGeneration;
  const projectId = props.workspace.projectId;
  const workspace = props.workspace;
  const popup = action === 'PREVIEW' ? window.open('about:blank', '_blank') : null;
  versionPreviewRevision.value = version.revisionId;
  versionError.value = null;
  failedOfficePreview.value = null;
  try {
    const ticket = await waitForOfficePreview(
      () => issueUnifiedFileRevisionAccessTicket(workspace, fileId, version.revisionId, action),
      {
        isCurrent: () => props.workspace === workspace && !popup?.closed && isVersionCurrent(generation, projectId, fileId),
        onPending: () => {
          versionPreviewStatus.value = '正在生成该版本的预览，完成后将自动打开。';
          showPreviewPending(popup);
        }
      }
    );
    if (!ticket || !isVersionCurrent(generation, projectId, fileId) || props.workspace !== workspace) {
      popup?.close();
      return;
    }
    if (popup) {
      popup.opener = null;
      popup.location.href = ticket.contentPath;
    } else {
      window.location.assign(ticket.contentPath);
    }
  } catch (error) {
    popup?.close();
    if (isVersionCurrent(generation, projectId, fileId)) {
      if (error instanceof ApiError && error.code === 'OFFICE_PREVIEW_FAILED') {
        failedOfficePreview.value = { projectId, fileId, revisionId: version.revisionId };
      }
      versionError.value = friendlyCollaborationError(error);
    }
  } finally {
    if (isVersionCurrent(generation, projectId, fileId)) {
      versionPreviewRevision.value = null;
      versionPreviewStatus.value = null;
    }
  }
}

async function retryOfficePreview(): Promise<void> {
  const target = failedOfficePreview.value;
  if (!target || actionKey.value || versionBusy.value || target.projectId !== props.workspace.projectId) return;
  const workspace = props.workspace;
  const popup = window.open('about:blank', '_blank');
  showPreviewPending(popup);
  const requestedKey = `office-retry:${target.fileId}:${target.revisionId}`;
  actionKey.value = requestedKey;
  const request = actionRequestGate.begin(target.projectId, requestedKey);
  const current = () => active && props.workspace === workspace && failedOfficePreview.value === target && !popup?.closed
    && actionRequestGate.isCurrent(request, props.workspace.projectId, actionKey.value);
  try {
    await retryUnifiedFileOfficePreview(workspace, target.fileId, target.revisionId);
    if (!current()) { popup?.close(); return; }
    browserError.value = null;
    versionError.value = null;
    const ticket = await waitForOfficePreview(
      () => issueUnifiedFileRevisionAccessTicket(workspace, target.fileId, target.revisionId, 'PREVIEW'),
      { isCurrent: current, onPending: () => { filePreviewStatus.value = '正在重新生成预览，完成后将自动打开。'; } }
    );
    if (!ticket || !current()) { popup?.close(); return; }
    failedOfficePreview.value = null;
    if (popup) popup.location.href = ticket.contentPath;
    else window.location.assign(ticket.contentPath);
  } catch (error) {
    popup?.close();
    if (active && props.workspace === workspace && actionRequestGate.isCurrent(request, props.workspace.projectId, actionKey.value)) {
      if (!(error instanceof ApiError) || error.code !== 'OFFICE_PREVIEW_FAILED') failedOfficePreview.value = null;
      handleFileActionError(error);
    }
  } finally {
    if (actionRequestGate.isCurrent(request, props.workspace.projectId, actionKey.value)) {
      actionKey.value = null;
      filePreviewStatus.value = null;
    }
  }
}

function showPreviewPending(popup: Window | null): void {
  if (!popup || popup.closed) return;
  try {
    popup.opener = null;
    popup.document.title = '正在生成预览';
    const notice = popup.document.createElement('p');
    notice.setAttribute('role', 'status');
    notice.textContent = '正在生成预览，完成后将自动打开。关闭此页可停止等待。';
    popup.document.body.replaceChildren(notice);
  } catch {
    // The file workspace also announces progress if the popup is inaccessible.
  }
}

async function switchVersion(version: UnifiedFileFileVersion): Promise<void> {
  const fileId = selectedFile.value?.access.identity.fileId;
  const fileRowVersion = versionPage.value?.fileRowVersion;
  if (
    !fileId
    || version.current
    || !isReadableFileVersion(version.status)
    || versionBusy.value
    || !Number.isSafeInteger(fileRowVersion)
  ) return;
  const generation = versionGeneration;
  const projectId = props.workspace.projectId;
  versionBusy.value = true;
  versionError.value = null;
  try {
    await commandPort.switchCurrentVersion(
      props.workspace,
      fileId,
      version.revisionId,
      { expectedFileRowVersion: fileRowVersion! }
    );
    if (!isVersionCurrent(generation, projectId, fileId)) return;
    await refreshSelectedFile(fileId);
  } catch (error) {
    if (isVersionCurrent(generation, projectId, fileId)) {
      versionError.value = friendlyCollaborationError(error);
    }
  } finally {
    if (isVersionCurrent(generation, projectId, fileId)) versionBusy.value = false;
  }
}

async function uploadVersion(file: File): Promise<void> {
  const fileId = selectedFile.value?.access.identity.fileId;
  const fileRowVersion = versionPage.value?.fileRowVersion;
  if (
    !fileId
    || versionUploadController.running
    || !Number.isSafeInteger(fileRowVersion)
  ) return;
  versionError.value = null;
  if (scopedTransfers.value?.uploads.isExecuting || recoveryBusy.value || uploadController.running) {
    versionError.value = '有文件正在上传，请等待当前上传结束后再追加版本。';
    return;
  }
  try {
    await versionUploadController.start(
      props.workspace,
      fileId,
      fileRowVersion!,
      file
    );
    await refreshSelectedFile(fileId);
  } catch (error) {
    versionError.value = friendlyCollaborationError(error);
  }
}

async function refreshSelectedFile(fileId: string): Promise<void> {
  const projectId = props.workspace.projectId;
  const detail = await readUnifiedFileDetail(props.workspace, fileId);
  if (
    !active
    || projectId !== props.workspace.projectId
    || selectedFile.value?.access.identity.fileId !== fileId
  ) return;
  selectedFile.value = detail;
  await Promise.all([controller.refreshAll(), loadVersions(fileId)]);
}

function handleFileActionError(error: unknown): void {
  if (!active) return;
  const message = friendlyCollaborationError(error);
  if (isWorkspaceSessionInvalid(error)) {
    emit('sessionInvalid', message);
    return;
  }
  browserError.value = message;
}

function closeDetail(): void {
  detailRequestGate.invalidate();
  clearThumbnail();
  versionUploadController.reset();
  resetVersionState();
  selectedFile.value = null;
  detailDrawerOpen.value = false;
}

function resetSelection(): void {
  selectionController.clear();
  syncBatchSelection();
  closeDetail();
}

function toggleSelectionMode(): void {
  selectionMode.value = !selectionMode.value;
  if (!selectionMode.value) clearBatchSelection();
}

function toggleResourceSelection(
  resource: FileSelectableResource,
  extendRange: boolean
): void {
  if (!selectionMode.value) selectionMode.value = true;
  selectionController.toggle(resource, currentPageResources.value, extendRange);
  syncBatchSelection();
}

function selectCurrentPage(): void {
  selectionController.selectPage(currentPageResources.value);
  syncBatchSelection();
}

function clearBatchSelection(): void {
  selectionController.clear();
  syncBatchSelection();
}

function syncBatchSelection(): void {
  selectedKeys.value = selectionController.selectedKeys;
  selectedResources.value = selectionController.selected;
  selectionActions.value = selectionController.actionIntersection;
}

function openCreateDirectory(): void {
  if (!canCreateDirectory.value) return;
  commandAction.value = 'CREATE_DIR';
  commandResource.value = null;
  commandTargetDirectoryId.value = controller.page.location.directoryId;
  commandTargetDirectoryName.value = currentDirectoryName.value;
  commandError.value = null;
}

function openCommand(
  resource: FileBrowserDirectory | FileBrowserFile,
  action: FileAction
): void {
  if (
    action !== 'RENAME'
    && action !== 'MOVE'
    && action !== 'COPY'
    && action !== 'TRASH'
  ) return;
  if (!resource.access.allowedActions.includes(action)) return;
  if (
    resource.access.resourceType === 'FILE'
    && !fileBrowserActions(resource as FileBrowserFile).includes(action)
  ) return;
  commandAction.value = action;
  commandResource.value = resource;
  commandTargetDirectoryId.value = controller.page.location.directoryId;
  commandTargetDirectoryName.value = currentDirectoryName.value;
  commandError.value = null;
}

function selectCommandTarget(directory: FileDirectoryNode | null): void {
  commandTargetDirectoryId.value = directory?.directoryId ?? null;
  commandTargetDirectoryName.value = directory?.name ?? '项目文件';
}

function closeCommand(): void {
  if (commandBusy.value) return;
  resetCommandState();
}

function resetCommandState(): void {
  commandBusy.value = false;
  commandAction.value = null;
  commandResource.value = null;
  commandTargetDirectoryId.value = null;
  commandTargetDirectoryName.value = '项目文件';
  commandError.value = null;
}

async function executeCommand(payload: {
  name: string;
  targetDirectoryId: string | null;
}): Promise<void> {
  const action = commandAction.value;
  if (!action || commandBusy.value) return;
  const generation = ++commandGeneration;
  const projectId = props.workspace.projectId;
  commandBusy.value = true;
  commandError.value = null;
  try {
    if (action === 'CREATE_DIR') {
      const parent = requireDirectoryAccess(controller.page.location.directoryId);
      await commandPort.createDirectory(props.workspace, {
        parentDirectoryId: requireDirectoryId(parent),
        name: payload.name,
        expectedParentRowVersion: requireRowVersion(parent.rowVersion)
      }, createCommandKey('create-directory'));
    } else {
      const resource = commandResource.value;
      if (!resource) return;
      const rowVersion = requireRowVersion(resource.access.rowVersion);
      const directoryId = resource.access.identity.directoryId;
      const fileId = resource.access.identity.fileId;
      if (action === 'RENAME') {
        if (resource.access.resourceType === 'DIRECTORY' && directoryId) {
          await commandPort.renameDirectory(props.workspace, directoryId, {
            name: payload.name,
            expectedRowVersion: rowVersion
          });
        } else if (fileId) {
          await commandPort.renameFile(props.workspace, fileId, {
            name: payload.name,
            expectedRowVersion: rowVersion
          });
        }
      } else if (action === 'MOVE') {
        const target = requireDirectoryAccess(payload.targetDirectoryId);
        const request = {
          targetDirectoryId: requireDirectoryId(target),
          expectedRowVersion: rowVersion,
          expectedTargetRowVersion: requireRowVersion(target.rowVersion)
        };
        if (resource.access.resourceType === 'DIRECTORY' && directoryId) {
          await commandPort.moveDirectory(props.workspace, directoryId, request);
        } else if (fileId) {
          await commandPort.moveFile(props.workspace, fileId, request);
        }
      } else if (action === 'COPY') {
        const target = requireDirectoryAccess(payload.targetDirectoryId);
        const request = {
          targetDirectoryId: requireDirectoryId(target),
          targetName: payload.name || null,
          expectedSourceRowVersion: rowVersion,
          expectedTargetRowVersion: requireRowVersion(target.rowVersion)
        };
        if (resource.access.resourceType === 'DIRECTORY' && directoryId) {
          const task = await commandPort.copyDirectory(
            props.workspace,
            directoryId,
            request,
            createCommandKey('copy-directory')
          );
          addLongTask(task);
        } else if (fileId) {
          await commandPort.copyFile(
            props.workspace,
            fileId,
            request,
            createCommandKey('copy-file')
          );
        }
      } else if (action === 'TRASH') {
        const request = { reason: null, expectedRowVersion: rowVersion };
        if (resource.access.resourceType === 'DIRECTORY' && directoryId) {
          await commandPort.trashDirectory(props.workspace, directoryId, request);
        } else if (fileId) {
          await commandPort.trashFile(props.workspace, fileId, request);
        }
      }
    }
    if (!isCommandCurrent(generation, projectId)) return;
    commandBusy.value = false;
    closeCommand();
    resetSelection();
    await controller.refreshAll();
  } catch (error) {
    if (!isCommandCurrent(generation, projectId)) return;
    commandError.value = friendlyCollaborationError(error);
  } finally {
    if (isCommandCurrent(generation, projectId)) commandBusy.value = false;
  }
}

function openBatchCommand(action: FileBatchAction): void {
  if (
    batchBusy.value
    || selectedResources.value.length === 0
    || !selectionActions.value.includes(action)
  ) return;
  batchAction.value = action;
  batchTargetDirectoryId.value = controller.page.location.directoryId;
  batchTargetDirectoryName.value = currentDirectoryName.value;
  batchError.value = null;
}

function selectBatchTarget(directory: FileDirectoryNode | null): void {
  batchTargetDirectoryId.value = directory?.directoryId ?? null;
  batchTargetDirectoryName.value = directory?.name ?? '项目文件';
}

function closeBatchCommand(force = false): void {
  if (batchBusy.value && !force) return;
  batchAction.value = null;
  batchTargetDirectoryId.value = null;
  batchTargetDirectoryName.value = '项目文件';
  batchError.value = null;
  if (force) batchBusy.value = false;
}

async function executeBatchCommand(): Promise<void> {
  const action = batchAction.value;
  const resources = selectedResources.value;
  if (
    !action
    || batchBusy.value
    || !resources.length
    || !selectionActions.value.includes(action)
  ) return;
  const projectId = props.workspace.projectId;
  batchBusy.value = true;
  batchError.value = null;
  try {
    if (action === 'ZIP') {
      const task = await commandPort.prepareZip(
        props.workspace,
        {
          selections: resources.map((resource) => ({
            resourceType: resource.access.resourceType,
            resourceId: requireResourceId(resource),
            revisionId: resource.access.resourceType === 'FILE'
              ? resource.access.identity.revisionId
              : null,
            expectedRowVersion: requireRowVersion(resource.access.rowVersion)
          }))
        },
        createCommandKey('zip')
      );
      if (projectId !== props.workspace.projectId) return;
      addLongTask(task);
      taskDrawerOpen.value = true;
    } else {
      const needsTarget = action === 'MOVE' || action === 'COPY';
      const target = needsTarget
        ? requireDirectoryAccess(batchTargetDirectoryId.value)
        : null;
      const result = await commandPort.batch(
        props.workspace,
        {
          action,
          targetDirectoryId: target ? requireDirectoryId(target) : null,
          expectedTargetRowVersion: target
            ? requireRowVersion(target.rowVersion)
            : null,
          items: resources.map((resource) => ({
            resourceType: resource.access.resourceType,
            resourceId: requireResourceId(resource),
            targetName: null,
            expectedRowVersion: requireRowVersion(resource.access.rowVersion)
          }))
        },
        createCommandKey(`batch-${action.toLowerCase()}`)
      );
      if (projectId !== props.workspace.projectId) return;
      batchResult.value = result;
      try {
        addLongTask(await commandPort.readTask(props.workspace, result.taskId));
      } catch {
        // The per-item result is already authoritative; task status can be refreshed later.
      }
    }
    if (projectId !== props.workspace.projectId) return;
    closeBatchCommand(true);
    clearBatchSelection();
    selectionMode.value = false;
    await controller.refreshAll();
  } catch (error) {
    if (projectId === props.workspace.projectId) {
      batchError.value = friendlyCollaborationError(error);
    }
  } finally {
    if (projectId === props.workspace.projectId) batchBusy.value = false;
  }
}

function requireResourceId(resource: FileSelectableResource): string {
  const resourceId = resource.access.resourceType === 'FILE'
    ? resource.access.identity.fileId
    : resource.access.identity.directoryId;
  if (!resourceId) throw new Error('选中资源身份无效，请刷新后重试');
  return resourceId;
}

function addLongTask(task: UnifiedFileFileTask): void {
  if (!longTaskController.add(task)) return;
  taskRevision.value += 1;
  startTaskPolling();
}

function startTaskPolling(): void {
  if (taskPollTimer !== null) return;
  taskPollTimer = window.setInterval(() => {
    const activeTasks = longTaskController.tasks.filter((task) =>
      longTaskController.shouldPoll(task.taskId)
    );
    if (!activeTasks.length) {
      stopTaskPolling();
      return;
    }
    for (const task of activeTasks) void refreshLongTask(task, true);
  }, 2500);
}

function stopTaskPolling(): void {
  if (taskPollTimer === null) return;
  window.clearInterval(taskPollTimer);
  taskPollTimer = null;
}

async function refreshLongTask(
  task: UnifiedFileFileTask,
  silent = false
): Promise<void> {
  if (taskBusyId.value && !silent) return;
  if (!silent) taskBusyId.value = task.taskId;
  taskError.value = null;
  try {
    if (await longTaskController.refresh(task.taskId)) taskRevision.value += 1;
  } catch (error) {
    if (!silent) taskError.value = friendlyCollaborationError(error);
  } finally {
    if (!silent) taskBusyId.value = null;
  }
}

async function cancelLongTask(task: UnifiedFileFileTask): Promise<void> {
  if (taskBusyId.value) return;
  taskBusyId.value = task.taskId;
  taskError.value = null;
  try {
    if (await longTaskController.cancel(task.taskId)) taskRevision.value += 1;
  } catch (error) {
    taskError.value = friendlyCollaborationError(error);
  } finally {
    taskBusyId.value = null;
  }
}

async function downloadZipTask(task: UnifiedFileFileTask): Promise<void> {
  if (taskBusyId.value) return;
  taskBusyId.value = task.taskId;
  taskError.value = null;
  try {
    const ticket = await longTaskController.createZipDownloadTicket(task.taskId);
    window.location.assign(ticket.contentPath);
  } catch (error) {
    taskError.value = friendlyCollaborationError(error);
  } finally {
    taskBusyId.value = null;
  }
}

function resetUploadRecovery(): void {
  ++recoveryGeneration;
  recoverySessionId.value = null;
  recoveryEntries.value = [];
  recoveryLoading.value = false;
  recoveryBusy.value = false;
  recoveryError.value = null;
  recoveryStatus.value = '';
}

function dismissUploadRecovery(): void {
  if (recoveryBusy.value) return;
  resetUploadRecovery();
  // Closing this view is not an upload cancellation or a deletion of its hint.
}

async function discoverOriginalUpload(): Promise<void> {
  let receipt = null;
  try { receipt = readUploadRecoveryReceipt(window.sessionStorage, props.workspace.projectId); }
  catch { /* Private browsing can disable storage; route recovery remains available. */ }
  const sessionId = props.resumeUploadSessionId ?? receipt?.sessionId;
  if (sessionId) await loadOriginalUpload(sessionId);
}

async function loadOriginalUpload(sessionId: string): Promise<void> {
  if (scopedTransfers.value?.uploads.isExecuting) return;
  if (recoveryBusy.value || uploadController.running) return;
  const generation = ++recoveryGeneration;
  const workspace = props.workspace;
  recoverySessionId.value = sessionId;
  recoveryLoading.value = true;
  recoveryError.value = null;
  recoveryStatus.value = '';
  recoveryEntries.value = [];
  try {
    const session = await commandPort.readUpload(workspace, sessionId);
    if (!active || generation !== recoveryGeneration || workspace !== props.workspace) return;
    if (isExpiredOrCancelledUploadSession(session)) {
      clearRecoveryReceipt(workspace.projectId, sessionId);
      resetUploadRecovery();
      await controller.refreshAll();
      return;
    }
    const view = uploadRecoveryPanelRecord(session, workspace.projectId, sessionId);
    if (!view.ok) {
      clearRecoveryReceipt(workspace.projectId, sessionId);
      recoveryError.value = view.message;
      return;
    }
    // A mixed session may still be finalizing another entry. Do not offer a
    // transfer action that the exact recovery contract cannot safely attach.
    recoveryEntries.value = view.processing ? [] : view.entries;
    if (view.complete) {
      clearRecoveryReceipt(workspace.projectId, sessionId);
      recoveryStatus.value = '原上传已完成，无需重新上传。';
      await controller.refreshAll();
    } else if (view.processing) {
      recoveryStatus.value = '原上传正在服务端校验或安全检查，请稍后重新检查；不会重复提交。';
    }
  } catch (error) {
    if (!active || generation !== recoveryGeneration || workspace !== props.workspace) return;
    if (error instanceof ApiError && (error.status === 404 || error.status === 410)) {
      clearRecoveryReceipt(workspace.projectId, sessionId);
      resetUploadRecovery();
      return;
    }
    recoveryError.value = friendlyCollaborationError(error);
    if (isWorkspaceSessionInvalid(error)) emit('sessionInvalid', recoveryError.value);
  } finally {
    if (generation === recoveryGeneration) recoveryLoading.value = false;
  }
}

async function continueOriginalUpload(selections: RecoveryFileSelection[]): Promise<void> {
  if (scopedTransfers.value?.uploads.isExecuting) return;
  if (!recoverySessionId.value || recoveryBusy.value || recoveryLoading.value) return;
  const sessionId = recoverySessionId.value;
  const generation = recoveryGeneration;
  const workspace = props.workspace;
  recoveryBusy.value = true;
  recoveryError.value = null;
  recoveryStatus.value = '正在核对完整文件和已接收分片，尚未发送文件。';
  try {
    const result = await uploadController.recoverExisting(workspace, sessionId, selections);
    if (!active || generation !== recoveryGeneration || workspace !== props.workspace) return;
    if (!result.ok) {
      recoveryError.value = result.error.message;
      return;
    }
    recoveryEntries.value = [];
    recoveryStatus.value = '';
    if (result.state === 'AVAILABLE') {
      clearRecoveryReceipt(workspace.projectId, sessionId);
      await controller.refreshAll();
      return;
    }
    // Do not call openUpload: its new-upload reset must not discard recovered Files.
    uploadOpen.value = true;
    await uploadController.retry();
    if (!active || generation !== recoveryGeneration || workspace !== props.workspace) return;
    if (uploadController.error) throw uploadController.error;
    if (uploadController.tasks.some((task) => task.state === 'AVAILABLE')) await controller.refreshAll();
  } catch (error) {
    if (!active || generation !== recoveryGeneration || workspace !== props.workspace) return;
    uploadError.value = friendlyCollaborationError(error);
    recoveryError.value = uploadError.value;
    if (isWorkspaceSessionInvalid(error)) emit('sessionInvalid', uploadError.value);
  } finally {
    if (generation === recoveryGeneration) recoveryBusy.value = false;
  }
}

watch(() => uploadController.sessionId, (sessionId) => {
  if (!sessionId) return;
  const workspace = props.workspace;
  const request = ++receiptRequestGeneration;
  void commandPort.readUpload(workspace, sessionId).then((session) => {
    if (!active || workspace !== props.workspace
      || request !== receiptRequestGeneration || uploadController.sessionId !== sessionId
      || (uploadController.tasks.length > 0 && uploadController.tasks.every((task) => ['AVAILABLE', 'SKIPPED', 'CANCELLED'].includes(task.state)))) return;
    const receipt = createUploadRecoveryReceipt(session);
    const storage = recoveryStorage();
    if (receipt && storage) {
      const existing = readUploadRecoveryReceipt(storage, workspace.projectId);
      if (!existing || existing.sessionId === sessionId) saveUploadRecoveryReceipt(storage, receipt);
    }
  }).catch(() => { /* A hint failure never discards the active File or restarts an upload. */ });
});

watch(() => uploadController.tasks.map((task) => task.state).join(':'), () => {
  if (uploadController.tasks.length > 0
    && uploadController.tasks.every((task) => task.state === 'AVAILABLE' || task.state === 'SKIPPED')) {
    ++receiptRequestGeneration;
    clearRecoveryReceipt(props.workspace.projectId, uploadController.sessionId);
  }
});

function recoveryStorage(): Storage | null {
  try { return window.sessionStorage; } catch { return null; }
}

function clearRecoveryReceipt(projectId: number, sessionId: string | null): void {
  const storage = recoveryStorage();
  if (sessionId && storage && readUploadRecoveryReceipt(storage, projectId)?.sessionId === sessionId) {
    clearUploadRecoveryReceipt(storage, projectId);
  }
}

function cancelUpload(): void {
  const workspace = props.workspace;
  const projectId = props.workspace.projectId;
  const sessionId = uploadController.sessionId;
  const request = receiptRequestGeneration;
  runUpload(async () => {
    await uploadController.cancel();
    if (!active || workspace !== props.workspace || request !== receiptRequestGeneration
      || uploadController.sessionId !== sessionId) return;
    ++receiptRequestGeneration;
    const storage = recoveryStorage();
    if (storage && readUploadRecoveryReceipt(storage, projectId)?.sessionId === sessionId) {
      clearUploadRecoveryReceipt(storage, projectId);
    }
  });
}

function openUpload(): void {
  stageUpload();
}

function openDroppedFiles(files: File[]): void {
  dropUploadStatus.value = '';
  const target = captureUploadTarget();
  if (!target || !files.length) return rejectDroppedFiles('请退出搜索，再打开有上传权限的目录。');
  if (recoveryLoading.value || recoveryBusy.value || uploadController.running || versionUploadController.running) {
    return rejectDroppedFiles('正在处理原上传，请稍后再拖入文件。');
  }
  const outcome = scopedTransfers.value?.uploads.enqueue({
    workspace: target.workspace, targetDirectoryId: target.directoryId, targetDirectoryName: target.name,
    browserDirectoryId: target.browserDirectoryId, expectedTargetRowVersion: target.rowVersion,
    files, modelGrant: temporaryModelUploadPolicy.grantFor(target.workspace), automaticDrop: true,
    canAppendVersions: props.canAppendVersions === true
  });
  if (!outcome?.ok) return rejectDroppedFiles(outcome?.message ?? '项目连接正在核验，请稍后再拖入文件。');
  browserError.value = null;
  dropUploadStatus.value = `${files.length} 个文件已加入上传队列，目标：${target.name}。`;
}

function rejectDroppedFiles(message: string): void {
  dropUploadStatus.value = '';
  browserError.value = message;
}

function captureUploadTarget() {
  const { workspace } = props;
  const { page, query, loading } = controller;
  const directory = controller.page.currentDirectoryAccess;
  const directoryId = directory.identity.directoryId;
  const rowVersion = directory.rowVersion;
  if (loading || query.keyword.trim() || !(Date.parse(workspace.expiresAt) > Date.now())
    || page.projectId !== String(workspace.projectId) || query.projectId !== workspace.projectId
    || page.location.directoryId !== query.directoryId || !directoryId
    || (page.location.directoryId !== null && page.location.directoryId !== directoryId)
    || directory.projectId !== page.projectId || directory.resourceType !== 'DIRECTORY' || directory.lifecycleState !== 'ACTIVE'
    || !directory.allowedActions.includes('UPLOAD') || typeof rowVersion !== 'number'
    || !Number.isSafeInteger(rowVersion) || rowVersion < 0) return null;
  return { workspace, directoryId, rowVersion, browserDirectoryId: page.location.directoryId, name: currentDirectoryName.value };
}

function stageUpload(): void {
  const target = captureUploadTarget();
  if (!target) return;
  if (recoveryLoading.value || recoveryBusy.value || uploadController.running) {
    browserError.value = '正在处理原上传，请先完成或关闭恢复面板。';
    return;
  }
  if (uploadOpen.value) return;
  if (uploadController.sessionId && uploadController.tasks.some((task) => !['AVAILABLE', 'SKIPPED', 'CANCELLED'].includes(task.state))) {
    uploadOpen.value = true;
    return;
  }
  ++uploadGeneration;
  uploadController.reset();
  uploadError.value = null;
  uploadTarget.value = target;
  uploadOpen.value = true;
}

function sameUploadTarget(): boolean {
  const target = uploadTarget.value;
  const access = controller.page.currentDirectoryAccess;
  return !!target && canUpload.value && props.workspace === target.workspace
    && access.identity.directoryId === target.directoryId && access.rowVersion === target.rowVersion;
}

function closeUpload(): void {
  if (uploadController.running) return;
  ++uploadGeneration;
  uploadOpen.value = false;
  uploadTarget.value = null;
}

async function loadTemporaryModelUploadPolicy(workspace: ActiveCollaborationWorkspace): Promise<void> {
  const error = await temporaryModelUploadPolicy.load(workspace);
  if (!active || props.workspace !== workspace) return;
  if (error?.code === 'AUTH_REQUIRED') {
    emit('sessionInvalid', error.message);
    return;
  }
  if (temporaryModelUploadPolicy.grantFor(workspace)) {
    void refreshTemporaryPublications(workspace);
  }
}

function startUpload(files: File[]): void {
  const target = uploadTarget.value;
  if (!uploadOpen.value || !target || !files.length || !sameUploadTarget()) return;
  const workspace = props.workspace;
  const modelGrant = temporaryModelUploadPolicy.grantFor(workspace);
  if (transferScope && !scopedTransfers.value) {
    uploadError.value = '项目访问状态正在核验，请稍后重试。';
    uploadConfirmReset.value++;
    return;
  }
  if (scopedTransfers.value) {
    const outcome = scopedTransfers.value.uploads.enqueue({
      workspace, targetDirectoryId: target.directoryId, targetDirectoryName: target.name,
      browserDirectoryId: target.browserDirectoryId,
      expectedTargetRowVersion: target.rowVersion, files, modelGrant
    });
    if (!outcome.ok) {
      uploadError.value = outcome.message;
      uploadConfirmReset.value++;
      return;
    }
    closeUpload();
    return;
  }
  const generation = uploadGeneration;
  runUpload(async () => {
    await uploadController.start(
      workspace,
      target.directoryId,
      target.rowVersion,
      files,
      modelGrant
    );
    if (!active || workspace !== props.workspace || generation !== uploadGeneration) return;
    if (uploadController.tasks.some((task) => task.state === 'AVAILABLE')) {
      await controller.refreshAll();
    }
  });
}

function locateTransferDirectory(directoryId: string): void {
  keywordDraft.value = '';
  fileKind.value = '';
  run(() => controller.locateDirectory(directoryId));
}

function runUpload(operation: () => Promise<void>): void {
  const workspace = props.workspace;
  const generation = uploadGeneration;
  uploadError.value = null;
  void operation().then(() => {
    if (uploadController.error) throw uploadController.error;
  }).catch((error) => {
    if (!active || workspace !== props.workspace || generation !== uploadGeneration) return;
    if (isWorkspaceSessionInvalid(error)) {
      emit('sessionInvalid', friendlyCollaborationError(error));
      return;
    }
    uploadError.value = friendlyCollaborationError(error);
  });
}

function retryUpload(): void {
  const workspace = props.workspace;
  const generation = uploadGeneration;
  runUpload(async () => {
    await uploadController.retry();
    if (!active || workspace !== props.workspace || generation !== uploadGeneration) return;
    if (uploadController.tasks.some((task) => task.state === 'AVAILABLE')) {
      await controller.refreshAll();
    }
  });
}

function openTrash(): void {
  trashOpen.value = true;
  void loadTrash(true);
}

async function loadTrash(reset: boolean): Promise<void> {
  if (trashLoading.value) return;
  const projectId = props.workspace.projectId;
  const generation = commandGeneration;
  trashLoading.value = true;
  trashError.value = null;
  try {
    const page = await commandPort.readTrash(
      props.workspace,
      reset ? null : trashCursor.value,
      50
    );
    if (!active || generation !== commandGeneration || projectId !== props.workspace.projectId) return;
    trashItems.value = reset ? page.items : [...trashItems.value, ...page.items];
    trashCursor.value = page.nextCursor;
    trashHasMore.value = page.hasMore;
  } catch (error) {
    if (generation === commandGeneration) {
      trashError.value = friendlyCollaborationError(error);
    }
  } finally {
    if (generation === commandGeneration) trashLoading.value = false;
  }
}

async function restoreTrashEntry(item: UnifiedFileTrashEntry): Promise<void> {
  if (trashBusyKey.value) return;
  const projectId = props.workspace.projectId;
  const generation = commandGeneration;
  trashBusyKey.value = item.trashEntryId;
  trashError.value = null;
  try {
    await commandPort.restore(props.workspace, item.trashEntryId, {
      expectedRowVersion: item.rowVersion
    });
    if (!isCommandCurrent(generation, projectId)) return;
    await Promise.all([loadTrash(true), controller.refreshAll()]);
  } catch (error) {
    if (isCommandCurrent(generation, projectId)) {
      trashError.value = friendlyCollaborationError(error);
    }
  } finally {
    if (isCommandCurrent(generation, projectId)) trashBusyKey.value = null;
  }
}

function resetTrashState(): void {
  trashOpen.value = false;
  trashItems.value = [];
  trashCursor.value = null;
  trashHasMore.value = false;
  trashLoading.value = false;
  trashBusyKey.value = null;
  trashError.value = null;
}

function requireDirectoryAccess(directoryId: string | null) {
  const access = controller.accessForDirectory(directoryId);
  if (
    !access
    || access.projectId !== String(props.workspace.projectId)
    || access.resourceType !== 'DIRECTORY'
    || access.lifecycleState !== 'ACTIVE'
    || !Number.isSafeInteger(access.rowVersion)
    || !access.allowedActions.length
    || (directoryId !== null && access.identity.directoryId !== directoryId)
  ) {
    throw new Error('目标目录尚未加载或已无权访问');
  }
  return access;
}

function requireDirectoryId(access: { identity: { directoryId: string | null } }): string {
  const directoryId = access.identity.directoryId;
  if (!directoryId) throw new Error('目标目录身份无效，请刷新后重试');
  return directoryId;
}

function requireRowVersion(value: number | null): number {
  if (!Number.isSafeInteger(value)) throw new Error('目录版本已失效，请刷新后重试');
  return value!;
}

function createCommandKey(scope: string): string {
  return typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `${scope}-${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

function isCommandCurrent(generation: number, projectId: number): boolean {
  return active
    && generation === commandGeneration
    && projectId === props.workspace.projectId;
}
</script>

<style scoped>
.workspace-drop-upload-status { margin: 0 0 8px; color: var(--zy-muted); font-size: .875rem; overflow-wrap: anywhere; }
.office-preview-retry { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; padding: 12px; color: var(--zy-muted); }
.office-preview-retry button { min-height: 44px; border: 1px solid var(--zy-line); border-radius: 6px; padding: 8px 14px; background: transparent; color: inherit; cursor: pointer; }
.office-preview-retry button:disabled { opacity: .6; cursor: wait; }
.office-preview-retry button:focus-visible { outline: 2px solid var(--zy-blue); outline-offset: 2px; }
</style>

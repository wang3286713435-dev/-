<template>
  <div v-if="failedOfficePreview" class="office-preview-retry" role="status">
    <span>此版本的 Office 预览生成失败。</span>
    <button type="button" :disabled="Boolean(actionKey) || versionBusy" @click="retryOfficePreview">重新生成预览</button>
  </div>
  <FileManagerWorkspace
    :page="controller.page"
    :query="controller.query"
    :keyword-draft="keywordDraft"
    :tree="controller.tree"
    :selected-file="selectedFile"
    :thumbnail-src="thumbnailSrc"
    :thumbnail-loading="thumbnailLoading"
    :selected-key="selectedKey"
    :action-key="actionKey"
    :expanded-directory-ids="controller.expandedDirectoryIds"
    :loading-directory-ids="controller.loadingDirectoryIds"
    :can-back="controller.canBack"
    :can-forward="controller.canForward"
    :loading="controller.loading"
    :error-message="browserError"
    :status-message="filePreviewStatus || versionPreviewStatus"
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
    @download="downloadFile"
    @create-directory="openCreateDirectory"
    @upload="openUpload"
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
    :target-name="currentDirectoryName"
    :tasks="uploadController.tasks"
    :running="uploadController.running"
    :paused="uploadController.paused"
    :error-message="uploadError"
    @close="closeUpload"
    @start="startUpload"
    @pause="runUpload(() => uploadController.pause())"
    @resume="runUpload(() => uploadController.resume())"
    @cancel="runUpload(() => uploadController.cancel())"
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
</template>

<script setup lang="ts">
import {
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  shallowReactive,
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
  issueCollaborationFileDeliveryDownloadSession,
  issueUnifiedFileAccessTicket,
  issueUnifiedFileRevisionAccessTicket,
  retryUnifiedFileOfficePreview,
  issueUnifiedFileThumbnailTicket,
  readUnifiedFileDetail
} from '@/api/unified-file-browser-read-port';
import { ApiError } from '@/lib/api';
import { friendlyCollaborationError } from '@/api/collaboration';
import { createUnifiedFileCommandPort } from '@/api/unified-file-command-port';
import { FileBrowserController } from './file-browser-controller';
import FileBatchCommandDialog from './FileBatchCommandDialog.vue';
import FileBatchResultDialog from './FileBatchResultDialog.vue';
import { FileActionRequestGate } from './file-action-request-gate';
import { waitForOfficePreview } from './office-preview-wait';
import {
  FileDetailRequestGate,
  type FileDetailRequest
} from './file-detail-request-gate';
import { isControlledPreviewSupported } from './file-list';
import { fileBrowserActions, fileBrowserCanPreview } from './file-browser-resource';
import {
  saveFileModelPreviewReturnState,
  takeFileModelPreviewReturnState
} from './file-model-preview-return-state';
import { canOpenIfcFile } from './file-model-preview-eligibility';
import { UnifiedFileChangePoller } from './file-change-poller';
import FileManagerWorkspace from './FileManagerWorkspace.vue';
import FileLongTaskDrawer from './FileLongTaskDrawer.vue';
import FileCommandDialog from './FileCommandDialog.vue';
import FileTrashDrawer from './FileTrashDrawer.vue';
import FileUploadDialog from './FileUploadDialog.vue';
import { UnifiedFileUploadController } from './upload/file-upload-controller';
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
  canViewModel?: boolean;
}>();

const emit = defineEmits<{
  sessionInvalid: [message: string];
  openModelPreview: [fileId: string, expectedSourceRevisionId: string];
}>();

const modelPreviewEnabled = computed(() => props.canViewModel === true && import.meta.env.VITE_ENABLE_BIM_LW_V2_VIEWER === 'true');

const controller = shallowReactive(
  new FileBrowserController(
    props.workspace,
    createUnifiedFileBrowserReadPort()
  )
);
const commandPort = createUnifiedFileCommandPort();
const uploadController = shallowReactive(
  new UnifiedFileUploadController(commandPort)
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
const uploadError = ref<string | null>(null);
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
let taskPollTimer: number | null = null;
let commandGeneration = 0;
let searchRevealGeneration = 0;
let searchRevealFileId: string | null = null;
let changePoller: UnifiedFileChangePoller | null = null;
const actionKey = ref<string | null>(null);
const filePreviewStatus = ref<string | null>(null);
const failedOfficePreview = ref<{ projectId: number; fileId: string; revisionId: string } | null>(null);
const versionPreviewStatus = ref<string | null>(null);
const fileDeliveryDownloadRetryKeys = new Map<string, string>();
const actionRequestGate = new FileActionRequestGate();
const detailRequestGate = new FileDetailRequestGate();
let active = true;

const selectedKey = computed(() => {
  const fileId = selectedFile.value?.access.identity.fileId;
  return fileId ? `file:${fileId}` : null;
});
const canCreateDirectory = computed(() =>
  !controller.query.keyword
  && controller.page.currentDirectoryAccess.allowedActions.includes('CREATE_DIR')
  && Number.isSafeInteger(controller.page.currentDirectoryAccess.rowVersion)
);
const canUpload = computed(() =>
  !controller.query.keyword
  && controller.page.currentDirectoryAccess.allowedActions.includes('UPLOAD')
  && Number.isSafeInteger(controller.page.currentDirectoryAccess.rowVersion)
);
const currentDirectoryName = computed(() =>
  controller.page.location.breadcrumbs.at(-1)?.name ?? '项目文件'
);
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

watch(
  () => props.workspace.projectId,
  (projectId, previousProjectId) => {
    if (previousProjectId === undefined || projectId === previousProjectId) return;
    fileDeliveryDownloadRetryKeys.clear();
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
    filePreviewStatus.value = null;
    resetSelection();
    stopFileChangePolling();
    void replaceWorkspaceAndResumePolling(props.workspace);
  }
);

onMounted(() => {
  document.addEventListener('visibilitychange', handleVisibilityChange);
  void initializeAndStartPolling();
});

onBeforeUnmount(() => {
  active = false;
  searchRevealGeneration += 1;
  searchRevealFileId = null;
  fileDeliveryDownloadRetryKeys.clear();
  actionRequestGate.invalidate();
  detailRequestGate.invalidate();
  controller.invalidate();
  stopFileChangePolling();
  document.removeEventListener('visibilitychange', handleVisibilityChange);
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
    if (returnState) {
      keywordDraft.value = returnState.query.keyword;
      fileKind.value = returnState.query.fileKind;
      await controller.restore(returnState);
      await nextTick();
      window.scrollTo({ top: returnState.scrollY, behavior: 'auto' });
    } else {
      await controller.initialize();
    }
    if (active) startFileChangePolling(props.workspace);
  } catch (error) {
    handleBrowserError(error);
  }
}

async function replaceWorkspaceAndResumePolling(
  workspace: ActiveCollaborationWorkspace
): Promise<void> {
  try {
    await controller.replaceWorkspace(workspace);
    if (active && props.workspace.projectId === workspace.projectId) {
      startFileChangePolling(workspace);
    }
  } catch (error) {
    handleBrowserError(error);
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
  if (modelPreviewEnabled.value && canOpenIfcFile(file)) {
    selectFileDetail(file);
    return;
  }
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
  const fileId = file.access.identity.fileId;
  const revisionId = file.access.identity.revisionId;
  if (!modelPreviewEnabled.value || !fileId || !revisionId || !canOpenIfcFile(file)
    || file.access.projectId !== String(props.workspace.projectId)) return;
  saveFileModelPreviewReturnState(window.sessionStorage, {
    projectId: props.workspace.projectId,
    fileId,
    fileName: file.name,
    query: { ...controller.query },
    location: {
      directoryId: controller.page.location.directoryId,
      breadcrumbs: controller.page.location.breadcrumbs.map(
        (breadcrumb) => ({ ...breadcrumb })
      )
    },
    scrollY: Math.max(0, window.scrollY),
    savedAt: Date.now()
  });
  emit('openModelPreview', fileId, revisionId);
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
  versionError.value = null;
  versionPreviewStatus.value = null;
}

async function previewFile(file: FileBrowserFile): Promise<void> {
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
    const ticket = await waitForOfficePreview(
      () => revisionId
        ? issueUnifiedFileRevisionAccessTicket(workspace, fileId, revisionId, 'PREVIEW')
        : issueUnifiedFileAccessTicket(workspace, fileId, 'PREVIEW'),
      {
        canRetry: Boolean(revisionId),
        isCurrent: () => active && !popup?.closed && actionRequestGate.isCurrent(
          actionRequest, props.workspace.projectId, actionKey.value
        ),
        onPending: () => {
          filePreviewStatus.value = '正在生成预览，完成后将自动打开。';
          showPreviewPending(popup);
        }
      }
    );
    if (
      !ticket || !active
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
  if (!fileId || actionKey.value) return;
  const projectId = props.workspace.projectId;
  const requestedActionKey = `download:${fileId}`;
  const retryKey = `${projectId}:${fileId}`;
  const idempotencyKey = fileDeliveryDownloadRetryKeys.get(retryKey)
    ?? createFileDeliveryDownloadIdempotencyKey();
  fileDeliveryDownloadRetryKeys.set(retryKey, idempotencyKey);
  actionKey.value = requestedActionKey;
  const actionRequest = actionRequestGate.begin(projectId, requestedActionKey);
  browserError.value = null;
  try {
    const session = await issueCollaborationFileDeliveryDownloadSession(
      props.workspace,
      fileId,
      idempotencyKey
    );
    if (
      !active
      || !actionRequestGate.isCurrent(
        actionRequest,
        props.workspace.projectId,
        actionKey.value
      )
    ) return;
    fileDeliveryDownloadRetryKeys.delete(retryKey);
    window.location.assign(session.downloadUrl);
  } catch (error) {
    if (
      active
      && actionRequestGate.isCurrent(
        actionRequest,
        props.workspace.projectId,
        actionKey.value
      )
    ) {
      handleFileActionError(error);
    }
  } finally {
    if (actionRequestGate.isCurrent(
      actionRequest,
      props.workspace.projectId,
      actionKey.value
    )) {
      actionKey.value = null;
    }
  }
}

async function previewVersion(version: UnifiedFileFileVersion): Promise<void> {
  await openFixedVersion(version, 'PREVIEW');
}

async function downloadVersion(version: UnifiedFileFileVersion): Promise<void> {
  await openFixedVersion(version, 'DOWNLOAD');
}

async function openFixedVersion(
  version: UnifiedFileFileVersion,
  action: 'PREVIEW' | 'DOWNLOAD'
): Promise<void> {
  const fileId = selectedFile.value?.access.identity.fileId;
  if (!fileId || versionBusy.value || !isReadableFileVersion(version.status)) return;
  if (action === 'PREVIEW' && (!selectedFile.value
    || !fileBrowserActions(selectedFile.value).includes('PREVIEW')
    || !isControlledPreviewSupported(version.contentType, version.originalName))) return;
  const generation = versionGeneration;
  const projectId = props.workspace.projectId;
  const workspace = props.workspace;
  const popup = action === 'PREVIEW' ? window.open('about:blank', '_blank') : null;
  versionBusy.value = true;
  versionError.value = null;
  failedOfficePreview.value = null;
  try {
    const requestTicket = () => issueUnifiedFileRevisionAccessTicket(
      workspace, fileId, version.revisionId, action
    );
    const ticket = action === 'PREVIEW'
      ? await waitForOfficePreview(requestTicket, {
        isCurrent: () => !popup?.closed && isVersionCurrent(generation, projectId, fileId),
        onPending: () => {
          versionPreviewStatus.value = '正在生成该版本的预览，完成后将自动打开。';
          showPreviewPending(popup);
        }
      })
      : await requestTicket();
    if (!ticket || !isVersionCurrent(generation, projectId, fileId)) {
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
      if (action === 'PREVIEW' && error instanceof ApiError && error.code === 'OFFICE_PREVIEW_FAILED') {
        failedOfficePreview.value = { projectId, fileId, revisionId: version.revisionId };
      }
      versionError.value = friendlyCollaborationError(error);
    }
  } finally {
    if (isVersionCurrent(generation, projectId, fileId)) {
      versionBusy.value = false;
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
  const current = () => active && failedOfficePreview.value === target && !popup?.closed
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
    if (active && actionRequestGate.isCurrent(request, props.workspace.projectId, actionKey.value)) {
      if (!(error instanceof ApiError) || error.code !== 'OFFICE_PREVIEW_FAILED') failedOfficePreview.value = null;
      handleFileActionError(error);
    }
  } finally {
    if (actionRequestGate.isCurrent(request, props.workspace.projectId, actionKey.value)) {
      actionKey.value = null; filePreviewStatus.value = null;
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
    // The main file list also announces progress if the popup is inaccessible.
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

function createFileDeliveryDownloadIdempotencyKey(): string {
  return typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `collab-download-${Date.now()}-${Math.random().toString(36).slice(2)}`;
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

function openUpload(): void {
  if (!canUpload.value) return;
  uploadController.reset();
  uploadError.value = null;
  uploadOpen.value = true;
}

function closeUpload(): void {
  if (uploadController.running) return;
  uploadOpen.value = false;
}

function startUpload(files: File[]): void {
  const access = requireDirectoryAccess(controller.page.location.directoryId);
  runUpload(async () => {
    await uploadController.start(
      props.workspace,
      requireDirectoryId(access),
      requireRowVersion(access.rowVersion),
      files
    );
    if (uploadController.tasks.some((task) => task.state === 'AVAILABLE')) {
      await controller.refreshAll();
    }
  });
}

function runUpload(operation: () => Promise<void>): void {
  uploadError.value = null;
  void operation().catch((error) => {
    uploadError.value = friendlyCollaborationError(error);
  });
}

function retryUpload(): void {
  runUpload(async () => {
    await uploadController.retry();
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
.office-preview-retry { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; padding: 12px; color: var(--text-secondary, #526174); }
.office-preview-retry button { min-height: 44px; border: 1px solid var(--border-color, #cbd5e1); border-radius: 6px; padding: 8px 14px; background: transparent; color: inherit; cursor: pointer; }
.office-preview-retry button:disabled { opacity: .6; cursor: wait; }
.office-preview-retry button:focus-visible { outline: 2px solid #2563eb; outline-offset: 2px; }
</style>

<template>
  <section
    class="file-manager-workspace"
    :aria-busy="loading"
    aria-label="项目文件管理器"
    @dragenter="enterFileDrop"
    @dragover="offerFileDrop"
    @dragleave="leaveFileDrop"
    @drop="dropWorkspaceFiles"
  >
    <div
      ref="layoutRef"
      class="file-manager-layout"
      :class="{ 'is-resizing': resizingDirectory }"
      :style="layoutStyle"
      :inert="drawerOpen ? true : undefined"
    >
      <FileDirectoryNavigator
        class="file-manager-directory-pane"
        :tree="tree"
        :active-directory-id="query.directoryId"
        :expanded-directory-ids="expandedDirectoryIds"
        :loading-directory-ids="loadingDirectoryIds"
        :dragging-file-count="draggingFiles.length"
        :is-searching="Boolean(query.keyword)"
        @expand="emit('expandDirectory', $event)"
        @open="emit('openTreeDirectory', $event)"
        @open-root="emit('openRoot')"
        @drop-move-to-directory="handleTreeDropMove"
      />

      <div
        class="file-manager-resize-handle"
        role="separator"
        aria-label="调整目录宽度"
        aria-orientation="vertical"
        :aria-valuemin="MIN_DIRECTORY_PANE_WIDTH"
        :aria-valuemax="directoryPaneMaximum"
        :aria-valuenow="directoryPaneWidth"
        :aria-valuetext="`${directoryPaneWidth}px`"
        tabindex="0"
        title="拖动调整目录宽度，双击恢复默认"
        @pointerdown="startDirectoryResize"
        @pointercancel="stopDirectoryResize"
        @dblclick="resetDirectoryWidth"
        @keydown.left.prevent="nudgeDirectoryWidth(-24)"
        @keydown.right.prevent="nudgeDirectoryWidth(24)"
      />

      <section class="file-manager-content" aria-label="当前文件和目录">
        <div v-if="$slots.transfers" class="file-manager-transfers"><slot name="transfers" /></div>
        <FileBreadcrumbs
          :breadcrumbs="page.location.breadcrumbs"
          :can-back="canBack"
          :can-forward="canForward"
          @back="emit('back')"
          @forward="emit('forward')"
          @navigate="emit('navigateBreadcrumb', $event)"
        />

        <FileBrowserToolbar
          :keyword="keywordDraft"
          :file-kind="query.fileKind"
          :file-kinds="page.fileKinds"
          :disciplines="disciplines"
          :discipline-filter="disciplineFilter"
          :page-size="query.pageSize"
          :total="page.total"
          :loading="loading"
          :can-create-directory="canCreateDirectory"
          :can-upload="canUpload"
          :can-select="canSelect"
          :selection-mode="selectionMode"
          :selected-count="selectedKeys.length"
          @update:keyword="emit('update:keywordDraft', $event)"
          @update:file-kind="emit('update:fileKind', $event)"
          @update:discipline-filter="emit('update:disciplineFilter', $event)"
          @update:page-size="emit('update:pageSize', $event)"
          @search="emit('search')"
          @refresh="emit('refresh')"
          @open-directories="emit('openDirectoryDrawer')"
          @create-directory="emit('createDirectory')"
          @create-preset-directories="emit('createPresetDirectories')"
          @upload-files="emit('uploadFiles', $event)"
          @open-trash="emit('openTrash')"
          @toggle-selection="emit('toggleSelectionMode')"
        />

        <FileSelectionToolbar
          v-if="selectionMode"
          :selected-count="selectedKeys.length"
          :selected-ifc-count="selectedIfcCount"
          :can-batch-classify="Boolean(disciplines?.length)"
          :common-actions="selectionActions"
          :busy="batchBusy"
          @select-page="emit('selectPage')"
          @clear="emit('clearSelection')"
          @batch="emit('batch', $event)"
          @batch-classify="emit('batchClassify')"
          @create-overlay="emit('createOverlay')"
        />

        <p v-if="errorMessage" class="file-manager-feedback" role="alert">
          {{ errorMessage }}
        </p>
        <p v-if="statusMessage" class="file-manager-status" role="status" aria-live="polite">
          {{ statusMessage }}
        </p>

        <div
          v-if="loading"
          class="file-manager-progress"
          role="status"
          aria-live="polite"
        >
          <span class="file-manager-progress__spinner" aria-hidden="true" />
          <span>
            {{ slowLoading
              ? '加载时间较长，仍在继续，请不要关闭页面'
              : '正在读取当前目录…' }}
          </span>
        </div>

        <div class="file-manager-results">
          <div v-if="loading && page.total === 0" class="file-manager-loading" role="status">
            <span v-for="index in 6" :key="index" />
            <p class="sr-only">正在读取文件目录…</p>
          </div>

          <div
            v-else-if="page.directories.length === 0 && page.files.length === 0"
            class="file-manager-empty"
            role="status"
          >
            <strong>{{ query.keyword ? '没有匹配的文件' : '当前目录为空' }}</strong>
            <p>
              {{ query.keyword
                ? '请调整搜索关键词、范围或文件类型。'
                : '这个目录暂时没有可浏览的文件或子目录。' }}
            </p>
          </div>

          <FileBrowserList
            v-else
            :directories="page.directories"
            :files="displayFiles ?? page.files"
            :selected-key="selectedKey"
            :action-key="actionKey"
            :download-preparing="downloadPreparing"
            :selection-mode="selectionMode"
            :selected-keys="selectedKeys"
            :model-preview-enabled="modelPreviewEnabled"
            :temporary-lightweight-enabled="temporaryLightweightEnabled"
            :temporary-model-version-enabled="temporaryModelVersionEnabled"
            :highlighted-file-id="highlightedFileId"
            :dragging-file-ids="draggingFileIds"
            @open-directory="emit('openPageDirectory', $event)"
            @select-file="emit('selectFile', $event)"
            @preview="emit('preview', $event)"
            @open-model-preview="emit('openModelPreview', $event)"
            @start-temporary-lightweight="emit('startTemporaryLightweight', $event)"
            @set-discipline="emit('setDiscipline', $event)"
            @update-version="emit('updateVersion', $event)"
            @download="emit('download', $event)"
            @manage="(resource, action) => emit('manage', resource, action)"
            @toggle-selection="(resource, extendRange) => emit('toggleResourceSelection', resource, extendRange)"
            @file-drag-start="handleFileDragStart"
            @file-drag-end="handleFileDragEnd"
            @drop-move-files="handleListDropMove"
          />
        </div>

        <FilePagination
          :page="page.page"
          :page-size="page.pageSize"
          :total="page.total"
          :loading="loading"
          @page="emit('page', $event)"
        />
      </section>

      <div v-if="selectedFile" ref="detailPaneRef" class="file-manager-detail-pane">
      <FileDetailPanel
        :file="selectedFile"
        :workspace="workspace"
        @select-related="emit('selectFile', $event)"
        :thumbnail-src="thumbnailSrc"
        :thumbnail-loading="thumbnailLoading"
        :action-key="actionKey"
        :download-preparing="downloadPreparing"
        :version-preview-revision="versionPreviewRevision"
        :version-page="versionPage"
        :version-loading="versionLoading"
        :version-busy="versionBusy"
        :version-upload-state="versionUploadState"
        :version-upload-progress="versionUploadProgress"
        :version-error-message="versionErrorMessage"
        :temporary-model-version-enabled="temporaryModelVersionEnabled"
        :disciplines="disciplines"
        :classification-busy="classificationBusy"
        @close="emit('closeDetail')"
        @thumbnail-error="emit('thumbnailError')"
        @preview="emit('preview', $event)"
        @download="emit('download', $event)"
        @manage="(resource, action) => emit('manage', resource, action)"
        @upload-version="emit('uploadVersion', $event)"
        @preview-version="emit('previewVersion', $event)"
        @download-version="emit('downloadVersion', $event)"
        @switch-version="emit('switchVersion', $event)"
        @update-classification="(file, payload) => emit('updateClassification', file, payload)"
      />
      </div>
    </div>

    <FileManagerDrawer
      v-if="directoryDrawerOpen"
      title="文件目录"
      panel-class="directory-drawer"
      @close="emit('closeDirectoryDrawer')"
    >
      <FileDirectoryNavigator
        :tree="tree"
        :active-directory-id="query.directoryId"
        :expanded-directory-ids="expandedDirectoryIds"
        :loading-directory-ids="loadingDirectoryIds"
        :dragging-file-count="draggingFiles.length"
        :is-searching="Boolean(query.keyword)"
        @expand="emit('expandDirectory', $event)"
        @open="emit('openTreeDirectory', $event)"
        @open-root="emit('openRoot')"
        @drop-move-to-directory="handleTreeDropMove"
      />
    </FileManagerDrawer>

    <FileManagerDrawer
      v-else-if="detailDrawerOpen && selectedFile"
      title="文件详情"
      panel-class="detail-drawer"
      @close="emit('closeDetail')"
    >
      <FileDetailPanel
        :file="selectedFile"
        :workspace="workspace"
        @select-related="emit('selectFile', $event)"
        :thumbnail-src="thumbnailSrc"
        :thumbnail-loading="thumbnailLoading"
        :action-key="actionKey"
        :download-preparing="downloadPreparing"
        :version-preview-revision="versionPreviewRevision"
        :version-page="versionPage"
        :version-loading="versionLoading"
        :version-busy="versionBusy"
        :version-upload-state="versionUploadState"
        :version-upload-progress="versionUploadProgress"
        :version-error-message="versionErrorMessage"
        :temporary-model-version-enabled="temporaryModelVersionEnabled"
        :disciplines="disciplines"
        :classification-busy="classificationBusy"
        @close="emit('closeDetail')"
        @thumbnail-error="emit('thumbnailError')"
        @preview="emit('preview', $event)"
        @download="emit('download', $event)"
        @manage="(resource, action) => emit('manage', resource, action)"
        @upload-version="emit('uploadVersion', $event)"
        @preview-version="emit('previewVersion', $event)"
        @download-version="emit('downloadVersion', $event)"
        @switch-version="emit('switchVersion', $event)"
        @update-classification="(file, payload) => emit('updateClassification', file, payload)"
      />
    </FileManagerDrawer>
    <div v-if="fileDropActive" ref="dropTargetRef" class="file-manager-drop-target" :class="{ 'is-refused': !canDrop }" role="status">
      <strong>{{ canDrop ? '松开后加入上传队列' : '当前目录不能接收上传' }}</strong>
      <span>{{ canDrop ? page.location.breadcrumbs.at(-1)?.name || '项目文件' : '请先打开一个有上传权限的目录' }}</span>
    </div>
  </section>
</template>

<script setup lang="ts">
import {
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  watch,
  type CSSProperties
} from 'vue';
import { animatePopoverEnter, animateSideSheetEnter } from '@/lib/apple-motion';
import type {
  FileAction,
  UnifiedFileFileVersion,
  UnifiedFileFileVersionPage,
  UnifiedFileResourceAccess
} from '@zhuoyu/platform-contracts';

import FileBreadcrumbs from './FileBreadcrumbs.vue';
import FileBrowserList from './FileBrowserList.vue';
import FileBrowserToolbar from './FileBrowserToolbar.vue';
import FileDetailPanel from './FileDetailPanel.vue';
import FileDirectoryNavigator from './FileDirectoryNavigator.vue';
import FileManagerDrawer from './FileManagerDrawer.vue';
import FilePagination from './FilePagination.vue';
import FileSelectionToolbar from './FileSelectionToolbar.vue';
import {
  DEFAULT_DIRECTORY_PANE_WIDTH,
  DIRECTORY_PANE_MAX_RATIO,
  MAX_DIRECTORY_PANE_WIDTH,
  MIN_DIRECTORY_PANE_WIDTH,
  clampDirectoryPaneWidth
} from './file-manager-pane-size';
import type { FileBatchAction } from './file-selection-state';
import type {
  FileBrowserBreadcrumb,
  FileBrowserQuery,
  FileDirectoryNode,
  FileDirectoryTree,
} from './file-browser-state';
import type {
  FileBrowserDirectory,
  FileBrowserFile,
  FileBrowserPage
} from '@/types/file-manager';

import type { DisciplineOption } from '@/api/file-classifications';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const props = defineProps<{
  workspace: ActiveCollaborationWorkspace;
  page: FileBrowserPage;
  displayFiles?: FileBrowserFile[];
  disciplines?: DisciplineOption[];
  disciplineFilter?: string;
  classificationBusy?: boolean;
  selectedIfcCount?: number;
  query: FileBrowserQuery;
  keywordDraft: string;
  tree: FileDirectoryTree;
  selectedFile: FileBrowserFile | null;
  thumbnailSrc: string | null;
  thumbnailLoading: boolean;
  selectedKey: string | null;
  actionKey: string | null;
  downloadPreparing?: (file: FileBrowserFile, revisionId?: string) => boolean;
  versionPreviewRevision?: string | null;
  expandedDirectoryIds: string[];
  loadingDirectoryIds: string[];
  canBack: boolean;
  canForward: boolean;
  loading: boolean;
  errorMessage: string | null;
  statusMessage?: string | null;
  directoryDrawerOpen: boolean;
  detailDrawerOpen: boolean;
  canCreateDirectory: boolean;
  canUpload: boolean;
  canSelect: boolean;
  selectionMode: boolean;
  selectedKeys: string[];
  selectionActions: FileBatchAction[];
  batchBusy: boolean;
  versionPage: UnifiedFileFileVersionPage | null;
  versionLoading: boolean;
  versionBusy: boolean;
  versionUploadState: string;
  versionUploadProgress: number;
  versionErrorMessage: string | null;
  modelPreviewEnabled: boolean;
  temporaryLightweightEnabled?: boolean;
  temporaryModelVersionEnabled?: boolean;
  highlightedFileId?: string | null;
}>();

const drawerOpen = computed(() =>
  props.directoryDrawerOpen
  || (props.detailDrawerOpen && Boolean(props.selectedFile))
);

const fileDropActive = ref(false);
let fileDropDepth = 0;
const canDrop = computed(() => props.canUpload && !props.loading && !props.query.keyword);

function isSystemFileDrag(event: DragEvent): boolean {
  return Array.from(event.dataTransfer?.types ?? []).includes('Files') || Boolean(event.dataTransfer?.files?.length);
}

function enterFileDrop(event: DragEvent): void {
  if (!isSystemFileDrag(event) || event.defaultPrevented) return;
  fileDropDepth++;
  fileDropActive.value = true;
  offerFileDrop(event);
}

function offerFileDrop(event: DragEvent): void {
  if (!isSystemFileDrag(event) || event.defaultPrevented) return;
  event.preventDefault();
  if (event.dataTransfer) event.dataTransfer.dropEffect = canDrop.value ? 'copy' : 'none';
}

function leaveFileDrop(event: DragEvent): void {
  if (!fileDropActive.value) return;
  const root = event.currentTarget;
  if (root instanceof HTMLElement && event.relatedTarget instanceof Node && !root.contains(event.relatedTarget)) {
    fileDropDepth = 0;
  } else {
    fileDropDepth = Math.max(0, fileDropDepth - 1);
  }
  fileDropActive.value = fileDropDepth > 0;
}

function dropWorkspaceFiles(event: DragEvent): void {
  if (!isSystemFileDrag(event) || event.defaultPrevented) return;
  event.preventDefault();
  fileDropDepth = 0;
  fileDropActive.value = false;
  if (!canDrop.value) {
    emit('dropRejected', '请退出搜索，再打开有上传权限的目录。');
    return;
  }
  const items = Array.from(event.dataTransfer?.items ?? []).filter(item => item.kind === 'file');
  if (items.some(item => item.webkitGetAsEntry?.()?.isDirectory)) {
    emit('dropRejected', '请拖入文件；如需上传整个文件夹请点击「上传文件夹」。');
    return;
  }
  const files = items.length ? items.flatMap((item) => {
    const file = item.getAsFile();
    return file ? [file] : [];
  }) : Array.from(event.dataTransfer?.files ?? []);
  if (files.length) emit('dropFiles', files);
}

const DIRECTORY_WIDTH_STORAGE_KEY = 'zhuoyu.collab.fileManager.directoryWidth';
const draggingFiles = ref<FileBrowserFile[]>([]);
const draggingFileIds = computed(() =>
  draggingFiles.value
    .map((file) => file.access.identity.fileId)
    .filter((id): id is string => Boolean(id))
);

function handleFileDragStart(files: FileBrowserFile[]): void {
  draggingFiles.value = files;
}

function handleFileDragEnd(): void {
  draggingFiles.value = [];
}

function handleListDropMove(payload: {
  targetDirectoryId: string;
  targetDirectoryName: string;
  targetAccess: UnifiedFileResourceAccess;
}): void {
  const files = draggingFiles.value;
  draggingFiles.value = [];
  if (!files.length) return;
  emit('moveDroppedFiles', {
    files,
    targetDirectoryId: payload.targetDirectoryId,
    targetDirectoryName: payload.targetDirectoryName,
    targetAccess: payload.targetAccess
  });
}

function handleTreeDropMove(payload: {
  targetDirectoryId: string | null;
  targetDirectoryName: string;
}): void {
  const files = draggingFiles.value;
  draggingFiles.value = [];
  if (!files.length) return;
  emit('moveDroppedFiles', {
    files,
    targetDirectoryId: payload.targetDirectoryId,
    targetDirectoryName: payload.targetDirectoryName
  });
}
const layoutRef = ref<HTMLElement | null>(null);
const detailPaneRef = ref<HTMLElement | null>(null);
const dropTargetRef = ref<HTMLElement | null>(null);
let stopDetailMotion: (() => void) | null = null;
let stopDropMotion: (() => void) | null = null;
const layoutWidth = ref(0);
const directoryPaneWidth = ref(DEFAULT_DIRECTORY_PANE_WIDTH);
const resizingDirectory = ref(false);
const slowLoading = ref(false);
let resizePointerId: number | null = null;
let slowLoadingTimer: number | null = null;

const layoutStyle = computed<CSSProperties>(() => ({
  '--file-directory-pane-width': `${directoryPaneWidth.value}px`
} as CSSProperties));
const directoryPaneMaximum = computed(() => {
  if (layoutWidth.value <= 0) return MAX_DIRECTORY_PANE_WIDTH;
  return Math.min(
    MAX_DIRECTORY_PANE_WIDTH,
    Math.max(
      MIN_DIRECTORY_PANE_WIDTH,
      Math.floor(layoutWidth.value * DIRECTORY_PANE_MAX_RATIO)
    )
  );
});

onMounted(() => {
  layoutWidth.value = layoutRef.value?.clientWidth ?? 0;
  const stored = Number(window.localStorage.getItem(DIRECTORY_WIDTH_STORAGE_KEY));
  directoryPaneWidth.value = clampDirectoryPaneWidth(
    Number.isFinite(stored) && stored > 0
      ? stored
      : DEFAULT_DIRECTORY_PANE_WIDTH,
    layoutWidth.value
  );
  window.addEventListener('resize', clampDirectoryWidthToLayout);
});

watch(() => props.loading, (loading) => {
  if (slowLoadingTimer !== null) window.clearTimeout(slowLoadingTimer);
  slowLoadingTimer = null;
  slowLoading.value = false;
  if (!loading) return;
  slowLoadingTimer = window.setTimeout(() => {
    slowLoading.value = true;
    slowLoadingTimer = null;
  }, 8000);
}, { immediate: true });

watch(() => Boolean(props.selectedFile), async (hasSelection) => {
  stopDetailMotion?.();
  stopDetailMotion = null;
  if (!hasSelection) return;
  await nextTick();
  stopDetailMotion = animateSideSheetEnter(detailPaneRef.value);
});

watch(fileDropActive, async (active) => {
  stopDropMotion?.();
  stopDropMotion = null;
  if (!active) return;
  await nextTick();
  stopDropMotion = animatePopoverEnter(dropTargetRef.value, { y: -10, scale: 0.94, duration: 0.24 });
});

onBeforeUnmount(() => {
  if (slowLoadingTimer !== null) window.clearTimeout(slowLoadingTimer);
  stopDetailMotion?.();
  stopDropMotion?.();
  stopDetailMotion = null;
  stopDropMotion = null;
  stopDirectoryResize();
  window.removeEventListener('resize', clampDirectoryWidthToLayout);
});

function startDirectoryResize(event: PointerEvent): void {
  if (event.button !== 0) return;
  resizingDirectory.value = true;
  resizePointerId = event.pointerId;
  (event.currentTarget as HTMLElement).setPointerCapture?.(event.pointerId);
  window.addEventListener('pointermove', handleDirectoryResize);
  window.addEventListener('pointerup', stopDirectoryResize);
  resizeDirectoryTo(event.clientX);
}

function handleDirectoryResize(event: PointerEvent): void {
  if (resizePointerId !== null && event.pointerId !== resizePointerId) return;
  resizeDirectoryTo(event.clientX);
}

function resizeDirectoryTo(clientX: number): void {
  const bounds = layoutRef.value?.getBoundingClientRect();
  if (!bounds) return;
  directoryPaneWidth.value = clampDirectoryPaneWidth(
    clientX - bounds.left,
    bounds.width
  );
}

function stopDirectoryResize(): void {
  if (!resizingDirectory.value && resizePointerId === null) return;
  resizingDirectory.value = false;
  resizePointerId = null;
  window.removeEventListener('pointermove', handleDirectoryResize);
  window.removeEventListener('pointerup', stopDirectoryResize);
  storeDirectoryWidth();
}

function resetDirectoryWidth(): void {
  directoryPaneWidth.value = clampDirectoryPaneWidth(
    DEFAULT_DIRECTORY_PANE_WIDTH,
    layoutRef.value?.clientWidth ?? 0
  );
  storeDirectoryWidth();
}

function nudgeDirectoryWidth(delta: number): void {
  directoryPaneWidth.value = clampDirectoryPaneWidth(
    directoryPaneWidth.value + delta,
    layoutRef.value?.clientWidth ?? 0
  );
  storeDirectoryWidth();
}

function clampDirectoryWidthToLayout(): void {
  layoutWidth.value = layoutRef.value?.clientWidth ?? 0;
  directoryPaneWidth.value = clampDirectoryPaneWidth(
    directoryPaneWidth.value,
    layoutWidth.value
  );
}

function storeDirectoryWidth(): void {
  window.localStorage.setItem(
    DIRECTORY_WIDTH_STORAGE_KEY,
    String(directoryPaneWidth.value)
  );
}

const emit = defineEmits<{
  'update:keywordDraft': [value: string];
  'update:fileKind': [value: string];
  'update:disciplineFilter': [value: string];
  'update:pageSize': [value: 25 | 50 | 100];
  search: [];
  refresh: [];
  openDirectoryDrawer: [];
  createDirectory: [];
  createPresetDirectories: [];
  uploadFiles: [files: File[]];
  dropFiles: [files: File[]];
  dropRejected: [message: string];
  moveDroppedFiles: [payload: {
    files: FileBrowserFile[];
    targetDirectoryId: string | null;
    targetDirectoryName: string;
    targetAccess?: UnifiedFileResourceAccess;
  }];
  openTrash: [];
  closeDirectoryDrawer: [];
  closeDetail: [];
  thumbnailError: [];
  back: [];
  forward: [];
  navigateBreadcrumb: [breadcrumb: FileBrowserBreadcrumb];
  expandDirectory: [directory: FileDirectoryNode];
  openTreeDirectory: [directory: FileDirectoryNode];
  openPageDirectory: [directory: FileBrowserDirectory];
  openRoot: [];
  selectFile: [file: FileBrowserFile];
  preview: [file: FileBrowserFile];
  openModelPreview: [file: FileBrowserFile];
  startTemporaryLightweight: [file: FileBrowserFile];
  setDiscipline: [file: FileBrowserFile];
  updateClassification: [file: FileBrowserFile, payload: { disciplineCode: string | null; storeyLabel: string | null }];
  batchClassify: [];
  createOverlay: [];
  updateVersion: [file: FileBrowserFile];
  download: [file: FileBrowserFile];
  manage: [resource: FileBrowserDirectory | FileBrowserFile, action: FileAction];
  toggleSelectionMode: [];
  toggleResourceSelection: [
    resource: FileBrowserDirectory | FileBrowserFile,
    extendRange: boolean
  ];
  selectPage: [];
  clearSelection: [];
  batch: [action: FileBatchAction];
  uploadVersion: [file: File];
  previewVersion: [version: UnifiedFileFileVersion];
  downloadVersion: [version: UnifiedFileFileVersion];
  switchVersion: [version: UnifiedFileFileVersion];
  page: [page: number];
}>();
</script>

<style scoped>
.file-manager-transfers {
  display: flex;
  justify-content: flex-end;
  padding: 6px 12px 0;
}

.file-manager-drop-target {
  position: fixed;
  z-index: 90;
  inset-inline: 50% auto;
  inset-block-start: 90px;
  max-width: calc(100vw - 24px);
  transform: translateX(-50%);
  display: grid;
  gap: 4px;
  pointer-events: none;
  padding: 14px 24px;
  border: 1px solid rgba(0, 113, 227, 0.35);
  border-radius: 16px;
  backdrop-filter: saturate(180%) blur(24px);
  -webkit-backdrop-filter: saturate(180%) blur(24px);
  background: rgba(255, 255, 255, 0.86);
  color: var(--zy-blue);
  text-align: center;
  box-shadow: var(--zy-shadow-float);
}

.file-manager-drop-target.is-refused {
  border-color: var(--zy-line);
  color: var(--zy-muted);
}
.file-manager-workspace {
  background: transparent;
  min-width: 0;
  overflow-x: hidden;
}

.file-manager-layout {
  backdrop-filter: saturate(180%) blur(18px);
  -webkit-backdrop-filter: saturate(180%) blur(18px);
  background: rgba(255, 255, 255, 0.88);
  border: 1px solid var(--zy-line);
  border-radius: 16px;
  box-shadow: var(--zy-shadow-sm);
  display: grid;
  grid-template-columns:
    var(--file-directory-pane-width, 320px)
    8px
    minmax(0, 1fr);
  min-height: clamp(620px, calc(100vh - 42px), 1040px);
  overflow: hidden;
  position: relative;
}

.file-manager-resize-handle {
  cursor: col-resize;
  min-height: 100%;
  outline: none;
  position: relative;
  touch-action: none;
}

.file-manager-resize-handle::before {
  background: rgb(148 163 184 / 28%);
  border-radius: 999px;
  content: '';
  inset: 10px 3px;
  position: absolute;
}

.file-manager-resize-handle:hover::before,
.file-manager-resize-handle:focus-visible::before,
.file-manager-layout.is-resizing .file-manager-resize-handle::before {
  background: var(--zy-blue);
}

.file-manager-detail-pane {
  backdrop-filter: saturate(180%) blur(24px);
  -webkit-backdrop-filter: saturate(180%) blur(24px);
  background: rgba(255, 255, 255, 0.86);
  border-left: 1px solid var(--zy-line);
  bottom: 0;
  box-shadow: -18px 0 42px rgb(15 23 42 / 12%);
  max-width: min(360px, 42vw);
  overflow: auto;
  position: absolute;
  right: 0;
  top: 0;
  width: 320px;
  z-index: 12;
}

.file-manager-content {
  display: flex;
  flex-direction: column;
  min-height: 0;
  min-width: 0;
}

.file-manager-results {
  flex: 1;
  min-height: 0;
  overflow: auto;
}

.file-manager-feedback {
  background: #fff7ed;
  border-bottom: 1px solid #fed7aa;
  color: #9a3412;
  margin: 0;
  padding: 10px 14px;
}

.file-manager-status {
  color: var(--zy-muted);
  font-size: 13px;
  margin: 0;
  padding: 10px 14px;
}

.file-manager-progress {
  align-items: center;
  background: #eff6ff;
  border-bottom: 1px solid #bfdbfe;
  color: var(--zy-blue-dark);
  display: flex;
  font-size: 12px;
  gap: 9px;
  min-height: 36px;
  padding: 7px 14px;
}

.file-manager-progress__spinner {
  animation: file-manager-spin 720ms linear infinite;
  border: 2px solid rgb(37 99 235 / 20%);
  border-radius: 999px;
  border-top-color: var(--zy-blue);
  flex: 0 0 16px;
  height: 16px;
  width: 16px;
}

.file-manager-empty {
  align-content: center;
  color: var(--zy-muted);
  display: grid;
  justify-items: center;
  min-height: 300px;
  padding: 28px;
  text-align: center;
}

.file-manager-empty strong {
  color: var(--zy-navy);
  font-size: 16px;
}

.file-manager-empty p {
  line-height: 1.65;
  margin: 8px 0 0;
}

.file-manager-loading {
  display: grid;
  gap: 10px;
  padding: 18px 14px;
}

.file-manager-loading span {
  animation: file-manager-pulse 1.4s ease-in-out infinite;
  background: #e7ebf1;
  border-radius: 8px;
  height: 54px;
}

@keyframes file-manager-pulse {
  50% {
    opacity: 0.48;
  }
}

@keyframes file-manager-spin {
  to { transform: rotate(360deg); }
}

@media (prefers-reduced-motion: reduce) {
  .file-manager-loading span,
  .file-manager-progress__spinner {
    animation: none;
  }
}

@media (min-width: 1181px) {
  .file-manager-layout {
    height: calc(100dvh - 40px);
    min-height: 0;
  }
}

@media (max-width: 960px) {
  .file-manager-layout {
    grid-template-columns: minmax(0, 1fr);
  }

  .file-manager-resize-handle,
  .file-manager-directory-pane,
  .file-manager-detail-pane {
    display: none;
  }
}

@media (max-width: 760px) {
  .file-manager-layout {
    border-left: 0;
    border-right: 0;
    min-height: calc(100dvh - 150px);
  }
}
</style>

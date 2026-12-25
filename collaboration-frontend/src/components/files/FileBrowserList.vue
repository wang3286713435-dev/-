<template>
  <section
    class="file-browser-list"
    aria-labelledby="file-browser-list-title"
    @click.self="closeContextMenu(false)"
  >
    <h2 id="file-browser-list-title" class="sr-only">当前文件和目录</h2>

    <div class="file-browser-list__head" :class="{ 'has-selection': selectionMode }" aria-hidden="true">
      <span v-if="selectionMode">选择</span>
      <span>名称</span>
      <span>版本</span>
      <span>类型</span>
      <span>大小</span>
      <span>状态</span>
      <span class="file-browser-list__head-actions">更多</span>
    </div>

    <ul ref="listItemsRef" class="file-browser-list__items" @click.self="closeContextMenu(false)">
      <li
        v-for="directory in directories"
        :key="directory.access.identity.directoryId ?? directory.name"
        class="file-browser-row file-browser-row--directory"
        :class="{
          'has-selection': selectionMode,
          'is-batch-selected': isBatchSelected(directory),
          'is-selected': activeResourceKey === resourceKey(directory)
            || selectedKey === `directory:${directory.access.identity.directoryId}`,
          'is-drop-target': Boolean(
            dropTargetDirectoryId
            && directory.access.identity.directoryId === dropTargetDirectoryId
          )
        }"
        @click="highlightResource(directory, $event)"
        @dblclick="activateResource(directory)"
        @contextmenu.prevent="openContextMenu(directory, $event)"
        @dragenter="onDirectoryDragEnter(directory, $event)"
        @dragover="onDirectoryDragOver(directory, $event)"
        @dragleave="onDirectoryDragLeave(directory, $event)"
        @drop="onDirectoryDrop(directory, $event)"
      >
        <label v-if="selectionMode" class="file-browser-select" @click.stop>
          <span class="sr-only">选择目录 {{ directory.name }}</span>
          <input
            type="checkbox"
            :checked="isBatchSelected(directory)"
            @click.stop="toggleSelection(directory, $event)"
          />
        </label>
        <button
          class="file-browser-name"
          type="button"
          :aria-label="`目录 ${directory.name}`"
          @keydown="handleResourceKeydown(directory, $event)"
        >
          <span class="file-browser-kind-icon file-browser-kind-icon--folder">
            <FileManagerIcon name="folder" />
          </span>
          <span class="file-browser-name__text">
            <strong>{{ directory.name }}</strong>
            <small>
              {{ directory.fileCount === null
                ? '双击进入目录'
                : `${directory.fileCount} 个文件` }}
            </small>
          </span>
        </button>
        <span class="file-browser-fact file-browser-fact--version tabular-nums" data-label="版本">
          <span class="sr-only">版本：不适用</span>
          <span class="file-browser-version-caption" aria-hidden="true">版本</span>
          <span aria-hidden="true">–</span>
        </span>
        <span class="file-browser-fact" data-label="类型">文件夹</span>
        <span class="file-browser-fact tabular-nums" data-label="大小">
          {{ directory.totalSizeBytes === null
            ? '—'
            : formatFileSize(directory.totalSizeBytes) }}
        </span>
        <span class="file-browser-fact" data-label="状态">可浏览</span>
        <div class="file-row-actions" @click.stop @dblclick.stop>
          <button
            v-if="buildMenuItems(directory).length"
            class="file-row-more"
            type="button"
            :aria-label="`更多操作：${directory.name}`"
            aria-haspopup="menu"
            @click="openTriggerContextMenu(directory, $event)"
          >
            <FileManagerIcon name="more" />
          </button>
        </div>
      </li>

      <li
        v-for="file in files"
        :key="file.access.identity.fileId ?? file.name"
        :data-file-id="file.access.identity.fileId ?? undefined"
        :draggable="canDragFileForMove(file)"
        class="file-browser-row"
        :class="{
          'has-selection': selectionMode,
          'is-batch-selected': isBatchSelected(file),
          'is-selected': activeResourceKey === resourceKey(file)
            || selectedKey === `file:${file.access.identity.fileId}`,
          'is-conflict-highlighted': Boolean(highlightedFileId && file.access.identity.fileId === highlightedFileId),
          'is-draggable': canDragFileForMove(file),
          'is-dragging': Boolean(
            file.access.identity.fileId
            && draggingFileIds?.includes(file.access.identity.fileId)
          ),
          'is-unavailable': fileBrowserAvailability(file) === 'UNAVAILABLE'
        }"
        @click="highlightResource(file, $event)"
        @dblclick="activateResource(file)"
        @contextmenu.prevent="openContextMenu(file, $event)"
        @dragstart="onFileDragStart(file, $event)"
        @dragend="onFileDragEnd"
      >
        <label v-if="selectionMode" class="file-browser-select" @click.stop>
          <span class="sr-only">选择文件 {{ file.name }}</span>
          <input
            type="checkbox"
            :checked="isBatchSelected(file)"
            @click.stop="toggleSelection(file, $event)"
          />
        </label>
        <div class="file-browser-name-cell">
          <button
            class="file-browser-name"
            type="button"
            :aria-label="`文件 ${file.name}`"
            @keydown="handleResourceKeydown(file, $event)"
          >
            <span class="file-browser-kind-icon">
              <FileManagerIcon name="file" />
            </span>
            <span class="file-browser-name__text">
              <strong>{{ file.name }}</strong>
              <span
                v-if="visibleDisciplineLabel(file) || file.storeyLabel || file.fileKind === 'MODEL'"
                class="file-browser-badges"
              >
                <span
                  v-if="visibleDisciplineLabel(file)"
                  class="file-disc-pill"
                  :data-tone="disciplineTone(file.disciplineCode)"
                >{{ visibleDisciplineLabel(file) }}</span>
                <span
                  v-else-if="file.fileKind === 'MODEL'"
                  class="file-disc-pill file-disc-pill--unset"
                >未设专业</span>
                <span v-if="file.storeyLabel" class="file-storey-pill">{{ file.storeyLabel }}</span>
              </span>
              <small
                v-if="file.searchMatch && file.locationLabel"
                class="file-browser-search-location"
                :title="file.locationLabel"
              >{{ file.locationLabel }}</small>
              <small
                v-if="file.searchMatch"
                class="file-browser-search-match"
              >{{ searchMatchLabel(file) }}</small>
              <small v-else>{{ file.mimeType || '类型待识别' }}</small>
            </span>
          </button>
          <FileScanIndicator :file="file" />
        </div>
        <span class="file-browser-fact file-browser-fact--version tabular-nums" data-label="版本">
          <span class="sr-only">版本：</span>
          <span class="file-browser-version-caption" aria-hidden="true">版本</span>
          {{ fileVersionLabel(file) }}
        </span>
        <span class="file-browser-fact" data-label="类型">
          {{ fileKindLabel(file.fileKind) }}
        </span>
        <span class="file-browser-fact tabular-nums" data-label="大小">
          {{ formatFileSize(file.sizeBytes) }}
        </span>
        <span class="file-browser-fact" data-label="状态">
          {{ fileStatusLabel(file) }}
        </span>
        <div class="file-row-actions" @click.stop @dblclick.stop>
          <button
            v-if="buildMenuItems(file).length"
            class="file-row-more"
            type="button"
            :aria-label="`更多操作：${file.name}`"
            aria-haspopup="menu"
            @click="openTriggerContextMenu(file, $event)"
          >
            <FileManagerIcon name="more" />
          </button>
          <span
            v-else-if="fileBrowserAvailability(file) === 'UNAVAILABLE'"
            class="file-row-unavailable"
          >
            暂不可用
          </span>
        </div>
      </li>
    </ul>

    <FileContextMenu
      v-if="contextMenu"
      :items="contextMenu.items"
      :x="contextMenu.x"
      :y="contextMenu.y"
      :auto-focus="contextMenu.focusMenu"
      @select="executeMenuItem"
      @close="closeContextMenu"
    />
  </section>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import type { FileAction, UnifiedFileResourceAccess } from '@zhuoyu/platform-contracts';
import { animateStaggerReveal } from '@/lib/apple-motion';

import { DISCIPLINE_TONE_MAP } from '@/api/file-classifications';
import FileContextMenu, { type FileContextMenuItem } from './FileContextMenu.vue';
import FileManagerIcon from './FileManagerIcon.vue';
import FileScanIndicator from './FileScanIndicator.vue';
import {
  INTERNAL_FILE_MOVE_MIME,
  canDragFileForMove,
  isInternalFileMoveDrag,
  resolveDraggedFiles
} from './file-drag-move';
import {
  fileBrowserActions,
  fileBrowserAvailability,
  fileBrowserCanPreview,
  fileBrowserContextActions,
  fileBrowserReadOnlyNasActions
} from './file-browser-resource';
import { formatFileSize } from './file-list';
import { isIfcModelPreviewCandidate } from './file-model-preview-eligibility';
import type {
  FileBrowserDirectory,
  FileBrowserFile,
  FileBrowserSearchMatchType
} from '@/types/file-manager';

const props = defineProps<{
  directories: FileBrowserDirectory[];
  files: FileBrowserFile[];
  selectedKey: string | null;
  actionKey: string | null;
  downloadPreparing?: (file: FileBrowserFile) => boolean;
  selectionMode: boolean;
  selectedKeys: string[];
  modelPreviewEnabled: boolean;
  temporaryLightweightEnabled?: boolean;
  temporaryModelVersionEnabled?: boolean;
  highlightedFileId?: string | null;
  draggingFileIds?: string[];
}>();

const emit = defineEmits<{
  openDirectory: [directory: FileBrowserDirectory];
  selectFile: [file: FileBrowserFile];
  preview: [file: FileBrowserFile];
  openModelPreview: [file: FileBrowserFile];
  startTemporaryLightweight: [file: FileBrowserFile];
  setDiscipline: [file: FileBrowserFile];
  updateVersion: [file: FileBrowserFile];
  download: [file: FileBrowserFile];
  manage: [resource: FileBrowserDirectory | FileBrowserFile, action: FileAction];
  toggleSelection: [
    resource: FileBrowserDirectory | FileBrowserFile,
    extendRange: boolean
  ];
  fileDragStart: [files: FileBrowserFile[]];
  fileDragEnd: [];
  dropMoveFiles: [payload: {
    targetDirectoryId: string;
    targetDirectoryName: string;
    targetAccess: UnifiedFileResourceAccess;
  }];
}>();

type BrowserResource = FileBrowserDirectory | FileBrowserFile;

interface FileContextMenuState {
  resource: BrowserResource;
  items: FileContextMenuItem[];
  x: number;
  y: number;
  focusMenu: boolean;
}

const listItemsRef = ref<HTMLElement | null>(null);
const activeResourceKey = ref<string | null>(null);
const contextMenu = ref<FileContextMenuState | null>(null);
const dropTargetDirectoryId = ref<string | null>(null);
let contextMenuOpener: HTMLElement | null = null;
let stopListMotion: (() => void) | null = null;

function onFileDragStart(file: FileBrowserFile, event: DragEvent): void {
  const dragged = resolveDraggedFiles(file, props.files, props.selectionMode, props.selectedKeys);
  if (!dragged.length) {
    event.preventDefault();
    return;
  }
  const ids = dragged
    .map((item) => item.access.identity.fileId)
    .filter((id): id is string => Boolean(id));
  if (event.dataTransfer) {
    event.dataTransfer.effectAllowed = 'move';
    event.dataTransfer.setData(INTERNAL_FILE_MOVE_MIME, JSON.stringify(ids));
    event.dataTransfer.setData(
      'text/plain',
      dragged.length > 1 ? `${dragged.length} 个文件` : file.name
    );
  }
  closeContextMenu(false);
  emit('fileDragStart', dragged);
}

function onFileDragEnd(): void {
  dropTargetDirectoryId.value = null;
  emit('fileDragEnd');
}

function onDirectoryDragEnter(directory: FileBrowserDirectory, event: DragEvent): void {
  const directoryId = directory.access.identity.directoryId;
  if (!directoryId || !isInternalFileMoveDrag(event.dataTransfer, props.draggingFileIds?.length ?? 0)) {
    return;
  }
  event.preventDefault();
  event.stopPropagation();
  dropTargetDirectoryId.value = directoryId;
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move';
}

function onDirectoryDragOver(directory: FileBrowserDirectory, event: DragEvent): void {
  const directoryId = directory.access.identity.directoryId;
  if (!directoryId || !isInternalFileMoveDrag(event.dataTransfer, props.draggingFileIds?.length ?? 0)) {
    return;
  }
  event.preventDefault();
  event.stopPropagation();
  if (dropTargetDirectoryId.value !== directoryId) {
    dropTargetDirectoryId.value = directoryId;
  }
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move';
}

function onDirectoryDragLeave(directory: FileBrowserDirectory, event: DragEvent): void {
  const directoryId = directory.access.identity.directoryId;
  if (!directoryId || dropTargetDirectoryId.value !== directoryId) return;
  const target = event.currentTarget;
  if (target instanceof HTMLElement && event.relatedTarget instanceof Node && target.contains(event.relatedTarget)) {
    return;
  }
  dropTargetDirectoryId.value = null;
}

function onDirectoryDrop(directory: FileBrowserDirectory, event: DragEvent): void {
  const directoryId = directory.access.identity.directoryId;
  if (!directoryId || !isInternalFileMoveDrag(event.dataTransfer, props.draggingFileIds?.length ?? 0)) {
    return;
  }
  event.preventDefault();
  event.stopPropagation();
  dropTargetDirectoryId.value = null;
  emit('dropMoveFiles', {
    targetDirectoryId: directoryId,
    targetDirectoryName: directory.name,
    targetAccess: directory.access
  });
}

function revealRows(): void {
  stopListMotion?.();
  stopListMotion = animateStaggerReveal(listItemsRef.value, '.file-browser-row', {
    y: 8,
    scale: 0.995,
    duration: 0.34,
    stagger: 0.022,
    maxItems: 14
  });
}

onMounted(() => {
  document.addEventListener('pointerdown', handleDocumentPointerdown);
  document.addEventListener('keydown', handleDocumentKeydown);
  window.addEventListener('resize', handleViewportChange);
  window.addEventListener('scroll', handleViewportChange, true);
  revealRows();
});

onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', handleDocumentPointerdown);
  document.removeEventListener('keydown', handleDocumentKeydown);
  window.removeEventListener('resize', handleViewportChange);
  window.removeEventListener('scroll', handleViewportChange, true);
  stopListMotion?.();
  stopListMotion = null;
});

watch(
  () => [props.directories, props.files],
  async () => {
    closeContextMenu(false);
    await nextTick();
    revealRows();
  }
);

function handleDocumentPointerdown(): void {
  closeContextMenu(false);
}

function handleViewportChange(): void {
  closeContextMenu(false);
}

function handleDocumentKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') closeContextMenu(true);
}

/** Single click highlights the row without popping up distracting panels. */
function highlightResource(resource: BrowserResource, event: MouseEvent): void {
  closeContextMenu(false);
  if (props.selectionMode && (event.ctrlKey || event.metaKey || event.shiftKey)) {
    emit('toggleSelection', resource, event.shiftKey);
    return;
  }
  activeResourceKey.value = resourceKey(resource);
}

/** Double click enters folders or previews files/models directly. */
function activateResource(resource: BrowserResource): void {
  activeResourceKey.value = resourceKey(resource);
  closeContextMenu(false);
  if (resource.access.resourceType === 'DIRECTORY') {
    emit('openDirectory', resource as FileBrowserDirectory);
    return;
  }
  const file = resource as FileBrowserFile;
  if (props.modelPreviewEnabled && isIfcModelPreviewCandidate(file)) {
    emit('openModelPreview', file);
    return;
  }
  if (canPreviewFile(file)) {
    emit('preview', file);
    return;
  }
  emit('selectFile', file);
}

function canPreviewFile(file: FileBrowserFile): boolean {
  return fileBrowserCanPreview(file)
    || fileBrowserReadOnlyNasActions(file).includes('PREVIEW');
}

function canDownloadFile(file: FileBrowserFile): boolean {
  return fileBrowserActions(file).includes('DOWNLOAD')
    || fileBrowserReadOnlyNasActions(file).includes('DOWNLOAD');
}

function canTemporaryLightweight(resource: BrowserResource): boolean {
  return props.temporaryLightweightEnabled === true
    && resource.access.resourceType === 'FILE'
    && isIfcModelPreviewCandidate(resource as FileBrowserFile);
}

function canUpdateFileVersion(file: FileBrowserFile): boolean {
  if (fileBrowserAvailability(file) !== 'AVAILABLE' || !file.access.allowedActions.includes('UPLOAD_VERSION')) {
    return false;
  }
  const isModel = file.fileKind === 'MODEL'
    || /\.(?:ifc|obj|rvt|nwd|nwc|glb|gltf|fbx|stl)$/i.test(file.name.trim());
  if (!isModel) return true;
  return props.temporaryModelVersionEnabled === true && /\.(?:ifc|obj)$/i.test(file.name.trim());
}

watch(
  () => props.highlightedFileId,
  (fileId) => {
    if (!fileId) return;
    void nextTick(() => {
      const target = listItemsRef.value?.querySelector<HTMLElement>(
        `[data-file-id="${CSS.escape ? CSS.escape(fileId) : fileId.replace(/"/g, '\\"')}"]`
      );
      target?.scrollIntoView?.({ behavior: 'smooth', block: 'center' });
    });
  }
);

function buildMenuItems(resource: BrowserResource): FileContextMenuItem[] {
  const items: FileContextMenuItem[] = [];
  if (resource.access.resourceType === 'DIRECTORY') {
    items.push({ id: 'open', kind: 'OPEN', label: '打开' });
    for (const action of managementActions(resource)) {
      items.push({
        id: `manage:${action}`,
        kind: 'MANAGE',
        action,
        label: actionLabel(action),
        danger: action === 'TRASH'
      });
    }
    return items;
  }

  const file = resource as FileBrowserFile;
  if ((props.modelPreviewEnabled && isIfcModelPreviewCandidate(file)) || canPreviewFile(file)) {
    items.push({ id: 'preview', kind: 'PREVIEW', label: '预览' });
  }
  if (canDownloadFile(file)) {
    items.push({ id: 'download', kind: 'DOWNLOAD', label: '下载' });
  }
  items.push({ id: 'details', kind: 'DETAILS', label: '详情' });
  items.push({ id: 'set-discipline', kind: 'SET_DISCIPLINE', label: '设置专业' });
  if (canUpdateFileVersion(file)) {
    items.push({ id: 'update-version', kind: 'UPDATE_VERSION', label: '更新文件版本' });
  }
  if (canTemporaryLightweight(file)) {
    items.push({ id: 'temporary-lightweight', kind: 'TEMPORARY_LIGHTWEIGHT', label: '模型轻量化' });
  }
  for (const action of managementActions(file)) {
    items.push({
      id: `manage:${action}`,
      kind: 'MANAGE',
      action,
      label: actionLabel(action),
      danger: action === 'TRASH'
    });
  }
  return items;
}

function managementActions(resource: BrowserResource): FileAction[] {
  const allowed = resource.access.resourceType === 'FILE'
    ? fileBrowserContextActions(resource as FileBrowserFile)
    : resource.access.allowedActions;
  return allowed.filter((action) =>
    action === 'RENAME'
    || action === 'MOVE'
    || action === 'COPY'
    || action === 'TRASH'
  );
}

function openContextMenu(
  resource: BrowserResource,
  event: MouseEvent,
  focusMenu = false,
  opener?: HTMLElement
): void {
  activeResourceKey.value = resourceKey(resource);
  const items = buildMenuItems(resource);
  if (items.length === 0) {
    closeContextMenu(false);
    return;
  }
  const estimatedWidth = 180;
  const estimatedHeight = Math.max(44, items.length * 40 + 12);
  contextMenu.value = {
    resource,
    items,
    x: Math.max(8, Math.min(event.clientX, window.innerWidth - estimatedWidth - 8)),
    y: Math.max(8, Math.min(event.clientY, window.innerHeight - estimatedHeight - 8)),
    focusMenu
  };
  contextMenuOpener = opener
    ?? (event.currentTarget instanceof HTMLElement ? event.currentTarget : null);
}

function openTriggerContextMenu(resource: BrowserResource, event: MouseEvent): void {
  const trigger = event.currentTarget as HTMLElement;
  const bounds = trigger.getBoundingClientRect();
  openContextMenu(
    resource,
    new MouseEvent('contextmenu', {
      clientX: bounds.right - 180,
      clientY: bounds.bottom + 4
    }),
    true,
    trigger
  );
}

function closeContextMenu(restoreFocus = false): void {
  contextMenu.value = null;
  if (restoreFocus) contextMenuOpener?.focus();
  contextMenuOpener = null;
}

function executeMenuItem(item: FileContextMenuItem): void {
  const resource = contextMenu.value?.resource;
  closeContextMenu(false);
  if (!resource) return;
  if (item.kind === 'OPEN' && resource.access.resourceType === 'DIRECTORY') {
    emit('openDirectory', resource as FileBrowserDirectory);
    return;
  }
  if (item.kind === 'PREVIEW' && resource.access.resourceType === 'FILE') {
    const file = resource as FileBrowserFile;
    if (props.modelPreviewEnabled && isIfcModelPreviewCandidate(file)) {
      emit('openModelPreview', file);
    } else {
      emit('preview', file);
    }
    return;
  }
  if (item.kind === 'DOWNLOAD' && resource.access.resourceType === 'FILE') {
    emit('download', resource as FileBrowserFile);
    return;
  }
  if (item.kind === 'DETAILS' && resource.access.resourceType === 'FILE') {
    emit('selectFile', resource as FileBrowserFile);
    return;
  }
  if (item.kind === 'SET_DISCIPLINE' && resource.access.resourceType === 'FILE') {
    emit('setDiscipline', resource as FileBrowserFile);
    return;
  }
  if (item.kind === 'UPDATE_VERSION' && resource.access.resourceType === 'FILE') {
    emit('updateVersion', resource as FileBrowserFile);
    return;
  }
  if (item.kind === 'TEMPORARY_LIGHTWEIGHT' && resource.access.resourceType === 'FILE') {
    emit('startTemporaryLightweight', resource as FileBrowserFile);
    return;
  }
  if (item.kind === 'MANAGE') {
    emit('manage', resource, item.action);
  }
}

function handleResourceKeydown(resource: BrowserResource, event: KeyboardEvent): void {
  if (event.key === 'Enter') {
    event.preventDefault();
    activateResource(resource);
    return;
  }
  if (event.key === 'ContextMenu' || (event.shiftKey && event.key === 'F10')) {
    event.preventDefault();
    const el = event.currentTarget as HTMLElement;
    const bounds = el.getBoundingClientRect();
    openContextMenu(
      resource,
      new MouseEvent('contextmenu', {
        clientX: bounds.left + 24,
        clientY: bounds.bottom
      }),
      true,
      el
    );
  }
}

function toggleSelection(resource: BrowserResource, event: MouseEvent): void {
  emit('toggleSelection', resource, event.shiftKey);
}

function isBatchSelected(resource: BrowserResource): boolean {
  const key = resource.access.resourceType === 'FILE'
    ? `file:${resource.access.identity.fileId}`
    : `directory:${resource.access.identity.directoryId}`;
  return props.selectedKeys.includes(key);
}

function resourceKey(resource: BrowserResource): string {
  return resource.access.identity.fileId
    ?? resource.access.identity.directoryId
    ?? resource.name;
}

function fileVersionLabel(file: FileBrowserFile): string {
  const label = typeof file.versionLabel === 'string' ? file.versionLabel.trim() : '';
  if (label) return label;
  const revision = file.currentRevisionNumber;
  return typeof revision === 'number' && Number.isSafeInteger(revision) && revision > 0
    ? `第 ${revision} 版`
    : '未提供';
}

function actionLabel(action: FileAction): string {
  return ({
    RENAME: '重命名',
    MOVE: '移动',
    COPY: '复制',
    TRASH: '移入回收站'
  } as Record<string, string>)[action] ?? action;
}

function fileStatusLabel(file: FileBrowserFile): string {
  if (file.access.lifecycleState !== 'ACTIVE') return '文件暂不可用';
  if (file.access.storageState === 'NAS_READ_ONLY') return 'NAS 只读';
  if (file.access.storageState === 'NAS_ONLY') return '未对象化';
  if (file.access.storageState === 'OBJECT_REPAIR_REQUIRED') return '文件暂不可用';
  return '可访问';
}

function fileKindLabel(kind: string): string {
  const labels: Record<string, string> = {
    ARCHIVE: '压缩包',
    DOCUMENT: '文档',
    DRAWING: '图纸',
    IMAGE: '图片',
    MODEL: '模型',
    OTHER: '其他'
  };
  return labels[kind.toUpperCase()] ?? kind;
}

function visibleDisciplineLabel(file: FileBrowserFile): string | null {
  const code = file.disciplineCode?.trim().toUpperCase();
  if (code === 'RESUMABLE_UPLOAD') return null;
  const name = file.disciplineName?.trim();
  if (name && name.toUpperCase() !== 'RESUMABLE_UPLOAD') return name;
  return code || null;
}

function disciplineTone(code: string | null | undefined): string {
  if (!code) return 'slate';
  return DISCIPLINE_TONE_MAP[code.toUpperCase()] ?? 'slate';
}

function searchMatchLabel(file: FileBrowserFile): string {
  const match = file.searchMatch;
  if (!match) return '';
  const labels: Record<FileBrowserSearchMatchType, string> = {
    NAME: '文件名',
    FILE_ID: '文件 ID',
    ASSET_UUID: '资产标识',
    OPAQUE_FILE_ID: '文件标识',
    PLATFORM_ASSET_CODE: '平台编码'
  };
  return `${labels[match.type]}：${match.value}`;
}
</script>

<style scoped>
.file-browser-list {
  --file-browser-data-columns:
    minmax(180px, 2fr)
    minmax(56px, 0.38fr)
    minmax(60px, 0.42fr)
    minmax(72px, 0.45fr)
    minmax(84px, 0.52fr)
    48px;
  min-width: 0;
}

.file-browser-list__head,
.file-browser-row {
  align-items: center;
  display: grid;
  gap: 10px;
  grid-template-columns: var(--file-browser-data-columns);
}

.file-browser-list__head.has-selection,
.file-browser-row.has-selection {
  grid-template-columns: 44px var(--file-browser-data-columns);
}

.file-browser-list__head {
  background: rgba(245, 245, 247, 0.82);
  border-bottom: 1px solid var(--zy-line);
  color: var(--zy-muted);
  font-size: 12px;
  font-weight: 600;
  padding: 9px 14px;
}

.file-browser-list__head-actions {
  text-align: right;
}

.file-browser-list__items {
  list-style: none;
  margin: 0;
  padding: 0;
}

.file-browser-row {
  border-bottom: 1px solid var(--zy-line);
  cursor: default;
  min-width: 0;
  padding: 6px 14px;
  transition: background 150ms var(--zy-ease-apple), box-shadow 150ms var(--zy-ease-apple);
  user-select: none;
}

.file-browser-row:hover {
  background: rgba(15, 23, 42, 0.028);
}

.file-browser-row.is-selected {
  background: rgba(0, 113, 227, 0.085);
  box-shadow: inset 3px 0 0 var(--zy-blue);
}

.file-browser-row.is-batch-selected {
  background: var(--zy-blue-soft);
}

.file-browser-row.is-unavailable {
  background: #f7f8fa;
  color: var(--zy-muted);
}

.file-browser-row.is-draggable {
  cursor: grab;
}

.file-browser-row.is-dragging {
  cursor: grabbing;
  opacity: 0.45;
}

.file-browser-row--directory.is-drop-target {
  background: rgba(0, 113, 227, 0.12) !important;
  border-radius: 8px;
  box-shadow: inset 0 0 0 2px var(--zy-blue);
}

.file-browser-select {
  align-items: center;
  display: inline-flex;
  justify-content: center;
  min-height: 40px;
}

.file-browser-select input {
  accent-color: var(--zy-blue);
  height: 18px;
  width: 18px;
}

.file-browser-name-cell {
  align-items: center;
  display: flex;
  min-width: 0;
}

.file-browser-name {
  align-items: center;
  background: transparent;
  border: 0;
  color: var(--zy-ink);
  cursor: pointer;
  display: flex;
  gap: 11px;
  min-height: 42px;
  min-width: 0;
  padding: 4px 0;
  text-align: left;
  width: 100%;
}

.file-browser-name:focus-visible {
  outline: 2px solid var(--zy-blue);
  outline-offset: 2px;
  border-radius: 6px;
}

.file-browser-kind-icon {
  align-items: center;
  background: rgba(15, 23, 42, 0.055);
  border-radius: 10px;
  color: var(--zy-muted);
  display: inline-flex;
  flex: 0 0 36px;
  height: 36px;
  justify-content: center;
  width: 36px;
}

.file-browser-kind-icon--folder {
  background: linear-gradient(145deg, rgba(0, 113, 227, 0.14) 0%, rgba(90, 173, 255, 0.24) 100%);
  color: var(--zy-blue-dark);
}

.file-browser-name__text {
  display: grid;
  min-width: 0;
}

.file-browser-name__text strong {
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  display: -webkit-box;
  font-size: 13px;
  line-clamp: 2;
  line-height: 1.4;
  overflow: hidden;
  overflow-wrap: anywhere;
}

.file-browser-name__text small {
  color: var(--zy-muted);
  font-size: 11px;
  margin-top: 2px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.file-browser-search-location { color: #526377; }
.file-browser-search-match { color: var(--zy-blue-dark); font-weight: 650; }
.file-browser-badges { display: inline-flex; flex-wrap: wrap; gap: 4px; margin-top: 3px; }
.file-disc-pill { background: #e2e8f0; border-radius: 999px; color: #334155; font-size: 11px; font-weight: 600; line-height: 1.45; padding: 1px 8px; }
.file-disc-pill--unset { background: #f1f5f9; border: 1px dashed #cbd5e1; color: #64748b; font-weight: 500; }
.file-disc-pill[data-tone='indigo'] { background: #e0e7ff; color: #3730a3; }
.file-disc-pill[data-tone='blue'] { background: #dbeafe; color: #1e40af; }
.file-disc-pill[data-tone='teal'] { background: #ccfbf1; color: #115e59; }
.file-disc-pill[data-tone='cyan'] { background: #cffafe; color: #155e75; }
.file-disc-pill[data-tone='amber'] { background: #fef3c7; color: #92400e; }
.file-disc-pill[data-tone='red'] { background: #fee2e2; color: #991b1b; }
.file-disc-pill[data-tone='purple'] { background: #f3e8ff; color: #6b21a8; }
.file-disc-pill[data-tone='emerald'] { background: #d1fae5; color: #065f46; }
.file-storey-pill { background: #f1f5f9; border-radius: 5px; color: #475569; font-size: 10.5px; font-weight: 500; line-height: 1.4; padding: 1px 6px; }
.file-browser-fact { color: var(--zy-muted); font-size: 12px; min-width: 0; }
.file-browser-fact--version { overflow-wrap: anywhere; }
.file-browser-version-caption { display: none; }

.file-row-actions {
  align-items: center;
  display: flex;
  justify-content: flex-end;
}

.file-row-more {
  align-items: center;
  background: transparent;
  border: 1px solid transparent;
  border-radius: 8px;
  color: var(--zy-muted);
  cursor: pointer;
  display: inline-flex;
  height: 36px;
  justify-content: center;
  opacity: 0.45;
  padding: 0;
  transition: opacity 0.15s ease, background 0.15s ease;
  width: 36px;
}

.file-browser-row:hover .file-row-more,
.file-browser-row.is-selected .file-row-more,
.file-browser-row.is-conflict-highlighted .file-row-more,
.file-row-more:focus-visible {
  opacity: 1;
}

.file-browser-row.is-conflict-highlighted {
  background: #fffbeb !important;
  box-shadow: inset 0 0 0 2px #d97706, 0 0 0 4px rgba(217, 119, 6, 0.16);
  animation: zy-conflict-pulse 1.6s ease-in-out 3;
}

.file-browser-row.is-conflict-highlighted .file-row-more {
  background: #fef3c7;
  border-color: #d97706;
  color: #b45309;
}

@keyframes zy-conflict-pulse {
  0%, 100% { box-shadow: inset 0 0 0 2px #d97706, 0 0 0 2px rgba(217, 119, 6, 0.12); }
  50% { box-shadow: inset 0 0 0 2px #b45309, 0 0 0 6px rgba(217, 119, 6, 0.28); }
}

.file-row-more:hover,
.file-row-more:focus-visible {
  background: var(--zy-blue-soft);
  border-color: var(--zy-line-strong);
  color: var(--zy-blue-dark);
}

.file-row-unavailable {
  color: var(--zy-muted);
  font-size: 11px;
}

@media (max-width: 760px) {
  .file-browser-list__head { display: none; }
  .file-browser-row,
  .file-browser-row.has-selection {
    background: var(--zy-surface);
    gap: 8px;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    padding: 12px 14px;
  }
  .file-browser-name,
  .file-browser-name-cell { grid-column: 1 / -1; }
  .file-row-actions { grid-column: 1 / -1; justify-content: flex-end; }
  .file-row-more { opacity: 1; border-color: var(--zy-line); min-height: 40px; min-width: 40px; }
  .file-browser-fact:not(.file-browser-fact--version)::before { content: attr(data-label); }
  .file-browser-fact:not(.file-browser-fact--version)::before,
  .file-browser-version-caption {
    color: var(--zy-muted); display: block; font-size: 10px; font-weight: 650; margin-bottom: 3px;
  }
}

@media (max-width: 430px) {
  .file-browser-row,
  .file-browser-row.has-selection {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>

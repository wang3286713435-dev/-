<template>
  <section
    class="file-browser-list"
    aria-labelledby="file-browser-list-title"
    @click.self="closeContextMenu"
  >
    <h2 id="file-browser-list-title" class="sr-only">当前文件和目录</h2>

    <div class="file-browser-list__head" :class="{ 'has-selection': selectionMode }" aria-hidden="true">
      <span v-if="selectionMode">选择</span>
      <span>名称</span>
      <span>版本</span>
      <span>类型</span>
      <span>大小</span>
      <span>状态</span>
      <span>操作</span>
    </div>

    <ul class="file-browser-list__items" @click.self="closeContextMenu">
      <li
        v-for="directory in directories"
        :key="directory.access.identity.directoryId ?? directory.name"
        class="file-browser-row file-browser-row--directory"
        :class="{
          'has-selection': selectionMode,
          'is-batch-selected': isBatchSelected(directory),
          'is-selected': activeResourceKey === resourceKey(directory)
            || selectedKey === `directory:${directory.access.identity.directoryId}`
        }"
        @contextmenu.prevent="openContextMenu(directory, $event)"
      >
        <label v-if="selectionMode" class="file-browser-select">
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
          :aria-label="`打开目录 ${directory.name}`"
          @click="openResource(directory, $event)"
          @dblclick="activateResource(directory)"
          @keydown="handleResourceKeydown(directory, $event)"
        >
          <span class="file-browser-kind-icon file-browser-kind-icon--folder">
            <FileManagerIcon name="folder" />
          </span>
          <span class="file-browser-name__text">
            <strong>{{ directory.name }}</strong>
            <small>
              {{ directory.fileCount === null
                ? '按需打开'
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
        <div class="file-row-actions">
          <button class="file-row-action file-row-action--desktop" type="button" @click="emit('openDirectory', directory)">
            打开
          </button>
          <button
            v-if="contextActions(directory).length"
            class="file-row-action file-row-action--mobile"
            type="button"
            @click="openTouchContextMenu(directory, $event)"
          >操作</button>
        </div>
      </li>

      <li
        v-for="file in files"
        :key="file.access.identity.fileId ?? file.name"
        class="file-browser-row"
        :class="{
          'has-selection': selectionMode,
          'is-batch-selected': isBatchSelected(file),
          'is-selected': activeResourceKey === resourceKey(file)
            || selectedKey === `file:${file.access.identity.fileId}`,
          'is-unavailable': fileBrowserAvailability(file) === 'UNAVAILABLE'
        }"
        @contextmenu.prevent="openContextMenu(file, $event)"
      >
        <label v-if="selectionMode" class="file-browser-select">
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
            :aria-label="`查看文件详情 ${file.name}`"
            @click="openResource(file, $event)"
            @dblclick="activateResource(file)"
            @keydown="handleResourceKeydown(file, $event)"
          >
            <span class="file-browser-kind-icon">
              <FileManagerIcon name="file" />
            </span>
            <span class="file-browser-name__text">
              <strong>{{ file.name }}</strong>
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
        <div class="file-row-actions">
          <button
            v-if="fileBrowserCanPreview(file)"
            class="file-row-action"
            type="button"
            :disabled="Boolean(actionKey)"
            @click.stop="emit('preview', file)"
          >
            {{ actionKey === `preview:${file.access.identity.fileId}`
              ? '打开中…'
              : '预览' }}
          </button>
          <button
            v-if="hasAction(file, 'DOWNLOAD')"
            class="file-row-action"
            type="button"
            :disabled="downloadPreparing?.(file)"
            @click.stop="emit('download', file)"
          >
            {{ downloadPreparing?.(file)
              ? '准备中…'
              : '下载' }}
          </button>
          <button
            v-if="fileBrowserReadOnlyNasActions(file).includes('PREVIEW')"
            class="file-row-action"
            type="button"
            :disabled="Boolean(actionKey)"
            @click.stop="emit('preview', file)"
          >
            {{ actionKey === `preview:${file.access.identity.fileId}`
              ? '打开中…'
              : '预览' }}
          </button>
          <button
            v-if="fileBrowserReadOnlyNasActions(file).includes('DOWNLOAD')"
            class="file-row-action"
            type="button"
            :disabled="downloadPreparing?.(file)"
            @click.stop="emit('download', file)"
          >
            {{ downloadPreparing?.(file)
              ? '准备中…'
              : '下载' }}
          </button>
          <button
            v-if="contextActions(file).length"
            class="file-row-action file-row-action--mobile"
            type="button"
            @click="openTouchContextMenu(file, $event)"
          >操作</button>
          <span
            v-if="fileBrowserAvailability(file) === 'UNAVAILABLE'
              || (fileBrowserAvailability(file) === 'NAS_READ_ONLY' && fileBrowserReadOnlyNasActions(file).length === 0)"
            class="file-row-unavailable"
          >
            暂无可用操作
          </span>
        </div>
      </li>
    </ul>

    <div
      v-if="contextMenu"
      ref="contextMenuRef"
      class="file-browser-context-menu"
      role="menu"
      aria-label="文件操作"
      :style="contextMenuStyle"
      @click.stop
      @pointerdown.stop
      @contextmenu.prevent
      @keydown="handleContextMenuKeydown"
    >
      <button
        v-for="action in contextActions(contextMenu.resource)"
        :key="action"
        type="button"
        role="menuitem"
        @click="runContextAction(action)"
      >{{ actionLabel(action) }}</button>
      <button
        v-if="canTemporaryLightweight(contextMenu.resource)"
        type="button"
        role="menuitem"
        @click="runTemporaryLightweight"
      >模型轻量化</button>
    </div>
  </section>
</template>

<script setup lang="ts">
import FileScanIndicator from './FileScanIndicator.vue';
import {
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  watch,
  type CSSProperties
} from 'vue';
import type { FileAction } from '@zhuoyu/platform-contracts';

import FileManagerIcon from './FileManagerIcon.vue';
import {
  fileBrowserCanPreview,
  fileBrowserActions,
  fileBrowserAvailability,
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
}>();

const emit = defineEmits<{
  openDirectory: [directory: FileBrowserDirectory];
  selectFile: [file: FileBrowserFile];
  preview: [file: FileBrowserFile];
  openModelPreview: [file: FileBrowserFile];
  startTemporaryLightweight: [file: FileBrowserFile];
  download: [file: FileBrowserFile];
  manage: [resource: FileBrowserDirectory | FileBrowserFile, action: FileAction];
  toggleSelection: [
    resource: FileBrowserDirectory | FileBrowserFile,
    extendRange: boolean
  ];
}>();

type BrowserResource = FileBrowserDirectory | FileBrowserFile;

function fileVersionLabel(file: FileBrowserFile): string {
  const label = typeof file.versionLabel === 'string' ? file.versionLabel.trim() : '';
  if (label) return label;
  const revision = file.currentRevisionNumber;
  return typeof revision === 'number' && Number.isSafeInteger(revision) && revision > 0
    ? `第 ${revision} 版`
    : '未提供';
}

interface FileContextMenuState {
  resource: BrowserResource;
  x: number;
  y: number;
}

const activeResourceKey = ref<string | null>(null);
const contextMenu = ref<FileContextMenuState | null>(null);
const contextMenuRef = ref<HTMLElement | null>(null);
let contextMenuOpener: HTMLElement | null = null;
const contextMenuStyle = computed<CSSProperties>(() => ({
  left: `${contextMenu.value?.x ?? 0}px`,
  top: `${contextMenu.value?.y ?? 0}px`
}));

onMounted(() => {
  document.addEventListener('pointerdown', closeContextMenu);
  document.addEventListener('keydown', handleDocumentKeydown);
  window.addEventListener('resize', closeContextMenu);
  window.addEventListener('scroll', closeContextMenu, true);
});

onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', closeContextMenu);
  document.removeEventListener('keydown', handleDocumentKeydown);
  window.removeEventListener('resize', closeContextMenu);
  window.removeEventListener('scroll', closeContextMenu, true);
});

watch(
  () => [props.directories, props.files],
  () => closeContextMenu()
);

function hasAction(file: FileBrowserFile, action: FileAction): boolean {
  return fileBrowserActions(file).includes(action);
}

function contextActions(resource: BrowserResource): FileAction[] {
  const allowed = resource.access.resourceType === 'FILE'
    ? fileBrowserContextActions(resource as FileBrowserFile)
    : resource.access.allowedActions;
  return allowed.filter((action) =>
    action === 'PREVIEW'
    || action === 'DOWNLOAD'
    || action === 'RENAME'
    || action === 'MOVE'
    || action === 'COPY'
    || action === 'TRASH'
  );
}

function openResource(
  resource: FileBrowserDirectory | FileBrowserFile,
  event: MouseEvent
): void {
  if (props.selectionMode && (event.ctrlKey || event.metaKey || event.shiftKey)) {
    emit('toggleSelection', resource, event.shiftKey);
    return;
  }
  activeResourceKey.value = resourceKey(resource);
  if (resource.access.resourceType === 'FILE') {
    emit('selectFile', resource as FileBrowserFile);
  }
}

function activateResource(resource: BrowserResource): void {
  activeResourceKey.value = resourceKey(resource);
  closeContextMenu();
  if (resource.access.resourceType === 'DIRECTORY') {
    emit('openDirectory', resource as FileBrowserDirectory);
    return;
  }
  const file = resource as FileBrowserFile;
  if (props.modelPreviewEnabled && isIfcModelPreviewCandidate(file)) {
    emit('openModelPreview', file);
    return;
  }
  if (fileBrowserCanPreview(file) || fileBrowserReadOnlyNasActions(file).includes('PREVIEW')) {
    emit('preview', file);
    return;
  }
  emit('selectFile', file);
}

function toggleSelection(
  resource: FileBrowserDirectory | FileBrowserFile,
  event: MouseEvent
): void {
  emit('toggleSelection', resource, event.shiftKey);
}

function isBatchSelected(resource: FileBrowserDirectory | FileBrowserFile): boolean {
  const key = resource.access.resourceType === 'FILE'
    ? `file:${resource.access.identity.fileId}`
    : `directory:${resource.access.identity.directoryId}`;
  return props.selectedKeys.includes(key);
}

function resourceKey(resource: FileBrowserDirectory | FileBrowserFile): string {
  return resource.access.identity.fileId
    ?? resource.access.identity.directoryId
    ?? resource.name;
}

function openContextMenu(
  resource: BrowserResource,
  event: MouseEvent,
  focusMenu = false,
  opener?: HTMLElement
): void {
  activeResourceKey.value = resourceKey(resource);
  if (resource.access.resourceType === 'FILE') {
    emit('selectFile', resource as FileBrowserFile);
  }
  if (!canTemporaryLightweight(resource)) {
    if (contextActions(resource).length === 0) {
      closeContextMenu();
      return;
    }
  }
  const estimatedWidth = 168;
  const menuCount = contextActions(resource).length + (canTemporaryLightweight(resource) ? 1 : 0);
  const estimatedHeight = Math.max(44, menuCount * 44 + 10);
  contextMenu.value = {
    resource,
    x: Math.max(8, Math.min(event.clientX, window.innerWidth - estimatedWidth - 8)),
    y: Math.max(8, Math.min(event.clientY, window.innerHeight - estimatedHeight - 8))
  };
  contextMenuOpener = opener
    ?? (event.currentTarget instanceof HTMLElement ? event.currentTarget : null);
  if (focusMenu) {
    void nextTick(() => menuItems()[0]?.focus());
  }
}

function openTouchContextMenu(resource: BrowserResource, event: MouseEvent): void {
  const bounds = (event.currentTarget as HTMLElement).getBoundingClientRect();
  openContextMenu(
    resource,
    new MouseEvent('contextmenu', {
      clientX: bounds.right,
      clientY: bounds.bottom
    }),
    false,
    event.currentTarget as HTMLElement
  );
}

function closeContextMenu(restoreFocus: boolean | Event = false): void {
  contextMenu.value = null;
  if (restoreFocus === true) contextMenuOpener?.focus();
  contextMenuOpener = null;
}

function handleResourceKeydown(resource: BrowserResource, event: KeyboardEvent): void {
  if (event.key === 'Enter') {
    event.preventDefault();
    activateResource(resource);
    return;
  }
  if (event.key === 'ContextMenu' || (event.shiftKey && event.key === 'F10')) {
    event.preventDefault();
    const bounds = (event.currentTarget as HTMLElement).getBoundingClientRect();
    openContextMenu(
      resource,
      new MouseEvent('contextmenu', {
        clientX: bounds.left + 24,
        clientY: bounds.bottom
      }),
      true,
      event.currentTarget as HTMLElement
    );
  }
}

function handleDocumentKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') closeContextMenu(true);
}

function handleContextMenuKeydown(event: KeyboardEvent): void {
  const items = menuItems();
  const currentIndex = items.indexOf(document.activeElement as HTMLButtonElement);
  if (event.key === 'Escape') {
    event.preventDefault();
    closeContextMenu(true);
    return;
  }
  if (event.key === 'Tab') {
    closeContextMenu();
    return;
  }
  if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return;
  event.preventDefault();
  const targetIndex = event.key === 'Home'
    ? 0
    : event.key === 'End'
      ? items.length - 1
      : event.key === 'ArrowDown'
        ? (currentIndex + 1 + items.length) % items.length
        : (currentIndex - 1 + items.length) % items.length;
  items[targetIndex]?.focus();
}

function menuItems(): HTMLButtonElement[] {
  return Array.from(
    contextMenuRef.value?.querySelectorAll<HTMLButtonElement>('[role="menuitem"]')
      ?? []
  );
}

function runContextAction(action: FileAction): void {
  const resource = contextMenu.value?.resource;
  closeContextMenu();
  if (!resource) return;
  if (action === 'PREVIEW' && resource.access.resourceType === 'FILE') {
    emit('preview', resource as FileBrowserFile);
    return;
  }
  if (action === 'DOWNLOAD' && resource.access.resourceType === 'FILE') {
    emit('download', resource as FileBrowserFile);
    return;
  }
  emit('manage', resource, action);
}

function canTemporaryLightweight(resource: BrowserResource): boolean {
  return props.temporaryLightweightEnabled === true
    && resource.access.resourceType === 'FILE'
    && isIfcModelPreviewCandidate(resource as FileBrowserFile);
}

function runTemporaryLightweight(): void {
  const resource = contextMenu.value?.resource;
  closeContextMenu();
  if (!resource || !canTemporaryLightweight(resource)) return;
  emit('startTemporaryLightweight', resource as FileBrowserFile);
}

function actionLabel(action: FileAction): string {
  return ({
    PREVIEW: '预览',
    DOWNLOAD: '下载',
    RENAME: '重命名',
    MOVE: '移动',
    COPY: '复制',
    TRASH: '移入回收站'
  } as Record<string, string>)[action] ?? action;
}

function fileStatusLabel(file: FileBrowserFile): string {
  if (file.access.lifecycleState !== 'ACTIVE') return '文件暂不可用';
  if (file.access.storageState === 'NAS_READ_ONLY') return 'NAS 只读（未对象化）';
  if (file.access.storageState === 'NAS_ONLY') return '未对象化';
  if (file.access.storageState === 'OBJECT_REPAIR_REQUIRED') {
    return '文件暂不可用';
  }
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
    minmax(146px, 1.5fr)
    minmax(44px, 0.32fr)
    minmax(54px, 0.45fr)
    minmax(64px, 0.42fr)
    minmax(80px, 0.55fr)
    minmax(104px, auto);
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
  background: #f1f5fa;
  border-bottom: 1px solid var(--zy-line);
  color: var(--zy-muted);
  font-size: 12px;
  font-weight: 650;
  padding: 9px 14px;
}

.file-browser-list__items {
  list-style: none;
  margin: 0;
  padding: 0;
}

.file-browser-row {
  border-bottom: 1px solid var(--zy-line);
  min-width: 0;
  padding: 8px 14px;
}

.file-browser-row:hover,
.file-browser-row.is-selected {
  background: #f7faff;
}

.file-browser-row.is-batch-selected {
  background: var(--zy-blue-soft);
}

.file-browser-select {
  align-items: center;
  display: inline-flex;
  justify-content: center;
  min-height: 44px;
}

.file-browser-select input {
  accent-color: var(--zy-blue);
  height: 18px;
  width: 18px;
}

.file-browser-row.is-selected {
  box-shadow: inset 0 0 0 1px rgba(37, 99, 235, 0.28);
}

.file-browser-row.is-unavailable {
  background: #f7f8fa;
  color: var(--zy-muted);
}

.file-browser-row.is-unavailable .file-browser-name,
.file-browser-row.is-unavailable .file-browser-kind-icon {
  color: #8793a3;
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
  min-height: 44px;
  min-width: 0;
  padding: 4px 0;
  text-align: left;
}

.file-browser-kind-icon {
  align-items: center;
  background: #eef2f7;
  border-radius: 8px;
  color: var(--zy-muted);
  display: inline-flex;
  flex: 0 0 36px;
  height: 36px;
  justify-content: center;
  width: 36px;
}

.file-browser-kind-icon--folder {
  background: var(--zy-blue-soft);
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

.file-browser-search-location {
  color: #526377;
}

.file-browser-search-match {
  color: var(--zy-blue-dark);
  font-weight: 650;
}

.file-browser-fact {
  color: var(--zy-muted);
  font-size: 12px;
  min-width: 0;
}

.file-browser-fact--version {
  overflow-wrap: anywhere;
}

.file-browser-version-caption {
  display: none;
}

.file-row-actions {
  align-items: center;
  display: flex;
  gap: 6px;
  justify-content: flex-end;
  min-width: 0;
}

.file-browser-context-menu {
  background: white;
  border: 1px solid var(--zy-line);
  border-radius: 9px;
  box-shadow: 0 10px 30px rgba(15, 23, 42, .16);
  display: grid;
  min-width: 160px;
  padding: 5px;
  position: fixed;
  z-index: 80;
}

.file-browser-context-menu button {
  background: white;
  border: 0;
  border-radius: 6px;
  min-height: 40px;
  padding: 0 10px;
  text-align: left;
}

.file-browser-context-menu button:hover,
.file-browser-context-menu button:focus-visible {
  background: var(--zy-blue-soft);
}

.file-row-action {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-blue-dark);
  cursor: pointer;
  font-size: 12px;
  font-weight: 650;
  min-height: 44px;
  padding: 7px 11px;
}

.file-row-action:hover:not(:disabled) {
  background: var(--zy-blue-soft);
}

.file-row-action--mobile {
  display: none;
}

.file-row-unavailable {
  color: var(--zy-muted);
  font-size: 12px;
  text-align: right;
}

@media (max-width: 760px) {
  .file-browser-list__head {
    display: none;
  }

  .file-browser-list__items {
    background: var(--zy-surface);
    display: block;
    padding: 0;
  }

  .file-browser-row,
  .file-browser-row.has-selection {
    background: var(--zy-surface);
    border-bottom: 1px solid var(--zy-line);
    gap: 8px;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    padding: 12px 14px;
  }

  .file-browser-name,
  .file-browser-name-cell,
  .file-row-actions,
  .file-row-action {
    grid-column: 1 / -1;
  }

  .file-browser-fact:not(.file-browser-fact--version)::before {
    content: attr(data-label);
  }

  .file-browser-fact:not(.file-browser-fact--version)::before,
  .file-browser-version-caption {
    color: var(--zy-muted);
    display: block;
    font-size: 10px;
    font-weight: 650;
    margin-bottom: 3px;
  }

  .file-row-actions {
    border-top: 1px solid var(--zy-line);
    justify-content: stretch;
    padding-top: 10px;
  }

  .file-row-action {
    flex: 1;
  }

  .file-row-action--desktop {
    display: none;
  }

  .file-row-action--mobile {
    display: inline-flex;
    justify-content: center;
  }

  .file-row-unavailable {
    flex: 1;
    min-height: 44px;
    padding-top: 12px;
    text-align: left;
  }
}

@media (max-width: 430px) {
  .file-browser-row,
  .file-browser-row.has-selection {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>

<template>
  <section class="file-browser-list" aria-labelledby="file-browser-list-title">
    <h2 id="file-browser-list-title" class="sr-only">当前文件和目录</h2>

    <div class="file-browser-list__head" aria-hidden="true">
      <span>名称</span>
      <span>类型</span>
      <span>大小</span>
      <span>状态</span>
      <span>操作</span>
    </div>

    <ul class="file-browser-list__items">
      <li
        v-for="directory in directories"
        :key="directory.access.identity.directoryId ?? directory.name"
        class="file-browser-row file-browser-row--directory"
        :class="{
          'is-selected': selectedKey
            === `directory:${directory.access.identity.directoryId}`
        }"
      >
        <button
          class="file-browser-name"
          type="button"
          :aria-label="`打开目录 ${directory.name}`"
          @click="emit('openDirectory', directory)"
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
        <span class="file-browser-fact" data-label="类型">文件夹</span>
        <span class="file-browser-fact tabular-nums" data-label="大小">
          {{ directory.totalSizeBytes === null
            ? '—'
            : formatFileSize(directory.totalSizeBytes) }}
        </span>
        <span class="file-browser-fact" data-label="状态">可浏览</span>
        <button
          class="file-row-action"
          type="button"
          @click="emit('openDirectory', directory)"
        >
          打开
        </button>
      </li>

      <li
        v-for="file in files"
        :key="file.access.identity.fileId ?? file.name"
        class="file-browser-row"
        :class="{
          'is-selected': selectedKey === `file:${file.access.identity.fileId}`,
          'is-unavailable': fileBrowserAvailability(file) === 'UNAVAILABLE'
        }"
      >
        <button
          class="file-browser-name"
          type="button"
          :aria-label="`查看文件详情 ${file.name}`"
          @click="emit('selectFile', file)"
        >
          <span class="file-browser-kind-icon">
            <FileManagerIcon name="file" />
          </span>
          <span class="file-browser-name__text">
            <strong>{{ file.name }}</strong>
            <small>{{ file.mimeType || '类型待识别' }}</small>
          </span>
        </button>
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
            v-if="hasAction(file, 'PREVIEW') && isInlinePreviewSupported(file.mimeType)"
            class="file-row-action"
            type="button"
            :disabled="Boolean(actionKey)"
            @click="emit('preview', file)"
          >
            {{ actionKey === `preview:${file.access.identity.fileId}`
              ? '打开中…'
              : '预览' }}
          </button>
          <button
            v-if="hasAction(file, 'DOWNLOAD')"
            class="file-row-action"
            type="button"
            :disabled="Boolean(actionKey)"
            @click="emit('download', file)"
          >
            {{ actionKey === `download:${file.access.identity.fileId}`
              ? '准备中…'
              : '下载' }}
          </button>
          <span
            v-if="fileBrowserAvailability(file) === 'UNAVAILABLE'"
            class="file-row-unavailable"
          >
            暂无可用操作
          </span>
        </div>
      </li>
    </ul>
  </section>
</template>

<script setup lang="ts">
import type { FileAction } from '@zhuoyu/platform-contracts';

import FileManagerIcon from './FileManagerIcon.vue';
import {
  fileBrowserActions,
  fileBrowserAvailability
} from './file-browser-resource';
import {
  formatFileSize,
  isInlinePreviewSupported
} from './file-list';
import type {
  FileBrowserDirectory,
  FileBrowserFile
} from '@/types/file-manager';

defineProps<{
  directories: FileBrowserDirectory[];
  files: FileBrowserFile[];
  selectedKey: string | null;
  actionKey: string | null;
}>();

const emit = defineEmits<{
  openDirectory: [directory: FileBrowserDirectory];
  selectFile: [file: FileBrowserFile];
  preview: [file: FileBrowserFile];
  download: [file: FileBrowserFile];
}>();

function hasAction(file: FileBrowserFile, action: FileAction): boolean {
  return fileBrowserActions(file).includes(action);
}

function fileStatusLabel(file: FileBrowserFile): string {
  if (file.access.storageState === 'NAS_ONLY') return '未对象化';
  if (file.access.storageState === 'OBJECT_REPAIR_REQUIRED') {
    return '文件暂不可用';
  }
  if (file.access.lifecycleState !== 'ACTIVE') return '文件暂不可用';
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
</script>

<style scoped>
.file-browser-list {
  min-width: 0;
}

.file-browser-list__head,
.file-browser-row {
  align-items: center;
  display: grid;
  gap: 12px;
  grid-template-columns:
    minmax(180px, 1.5fr)
    minmax(60px, 0.45fr)
    minmax(70px, 0.42fr)
    minmax(80px, 0.55fr)
    minmax(104px, auto);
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

.file-browser-fact {
  color: var(--zy-muted);
  font-size: 12px;
  min-width: 0;
}

.file-row-actions {
  align-items: center;
  display: flex;
  gap: 6px;
  justify-content: flex-end;
  min-width: 0;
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

  .file-browser-row {
    background: var(--zy-surface);
    border-bottom: 1px solid var(--zy-line);
    gap: 8px;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    padding: 12px 14px;
  }

  .file-browser-name,
  .file-row-actions,
  .file-row-action {
    grid-column: 1 / -1;
  }

  .file-browser-fact::before {
    color: var(--zy-muted);
    content: attr(data-label);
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

  .file-row-unavailable {
    flex: 1;
    min-height: 44px;
    padding-top: 12px;
    text-align: left;
  }
}

@media (max-width: 430px) {
  .file-browser-row {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .file-browser-fact:nth-of-type(4) {
    grid-column: 1 / -1;
  }
}
</style>

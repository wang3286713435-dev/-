<template>
  <form
    class="file-browser-toolbar"
    aria-label="文件搜索和筛选"
    @submit.prevent="emit('search')"
  >
    <div class="toolbar-command-row" aria-label="文件管理操作">
      <button
        class="toolbar-command toolbar-command--primary"
        type="button"
        :disabled="!canUpload || loading"
        @click="openFilePicker"
      >
        <FileManagerIcon name="upload" />
        上传文件
      </button>
      <button
        class="toolbar-command"
        type="button"
        :disabled="!canUpload || loading"
        @click="openFolderPicker"
      >
        <FileManagerIcon name="folder-open" />
        上传文件夹
      </button>
      <input
        ref="fileInputRef"
        class="sr-only"
        type="file"
        multiple
        tabindex="-1"
        aria-hidden="true"
        @change="onPickedFiles"
      />
      <input
        ref="folderInputRef"
        class="sr-only"
        type="file"
        multiple
        webkitdirectory
        tabindex="-1"
        aria-hidden="true"
        @change="onPickedFiles"
      />
      <button
        class="toolbar-command"
        type="button"
        :disabled="!canCreateDirectory || loading"
        @click="emit('createDirectory')"
      >
        <FileManagerIcon name="plus" />
        新建文件夹
      </button>
      <button
        v-if="disciplines?.length"
        class="toolbar-command"
        type="button"
        :disabled="!canCreateDirectory || loading"
        title="在当前目录下创建标准专业子目录"
        @click="emit('createPresetDirectories')"
      >
        创建专业目录
      </button>
      <button
        class="toolbar-command"
        type="button"
        :disabled="!canSelect || loading"
        :aria-pressed="selectionMode"
        @click="emit('toggleSelection')"
      >
        批量选择<span v-if="selectedCount">（{{ selectedCount }}）</span>
      </button>
      <button
        class="toolbar-command"
        type="button"
        :disabled="loading"
        @click="emit('openTrash')"
      >
        <FileManagerIcon name="trash" />
        回收站
      </button>
    </div>

    <button
      class="directory-drawer-button"
      type="button"
      aria-label="打开文件目录"
      @click="emit('openDirectories')"
    >
      <FileManagerIcon name="menu" />
      <span>目录</span>
    </button>

    <label class="file-search-field">
      <span class="sr-only">搜索文件</span>
      <FileManagerIcon name="search" />
      <input
        v-model="keywordModel"
        type="search"
        autocomplete="off"
        placeholder="搜索文件名、文件 ID 或平台编码"
      />
      <span class="file-search-field__scope" aria-label="搜索范围：全项目">全项目</span>
    </label>

    <button class="toolbar-search-button" type="submit" :disabled="loading">
      搜索
    </button>

    <button
      class="toolbar-icon-button"
      type="button"
      aria-label="刷新当前目录"
      :disabled="loading"
      @click="emit('refresh')"
    >
      <FileManagerIcon name="refresh" />
    </button>

    <div class="toolbar-filter-row">
      <label class="toolbar-field">
        <span>类型</span>
        <select v-model="fileKindModel" aria-label="文件类型">
          <option value="">全部</option>
          <option v-for="kind in fileKinds" :key="kind" :value="kind">
            {{ fileKindLabel(kind) }}
          </option>
        </select>
      </label>

      <label v-if="disciplines?.length" class="toolbar-field">
        <span>专业</span>
        <select v-model="disciplineFilterModel" aria-label="所属专业">
          <option value="">全部专业</option>
          <option value="__UNCLASSIFIED__">未分类</option>
          <option v-for="disc in disciplines" :key="disc.code" :value="disc.code">
            {{ disc.name }}
          </option>
        </select>
      </label>

      <div class="toolbar-result-summary" role="status" aria-live="polite">
        <span>共 <strong class="tabular-nums">{{ total }}</strong> 项</span>
        <label>
          <span>每页</span>
          <select v-model.number="pageSizeModel" aria-label="每页数量">
            <option value="25">25</option>
            <option value="50">50</option>
            <option value="100">100</option>
          </select>
        </label>
      </div>
    </div>
  </form>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';

import type { DisciplineOption } from '@/api/file-classifications';
import FileManagerIcon from './FileManagerIcon.vue';

const props = defineProps<{
  keyword: string;
  fileKind: string;
  fileKinds: string[];
  disciplines?: DisciplineOption[];
  disciplineFilter?: string;
  pageSize: 25 | 50 | 100;
  total: number;
  loading: boolean;
  canCreateDirectory: boolean;
  canUpload: boolean;
  canSelect: boolean;
  selectionMode: boolean;
  selectedCount: number;
}>();

const emit = defineEmits<{
  'update:keyword': [value: string];
  'update:fileKind': [value: string];
  'update:disciplineFilter': [value: string];
  'update:pageSize': [value: 25 | 50 | 100];
  search: [];
  refresh: [];
  openDirectories: [];
  createDirectory: [];
  createPresetDirectories: [];
  uploadFiles: [files: File[]];
  openTrash: [];
  toggleSelection: [];
}>();

const fileInputRef = ref<HTMLInputElement | null>(null);
const folderInputRef = ref<HTMLInputElement | null>(null);

const keywordModel = computed({
  get: () => props.keyword,
  set: (value: string) => emit('update:keyword', value)
});
const fileKindModel = computed({
  get: () => props.fileKind,
  set: (value: string) => emit('update:fileKind', value)
});
const disciplineFilterModel = computed({
  get: () => props.disciplineFilter ?? '',
  set: (value: string) => emit('update:disciplineFilter', value)
});
const pageSizeModel = computed({
  get: () => props.pageSize,
  set: (value: 25 | 50 | 100) => emit('update:pageSize', value)
});

function openFilePicker(): void {
  if (!props.canUpload || props.loading) return;
  fileInputRef.value?.click();
}

function openFolderPicker(): void {
  if (!props.canUpload || props.loading) return;
  folderInputRef.value?.click();
}

function onPickedFiles(event: Event): void {
  const input = event.target as HTMLInputElement;
  const picked = Array.from(input.files ?? []);
  input.value = '';
  if (picked.length > 0) {
    emit('uploadFiles', picked);
  }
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
.file-browser-toolbar {
  align-items: end;
  background: rgba(255, 255, 255, 0.65);
  border-bottom: 1px solid var(--zy-line);
  display: grid;
  gap: 10px;
  grid-template-columns: minmax(0, 1fr) auto 44px;
  padding: 12px 14px;
}

.directory-drawer-button { display: none; }

.toolbar-command-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  grid-column: 1 / -1;
}

.toolbar-command {
  align-items: center;
  background: rgba(255, 255, 255, 0.86);
  border: 1px solid var(--zy-line-strong);
  border-radius: 10px;
  box-shadow: var(--zy-shadow-xs);
  color: var(--zy-ink);
  cursor: pointer;
  display: inline-flex;
  font-size: 13px;
  font-weight: 600;
  gap: 7px;
  min-height: 40px;
  padding: 0 14px;
  transition: background 180ms var(--zy-ease-apple), border-color 180ms var(--zy-ease-apple), box-shadow 180ms var(--zy-ease-apple), color 180ms var(--zy-ease-apple);
}

.toolbar-command:hover:not(:disabled) {
  background: #ffffff;
  border-color: rgba(15, 23, 42, 0.2);
}

.toolbar-command--primary {
  background: var(--zy-blue);
  border-color: rgba(0, 91, 181, 0.35);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.22), 0 1px 2px rgba(0, 113, 227, 0.18);
  color: white;
}

.toolbar-command--primary:hover:not(:disabled) {
  background: var(--zy-blue-dark);
  border-color: var(--zy-blue-dark);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.18), 0 6px 16px rgba(0, 113, 227, 0.24);
}

.toolbar-command:disabled { cursor: not-allowed; opacity: .5; }

.file-search-field {
  align-items: center;
  background: #ffffff;
  border: 1px solid var(--zy-line-strong);
  border-radius: 10px;
  box-shadow: var(--zy-shadow-xs);
  color: var(--zy-muted);
  display: flex;
  min-height: 40px;
  padding: 0 11px;
  transition: border-color 180ms var(--zy-ease-apple), box-shadow 180ms var(--zy-ease-apple);
}

.file-search-field:focus-within {
  border-color: var(--zy-blue);
  box-shadow: 0 0 0 3.5px rgba(0, 113, 227, 0.16);
}

.file-search-field input {
  background: transparent;
  border: 0;
  color: var(--zy-ink);
  flex: 1;
  min-width: 0;
  outline: 0;
  padding: 8px;
}

.file-search-field__scope {
  background: var(--zy-blue-soft);
  border-radius: 999px;
  color: var(--zy-blue-dark);
  flex: none;
  font-size: 11px;
  font-weight: 700;
  padding: 3px 8px;
}

.toolbar-field { display: grid; gap: 5px; }
.toolbar-field > span,
.toolbar-result-summary label > span { color: var(--zy-muted); font-size: 11px; font-weight: 650; }
.toolbar-field select,
.toolbar-result-summary select {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-ink);
  min-height: 38px;
  padding: 0 10px;
}

.toolbar-search-button,
.toolbar-icon-button,
.directory-drawer-button {
  align-items: center;
  border-radius: 10px;
  cursor: pointer;
  justify-content: center;
  min-height: 40px;
  transition: background 180ms var(--zy-ease-apple), border-color 180ms var(--zy-ease-apple), box-shadow 180ms var(--zy-ease-apple), color 180ms var(--zy-ease-apple);
}

.toolbar-search-button {
  background: var(--zy-blue);
  border: 1px solid rgba(0, 91, 181, 0.35);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.22), 0 1px 2px rgba(0, 113, 227, 0.18);
  color: #ffffff;
  display: inline-flex;
  font-weight: 600;
  padding: 0 16px;
}

.toolbar-search-button:hover:not(:disabled) { background: var(--zy-blue-dark); }

.toolbar-icon-button,
.directory-drawer-button {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  color: var(--zy-muted);
}

.toolbar-icon-button { display: inline-flex; padding: 0; width: 40px; }
.toolbar-icon-button:hover:not(:disabled),
.directory-drawer-button:hover { background: var(--zy-blue-soft); color: var(--zy-blue-dark); }

.toolbar-filter-row {
  align-items: end;
  display: grid;
  gap: 10px;
  grid-column: 1 / -1;
  grid-template-columns: minmax(110px, auto) minmax(110px, auto) minmax(0, 1fr);
}

.toolbar-result-summary {
  align-items: center;
  color: var(--zy-muted);
  display: flex;
  font-size: 12px;
  gap: 14px;
  justify-content: flex-end;
}

.toolbar-result-summary label { align-items: center; display: flex; gap: 6px; }

@media (max-width: 960px) {
  .file-browser-toolbar { grid-template-columns: auto minmax(0, 1fr) auto 40px; }
  .directory-drawer-button { display: inline-flex; gap: 7px; padding: 0 12px; }
  .file-search-field { grid-column: 2; }
  .toolbar-search-button { grid-column: 3; }
  .toolbar-icon-button { grid-column: 4; }
  .toolbar-filter-row { grid-column: 1 / -1; }
}

@media (max-width: 640px) {
  .file-browser-toolbar { align-items: stretch; grid-template-columns: auto minmax(0, 1fr) 40px; }
  .toolbar-command-row { grid-row: 1; }
  .toolbar-search-button { grid-column: 1 / -1; grid-row: 3; }
  .toolbar-icon-button { grid-column: 3; grid-row: 2; }
  .directory-drawer-button { grid-column: 1; grid-row: 2; }
  .file-search-field { grid-column: 2; grid-row: 2; }
  .toolbar-filter-row { grid-column: 1 / -1; grid-row: 4; grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .toolbar-result-summary { grid-column: 1 / -1; justify-content: space-between; }
}
</style>

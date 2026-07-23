<template>
  <form
    class="file-browser-toolbar"
    aria-label="文件搜索和筛选"
    @submit.prevent="emit('search')"
  >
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
        placeholder="搜索文件名"
      />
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
      <label v-if="fileKinds.length > 0" class="toolbar-field">
        <span>范围</span>
        <select v-model="scopeModel" aria-label="搜索范围">
          <option value="CURRENT">当前目录</option>
          <option value="DESCENDANTS">当前目录及子目录</option>
          <option value="PROJECT">整个项目</option>
        </select>
      </label>

      <label class="toolbar-field">
        <span>类型</span>
        <select v-model="fileKindModel" aria-label="文件类型">
          <option value="">全部</option>
          <option v-for="kind in fileKinds" :key="kind" :value="kind">
            {{ fileKindLabel(kind) }}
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
import { computed } from 'vue';

import FileManagerIcon from './FileManagerIcon.vue';
import type { FileSearchScope } from './file-browser-state';

const props = defineProps<{
  keyword: string;
  searchScope: FileSearchScope;
  fileKind: string;
  fileKinds: string[];
  pageSize: 25 | 50 | 100;
  total: number;
  loading: boolean;
}>();

const emit = defineEmits<{
  'update:keyword': [value: string];
  'update:searchScope': [value: FileSearchScope];
  'update:fileKind': [value: string];
  'update:pageSize': [value: 25 | 50 | 100];
  search: [];
  refresh: [];
  openDirectories: [];
}>();

const keywordModel = computed({
  get: () => props.keyword,
  set: (value: string) => emit('update:keyword', value)
});
const scopeModel = computed({
  get: () => props.searchScope,
  set: (value: FileSearchScope) => emit('update:searchScope', value)
});
const fileKindModel = computed({
  get: () => props.fileKind,
  set: (value: string) => emit('update:fileKind', value)
});
const pageSizeModel = computed({
  get: () => props.pageSize,
  set: (value: 25 | 50 | 100) => emit('update:pageSize', value)
});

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
  border-bottom: 1px solid var(--zy-line);
  display: grid;
  gap: 10px;
  grid-template-columns: minmax(0, 1fr) auto 44px;
  padding: 12px;
}

.directory-drawer-button {
  display: none;
}

.file-search-field {
  align-items: center;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-muted);
  display: flex;
  min-height: 44px;
  padding: 0 11px;
}

.file-search-field:focus-within {
  border-color: var(--zy-blue);
  box-shadow: 0 0 0 2px rgba(37, 99, 235, 0.14);
}

.file-search-field input {
  background: transparent;
  border: 0;
  color: var(--zy-ink);
  flex: 1;
  min-width: 0;
  outline: 0;
  padding: 9px 8px;
}

.toolbar-field {
  display: grid;
  gap: 5px;
}

.toolbar-field > span,
.toolbar-result-summary label > span {
  color: var(--zy-muted);
  font-size: 11px;
  font-weight: 650;
}

.toolbar-field select,
.toolbar-result-summary select {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-ink);
  min-height: 44px;
  padding: 0 10px;
}

.toolbar-search-button,
.toolbar-icon-button,
.directory-drawer-button {
  align-items: center;
  border-radius: 8px;
  cursor: pointer;
  justify-content: center;
  min-height: 44px;
}

.toolbar-search-button {
  background: var(--zy-blue);
  border: 1px solid var(--zy-blue);
  color: var(--zy-surface);
  display: inline-flex;
  font-weight: 650;
  padding: 0 16px;
}

.toolbar-search-button:hover:not(:disabled) {
  background: var(--zy-blue-dark);
}

.toolbar-icon-button,
.directory-drawer-button {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  color: var(--zy-muted);
}

.toolbar-icon-button {
  display: inline-flex;
  padding: 0;
  width: 44px;
}

.toolbar-icon-button:hover:not(:disabled),
.directory-drawer-button:hover {
  background: var(--zy-blue-soft);
  color: var(--zy-blue-dark);
}

.toolbar-filter-row {
  align-items: end;
  display: grid;
  gap: 10px;
  grid-column: 1 / -1;
  grid-template-columns:
    minmax(140px, 1fr)
    minmax(110px, 1fr)
    auto;
}

.toolbar-result-summary {
  align-items: center;
  color: var(--zy-muted);
  display: flex;
  font-size: 12px;
  gap: 14px;
  justify-content: flex-end;
}

.toolbar-result-summary label {
  align-items: center;
  display: flex;
  gap: 6px;
}

@media (max-width: 1390px) {
  .file-browser-toolbar {
    grid-template-columns: auto minmax(0, 1fr) auto 44px;
  }

  .directory-drawer-button {
    display: inline-flex;
    gap: 7px;
    padding: 0 12px;
  }

  .file-search-field {
    grid-column: 2;
  }

  .toolbar-search-button {
    grid-column: 3;
  }

  .toolbar-icon-button {
    grid-column: 4;
  }

  .toolbar-filter-row {
    grid-column: 1 / -1;
  }
}

@media (max-width: 640px) {
  .file-browser-toolbar {
    align-items: stretch;
    grid-template-columns: auto minmax(0, 1fr) 44px;
  }

  .toolbar-search-button {
    grid-column: 1 / -1;
    grid-row: 2;
  }

  .toolbar-icon-button {
    grid-column: 3;
    grid-row: 1;
  }

  .directory-drawer-button {
    grid-column: 1;
  }

  .file-search-field {
    grid-column: 2;
  }

  .toolbar-filter-row {
    grid-column: 1 / -1;
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .toolbar-result-summary {
    grid-column: 1 / -1;
    justify-content: space-between;
  }
}
</style>

<template>
  <form class="file-filters" aria-label="项目文件筛选" @submit.prevent>
    <div class="file-filter-field file-filter-field--search">
      <label for="project-file-keyword">文件名</label>
      <input
        id="project-file-keyword"
        v-model="keywordModel"
        type="search"
        autocomplete="off"
        placeholder="输入文件名查找"
      />
    </div>

    <div class="file-filter-field">
      <label for="project-file-kind">文件类型</label>
      <select id="project-file-kind" v-model="fileKindModel">
        <option value="">全部类型</option>
        <option v-for="kind in fileKinds" :key="kind" :value="kind">
          {{ fileKindLabel(kind) }}
        </option>
      </select>
    </div>

    <div class="file-filter-summary" role="status" aria-live="polite">
      <span>显示 <strong class="tabular-nums">{{ resultCount }}</strong> / {{ totalCount }} 个文件</span>
      <button
        v-if="keyword || fileKind"
        class="file-filter-clear"
        type="button"
        @click="clearFilters"
      >
        清除筛选
      </button>
    </div>
  </form>
</template>

<script setup lang="ts">
import { computed } from 'vue';

const props = defineProps<{
  keyword: string;
  fileKind: string;
  fileKinds: string[];
  resultCount: number;
  totalCount: number;
}>();

const emit = defineEmits<{
  'update:keyword': [value: string];
  'update:fileKind': [value: string];
}>();

const keywordModel = computed({
  get: () => props.keyword,
  set: (value: string) => emit('update:keyword', value)
});

const fileKindModel = computed({
  get: () => props.fileKind,
  set: (value: string) => emit('update:fileKind', value)
});

function clearFilters(): void {
  emit('update:keyword', '');
  emit('update:fileKind', '');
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
.file-filters {
  align-items: end;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  display: grid;
  gap: 16px;
  grid-template-columns: minmax(240px, 1fr) minmax(180px, 0.45fr) auto;
  margin-bottom: 18px;
  padding: 18px;
}

.file-filter-field {
  display: grid;
  gap: 7px;
  min-width: 0;
}

.file-filter-field label {
  color: var(--zy-ink);
  font-size: 13px;
  font-weight: 650;
}

.file-filter-field input,
.file-filter-field select,
.file-filter-clear {
  border-radius: 8px;
  font: inherit;
  min-height: 44px;
}

.file-filter-field input,
.file-filter-field select {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  color: var(--zy-ink);
  min-width: 0;
  padding: 9px 12px;
  width: 100%;
}

.file-filter-summary {
  align-items: center;
  color: var(--zy-muted);
  display: flex;
  font-size: 13px;
  gap: 10px;
  justify-content: flex-end;
  min-height: 44px;
  white-space: nowrap;
}

.file-filter-clear {
  background: transparent;
  border: 0;
  color: var(--zy-blue);
  cursor: pointer;
  padding: 8px;
}

@media (max-width: 760px) {
  .file-filters {
    align-items: stretch;
    border-radius: 10px;
    grid-template-columns: minmax(0, 1fr) minmax(138px, 0.55fr);
    padding: 16px;
  }

  .file-filter-summary {
    grid-column: 1 / -1;
    justify-content: space-between;
    white-space: normal;
  }
}

@media (max-width: 430px) {
  .file-filters {
    grid-template-columns: minmax(0, 1fr);
  }

  .file-filter-summary {
    grid-column: auto;
  }
}
</style>

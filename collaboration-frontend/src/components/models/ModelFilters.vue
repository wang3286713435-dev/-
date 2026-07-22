<template>
  <section class="model-filters" aria-label="模型筛选">
    <div class="model-filter-field">
      <label for="project-model-keyword">模型名称</label>
      <input
        id="project-model-keyword"
        type="search"
        :value="keyword"
        placeholder="搜索当前项目模型"
        autocomplete="off"
        @input="updateKeyword"
      />
    </div>

    <div class="model-filter-field">
      <label for="project-model-archive-filter">归档状态</label>
      <select
        id="project-model-archive-filter"
        :value="archiveFilter"
        @change="updateArchiveFilter"
      >
        <option value="active">使用中</option>
        <option value="archived">已归档</option>
        <option value="all">全部模型</option>
      </select>
    </div>

    <div class="model-filter-summary">
      <p role="status" aria-live="polite">
        找到 <strong class="tabular-nums">{{ resultCount }}</strong> 个模型
      </p>
      <button type="button" :disabled="!hasFilter" @click="clearFilters">
        清除筛选
      </button>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue';

type ModelArchiveFilter = 'active' | 'archived' | 'all';

const props = defineProps<{
  keyword: string;
  archiveFilter: ModelArchiveFilter;
  resultCount: number;
}>();

const emit = defineEmits<{
  'update:keyword': [value: string];
  'update:archiveFilter': [value: ModelArchiveFilter];
}>();

const hasFilter = computed(() => Boolean(props.keyword) || props.archiveFilter !== 'active');

function updateKeyword(event: Event): void {
  emit('update:keyword', (event.currentTarget as HTMLInputElement).value);
}

function updateArchiveFilter(event: Event): void {
  emit(
    'update:archiveFilter',
    (event.currentTarget as HTMLSelectElement).value as ModelArchiveFilter
  );
}

function clearFilters(): void {
  emit('update:keyword', '');
  emit('update:archiveFilter', 'active');
}
</script>

<style scoped>
.model-filters {
  align-items: end;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  display: grid;
  gap: 16px;
  grid-template-columns: minmax(220px, 1fr) minmax(150px, 0.38fr) auto;
  margin-bottom: 18px;
  padding: 18px;
}

.model-filter-field {
  display: grid;
  gap: 7px;
  min-width: 0;
}

.model-filter-field label {
  color: var(--zy-ink);
  font-size: 13px;
  font-weight: 650;
}

.model-filter-field input,
.model-filter-field select,
.model-filter-summary button {
  min-height: 44px;
}

.model-filter-field input,
.model-filter-field select {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-ink);
  min-width: 0;
  padding: 9px 12px;
  width: 100%;
}

.model-filter-summary {
  align-items: center;
  display: flex;
  gap: 10px;
}

.model-filter-summary p {
  color: var(--zy-muted);
  font-size: 12px;
  margin: 0;
  white-space: nowrap;
}

.model-filter-summary button {
  background: transparent;
  border: 0;
  color: var(--zy-blue);
  cursor: pointer;
  font-size: 13px;
  padding: 8px;
  white-space: nowrap;
}

@media (max-width: 640px) {
  .model-filters {
    grid-template-columns: minmax(0, 1fr);
    padding: 16px;
  }

  .model-filter-summary {
    justify-content: space-between;
  }
}
</style>

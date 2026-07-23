<template>
  <nav class="file-pagination" aria-label="文件分页">
    <span class="tabular-nums">
      第 {{ page }} / {{ pageCount }} 页
    </span>
    <div>
      <button
        type="button"
        :disabled="loading || page <= 1"
        @click="emit('page', page - 1)"
      >上一页</button>
      <button
        type="button"
        :disabled="loading || page >= pageCount"
        @click="emit('page', page + 1)"
      >下一页</button>
    </div>
  </nav>
</template>

<script setup lang="ts">
import { computed } from 'vue';

const props = defineProps<{
  page: number;
  pageSize: number;
  total: number;
  loading: boolean;
}>();

const emit = defineEmits<{
  page: [page: number];
}>();

const pageCount = computed(() =>
  Math.max(1, Math.ceil(Math.max(0, props.total) / props.pageSize))
);
</script>

<style scoped>
.file-pagination {
  align-items: center;
  background: var(--zy-surface);
  color: var(--zy-muted);
  display: flex;
  font-size: 12px;
  justify-content: space-between;
  min-height: 60px;
  padding: 8px 14px;
}

.file-pagination div {
  display: flex;
  gap: 8px;
}

.file-pagination button {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-blue-dark);
  cursor: pointer;
  min-height: 44px;
  padding: 7px 14px;
}

.file-pagination button:hover:not(:disabled) {
  background: var(--zy-blue-soft);
}
</style>

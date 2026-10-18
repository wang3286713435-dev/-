<template>
  <FileManagerDrawer title="回收站" panel-class="trash-drawer" @close="emit('close')">
    <section class="file-trash" aria-label="项目回收站">
      <header>
        <p>这里只能恢复文件和目录，不提供永久删除。</p>
        <button type="button" :disabled="loading" @click="emit('refresh')">刷新</button>
      </header>
      <p v-if="errorMessage" class="file-trash-error" role="alert">{{ errorMessage }}</p>
      <p v-else-if="loading && items.length === 0" role="status">正在读取回收站…</p>
      <p v-else-if="items.length === 0" role="status">回收站为空</p>
      <ul v-else>
        <li v-for="item in items" :key="item.trashEntryId">
          <div>
            <strong>{{ item.displayName }}</strong>
            <span>{{ item.targetType === 'DIRECTORY' ? '文件夹' : '文件' }}</span>
            <small>到期：{{ formatDate(item.expiresAt) }}</small>
          </div>
          <button
            type="button"
            :disabled="busyKey === item.trashEntryId"
            @click="emit('restore', item)"
          >
            {{ busyKey === item.trashEntryId ? '恢复中…' : '恢复' }}
          </button>
        </li>
      </ul>
      <button v-if="hasMore" type="button" :disabled="loading" @click="emit('loadMore')">
        加载更多
      </button>
    </section>
  </FileManagerDrawer>
</template>

<script setup lang="ts">
import type { UnifiedFileTrashEntry } from '@zhuoyu/platform-contracts';

import FileManagerDrawer from './FileManagerDrawer.vue';

defineProps<{
  items: UnifiedFileTrashEntry[];
  loading: boolean;
  hasMore: boolean;
  busyKey: string | null;
  errorMessage: string | null;
}>();

const emit = defineEmits<{
  close: [];
  refresh: [];
  loadMore: [];
  restore: [item: UnifiedFileTrashEntry];
}>();

function formatDate(value: string | null): string {
  if (!value) return '未设置';
  const date = new Date(value);
  return Number.isNaN(date.getTime())
    ? '未设置'
    : new Intl.DateTimeFormat('zh-CN').format(date);
}
</script>

<style scoped>
.file-trash { display: grid; gap: 14px; padding: 16px; }
.file-trash > header { align-items: center; display: flex; gap: 10px; justify-content: space-between; }
.file-trash p { color: var(--zy-muted); line-height: 1.55; margin: 0; }
.file-trash ul { display: grid; gap: 8px; list-style: none; margin: 0; padding: 0; }
.file-trash li { align-items: center; border: 1px solid var(--zy-line); border-radius: 10px; display: flex; gap: 12px; justify-content: space-between; padding: 12px; }
.file-trash li div { display: grid; gap: 3px; min-width: 0; }
.file-trash li strong { overflow-wrap: anywhere; }
.file-trash li span, .file-trash li small { color: var(--zy-muted); font-size: 11px; }
.file-trash button { background: white; border: 1px solid var(--zy-line-strong); border-radius: 8px; min-height: 44px; padding: 0 13px; }
.file-trash-error { color: #b42318 !important; }
</style>

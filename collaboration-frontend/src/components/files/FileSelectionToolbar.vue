<template>
  <section class="file-selection-toolbar" aria-label="批量文件操作">
    <div>
      <strong>已选择 {{ selectedCount }} 项</strong>
      <span>按钮只显示所有选中项共同允许的操作。</span>
    </div>
    <div class="selection-actions">
      <button type="button" :disabled="busy" @click="emit('selectPage')">选择当前页</button>
      <button type="button" :disabled="busy || selectedCount === 0" @click="emit('clear')">清除选择</button>
      <button v-if="commonActions.includes('MOVE')" type="button" :disabled="busy" @click="emit('batch', 'MOVE')">批量移动</button>
      <button v-if="commonActions.includes('COPY')" type="button" :disabled="busy" @click="emit('batch', 'COPY')">批量复制</button>
      <button v-if="commonActions.includes('TRASH')" type="button" :disabled="busy" @click="emit('batch', 'TRASH')">移入回收站</button>
      <button
        v-if="canBatchClassify && selectedCount > 0"
        type="button"
        :disabled="busy"
        @click="emit('batchClassify')"
      >批量设置专业</button>
      <button
        v-if="(selectedIfcCount ?? 0) >= 2 && (selectedIfcCount ?? 0) <= 12"
        class="is-primary"
        type="button"
        :disabled="busy"
        @click="emit('createOverlay')"
      >多专业叠图（{{ selectedIfcCount }}）</button>
      <button v-if="commonActions.includes('ZIP')" class="is-primary" type="button" :disabled="busy" @click="emit('batch', 'ZIP')">打包 ZIP</button>
    </div>
  </section>
</template>

<script setup lang="ts">
import type { FileBatchAction } from './file-selection-state';

defineProps<{
  selectedCount: number;
  selectedIfcCount?: number;
  canBatchClassify?: boolean;
  commonActions: FileBatchAction[];
  busy: boolean;
}>();

const emit = defineEmits<{
  selectPage: [];
  clear: [];
  batch: [action: FileBatchAction];
  batchClassify: [];
  createOverlay: [];
}>();
</script>

<style scoped>
.file-selection-toolbar { align-items: center; background: #f8fbff; border-bottom: 1px solid #bfd5ff; display: flex; gap: 14px; justify-content: space-between; padding: 10px 14px; }
.file-selection-toolbar > div:first-child { display: grid; gap: 2px; }
.file-selection-toolbar strong { color: var(--zy-navy); font-size: 13px; }
.file-selection-toolbar span { color: var(--zy-muted); font-size: 11px; }
.selection-actions { display: flex; flex-wrap: wrap; gap: 7px; justify-content: flex-end; }
.selection-actions button { background: white; border: 1px solid var(--zy-line-strong); border-radius: 8px; color: var(--zy-ink); cursor: pointer; min-height: 44px; padding: 0 12px; }
.selection-actions button.is-primary { background: var(--zy-blue); border-color: var(--zy-blue); color: white; }
.selection-actions button:disabled { cursor: not-allowed; opacity: .5; }
@media (max-width: 760px) { .file-selection-toolbar { align-items: stretch; flex-direction: column; } .selection-actions { justify-content: flex-start; } }
</style>

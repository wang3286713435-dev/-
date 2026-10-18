<template>
  <div class="batch-command-backdrop" @mousedown.self="emit('close')">
    <section class="batch-command-dialog" role="dialog" aria-modal="true" aria-labelledby="batch-command-title" @keydown.esc="emit('close')">
      <header><div><span>批量文件管理</span><h2 id="batch-command-title">{{ title }}</h2></div><button type="button" aria-label="关闭批量操作" @click="emit('close')">×</button></header>
      <div class="batch-command-body">
        <p>本次操作共 {{ selectedCount }} 项。服务端会逐项复核项目、权限和版本。</p>
        <template v-if="needsTarget">
          <div class="batch-target-heading"><strong>选择目标目录</strong><span>{{ targetDirectoryName }}</span></div>
          <FileDirectoryNavigator
            class="batch-directory-tree"
            :tree="tree"
            :active-directory-id="targetDirectoryId"
            :expanded-directory-ids="expandedDirectoryIds"
            :loading-directory-ids="loadingDirectoryIds"
            @expand="emit('expandDirectory', $event)"
            @open="emit('selectTarget', $event)"
            @open-root="emit('selectTarget', null)"
          />
        </template>
        <p v-if="action === 'TRASH'" class="batch-warning">选中项将进入回收站，保留期内可以恢复。</p>
        <p v-if="action === 'ZIP'" class="batch-note">文件夹会按当前内容快照打包；ZIP 未完整生成时不会提供残缺下载。</p>
        <p v-if="errorMessage" class="batch-error" role="alert">{{ errorMessage }}</p>
      </div>
      <footer><button type="button" class="secondary-button" :disabled="busy" @click="emit('close')">取消</button><button type="button" class="primary-button" :disabled="busy" @click="emit('submit')">{{ busy ? '提交中…' : submitLabel }}</button></footer>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import FileDirectoryNavigator from './FileDirectoryNavigator.vue';
import type { FileBatchAction } from './file-selection-state';
import type { FileDirectoryNode, FileDirectoryTree } from './file-browser-state';

const props = defineProps<{
  action: FileBatchAction;
  selectedCount: number;
  tree: FileDirectoryTree;
  expandedDirectoryIds: string[];
  loadingDirectoryIds: string[];
  targetDirectoryId: string | null;
  targetDirectoryName: string;
  busy: boolean;
  errorMessage: string | null;
}>();
const emit = defineEmits<{
  close: [];
  submit: [];
  selectTarget: [directory: FileDirectoryNode | null];
  expandDirectory: [directory: FileDirectoryNode];
}>();
const needsTarget = computed(() => props.action === 'MOVE' || props.action === 'COPY');
const title = computed(() => ({ MOVE: '批量移动', COPY: '批量复制', TRASH: '移入回收站', ZIP: '打包 ZIP' }[props.action]));
const submitLabel = computed(() => props.action === 'ZIP' ? '开始打包' : '确认执行');
</script>

<style scoped>
.batch-command-backdrop { align-items: center; background: rgba(15,23,42,.42); display: flex; inset: 0; justify-content: center; padding: 20px; position: fixed; z-index: 94; }
.batch-command-dialog { background: white; border-radius: 13px; box-shadow: 0 24px 80px rgba(15,23,42,.28); max-height: calc(100vh - 40px); overflow: hidden; width: min(640px, 100%); }
.batch-command-dialog header, .batch-command-dialog footer { align-items: center; display: flex; justify-content: space-between; padding: 14px 18px; }.batch-command-dialog header { border-bottom: 1px solid var(--zy-line); }.batch-command-dialog footer { border-top: 1px solid var(--zy-line); gap: 8px; justify-content: flex-end; }
.batch-command-dialog header span { color: var(--zy-muted); font-size: 11px; }.batch-command-dialog h2 { font-size: 18px; margin: 2px 0 0; }.batch-command-dialog header button { background: transparent; border: 0; cursor: pointer; font-size: 22px; min-height: 44px; width: 44px; }
.batch-command-body { display: grid; gap: 14px; max-height: calc(100vh - 190px); overflow: auto; padding: 18px; }.batch-command-body > p { color: var(--zy-muted); line-height: 1.6; margin: 0; }.batch-target-heading { align-items: center; display: flex; justify-content: space-between; }.batch-target-heading span { background: var(--zy-blue-soft); border-radius: 999px; color: var(--zy-blue-dark); font-size: 11px; padding: 6px 9px; }.batch-directory-tree { border: 1px solid var(--zy-line); border-radius: 10px; min-height: 260px; overflow: hidden; }
.batch-warning { background: #fff7ed; border: 1px solid #fed7aa; border-radius: 8px; color: #9a3412 !important; padding: 12px; }.batch-note { background: #f8fbff; border: 1px solid #bfd5ff; border-radius: 8px; padding: 12px; }.batch-error { color: #b42318 !important; }
.primary-button,.secondary-button { border-radius: 8px; cursor: pointer; font-weight: 700; min-height: 44px; padding: 0 16px; }.primary-button { background: var(--zy-blue); border: 1px solid var(--zy-blue); color: white; }.secondary-button { background: white; border: 1px solid var(--zy-line-strong); }.primary-button:disabled,.secondary-button:disabled { cursor: not-allowed; opacity: .5; }
</style>

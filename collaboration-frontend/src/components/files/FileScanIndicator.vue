<template>
  <span v-if="hasUnfinishedContentScan(file)" class="file-scan-hint">
    <button
      type="button"
      class="file-scan-indicator"
      aria-label="未完成安全扫描，请注意文件安全"
      @mouseenter="dismissed = false"
      @focus="dismissed = false"
      @keydown.esc.stop="dismissed = true"
      @pointerdown.stop
      @click.stop
      @dblclick.stop
    >
      <FileManagerIcon name="scan-pending" />
    </button>
    <span v-if="!dismissed" class="file-scan-tooltip" aria-hidden="true">未完成安全扫描，请注意文件安全</span>
  </span>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import FileManagerIcon from './FileManagerIcon.vue';
import { hasUnfinishedContentScan } from '../../../../packages/file-manager-ui/src/content-safety';

defineProps<{ file: unknown }>();
const dismissed = ref(false);
</script>

<style scoped>
.file-scan-hint {
  display: inline-flex;
  flex: 0 0 auto;
  position: relative;
  vertical-align: middle;
}
.file-scan-indicator {
  align-items: center;
  background: transparent;
  border: 0;
  border-radius: 3px;
  color: #737b86;
  cursor: help;
  display: inline-flex;
  height: 24px;
  justify-content: center;
  margin-left: 4px;
  padding: 0;
  width: 24px;
}
.file-scan-indicator :deep(svg) {
  height: 14px;
  width: 14px;
}
.file-scan-indicator:focus-visible {
  outline: 2px solid currentColor;
  outline-offset: 2px;
}
.file-scan-tooltip {
  background: #30363e;
  border-radius: 4px;
  color: white;
  font-size: 12px;
  font-weight: 400;
  left: 0;
  line-height: 1.5;
  padding: 5px 8px;
  position: absolute;
  top: 100%;
  visibility: hidden;
  white-space: nowrap;
  z-index: 10;
}
.file-scan-hint:hover .file-scan-tooltip,
.file-scan-hint:focus-within .file-scan-tooltip {
  visibility: visible;
}
</style>

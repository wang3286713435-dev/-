<template>
  <el-tooltip v-if="hasUnfinishedContentScan(file)" content="未完成安全扫描，请注意文件安全" placement="top" :trigger="['hover', 'focus']" :show-after="200">
    <button
      type="button"
      class="file-scan-indicator"
      aria-label="未完成安全扫描，请注意文件安全"
      @pointerdown.stop
      @click.stop
      @dblclick.stop
    >
      <WarnTriangleFilled aria-hidden="true" />
    </button>
  </el-tooltip>
</template>

<script setup lang="ts">
import { WarnTriangleFilled } from '@element-plus/icons-vue';
import { hasUnfinishedContentScan } from '../../../../../packages/file-manager-ui/src/content-safety';

defineProps<{ file: unknown }>();
</script>

<style scoped>
.file-scan-indicator {
  align-items: center;
  background: transparent;
  border: 0;
  border-radius: 3px;
  color: #737b86;
  cursor: help;
  display: inline-flex;
  flex: 0 0 24px;
  height: 24px;
  justify-content: center;
  margin-left: 4px;
  padding: 0;
  vertical-align: middle;
  width: 24px;
}
.file-scan-indicator svg {
  height: 14px;
  width: 14px;
}
.file-scan-indicator:focus-visible {
  outline: 2px solid currentColor;
  outline-offset: 2px;
}
</style>

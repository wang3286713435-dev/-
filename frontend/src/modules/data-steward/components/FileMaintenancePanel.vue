<template>
  <section v-if="authorized" class="file-maintenance" aria-label="文件维护控制" :aria-busy="state.busy">
    <header class="file-maintenance__header">
      <div><h2>文件维护</h2><p>管理平台文件访问和后台文件任务。</p></div>
      <el-button :disabled="state.busy" @click="panel.refresh()">刷新状态</el-button>
    </header>
    <p v-if="state.error" class="file-maintenance__error" role="alert">{{ state.error }}</p>
    <div v-if="state.snapshot" aria-live="polite">
      <p>当前状态：<strong>{{ maintenanceModeLabel[state.snapshot.work.mode] }}</strong></p>
      <p>正在处理：{{ state.snapshot.work.activeWork }} 项</p>
      <p v-if="state.snapshot.work.mode === 'DRAINING'">正在等待已开始的工作结束，请稍后刷新状态。</p>
      <p v-if="state.snapshot.work.mode === 'RECOVERY_REQUIRED'">{{ state.snapshot.recoveryBlocker?.message || '维护状态需要核查，请联系维护人员处理后再刷新。当前不能直接恢复。' }}</p>
    </div>
    <p v-else-if="!state.error" role="status">{{ state.busy ? '正在获取维护状态…' : '尚未获取维护状态' }}</p>
    <p class="file-maintenance__hint">暂停后，新的文件访问和后台文件任务会等待恢复；已有数据不会删除。此操作与对象化自动处理的暂停不同。</p>
    <div class="file-maintenance__actions">
      <el-button :disabled="!panel.can('drain')" @click="panel.act('drain')">暂停文件处理</el-button>
      <el-button type="primary" :disabled="!panel.can('resume')" @click="panel.act('resume')">恢复文件处理</el-button>
    </div>
  </section>
</template>
<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, watch } from 'vue';
import { ElMessageBox } from 'element-plus';
import { useAuthStore } from '@/stores/auth';
import { getFileMaintenance, changeFileMaintenance } from '../api/fileMaintenance';
import { createFileMaintenancePanel, maintenanceModeLabel } from '../utils/fileMaintenancePanel';
const auth = useAuthStore();
const authorized = computed(() => (auth.currentUser?.systemRoleCodes ?? []).includes('SUPER_ADMIN'));
const panel = createFileMaintenancePanel({
  authorized: () => authorized.value,
  read: getFileMaintenance,
  change: changeFileMaintenance,
  confirm: action => ElMessageBox.confirm(
    action === 'drain'
      ? '这会暂停新的文件访问和后台文件任务，并等待已开始的工作结束。已有数据不会删除。是否继续？'
      : '恢复后，文件访问和后台文件任务将继续。是否恢复？',
    action === 'drain' ? '确认暂停文件处理' : '确认恢复文件处理',
    { confirmButtonText: action === 'drain' ? '确认暂停' : '确认恢复', cancelButtonText: '取消', type: 'warning' }
  ).then(() => true, () => false)
});
const state = panel.state;
onMounted(() => { void panel.refresh(); });
watch(authorized, allowed => { if (!allowed) panel.dispose(); });
watch(() => auth.currentUser?.userId, () => panel.dispose());
onBeforeUnmount(() => panel.dispose());
</script>
<style scoped>
.file-maintenance { display: grid; gap: 18px; color: var(--el-text-color-primary); }
.file-maintenance__header { display: flex; align-items: center; justify-content: space-between; gap: 16px; }
.file-maintenance h2 { margin: 0 0 8px; font-size: 18px; }
.file-maintenance p { margin: 8px 0; line-height: 1.6; }
.file-maintenance__header p, .file-maintenance__hint { color: var(--el-text-color-secondary); }
.file-maintenance__error { color: var(--el-color-danger); }
.file-maintenance__actions { display: flex; flex-wrap: wrap; gap: 12px; }
.file-maintenance__actions :deep(.el-button + .el-button) { margin-left: 0; }
</style>

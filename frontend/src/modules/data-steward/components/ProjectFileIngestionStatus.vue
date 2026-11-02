<template>
  <section class="project-file-ingestion-status" aria-label="项目文件接入状态" :aria-busy="state.busy">
    <ProjectIngestionProgress
      v-if="state.snapshot"
      :snapshot="state.snapshot"
      :stale="state.stale"
      :load-error="state.error"
      :compact="compact"
    >
      <template #actions>
        <el-button text size="small" :loading="state.busy" @click.stop="refreshVisible(true)">刷新状态</el-button>
      </template>
    </ProjectIngestionProgress>
    <template v-else>
      <header class="project-file-ingestion-status__header">
        <strong>文件接入</strong>
        <el-button text size="small" :loading="state.busy" @click.stop="refreshVisible(true)">刷新状态</el-button>
      </header>
      <p v-if="state.error" class="project-file-ingestion-status__error" role="status">
        接入状态暂不可用。{{ state.error }}
      </p>
      <p v-else-if="state.busy || !state.loaded" role="status">正在读取接入状态…</p>
      <div v-else class="project-file-ingestion-status__empty" role="status">
        <span>尚未接入</span>
        <p v-if="!compact">此项目暂无文件接入任务。已有平台文件仍按原权限使用。</p>
      </div>
    </template>
  </section>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, watch } from 'vue';
import { getCurrentNasInitializationRun } from '../api/nasInitialization';
import { createProjectFileIngestionStatus } from '../utils/projectFileIngestionStatus';
import ProjectIngestionProgress from './ProjectIngestionProgress.vue';

const props = withDefaults(defineProps<{ projectId: number; compact?: boolean }>(), { compact: false });
const status = createProjectFileIngestionStatus({ fetch: getCurrentNasInitializationRun });
const { state } = status;
let mounted = false;
let timer: ReturnType<typeof setTimeout> | undefined;

function clearTimer() {
  if (timer !== undefined) clearTimeout(timer);
  timer = undefined;
}

function isVisible() {
  return mounted && document.visibilityState === 'visible';
}

function scheduleRefresh() {
  clearTimer();
  if (!isVisible() || state.permissionDenied) return;
  const active = state.currentRun && ['QUEUED', 'RUNNING', 'PAUSING'].includes(state.currentRun.status);
  timer = setTimeout(() => { void refreshVisible(); }, active ? 5000 : 30000);
}

async function refreshVisible(retryPermission = false) {
  if (!isVisible()) return;
  await status.refresh({ retryPermission });
  scheduleRefresh();
}

function visibilityChanged() {
  if (isVisible()) void refreshVisible();
  else clearTimer();
}

watch(() => props.projectId, async projectId => {
  clearTimer();
  await status.select(projectId, false);
  if (projectId === props.projectId) await refreshVisible();
}, { immediate: true });

onMounted(() => {
  mounted = true;
  document.addEventListener('visibilitychange', visibilityChanged);
  void refreshVisible();
});

onBeforeUnmount(() => {
  mounted = false;
  clearTimer();
  document.removeEventListener('visibilitychange', visibilityChanged);
  status.dispose();
});
</script>

<style scoped>
.project-file-ingestion-status { min-width: 0; padding: 16px 0; color: var(--el-text-color-primary); }
.project-file-ingestion-status__header { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px; }
.project-file-ingestion-status__header strong { font-size: 16px; }
.project-file-ingestion-status p { margin: 8px 0 0; font-size: 13px; line-height: 1.6; overflow-wrap: anywhere; color: var(--el-text-color-secondary); }
.project-file-ingestion-status__error { border: 1px solid var(--el-border-color); border-radius: var(--el-border-radius-base); padding: 10px 12px; background: var(--el-fill-color-light); }
.project-file-ingestion-status__empty > span { display: inline-block; margin-top: 8px; font-size: 14px; }
.project-file-ingestion-status :deep(.el-button) { min-height: 32px; }
@media (max-width: 640px) {
  .project-file-ingestion-status :deep(.el-button) { min-height: 44px; }
}
</style>

<template>
  <section class="project-file-ingestion-status" aria-label="项目文件接入状态" :aria-busy="state.busy">
    <template v-if="state.snapshot">
      <div
        v-if="state.currentRun?.mode === 'RECONCILE' && typeof objectStoredFiles === 'number' && objectStoredFiles > 0"
        class="project-file-ingestion-status__baseline"
        role="status"
      >
        <strong>MinIO 对象存储基线正常</strong>
        <span>已有 {{ formatCount(objectStoredFiles) }} 个文件已对象化并可正常读取；下方展示第 {{ state.currentRun.generation }} 轮 NAS 增量核对状态。</span>
      </div>
      <ProjectIngestionProgress
        :snapshot="state.snapshot"
        :stale="state.stale"
        :load-error="state.error"
        :compact="compact"
      >
        <template #actions>
          <el-button v-if="managed && state.currentRun?.canPause && !state.stale" size="small" :loading="acting" @click="changeRun('pause')">暂停接入</el-button>
          <el-button v-if="managed && state.currentRun?.canRetry && !state.stale" size="small" type="primary" plain :loading="acting" @click="changeRun('retry')">重试失败项</el-button>
          <el-button text size="small" :loading="state.busy" @click.stop="refreshVisible(true)">刷新状态</el-button>
        </template>
      </ProjectIngestionProgress>
    </template>
    <template v-else-if="isDirectObjectStorage">
      <header class="project-file-ingestion-status__header">
        <div class="project-file-ingestion-status__direct-title">
          <strong>对象存储直存</strong>
          <el-tag type="success" size="small" effect="plain">已就绪 · 无需 NAS 接入</el-tag>
        </div>
        <el-button text size="small" :loading="state.busy" @click.stop="refreshVisible(true)">刷新状态</el-button>
      </header>
      <div class="project-file-ingestion-status__direct-body" role="status">
        <p>当前项目为临时协作项目，项目协同上传的文件会自动直存 MinIO 对象存储并实时可用，无需发起 NAS 文件夹接入任务。</p>
        <dl v-if="directFileCount !== null || directTotalBytes !== null" class="project-file-ingestion-status__direct-stats">
          <div v-if="directFileCount !== null">
            <dt>已存入 MinIO</dt>
            <dd>{{ formatCount(directFileCount) }} 个文件</dd>
          </div>
          <div v-if="directTotalBytes !== null">
            <dt>对象存储占用</dt>
            <dd>{{ formatBytes(directTotalBytes) }}</dd>
          </div>
        </dl>
      </div>
    </template>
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
    <p v-if="actionError" role="alert">{{ actionError }}</p>
    <section v-if="managed && state.projectHandle && state.canInitialize" class="project-file-ingestion-status__history" aria-label="接入运行记录">
      <header class="project-file-ingestion-status__history-head">
        <div>
          <h3>运行记录</h3>
          <p>记录按加载时点显示，可刷新查看最新状态。</p>
        </div>
        <el-button text :loading="history.state.busy" @click="history.refresh">刷新记录</el-button>
      </header>
      <p v-if="history.state.error" role="status">{{ history.state.error }}</p>
      <el-table :data="history.state.items" empty-text="暂无运行记录">
        <el-table-column prop="generation" label="轮次" width="75" />
        <el-table-column label="状态"><template #default="{ row }">{{ runStatusLabel(row.status) }}</template></el-table-column>
        <el-table-column label="已校验 / 已发现"><template #default="{ row }">{{ row.progress.verified }} / {{ row.progress.observed }}</template></el-table-column>
        <el-table-column prop="progress.problem" label="问题数" />
        <el-table-column label="更新时间"><template #default="{ row }">{{ new Date(row.updatedAt).toLocaleString() }}</template></el-table-column>
      </el-table>
      <el-button v-if="history.state.nextBeforeGeneration !== null" :loading="history.state.busy" @click="history.more">更早的记录</el-button>
    </section>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { getCurrentNasInitializationRun, getNasInitializationHistory, pauseNasInitializationRun, retryFailedNasInitializationRun } from '../api/nasInitialization';
import { createProjectFileIngestionStatus } from '../utils/projectFileIngestionStatus';
import { createNasInitializationHistory } from '../utils/nasInitializationHistory';
import ProjectIngestionProgress from './ProjectIngestionProgress.vue';

const props = withDefaults(defineProps<{
  projectId: number;
  compact?: boolean;
  managed?: boolean;
  assetSource?: string | null;
  fileCount?: number | null;
  objectStoredFiles?: number | null;
  totalSizeBytes?: number | null;
}>(), {
  compact: false,
  managed: false,
  assetSource: null,
  fileCount: null,
  objectStoredFiles: null,
  totalSizeBytes: null
});
const isDirectObjectStorage = computed(() => (props.assetSource ?? '').toUpperCase() === 'TEMPORARY');
const directFileCount = computed(() => {
  if (typeof props.objectStoredFiles === 'number' && props.objectStoredFiles >= 0) return props.objectStoredFiles;
  if (typeof props.fileCount === 'number' && props.fileCount >= 0) return props.fileCount;
  return null;
});
const directTotalBytes = computed(() => (
  typeof props.totalSizeBytes === 'number' && props.totalSizeBytes >= 0 ? props.totalSizeBytes : null
));

function formatCount(value: number): string {
  return value.toLocaleString('zh-CN');
}

function formatBytes(value: number): string {
  if (value < 1024) return `${formatCount(value)} B`;
  const units = ['KiB', 'MiB', 'GiB', 'TiB', 'PiB'];
  let scaled = value / 1024;
  let index = 0;
  while (scaled >= 1024 && index < units.length - 1) {
    scaled /= 1024;
    index += 1;
  }
  return `${scaled.toLocaleString('zh-CN', { maximumFractionDigits: 2 })} ${units[index]}`;
}

const status = createProjectFileIngestionStatus({ fetch: getCurrentNasInitializationRun });
const { state } = status;
const history = createNasInitializationHistory({ list: getNasInitializationHistory });
const acting = ref(false);
const actionError = ref('');
watch(() => props.managed && state.canInitialize ? state.projectHandle : null, value => { void history.select(value); });
function runStatusLabel(value: string) {
  return ({ QUEUED: '等待接入', RUNNING: '处理中', PAUSING: '正在暂停', PAUSED: '已暂停', COMPLETED: '已完成', COMPLETED_WITH_ISSUES: '完成，存在问题', FAILED: '失败', CANCELLED: '已取消' } as Record<string, string>)[value] ?? value;
}
async function changeRun(action: 'pause' | 'retry') {
  const run = state.currentRun;
  if (acting.value || state.stale || !run || !(action === 'pause' ? run.canPause : run.canRetry)) return;
  const project = props.projectId;
  acting.value = true; actionError.value = '';
  try {
    await (action === 'pause' ? pauseNasInitializationRun : retryFailedNasInitializationRun)(run.projectHandle, run.runHandle, { expectedRowVersion: run.rowVersion });
    if (project === props.projectId) { await refreshVisible(); await history.refresh(); }
  } catch (error) {
    if (project === props.projectId) { actionError.value = error instanceof Error ? error.message : '操作未完成，请刷新状态后重试'; await refreshVisible(); }
  } finally { acting.value = false; }
}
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
  actionError.value = '';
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
  history.dispose();
});
</script>

<style scoped>
.project-file-ingestion-status {
  min-width: 0;
  padding: 20px 22px;
  border-radius: 20px;
  border: 1px solid rgba(255, 255, 255, 0.84);
  background: rgba(255, 255, 255, 0.76);
  -webkit-backdrop-filter: saturate(185%) blur(24px);
  backdrop-filter: saturate(185%) blur(24px);
  box-shadow: var(--apple-glass-shadow);
  color: var(--el-text-color-primary);
}
.project-file-ingestion-status__header { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px; }
.project-file-ingestion-status__header strong { font-size: 16px; }
.project-file-ingestion-status__direct-title { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.project-file-ingestion-status__baseline {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-bottom: 14px;
  padding: 12px 14px;
  border-radius: 14px;
  background: rgba(0, 113, 227, 0.07);
  border: 1px solid rgba(0, 113, 227, 0.16);
}
.project-file-ingestion-status__baseline strong { font-size: 13px; color: #0071e3; }
.project-file-ingestion-status__baseline span { font-size: 13px; color: #1d1d1f; line-height: 1.5; }
.project-file-ingestion-status__direct-body {
  margin-top: 12px;
  padding: 14px 16px;
  border-radius: 14px;
  background: rgba(52, 199, 89, 0.08);
  border: 1px solid rgba(52, 199, 89, 0.22);
}
.project-file-ingestion-status__direct-body p { margin: 0; color: #1d1d1f; }
.project-file-ingestion-status__direct-stats {
  display: flex;
  flex-wrap: wrap;
  gap: 12px 24px;
  margin: 12px 0 0;
  padding: 0;
}
.project-file-ingestion-status__direct-stats > div { display: flex; flex-direction: column; gap: 2px; }
.project-file-ingestion-status__direct-stats dt { font-size: 12px; color: var(--el-text-color-secondary); }
.project-file-ingestion-status__direct-stats dd { margin: 0; font-size: 15px; font-weight: 600; font-variant-numeric: tabular-nums; color: #1f7a38; }
.project-file-ingestion-status__history { margin-top: 20px; padding-top: 16px; border-top: 1px solid rgba(15, 23, 42, 0.08); }
.project-file-ingestion-status__history-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; margin-bottom: 10px; }
.project-file-ingestion-status__history-head h3 { margin: 0; font-size: 15px; }
.project-file-ingestion-status p { margin: 8px 0 0; font-size: 13px; line-height: 1.6; overflow-wrap: anywhere; color: var(--el-text-color-secondary); }
.project-file-ingestion-status__error { border: 1px solid var(--el-border-color); border-radius: var(--el-border-radius-base); padding: 10px 12px; background: var(--el-fill-color-light); }
.project-file-ingestion-status__empty > span { display: inline-block; margin-top: 8px; font-size: 14px; }
.project-file-ingestion-status :deep(.el-button) { min-height: 32px; }
@media (max-width: 640px) {
  .project-file-ingestion-status :deep(.el-button) { min-height: 44px; }
}
</style>

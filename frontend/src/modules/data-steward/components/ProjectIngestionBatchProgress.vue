<template>
  <section class="project-ingestion-batch" aria-label="各项目文件接入进度">
    <header class="project-ingestion-batch__header">
      <div>
        <h2>项目文件接入与对象存储</h2>
        <p>查看各项目的实际入库进度：NAS 托管项目由后台自动同步，临时项目上传文件直接进入 MinIO。</p>
      </div>
      <el-button
        :loading="state.loading"
        :disabled="state.permissionDenied || state.totalProjects === 0"
        @click="batch.refresh()"
      >刷新进度</el-button>
    </header>

    <p v-if="state.error" class="project-ingestion-batch__error" role="status">
      {{ state.error }}
    </p>
    <p v-if="actionError" class="project-ingestion-batch__error" role="alert">
      {{ actionError }}
    </p>
    <p v-if="state.totalProjects === 0 && !state.error" class="project-ingestion-batch__empty">
      暂无可查看的项目。添加项目并选择项目文件夹后，可在这里查看接入进度。
    </p>

    <ol v-else class="project-ingestion-batch__list">
      <li v-for="row in state.rows" :key="row.projectId" class="project-ingestion-batch__row">
        <header class="project-ingestion-batch__project">
          <div class="project-ingestion-batch__project-title">
            <h3>{{ row.projectName }}</h3>
            <el-tag v-if="isDirectObjectStorage(row)" type="success" size="small" effect="plain">
              MinIO 直存 · 临时项目
            </el-tag>
            <el-tag v-else-if="row.item?.currentRun?.mode === 'RECONCILE'" type="info" size="small" effect="plain">
              第 {{ row.item.currentRun.generation }} 轮 NAS 同步
            </el-tag>
          </div>
          <div class="project-ingestion-batch__project-actions">
            <el-button
              v-if="row.item?.currentRun?.canRetry && !row.stale"
              size="small"
              type="primary"
              plain
              :loading="retryingProjectId === row.projectId"
              @click="retryRow(row)"
            >重试失败项</el-button>
            <el-button
              v-if="isDirectObjectStorage(row) || (row.item && (row.item.currentRun || row.item.canInitialize))"
              text
              type="primary"
              @click="emit('manage', row.projectId)"
            >查看项目</el-button>
          </div>
        </header>

        <template v-if="row.snapshot">
          <p v-if="row.item?.currentRun?.mode === 'RECONCILE'" class="project-ingestion-batch__baseline">
            当前为 NAS 增量同步核对轮次；历史已入 MinIO 的可用文件不受影响，仍可在项目协同正常使用。
          </p>
          <ProjectIngestionProgress
            :snapshot="row.snapshot"
            :stale="row.stale"
            :load-error="row.error || null"
            compact
          />
        </template>
        <div v-else-if="isDirectObjectStorage(row)" class="project-ingestion-batch__direct" role="status">
          <div class="project-ingestion-batch__direct-head">
            <strong>对象存储直存已就绪</strong>
            <span v-if="typeof row.fileCount === 'number'">
              已存 {{ formatCount(row.fileCount) }} 个文件<template v-if="typeof row.totalSizeBytes === 'number'"> · {{ formatBytes(row.totalSizeBytes) }}</template>
            </span>
          </div>
          <p>协同工作台上传的文件会自动直存 MinIO 并实时可用，无需发起 NAS 文件夹接入。</p>
        </div>
        <template v-else-if="row.item">
          <p class="project-ingestion-batch__empty">{{ row.stale ? '上次状态：尚未接入' : '尚未接入' }}</p>
          <p v-if="row.error" class="project-ingestion-batch__stale">{{ row.error }}，此状态尚未更新。</p>
        </template>
        <el-skeleton v-else-if="state.loading" :rows="2" animated aria-label="正在读取项目接入进度" />
        <p v-else class="project-ingestion-batch__empty">
          {{ state.permissionDenied ? '无权查看当前项目的接入进度' : row.error ? '接入状态暂时无法加载' : '正在等待接入状态' }}
        </p>
      </li>
    </ol>

    <footer v-if="state.totalProjects > 0" class="project-ingestion-batch__footer">
      <span>共 {{ state.totalProjects.toLocaleString('zh-CN') }} 个项目，每页最多 20 个</span>
      <el-pagination
        v-if="state.pageCount > 1"
        :current-page="state.page"
        :page-size="20"
        :total="state.totalProjects"
        :disabled="state.permissionDenied"
        :pager-count="5"
        layout="prev, pager, next"
        aria-label="项目接入进度分页"
        @current-change="batch.setPage"
      />
    </footer>
  </section>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, ref, shallowRef, watch } from 'vue';
import { getCurrentNasInitializationRuns, retryFailedNasInitializationRun } from '../api/nasInitialization';
import {
  createProjectIngestionBatch,
  type ProjectIngestionBatchProject,
  type ProjectIngestionBatchRow,
  type ProjectIngestionBatchState
} from '../utils/projectIngestionBatch';
import ProjectIngestionProgress from './ProjectIngestionProgress.vue';

const props = defineProps<{ projects: ProjectIngestionBatchProject[] }>();
const emit = defineEmits<{ manage: [projectId: number] }>();
const state = shallowRef<ProjectIngestionBatchState>({
  rows: [], page: 1, pageCount: 1, totalProjects: 0,
  loading: false, error: '', permissionDenied: false
});
const retryingProjectId = ref<number | null>(null);
const actionError = ref('');
const batch = createProjectIngestionBatch({
  fetch: getCurrentNasInitializationRuns,
  onChange: next => { state.value = next; }
});

function isDirectObjectStorage(row: ProjectIngestionBatchRow): boolean {
  return (row.assetSource ?? '').toUpperCase() === 'TEMPORARY';
}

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

async function retryRow(row: ProjectIngestionBatchRow) {
  const run = row.item?.currentRun;
  if (!run || !run.canRetry || retryingProjectId.value !== null) return;
  retryingProjectId.value = row.projectId;
  actionError.value = '';
  try {
    await retryFailedNasInitializationRun(run.projectHandle, run.runHandle, { expectedRowVersion: run.rowVersion });
    await batch.refresh();
  } catch (error) {
    actionError.value = error instanceof Error ? error.message : '重试操作未完成，请刷新状态后重试';
    await batch.refresh();
  } finally {
    retryingProjectId.value = null;
  }
}

watch(() => props.projects, value => { void batch.setProjects(value); }, { immediate: true, deep: true });

function updateVisibility() { void batch.setVisible(document.visibilityState !== 'hidden'); }
onMounted(() => {
  document.addEventListener('visibilitychange', updateVisibility);
  updateVisibility();
});
onUnmounted(() => {
  document.removeEventListener('visibilitychange', updateVisibility);
  batch.dispose();
});
</script>

<style scoped>
.project-ingestion-batch { min-width: 0; color: var(--el-text-color-primary); }
.project-ingestion-batch__header,
.project-ingestion-batch__project,
.project-ingestion-batch__footer { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 0.75rem 1rem; }
.project-ingestion-batch__header h2 { margin: 0; font-size: 1.125rem; line-height: 1.5; }
.project-ingestion-batch__header p { margin: 0.375rem 0 0; max-width: 72ch; color: var(--el-text-color-regular); font-size: 0.875rem; }
.project-ingestion-batch__list { margin: 1rem 0 0; padding: 0; list-style: none; display: grid; gap: 14px; }
.project-ingestion-batch__row {
  padding: 18px 20px;
  border-radius: 18px;
  border: 1px solid rgba(255, 255, 255, 0.82);
  background: rgba(255, 255, 255, 0.68);
  -webkit-backdrop-filter: saturate(175%) blur(18px);
  backdrop-filter: saturate(175%) blur(18px);
  box-shadow: 0 4px 16px rgba(15, 23, 42, 0.04);
}
.project-ingestion-batch__project { margin-bottom: 0.75rem; }
.project-ingestion-batch__project-title { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; min-width: 0; flex: 1; }
.project-ingestion-batch__project-actions { display: flex; align-items: center; gap: 6px; }
.project-ingestion-batch__project h3 { min-width: 0; margin: 0; font-size: 1rem; line-height: 1.5; overflow-wrap: anywhere; }
.project-ingestion-batch__baseline {
  margin: 0 0 10px;
  padding: 8px 12px;
  border-radius: 12px;
  background: rgba(0, 113, 227, 0.06);
  color: #1d1d1f;
  font-size: 0.8125rem;
  line-height: 1.5;
}
.project-ingestion-batch__direct {
  padding: 12px 14px;
  border-radius: 14px;
  background: rgba(52, 199, 89, 0.08);
  border: 1px solid rgba(52, 199, 89, 0.22);
}
.project-ingestion-batch__direct-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 0.875rem;
  color: #1d1d1f;
}
.project-ingestion-batch__direct-head span {
  font-size: 0.8125rem;
  font-variant-numeric: tabular-nums;
  color: #1f7a38;
  font-weight: 600;
}
.project-ingestion-batch__direct p {
  margin: 6px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 0.8125rem;
  line-height: 1.55;
}
.project-ingestion-batch__empty { margin: 0.875rem 0; color: var(--el-text-color-regular); font-size: 0.875rem; line-height: 1.6; }
.project-ingestion-batch__error { margin: 1rem 0; padding: 0.75rem; border: 1px solid var(--el-border-color); border-radius: var(--el-border-radius-base); background: var(--el-fill-color-light); color: var(--el-text-color-regular); line-height: 1.5; }
.project-ingestion-batch__stale { color: var(--el-text-color-secondary); font-size: 0.8125rem; }
.project-ingestion-batch__footer { margin-top: 1rem; color: var(--el-text-color-secondary); font-size: 0.8125rem; }

@media (max-width: 640px) {
  .project-ingestion-batch__header { align-items: flex-start; }
  .project-ingestion-batch__footer { align-items: flex-start; flex-direction: column; }
}
</style>

<template>
  <section class="project-ingestion-batch" aria-label="各项目文件接入进度">
    <header class="project-ingestion-batch__header">
      <div>
        <h2>项目文件接入</h2>
        <p>查看各项目的实际入库进度，后台任务不受页面关闭影响。</p>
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
    <p v-if="state.totalProjects === 0 && !state.error" class="project-ingestion-batch__empty">
      暂无可查看的项目。添加项目并选择项目文件夹后，可在这里查看接入进度。
    </p>

    <ol v-else class="project-ingestion-batch__list">
      <li v-for="row in state.rows" :key="row.projectId" class="project-ingestion-batch__row">
        <header class="project-ingestion-batch__project">
          <h3>{{ row.projectName }}</h3>
          <el-button
            v-if="row.item && (row.item.currentRun || row.item.canInitialize)"
            text
            type="primary"
            @click="emit('manage', row.projectId)"
          >查看项目</el-button>
        </header>

        <ProjectIngestionProgress
          v-if="row.snapshot"
          :snapshot="row.snapshot"
          :stale="row.stale"
          :load-error="row.error || null"
          compact
        />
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
import { onMounted, onUnmounted, shallowRef, watch } from 'vue';
import { getCurrentNasInitializationRuns } from '../api/nasInitialization';
import {
  createProjectIngestionBatch,
  type ProjectIngestionBatchProject,
  type ProjectIngestionBatchState
} from '../utils/projectIngestionBatch';
import ProjectIngestionProgress from './ProjectIngestionProgress.vue';

const props = defineProps<{ projects: ProjectIngestionBatchProject[] }>();
const emit = defineEmits<{ manage: [projectId: number] }>();
const state = shallowRef<ProjectIngestionBatchState>({
  rows: [], page: 1, pageCount: 1, totalProjects: 0,
  loading: false, error: '', permissionDenied: false
});
const batch = createProjectIngestionBatch({
  fetch: getCurrentNasInitializationRuns,
  onChange: next => { state.value = next; }
});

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
.project-ingestion-batch__header p { margin: 0.375rem 0 0; max-width: 70ch; color: var(--el-text-color-regular); font-size: 0.875rem; }
.project-ingestion-batch__list { margin: 1rem 0 0; padding: 0; list-style: none; }
.project-ingestion-batch__row { padding: 1.25rem 0; border-bottom: 1px solid var(--el-border-color-lighter); }
.project-ingestion-batch__row:first-child { border-top: 1px solid var(--el-border-color-lighter); }
.project-ingestion-batch__project { margin-bottom: 0.75rem; }
.project-ingestion-batch__project h3 { min-width: 0; flex: 1; margin: 0; font-size: 1rem; line-height: 1.5; overflow-wrap: anywhere; }
.project-ingestion-batch__empty { margin: 0.875rem 0; color: var(--el-text-color-regular); font-size: 0.875rem; line-height: 1.6; }
.project-ingestion-batch__error { margin: 1rem 0; padding: 0.75rem; border: 1px solid var(--el-border-color); border-radius: var(--el-border-radius-base); background: var(--el-fill-color-light); color: var(--el-text-color-regular); line-height: 1.5; }
.project-ingestion-batch__stale { color: var(--el-text-color-secondary); font-size: 0.8125rem; }
.project-ingestion-batch__footer { margin-top: 1rem; color: var(--el-text-color-secondary); font-size: 0.8125rem; }

@media (max-width: 640px) {
  .project-ingestion-batch__header { align-items: flex-start; }
  .project-ingestion-batch__footer { align-items: flex-start; flex-direction: column; }
}
</style>

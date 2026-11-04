<template>
  <section class="object-console">
    <header class="object-console__header">
      <div>
        <span class="object-console__eyebrow">资产治理</span>
        <h1>对象存储</h1>
        <p>查看已收录文件的对象化进度与后台运行状态。</p>
      </div>
      <div class="object-console__header-actions">
        <span v-if="refreshing" class="object-console__refreshing">正在更新</span>
        <el-button v-if="isSuperAdmin" :icon="FolderOpened" @click="nasPanelVisible = true">NAS 项目</el-button>
        <el-button v-if="isSuperAdmin" text @click="maintenanceVisible = true">高级管理</el-button>
        <el-button v-if="canManage" text @click="openDiagnostics">高级诊断</el-button>
        <el-button :icon="Refresh" :loading="refreshing" @click="refresh">刷新</el-button>
      </div>
    </header>

    <section class="object-console__ingestion">
      <el-alert v-if="ingestionProjectsError" :title="ingestionProjectsError" type="error" :closable="false" show-icon />
      <el-skeleton v-if="!ingestionProjectsLoaded && refreshing" :rows="3" animated />
      <ProjectIngestionBatchProgress v-else-if="ingestionProjectsLoaded" :projects="ingestionProjects" @manage="openProject" />
    </section>

    <el-alert
      v-if="loadState === 'error'"
      :title="loadError || '对象化状态暂时无法加载'"
      type="error"
      :closable="false"
      show-icon
    >
      <template #default>
        <el-button text type="primary" @click="refresh">重新加载</el-button>
      </template>
    </el-alert>

    <div v-if="loadState === 'loading' && !hasSnapshot" class="object-console__loading">
      <el-skeleton :rows="8" animated />
    </div>

    <template v-else-if="hasSnapshot">
      <section class="object-console__status-band">
        <div class="object-console__state">
          <span class="object-console__state-dot" :class="`is-${stateTone}`" aria-hidden="true"></span>
          <div>
            <span>当前状态</span>
            <strong>{{ stateLabel }}</strong>
            <small>{{ stateDescription }}</small>
          </div>
        </div>
        <div class="object-console__progress">
          <div>
            <span>已收录文件对象化率</span>
            <strong>{{ formatPercent(overallRate) }}%</strong>
          </div>
          <el-progress :percentage="overallRate" :stroke-width="10" :show-text="false" />
        </div>
        <div v-if="canManage" class="object-console__controls">
          <el-button
            v-if="configuredStatus === 'STOPPED'"
            type="primary"
            :loading="actionLoading"
            @click="runAction('start')"
          >
            开始
          </el-button>
          <el-button
            v-if="configuredStatus === 'RUNNING'"
            :loading="actionLoading"
            @click="runAction('pause')"
          >
            暂停
          </el-button>
          <el-button
            v-if="configuredStatus === 'PAUSED'"
            type="primary"
            :loading="actionLoading"
            @click="runAction('resume')"
          >
            继续
          </el-button>
        </div>
      </section>

      <section class="object-console__metrics" aria-label="对象化概览">
        <article>
          <span>已对象化</span>
          <strong>{{ formatCount(summary.objectStoredFiles) }}</strong>
        </article>
        <article>
          <span>待对象化</span>
          <strong>{{ formatCount(summary.pendingFiles) }}</strong>
        </article>
        <article>
          <span>失败池</span>
          <strong>{{ formatCount(summary.failurePoolFiles) }}</strong>
        </article>
        <article>
          <span>待治理</span>
          <strong>{{ formatCount(summary.governanceItemCount) }}</strong>
        </article>
      </section>

      <section class="object-console__runtime">
        <div>
          <span>当前项目</span>
          <strong>{{ projectLabel(autopilot?.currentProject) }}</strong>
          <small>{{ currentTaskLabel }}</small>
        </div>
        <div>
          <span>下一项目</span>
          <strong>{{ projectLabel(autopilot?.nextProject) }}</strong>
          <small>{{ nextProjectHint }}</small>
        </div>
        <div>
          <span>最近心跳</span>
          <strong>{{ formatDate(autopilot?.lastHeartbeatAt) }}</strong>
          <small>{{ recentHourLabel }}</small>
        </div>
        <div>
          <span>动态预计剩余</span>
          <strong>{{ formatDuration(autopilot?.recentHour?.estimatedRemainingSeconds) }}</strong>
          <small>随处理速度持续更新</small>
        </div>
      </section>

      <section class="object-console__projects">
        <header>
          <div>
            <h2>已收录文件统计</h2>
            <span>{{ projectRows.length }} 个已收录项目</span>
          </div>
          <el-button text type="primary" @click="openQuality">查看待治理问题</el-button>
        </header>
        <el-table :data="projectRows" row-key="projectId" empty-text="暂无项目数据">
          <el-table-column label="项目" min-width="220">
            <template #default="{ row }">
              <div class="object-console__project-name">
                <strong>{{ row.projectName }}</strong>
                <span>{{ row.projectCode }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="130">
            <template #default="{ row }">
              <el-tag :type="projectStatusTone(row.status)" effect="plain">
                {{ projectStatusLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="文件" width="110" align="right">
            <template #default="{ row }">{{ formatCount(row.totalFiles) }}</template>
          </el-table-column>
          <el-table-column label="已对象化" width="120" align="right">
            <template #default="{ row }">{{ formatCount(row.objectStoredFiles) }}</template>
          </el-table-column>
          <el-table-column label="待对象化" width="120" align="right">
            <template #default="{ row }">{{ formatCount(row.pendingFiles) }}</template>
          </el-table-column>
          <el-table-column label="失败 / 治理" width="130" align="right">
            <template #default="{ row }">{{ formatCount(row.failureFiles) }} / {{ formatCount(row.governanceFiles) }}</template>
          </el-table-column>
          <el-table-column label="进度" min-width="180">
            <template #default="{ row }">
              <div class="object-console__row-progress">
                <el-progress :percentage="row.rate" :stroke-width="7" :show-text="false" />
                <span>{{ formatPercent(row.rate) }}%</span>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </section>
    </template>
    <el-drawer v-model="maintenanceVisible" title="对象存储高级管理" size="min(640px, 100vw)" destroy-on-close>
      <FileMaintenancePanel v-if="maintenanceVisible && isSuperAdmin" :key="authStore.currentUser?.userId" />
    </el-drawer>
    <el-drawer v-model="nasPanelVisible" title="NAS 项目初始化" size="min(1100px, 100vw)" destroy-on-close>
      <NasProjectInitializationPanel v-if="nasPanelVisible && isSuperAdmin" auto-discover @run-started="refresh" />
    </el-drawer>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { FolderOpened, Refresh } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { useRouter } from 'vue-router';

import {
  fetchAssetProjects,
  fetchStorageObjectificationAutopilotStatus,
  fetchStorageObjectificationCoverage,
  pauseStorageObjectificationAutopilot,
  resumeStorageObjectificationAutopilot,
  startStorageObjectificationAutopilot,
  type ProjectStorageObjectificationCoverage,
  type StorageObjectificationAutopilotProject,
  type StorageObjectificationAutopilotStatus,
  type StorageObjectificationCoverageReport
} from '@/modules/data-steward/api/dataSteward';
import {
  readStorageOverviewSnapshot,
  writeStorageOverviewSnapshot,
  type StorageOverviewSnapshot
} from '@/modules/data-steward/state/viewSnapshots';
import { useAuthStore } from '@/stores/auth';
import FileMaintenancePanel from '@/modules/data-steward/components/FileMaintenancePanel.vue';
import NasProjectInitializationPanel from '@/modules/data-steward/components/NasProjectInitializationPanel.vue';
import ProjectIngestionBatchProgress from '@/modules/data-steward/components/ProjectIngestionBatchProgress.vue';

type LoadState = 'idle' | 'loading' | 'ready' | 'error';
type AutopilotAction = 'start' | 'pause' | 'resume';

interface ProjectRow {
  projectId: number;
  projectCode: string;
  projectName: string;
  totalFiles: number;
  objectStoredFiles: number;
  pendingFiles: number;
  failureFiles: number;
  governanceFiles: number;
  rate: number;
  status: string;
}

const authStore = useAuthStore();
const nasPanelVisible = ref(false);
const maintenanceVisible = ref(false);
const isSuperAdmin = computed(() => (authStore.currentUser?.systemRoleCodes ?? []).includes('SUPER_ADMIN'));
const router = useRouter();
const cachedStorageSnapshot: StorageOverviewSnapshot | null = readStorageOverviewSnapshot(
  authStore.currentUser?.userId
);
const coverage = ref<StorageObjectificationCoverageReport | null>(cachedStorageSnapshot?.coverage ?? null);
const autopilot = ref<StorageObjectificationAutopilotStatus | null>(cachedStorageSnapshot?.autopilot ?? null);
const loadState = ref<LoadState>(cachedStorageSnapshot ? 'ready' : 'idle');
const loadError = ref('');
const refreshing = ref(false);
const actionLoading = ref(false);
const ingestionProjects = ref<Array<{ projectId: number; projectName: string }>>([]);
const ingestionProjectsLoaded = ref(false);
const ingestionProjectsError = ref('');

function openProject(projectId: number) {
  if (Number.isSafeInteger(projectId) && projectId > 0) void router.push(`/data-steward/assets/${projectId}`);
}

const permissions = computed(() => authStore.currentUser?.permissions ?? []);
const canManage = computed(() => (
  permissions.value.includes('CORE_USER_MANAGE')
  || permissions.value.includes('CORE_PROJECT_ROLE_MANAGE')
));
const hasSnapshot = computed(() => Boolean(coverage.value || autopilot.value));
const configuredStatus = computed(() => autopilot.value?.configuredStatus ?? 'STOPPED');
const overallRate = computed(() => clampPercent(
  coverage.value?.summary.overallObjectificationRate
  ?? autopilot.value?.objectificationCoverageRate
  ?? 0
));
const summary = computed(() => ({
  objectStoredFiles: coverage.value?.summary.objectStoredFiles ?? autopilot.value?.objectStoredFiles ?? 0,
  pendingFiles: coverage.value?.summary.nasOnlyFiles ?? autopilot.value?.nasOnlyFiles ?? 0,
  failurePoolFiles: autopilot.value?.failurePoolFiles ?? coverage.value?.summary.failedFiles ?? 0,
  governanceItemCount: autopilot.value?.governanceItemCount
    ?? coverage.value?.summary.failedOrGovernanceProjects
    ?? 0
}));
const stateLabel = computed(() => ({
  RUNNING: '运行中',
  PAUSED: '已暂停',
  STOPPED: '未启动',
  BLOCKED: '已阻止',
  DEGRADED: '部分项目需处理'
} as Record<string, string>)[autopilot.value?.autopilotStatus ?? 'STOPPED'] ?? '状态待确认');
const stateTone = computed(() => ({
  RUNNING: 'success',
  PAUSED: 'warning',
  STOPPED: 'neutral',
  BLOCKED: 'danger',
  DEGRADED: 'warning'
} as Record<string, string>)[autopilot.value?.autopilotStatus ?? 'STOPPED'] ?? 'neutral');
const stateDescription = computed(() => {
  if (autopilot.value?.lastErrorReason) return autopilot.value.lastErrorReason;
  if (autopilot.value?.lastOutcomeMessage) return autopilot.value.lastOutcomeMessage;
  if (autopilot.value?.currentTask) return `正在处理 ${autopilot.value.currentTask.fileName}`;
  if (autopilot.value?.configuredStatus === 'RUNNING') return '等待下一个符合条件的文件任务';
  return '后台对象化未在推进';
});
const currentTaskLabel = computed(() => {
  const task = autopilot.value?.currentTask;
  if (!task) return '当前没有文件正在处理';
  return `${task.fileName} · ${formatBytes(task.sizeBytes)}`;
});
const nextProjectHint = computed(() => {
  const project = autopilot.value?.nextProject;
  if (!project) return '暂无候选项目';
  return `${formatCount(project.eligibleCandidateFiles)} 个文件可进入队列`;
});
const recentHourLabel = computed(() => {
  const metrics = autopilot.value?.recentHour;
  if (!metrics) return '暂无最近一小时数据';
  return `最近一小时成功 ${formatCount(metrics.successfulFiles)} 个`;
});
const projectRows = computed<ProjectRow[]>(() => {
  if (autopilot.value?.projects?.length) {
    return autopilot.value.projects.map((project) => ({
      projectId: project.projectId,
      projectCode: project.projectCode,
      projectName: project.projectName,
      totalFiles: project.totalFiles,
      objectStoredFiles: project.objectStoredFiles,
      pendingFiles: project.nasOnlyFiles,
      failureFiles: project.failurePoolFiles,
      governanceFiles: project.governanceItemCount,
      rate: clampPercent(project.objectificationCoverageRate),
      status: project.status
    }));
  }
  return (coverage.value?.projects ?? []).map(coverageProjectRow);
});

onMounted(refresh);

async function refresh() {
  if (refreshing.value) return;
  if (!hasSnapshot.value) loadState.value = 'loading';
  refreshing.value = true;
  loadError.value = '';
  const requests: Array<Promise<unknown>> = [fetchStorageObjectificationCoverage()];
  if (canManage.value) requests.push(fetchStorageObjectificationAutopilotStatus());
  const projectsIndex = requests.length;
  requests.push(fetchAssetProjects());
  const results = await Promise.allSettled(requests);
  const nextCoverage = results[0];
  const nextAutopilot = canManage.value ? results[1] : null;
  const nextProjects = results[projectsIndex];
  if (nextProjects?.status === 'fulfilled') {
    ingestionProjects.value = (nextProjects.value as Awaited<ReturnType<typeof fetchAssetProjects>>)
      .map(project => ({ projectId: project.projectId, projectName: project.name }));
    ingestionProjectsLoaded.value = true;
    ingestionProjectsError.value = '';
  } else {
    ingestionProjectsError.value = '项目列表暂时无法更新，请重试';
    const status = nextProjects?.status === 'rejected' ? nextProjects.reason?.status ?? nextProjects.reason?.response?.status : undefined;
    if (status === 401 || status === 403) { ingestionProjects.value = []; ingestionProjectsLoaded.value = false; }
  }

  if (nextCoverage?.status === 'fulfilled') coverage.value = nextCoverage.value as StorageObjectificationCoverageReport;
  if (nextAutopilot?.status === 'fulfilled') autopilot.value = nextAutopilot.value as StorageObjectificationAutopilotStatus;

  const errors = results
    .filter((result): result is PromiseRejectedResult => result.status === 'rejected')
    .map((result) => errorMessage(result.reason, '状态加载失败'));

  if (hasSnapshot.value) {
    writeStorageOverviewSnapshot(authStore.currentUser?.userId, {
      coverage: coverage.value,
      autopilot: autopilot.value,
      savedAt: Date.now()
    });
    loadState.value = 'ready';
    if (errors.length) loadError.value = errors[0];
  } else {
    loadError.value = errors[0] ?? '对象化状态暂时无法加载';
    loadState.value = 'error';
  }
  refreshing.value = false;
}

async function runAction(action: AutopilotAction) {
  if (!canManage.value) return;
  const copy = {
    start: ['开启自动对象化？', '平台将继续按项目顺序处理符合条件的文件。'],
    pause: ['暂停自动对象化？', '当前结果会保留，后台不再创建新的项目任务。'],
    resume: ['继续自动对象化？', '平台将从持久化队列继续推进。']
  } as const;
  try {
    await ElMessageBox.confirm(copy[action][1], copy[action][0], {
      type: 'warning',
      confirmButtonText: '确认',
      cancelButtonText: '取消'
    });
  } catch {
    return;
  }

  actionLoading.value = true;
  try {
    const result = action === 'start'
      ? await startStorageObjectificationAutopilot()
      : action === 'pause'
        ? await pauseStorageObjectificationAutopilot()
        : await resumeStorageObjectificationAutopilot();
    autopilot.value = result;
    writeStorageOverviewSnapshot(authStore.currentUser?.userId, {
      coverage: coverage.value,
      autopilot: result,
      savedAt: Date.now()
    });
    ElMessage.success(action === 'pause' ? '自动对象化已暂停' : '自动对象化已开始');
    await refresh();
  } catch (error) {
    ElMessage.error(errorMessage(error, '操作失败'));
  } finally {
    actionLoading.value = false;
  }
}

function coverageProjectRow(project: ProjectStorageObjectificationCoverage): ProjectRow {
  return {
    projectId: project.projectId,
    projectCode: project.projectCode,
    projectName: project.projectName,
    totalFiles: project.totalFiles,
    objectStoredFiles: project.objectStoredCount,
    pendingFiles: project.nasOnlyCount,
    failureFiles: project.migrationFailedCount,
    governanceFiles: project.governanceCount,
    rate: clampPercent(project.objectificationCoverageRate),
    status: project.status
  };
}

function openDiagnostics() {
  router.push({ name: 'data-steward-storage-diagnostics' });
}

function openQuality() {
  router.push({ name: 'data-steward-quality' });
}

function projectLabel(project: StorageObjectificationAutopilotProject | null | undefined) {
  return project ? project.projectName : '暂无';
}

function projectStatusLabel(value: string) {
  return ({
    COMPLETED: '已完成',
    RUNNING: '进行中',
    QUEUED: '等待中',
    PARTIAL: '部分完成',
    NAS_ONLY: '待对象化',
    FAILED_NEEDS_GOVERNANCE: '需治理',
    GOVERNANCE_REQUIRED: '需治理',
    BLOCKED: '已阻止',
    EXCLUDED: '不参与'
  } as Record<string, string>)[value] ?? (value || '待确认');
}

function projectStatusTone(value: string) {
  if (value === 'COMPLETED') return 'success';
  if (['FAILED_NEEDS_GOVERNANCE', 'GOVERNANCE_REQUIRED', 'BLOCKED'].includes(value)) return 'danger';
  if (['PARTIAL', 'RUNNING'].includes(value)) return 'warning';
  return 'info';
}

function clampPercent(value: number) {
  const number = Number(value ?? 0);
  if (!Number.isFinite(number)) return 0;
  return Math.min(100, Math.max(0, Number(number.toFixed(2))));
}

function formatPercent(value: number) {
  return clampPercent(value).toLocaleString('zh-CN', { maximumFractionDigits: 2 });
}

function formatCount(value: number | null | undefined) {
  return Number(value ?? 0).toLocaleString('zh-CN');
}

function formatBytes(value: number | null | undefined) {
  const bytes = Number(value ?? 0);
  if (!bytes) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  const index = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1);
  return `${(bytes / (1024 ** index)).toFixed(index > 1 ? 1 : 0)} ${units[index]}`;
}

function formatDate(value: string | null | undefined) {
  if (!value) return '暂无';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '暂无';
  return date.toLocaleString('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' });
}

function formatDuration(seconds: number | null | undefined) {
  const value = Number(seconds ?? 0);
  if (!value || value < 0) return '待计算';
  if (value < 3600) return `约 ${Math.ceil(value / 60)} 分钟`;
  if (value < 86_400) return `约 ${Math.ceil(value / 3600)} 小时`;
  return `约 ${Math.ceil(value / 86_400)} 天`;
}

function errorMessage(error: unknown, fallback: string) {
  return error instanceof Error && error.message ? error.message : fallback;
}
</script>

<style scoped>
.object-console {
  display: grid;
  gap: 16px;
  min-width: 0;
  padding: 20px 24px 36px;
}

.object-console__header,
.object-console__header-actions,
.object-console__status-band,
.object-console__progress > div,
.object-console__projects > header,
.object-console__projects > header > div,
.object-console__row-progress {
  display: flex;
  align-items: center;
}

.object-console__header,
.object-console__projects > header {
  justify-content: space-between;
  gap: 20px;
}

.object-console__header h1 {
  margin: 3px 0 4px;
  color: #172033;
  font-size: 24px;
  letter-spacing: 0;
}

.object-console__header p {
  margin: 0;
  color: #6d778b;
  font-size: 14px;
}

.object-console__eyebrow {
  color: #2563eb;
  font-size: 12px;
  font-weight: 700;
}

.object-console__header-actions {
  gap: 8px;
}

.object-console__refreshing {
  color: #7a8599;
  font-size: 12px;
}

.object-console__loading {
  padding: 24px;
  border: 1px solid #dbe3ef;
  border-radius: 8px;
  background: #fff;
}

.object-console__status-band {
  display: grid;
  grid-template-columns: minmax(260px, 1.3fr) minmax(280px, 1fr) auto;
  gap: 24px;
  padding: 20px;
  border: 1px solid #dbe3ef;
  border-radius: 8px;
  background: #fff;
}

.object-console__state {
  display: grid;
  grid-template-columns: 12px minmax(0, 1fr);
  align-items: start;
  gap: 12px;
}

.object-console__state-dot {
  width: 10px;
  height: 10px;
  margin-top: 5px;
  border-radius: 50%;
  background: #94a3b8;
}

.object-console__state-dot.is-success { background: #16a36a; }
.object-console__state-dot.is-warning { background: #d99513; }
.object-console__state-dot.is-danger { background: #d94a45; }

.object-console__state div,
.object-console__state span,
.object-console__state strong,
.object-console__state small,
.object-console__runtime span,
.object-console__runtime strong,
.object-console__runtime small,
.object-console__project-name strong,
.object-console__project-name span {
  display: block;
}

.object-console__state span,
.object-console__progress span,
.object-console__runtime span,
.object-console__metrics span,
.object-console__project-name span {
  color: #6d778b;
  font-size: 12px;
}

.object-console__state strong {
  margin: 3px 0 4px;
  color: #172033;
  font-size: 18px;
}

.object-console__state small,
.object-console__runtime small {
  color: #7a8599;
  line-height: 1.5;
}

.object-console__progress > div {
  justify-content: space-between;
  margin-bottom: 12px;
}

.object-console__progress strong {
  color: #172033;
  font-size: 24px;
  letter-spacing: 0;
}

.object-console__controls {
  display: flex;
  align-items: center;
}

.object-console__metrics,
.object-console__runtime {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  border: 1px solid #dbe3ef;
  border-radius: 8px;
  background: #fff;
}

.object-console__metrics article,
.object-console__runtime > div {
  min-width: 0;
  padding: 17px 20px;
  border-right: 1px solid #e8edf4;
}

.object-console__metrics article:last-child,
.object-console__runtime > div:last-child {
  border-right: 0;
}

.object-console__metrics strong {
  display: block;
  margin-top: 6px;
  color: #172033;
  font-size: 24px;
  letter-spacing: 0;
}

.object-console__runtime strong {
  overflow: hidden;
  margin: 5px 0 4px;
  color: #263248;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.object-console__projects {
  min-width: 0;
  overflow: hidden;
  border: 1px solid #dbe3ef;
  border-radius: 8px;
  background: #fff;
}

.object-console__projects > header {
  padding: 15px 16px;
  border-bottom: 1px solid #e8edf4;
}

.object-console__projects > header > div {
  gap: 10px;
}

.object-console__projects h2 {
  margin: 0;
  color: #172033;
  font-size: 16px;
  letter-spacing: 0;
}

.object-console__projects header span {
  color: #7a8599;
  font-size: 12px;
}

.object-console__project-name {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.object-console__project-name strong {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.object-console__row-progress {
  gap: 10px;
}

.object-console__row-progress :deep(.el-progress) {
  flex: 1;
}

.object-console__row-progress span {
  width: 52px;
  color: #4d5a70;
  font-size: 12px;
  text-align: right;
}

@media (max-width: 1024px) {
  .object-console__status-band {
    grid-template-columns: minmax(0, 1fr) minmax(260px, 1fr);
  }

  .object-console__controls {
    grid-column: 1 / -1;
    justify-content: flex-end;
  }

  .object-console__metrics,
  .object-console__runtime {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .object-console__metrics article:nth-child(2),
  .object-console__runtime > div:nth-child(2) {
    border-right: 0;
  }

  .object-console__metrics article:nth-child(-n + 2),
  .object-console__runtime > div:nth-child(-n + 2) {
    border-bottom: 1px solid #e8edf4;
  }
}

@media (max-width: 700px) {
  .object-console {
    padding: 16px;
  }

  .object-console__header {
    align-items: flex-start;
    flex-direction: column;
  }

  .object-console__header-actions {
    width: 100%;
    justify-content: flex-end;
  }

  .object-console__status-band {
    grid-template-columns: 1fr;
  }

  .object-console__controls {
    grid-column: auto;
  }

  .object-console__metrics,
  .object-console__runtime {
    grid-template-columns: 1fr;
  }

  .object-console__metrics article,
  .object-console__runtime > div {
    border-right: 0;
    border-bottom: 1px solid #e8edf4;
  }

  .object-console__metrics article:last-child,
  .object-console__runtime > div:last-child {
    border-bottom: 0;
  }
}
</style>

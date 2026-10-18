<template>
  <section class="bim-collab-page" :class="{ 'is-dark': themeMode === 'dark' }">
    <header class="bim-collab-hero">
      <div class="bim-collab-hero__title">
        <span>BIM COLLABORATION · PROJECT DATA</span>
        <h1>BIM协同管理平台</h1>
        <p>{{ dashboard?.project.name ?? projectLabel }}</p>
      </div>
      <div class="bim-collab-hero__actions">
        <el-tag effect="plain" round>{{ dashboard ? `项目 ${dashboard.project.projectId}` : '等待项目上下文' }}</el-tag>
        <el-button plain @click="toggleTheme">
          {{ darkThemeEnabled ? '切换浅色' : '切换深色' }}
        </el-button>
        <el-button :icon="Refresh" :loading="loading" @click="loadPage">刷新平台数据</el-button>
      </div>
    </header>

    <el-alert
      v-if="errorMessage"
      :title="errorMessage"
      type="error"
      show-icon
      :closable="false"
    />

    <section v-if="!projectId && !errorMessage" class="bim-ready-catalog" aria-label="已轻量化模型目录">
      <div class="bim-ready-catalog__head">
        <div>
          <span>READY MODEL CATALOG</span>
          <h2>已轻量化模型</h2>
          <p>未选择项目时，先按项目查看可预览模型；点击模型进入受控 Viewer。</p>
        </div>
        <el-button :loading="readyCatalogLoading" @click="loadReadyModelCatalog(true)">刷新目录</el-button>
      </div>

      <el-alert
        v-if="readyCatalogError"
        :title="readyCatalogError"
        type="warning"
        show-icon
        :closable="false"
      />

      <el-skeleton v-if="readyCatalogLoading && !readyModelGroups.length" :rows="6" animated />

      <template v-else-if="readyModelGroups.length">
        <div class="bim-ready-catalog__summary">
          <article>
            <span>可预览模型</span>
            <strong>{{ formatCount(readyModelTotal) }}</strong>
          </article>
          <article>
            <span>覆盖项目</span>
            <strong>{{ formatCount(readyModelGroups.length) }}</strong>
          </article>
          <article>
            <span>打开方式</span>
            <strong>受控 Viewer</strong>
          </article>
        </div>

        <div class="bim-ready-catalog__groups">
          <article v-for="group in readyModelGroups" :key="group.projectId" class="bim-ready-project">
            <header>
              <div>
                <span>{{ group.projectCode }}</span>
                <strong>{{ group.projectName }}</strong>
                <em>{{ group.roleName || '项目成员' }} · {{ formatCount(group.readyModelCount) }} 个 READY 模型</em>
              </div>
              <el-button size="small" @click="openReadyProject(group.projectId)">进入项目 BIM</el-button>
            </header>
            <div class="bim-ready-project__models">
              <button
                v-for="model in group.models"
                :key="`${group.projectId}-${model.fileId}-${model.latestJobId}`"
                class="bim-ready-model"
                type="button"
                @click="openReadyModel(group.projectId, model)"
              >
                <span>{{ model.extension || 'MODEL' }}</span>
                <strong>{{ model.fileName }}</strong>
                <em>{{ formatBytes(model.sizeBytes) }}</em>
              </button>
            </div>
          </article>
        </div>
      </template>

      <el-empty v-else description="当前可访问项目暂无 READY 轻量化模型" />
    </section>

    <template v-if="dashboard && bimData">
      <section
        v-if="bimLwV2ViewerEnabled"
        class="bim-v2-ready-panel"
        aria-label="V2 READY 轻量化模型"
      >
        <header>
          <div>
            <span>V2 READY MODELS</span>
            <strong>已发布的轻量化模型</strong>
            <small>只展示已绑定固定版本、完整 8+1 产物和构件投影的模型。</small>
          </div>
          <el-select
            v-if="bimLwV2ReadyModels.length > 1"
            v-model="selectedBimLwV2ModelId"
            aria-label="选择 V2 READY 模型"
          >
            <el-option
              v-for="model in bimLwV2ReadyModels"
              :key="`${model.modelId}-${model.revisionId}`"
              :label="`${model.modelName} · ${model.revisionLabel}`"
              :value="model.modelId"
            />
          </el-select>
        </header>

        <el-alert
          v-if="bimLwV2Error"
          :title="bimLwV2Error"
          type="error"
          show-icon
          :closable="false"
        />

        <BimLwV2Viewer
          v-if="selectedBimLwV2Model && projectId"
          :project-id="String(projectId)"
          :model="selectedBimLwV2Model"
        />
        <el-empty
          v-else-if="!bimLwV2Loading"
          description="当前项目暂无可预览的 V2 READY 模型"
        />
        <el-skeleton v-else :rows="8" animated />
      </section>

      <main class="bim-collab-window-card" v-loading="loading" aria-label="平台内 BIM 协同窗口">
        <div class="bim-collab-window-card__header">
          <div>
            <span>平台窗口 · sc-datav BIM 前端组件</span>
            <strong>{{ dashboard.project.code }} / {{ dashboard.project.name }}</strong>
          </div>
          <div>
            <el-tag size="small" type="success" effect="plain">真实项目数据</el-tag>
            <el-tag size="small" effect="plain">{{ engineModeLabel(dashboard.modelSummary.engineMode) }}</el-tag>
            <el-tag v-if="!dashboard.modelSummary.viewerAvailable" size="small" type="warning" effect="plain">元数据视图</el-tag>
          </div>
        </div>

        <div ref="bimHostRef" class="bim-collab-react-host" />
      </main>
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { Refresh } from '@element-plus/icons-vue';
import { useRoute, useRouter } from 'vue-router';
import { createElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import type { ReadyModelSummary } from '@zhuoyu/platform-contracts';

import BimCollaborationIsland from '@/modules/visualization/bim-collab/BimCollaborationIsland';
import BimLwV2Viewer from '@/modules/visualization/components/BimLwV2Viewer.vue';
import { fetchDataHubBimLwReadyModels } from '@/modules/visualization/api/bimLwV2Viewer';
import { mapDashboardToBimCollab } from '@/modules/visualization/bim-collab/mapDashboardToBimCollab';
import type { BimLightweightSummary, BimMetric, BimThemeMode } from '@/modules/visualization/bim-collab/types';
import {
  fetchDigitalTwinDashboard,
  fetchGlandarModelFiles,
  fetchGlandarReadyModelCatalog,
  type GlandarModelFile,
  type GlandarReadyModelProject,
  type DigitalTwinDashboard
} from '@/modules/visualization/api/visualization';
import type { BimEmbeddedPreviewModel } from '@/modules/visualization/bim-collab/types';
import {
  fetchFileOwnershipCoverage,
  fetchFileOwnershipTree,
  type FileOwnershipCoverage,
  type FileOwnershipTree
} from '@/modules/data-steward/api/dataSteward';
import {
  fetchSectionTree,
  fetchStandardStatus,
  type SectionNode,
  type StandardStatus
} from '@/modules/master-data/api/masterData';
import { useAuthStore } from '@/stores/auth';

const THEME_STORAGE_KEY = 'delivery:bim-collab-theme';
const bimLwV2ViewerEnabled = import.meta.env.VITE_ENABLE_BIM_LW_V2_VIEWER === 'true';

const authStore = useAuthStore();
const route = useRoute();
const router = useRouter();
const loading = ref(false);
const dashboard = ref<DigitalTwinDashboard | null>(null);
const modelFiles = ref<GlandarModelFile[]>([]);
const readyCatalog = ref<GlandarReadyModelProject[]>([]);
const readyCatalogLoading = ref(false);
const readyCatalogError = ref('');
const readyCatalogLoaded = ref(false);
const bimLwV2ReadyModels = ref<ReadyModelSummary[]>([]);
const bimLwV2Loading = ref(false);
const bimLwV2Error = ref('');
const selectedBimLwV2ModelId = ref('');
const standardStatus = ref<StandardStatus | null>(null);
const sectionTree = ref<SectionNode[]>([]);
const ownershipCoverage = ref<FileOwnershipCoverage | null>(null);
const ownershipTree = ref<FileOwnershipTree | null>(null);
const errorMessage = ref('');
const bimHostRef = ref<HTMLElement | null>(null);
const darkThemeEnabled = ref(readInitialTheme() === 'dark');
let bimRoot: Root | null = null;

const routeProjectId = computed(() => Number(route.params.projectId));
const routeQueryProjectId = computed(() => Number(route.query.projectId));
const projectId = computed(() => {
  const routeId = routeProjectId.value;
  if (Number.isFinite(routeId) && routeId > 0) return routeId;
  const queryId = routeQueryProjectId.value;
  if (Number.isFinite(queryId) && queryId > 0) return queryId;
  return null;
});

const themeMode = computed<BimThemeMode>(() => (darkThemeEnabled.value ? 'dark' : 'light'));
const projectLabel = computed(() => {
  const selectedProject = authStore.currentUser?.projects.find((item) => item.id === projectId.value);
  return selectedProject?.name ?? authStore.currentUser?.currentProject?.name ?? '等待项目上下文';
});
const bimData = computed(() => (dashboard.value ? mapDashboardToBimCollab(dashboard.value) : null));
const sortedModelFiles = computed(() => (
  [...modelFiles.value].sort((left, right) => {
    const rankDiff = lightweightSortRank(left) - lightweightSortRank(right);
    if (rankDiff !== 0) return rankDiff;
    const scoreDiff = scoreModelCompleteness(right) - scoreModelCompleteness(left);
    if (scoreDiff !== 0) return scoreDiff;
    return (left.fileId ?? 0) - (right.fileId ?? 0);
  })
));
const readyModelGroups = computed(() => readyCatalog.value.filter((group) => group.models.length > 0));
const readyModelTotal = computed(() =>
  readyModelGroups.value.reduce((total, group) => total + group.readyModelCount, 0)
);
const selectedBimLwV2Model = computed(() =>
  bimLwV2ReadyModels.value.find((item) => item.modelId === selectedBimLwV2ModelId.value)
    ?? bimLwV2ReadyModels.value[0]
    ?? null
);
const embeddedPreviewModels = computed<BimEmbeddedPreviewModel[]>(() => {
  const currentProjectId = projectId.value;
  if (!currentProjectId) return [];
  return sortedModelFiles.value
    .filter((item) => item.viewerAvailable && item.latestJobId)
    .sort((left, right) => scoreModelCompleteness(right) - scoreModelCompleteness(left))
    .map((item) => ({
      id: `glandar-${item.fileId}`,
      modelFileId: item.fileId,
      label: item.fileName,
      meta: `文件 ${item.fileId} · ${formatBytes(item.sizeBytes)}`,
      modelFormat: item.extension || 'RVT',
      versionNo: item.versionNo || 'V1',
      integrationStatus: 'GLANDAR_READY',
      status: 'normal',
      weight: Math.max(item.sizeBytes ?? 1, 1),
      previewStatus: 'AVAILABLE',
      previewMode: 'GLANDAR_VIEWER',
      conversionStatus: item.taskStatus || 'READY',
      viewerAvailable: true,
      statusLabel: normalizedLightweightStatusLabel(item),
      actionHint: '已通过葛兰岱尔轻量化，可在当前 BIM 协同窗口内直接预览。',
      fileManagerUrl: `/data-steward/assets/${currentProjectId}?tab=files&fileKeyword=${encodeURIComponent(item.fileName)}&lastFileId=${item.fileId}`,
      sizeLabel: formatBytes(item.sizeBytes),
      frameUrl: `/visualization/glandar-viewer-embed?projectId=${currentProjectId}&jobId=${encodeURIComponent(item.latestJobId || '')}&fileName=${encodeURIComponent(item.fileName)}&modelFileId=${item.fileId}&embedded=1&theme=${themeMode.value}`
    }));
});
const lightweightSummary = computed<BimLightweightSummary>(() => {
  const totalModelFiles = modelFiles.value.length || dashboard.value?.assetSummary.modelFileCount || 0;
  const readyModels = embeddedPreviewModels.value;
  const failedCount = modelFiles.value.filter((item) => item.taskStatus === 'FAILED').length;
  return {
    totalModelFiles,
    readyCount: readyModels.length,
    pendingCount: Math.max(totalModelFiles - readyModels.length, 0),
    failedCount,
    allModels: sortedModelFiles.value.map((item) => ({
      id: `glandar-${item.fileId}`,
      fileId: item.fileId,
      assetUuid: item.assetUuid,
      fileName: item.fileName,
      extension: item.extension || 'UNKNOWN',
      sizeLabel: formatBytes(item.sizeBytes),
      versionNo: item.versionNo || 'V1',
      statusLabel: normalizedLightweightStatusLabel(item),
      actionHint: item.actionHint || item.unsupportedReason || '可在文件管理中查看模型轻量化状态。',
      lightweightStatus: item.lightweightStatus,
      viewerAvailable: item.viewerAvailable,
      supported: item.supported,
      fileManagerUrl: `/data-steward/assets/${projectId.value}?tab=files&fileKeyword=${encodeURIComponent(item.fileName)}&lastFileId=${item.fileId}`
    })),
    readyModels
  };
});

const kpiCards = computed<BimMetric[]>(() => {
  const item = dashboard.value;
  if (!item) return [];
  return [
    { label: '资产文件', value: formatCount(item.assetSummary.fileCount), hint: formatBytes(item.assetSummary.totalSizeBytes) },
    { label: '模型文件', value: formatCount(item.assetSummary.modelFileCount), hint: `${formatCount(item.modelSummary.publishedModelCount)} 已发布` },
    { label: '图纸文件', value: formatCount(item.assetSummary.drawingFileCount), hint: '平台真实资产' },
    { label: '管理对象', value: formatCount(item.modelSummary.managedObjectCount), hint: engineModeLabel(item.modelSummary.engineMode) },
    { label: '质量风险', value: formatCount(item.qualitySummary.riskSignalCount), hint: `${formatCount(item.qualitySummary.pendingReviewCount)} 待审核` },
    { label: '交付完成', value: formatPercent(item.deliverySummary.completionRate), hint: `${formatCount(item.deliverySummary.missingCount)} 缺失` }
  ];
});

watch(projectId, () => loadPage(), { immediate: true });
watch([bimData, themeMode, embeddedPreviewModels, lightweightSummary, kpiCards], () => renderBimWindow());

onMounted(() => renderBimWindow());
onBeforeUnmount(() => {
  bimRoot?.unmount();
  bimRoot = null;
});

async function loadPage() {
  const targetProjectId = projectId.value;
  if (!targetProjectId) {
    dashboard.value = null;
    modelFiles.value = [];
    renderBimWindow();
    void loadReadyModelCatalog(false);
    return;
  }
  loading.value = true;
  errorMessage.value = '';
  try {
    if (!(await ensureProjectContext(targetProjectId))) {
      dashboard.value = null;
      modelFiles.value = [];
      renderBimWindow();
      return;
    }
    dashboard.value = await fetchDigitalTwinDashboard(targetProjectId);
    await Promise.all([
      loadModelFiles(),
      loadBimLwV2ReadyModels(targetProjectId),
      loadMasterDataContext(targetProjectId)
    ]);
  } catch (error) {
    dashboard.value = null;
    standardStatus.value = null;
    sectionTree.value = [];
    ownershipCoverage.value = null;
    ownershipTree.value = null;
    errorMessage.value = error instanceof Error ? error.message : 'BIM 协同窗口数据加载失败';
  } finally {
    loading.value = false;
  }
}

async function loadBimLwV2ReadyModels(targetProjectId: number): Promise<void> {
  if (!bimLwV2ViewerEnabled) {
    bimLwV2ReadyModels.value = [];
    selectedBimLwV2ModelId.value = '';
    bimLwV2Error.value = '';
    return;
  }
  bimLwV2Loading.value = true;
  bimLwV2Error.value = '';
  try {
    const page = await fetchDataHubBimLwReadyModels(String(targetProjectId));
    bimLwV2ReadyModels.value = page.items;
    if (!page.items.some((item) => item.modelId === selectedBimLwV2ModelId.value)) {
      selectedBimLwV2ModelId.value = page.items[0]?.modelId ?? '';
    }
  } catch (error) {
    bimLwV2ReadyModels.value = [];
    selectedBimLwV2ModelId.value = '';
    bimLwV2Error.value = error instanceof Error
      ? error.message
      : 'V2 READY 模型目录暂时无法加载';
  } finally {
    bimLwV2Loading.value = false;
  }
}

async function loadReadyModelCatalog(force: boolean) {
  if (projectId.value) return;
  if (readyCatalogLoading.value || (readyCatalogLoaded.value && !force)) return;
  readyCatalogLoading.value = true;
  readyCatalogError.value = '';
  try {
    readyCatalog.value = await fetchGlandarReadyModelCatalog();
    readyCatalogLoaded.value = true;
  } catch (error) {
    readyCatalogError.value = error instanceof Error ? error.message : '已轻量化模型目录加载失败';
  } finally {
    readyCatalogLoading.value = false;
  }
}

async function openReadyProject(targetProjectId: number) {
  if (!(await ensureProjectContext(targetProjectId))) return;
  await router.push({ name: 'bim-collaboration', query: { projectId: targetProjectId } });
}

function openReadyModel(targetProjectId: number, model: GlandarModelFile) {
  if (!model.latestJobId) return;
  const origin = projectId.value ? undefined : 'ready-model-catalog';
  router.push({
    name: 'glandar-model-preview',
    query: {
      projectId: targetProjectId,
      jobId: model.latestJobId,
      fileName: model.fileName,
      modelFileId: model.fileId,
      origin
    }
  });
}

async function ensureProjectContext(targetProjectId: number) {
  if (authStore.currentProjectId === targetProjectId) return true;
  try {
    await authStore.changeProject(targetProjectId);
    return true;
  } catch {
    errorMessage.value = '当前账号无法切换到该项目，请确认项目授权后重试。';
    return false;
  }
}

async function loadModelFiles() {
  const targetProjectId = projectId.value;
  if (!targetProjectId) {
    modelFiles.value = [];
    return;
  }
  try {
    modelFiles.value = await fetchGlandarModelFiles(targetProjectId);
    renderBimWindow();
  } catch {
    modelFiles.value = [];
    renderBimWindow();
  }
}

async function loadMasterDataContext(targetProjectId: number) {
  const [standardResult, sectionResult, coverageResult, treeResult] = await Promise.allSettled([
    fetchStandardStatus(targetProjectId),
    fetchSectionTree(targetProjectId),
    fetchFileOwnershipCoverage(targetProjectId),
    fetchFileOwnershipTree(targetProjectId)
  ]);
  standardStatus.value = standardResult.status === 'fulfilled' ? standardResult.value : null;
  sectionTree.value = sectionResult.status === 'fulfilled' ? sectionResult.value : [];
  ownershipCoverage.value = coverageResult.status === 'fulfilled' ? coverageResult.value : null;
  ownershipTree.value = treeResult.status === 'fulfilled' ? treeResult.value : null;
}

function renderBimWindow() {
  void nextTick(() => {
    if (!bimHostRef.value) return;
    if (!bimRoot) {
      bimRoot = createRoot(bimHostRef.value);
    }
    const data = bimData.value;
    bimRoot.render(data ? createElement(BimCollaborationIsland, {
      data,
      embeddedPreviewModels: embeddedPreviewModels.value,
      lightweightSummary: lightweightSummary.value,
      heroMetrics: kpiCards.value,
      standardStatus: standardStatus.value,
      sectionTree: sectionTree.value,
      ownershipCoverage: ownershipCoverage.value,
      ownershipTree: ownershipTree.value,
      theme: themeMode.value
    }) : null);
  });
}

function persistTheme() {
  localStorage.setItem(THEME_STORAGE_KEY, themeMode.value);
  renderBimWindow();
}

function toggleTheme() {
  darkThemeEnabled.value = !darkThemeEnabled.value;
  persistTheme();
}

function scoreModelCompleteness(item: GlandarModelFile) {
  const name = item.fileName || '';
  let score = item.sizeBytes ?? 0;
  if (name.includes('全楼层')) score += 10_000_000_000;
  if (name.includes('全楼') || name.includes('全栋')) score += 8_000_000_000;
  if (/\d+\s*栋/.test(name)) score += 2_000_000_000;
  if (item.viewerAvailable && item.latestJobId) score += 1_000_000_000;
  return score;
}

function lightweightSortRank(item: GlandarModelFile) {
  const status = item.taskStatus || item.lightweightStatus;
  if (item.viewerAvailable && item.latestJobId) return 0;
  if (status === 'READY') return 0;
  if (status === 'RUNNING' || status === 'SUBMITTED' || status === 'UPLOADED') return 1;
  if (status === 'FAILED') return 2;
  if (!item.supported || status === 'UNSUPPORTED') return 4;
  return 3;
}

function normalizedLightweightStatusLabel(item: GlandarModelFile) {
  const status = item.taskStatus || item.lightweightStatus;
  if (item.viewerAvailable && item.latestJobId) return '已轻量化';
  if (!item.supported || status === 'UNSUPPORTED') return '暂不支持';
  return lightweightStatusLabel(status);
}

function lightweightStatusLabel(value: string | null | undefined) {
  if (value === 'READY') return '已轻量化';
  if (value === 'RUNNING') return '处理中';
  if (value === 'FAILED') return '轻量化失败';
  if (value === 'UNSUPPORTED') return '暂不支持';
  return '未轻量化';
}

function readInitialTheme(): BimThemeMode {
  const saved = localStorage.getItem(THEME_STORAGE_KEY);
  return saved === 'light' ? 'light' : 'dark';
}

function formatCount(value: number | null | undefined) {
  return new Intl.NumberFormat('zh-CN').format(value ?? 0);
}

function formatPercent(value: number | null | undefined) {
  return `${Math.round((value ?? 0) * 100)}%`;
}

function formatBytes(value: number | null | undefined) {
  const size = value ?? 0;
  if (size >= 1024 ** 4) return `${(size / 1024 ** 4).toFixed(1)} TB`;
  if (size >= 1024 ** 3) return `${(size / 1024 ** 3).toFixed(1)} GB`;
  if (size >= 1024 ** 2) return `${(size / 1024 ** 2).toFixed(1)} MB`;
  if (size >= 1024) return `${(size / 1024).toFixed(1)} KB`;
  return `${size} B`;
}

function engineModeLabel(value: string | null | undefined) {
  if (!value || value === 'MOCK' || value === 'METADATA_ADAPTER') return '元数据适配';
  return value;
}
</script>

<style scoped>
.bim-collab-page {
  --bim-bg: var(--zy-surface);
  --bim-panel: rgba(255, 255, 255, 0.94);
  --bim-line: rgba(37, 99, 235, 0.16);
  --bim-text: var(--zy-ink);
  --bim-muted: var(--zy-muted);
  --bim-accent: var(--zy-blue-600);
  background:
    linear-gradient(90deg, rgba(37, 99, 235, 0.05) 1px, transparent 1px),
    linear-gradient(180deg, rgba(37, 99, 235, 0.04) 1px, transparent 1px),
    var(--bim-bg);
  background-size: 42px 42px;
  border: 1px solid var(--bim-line);
  border-radius: var(--zy-radius-base);
  color: var(--bim-text);
  display: grid;
  gap: var(--zy-sp-4);
  min-width: 0;
  padding: var(--zy-sp-4);
}

.bim-collab-page.is-dark {
  --bim-bg: #07111f;
  --bim-panel: rgba(10, 27, 50, 0.9);
  --bim-line: rgba(91, 180, 255, 0.22);
  --bim-text: #e8f3ff;
  --bim-muted: #9fb7d1;
  --bim-accent: #66d8ff;
}

.bim-collab-hero {
  align-items: flex-start;
  display: flex;
  gap: var(--zy-sp-4);
  justify-content: space-between;
  min-width: 0;
}

.bim-collab-hero__title {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.bim-collab-hero__title span {
  color: var(--bim-accent);
  font-size: var(--zy-fs-xs);
  font-weight: var(--zy-fw-semi);
}

.bim-collab-hero h1 {
  color: var(--bim-text);
  font-size: var(--zy-fs-3xl);
  line-height: 1.2;
  margin: 0;
}

.bim-collab-hero p {
  color: var(--bim-muted);
  margin: 0;
}

.bim-collab-hero__actions {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: var(--zy-sp-2);
  justify-content: flex-end;
}

.bim-collab-window-card {
  background: var(--bim-panel);
  border: 1px solid var(--bim-line);
  border-radius: var(--zy-radius-base);
  box-shadow: 0 12px 30px rgba(15, 23, 42, 0.08);
}

.bim-v2-ready-panel {
  background: var(--bim-panel);
  border: 1px solid var(--bim-line);
  border-radius: var(--zy-radius-base);
  display: grid;
  gap: var(--zy-sp-3);
  min-width: 0;
  padding: var(--zy-sp-3);
}

.bim-v2-ready-panel > header {
  align-items: center;
  display: flex;
  gap: var(--zy-sp-3);
  justify-content: space-between;
  min-width: 0;
}

.bim-v2-ready-panel > header > div {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.bim-v2-ready-panel > header span { color: var(--bim-accent); font-size: var(--zy-fs-xs); font-weight: var(--zy-fw-semi); }
.bim-v2-ready-panel > header strong { color: var(--bim-text); font-size: var(--zy-fs-lg); }
.bim-v2-ready-panel > header small { color: var(--bim-muted); }

@media (max-width: 640px) {
  .bim-v2-ready-panel > header { align-items: stretch; flex-direction: column; }
}

.bim-collab-window-card__header span {
  color: var(--bim-muted);
  font-size: var(--zy-fs-xs);
  font-style: normal;
}

.bim-collab-inline-viewer {
  border: 1px solid var(--bim-line);
  border-radius: 12px;
  display: grid;
  gap: var(--zy-sp-3);
  min-width: 0;
  padding: var(--zy-sp-3);
}

.bim-collab-inline-viewer__head {
  align-items: flex-start;
  display: flex;
  gap: var(--zy-sp-3);
  justify-content: space-between;
  min-width: 0;
}

.bim-collab-inline-viewer__head > div:first-child {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.bim-collab-inline-viewer__head span {
  color: var(--bim-accent);
  font-size: var(--zy-fs-xs);
  font-weight: var(--zy-fw-semi);
}

.bim-collab-inline-viewer__head h3 {
  color: var(--bim-text);
  font-size: var(--zy-fs-lg);
  margin: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.bim-collab-inline-viewer__head p {
  color: var(--bim-muted);
  font-size: var(--zy-fs-xs);
  margin: 0;
}

.bim-collab-inline-viewer__head > div:last-child {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: var(--zy-sp-2);
  justify-content: flex-end;
}

.bim-collab-window-card {
  display: grid;
  grid-template-rows: auto minmax(0, 1fr);
  min-height: clamp(980px, 92dvh, 1160px);
  min-width: 0;
  overflow: hidden;
}

.bim-collab-window-card__header {
  align-items: center;
  border-bottom: 1px solid var(--bim-line);
  display: flex;
  gap: var(--zy-sp-3);
  justify-content: space-between;
  min-width: 0;
  padding: var(--zy-sp-3) var(--zy-sp-4);
}

.bim-collab-window-card__header > div {
  display: flex;
  flex-wrap: wrap;
  gap: var(--zy-sp-2);
  min-width: 0;
}

.bim-collab-window-card__header > div:first-child {
  display: grid;
  gap: 2px;
}

.bim-collab-window-card__header strong {
  color: var(--bim-text);
  font-weight: var(--zy-fw-semi);
}

.bim-collab-react-host {
  min-height: 0;
  min-width: 0;
  overflow: hidden;
}

.bim-ready-catalog {
  background: var(--bim-panel);
  border: 1px solid var(--bim-line);
  border-radius: var(--zy-radius-base);
  display: grid;
  gap: var(--zy-sp-4);
  min-width: 0;
  padding: var(--zy-sp-4);
}

.bim-ready-catalog__head,
.bim-ready-project header {
  align-items: flex-start;
  display: flex;
  gap: var(--zy-sp-3);
  justify-content: space-between;
  min-width: 0;
}

.bim-ready-catalog__head > div,
.bim-ready-project header > div {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.bim-ready-catalog__head span,
.bim-ready-project header span {
  color: var(--bim-accent);
  font-size: var(--zy-fs-xs);
  font-weight: var(--zy-fw-semi);
}

.bim-ready-catalog__head h2 {
  color: var(--bim-text);
  font-size: var(--zy-fs-2xl);
  line-height: 1.2;
  margin: 0;
}

.bim-ready-catalog__head p,
.bim-ready-project header em,
.bim-ready-model em {
  color: var(--bim-muted);
  font-size: var(--zy-fs-xs);
  font-style: normal;
  line-height: 1.45;
  margin: 0;
}

.bim-ready-catalog__summary {
  display: grid;
  gap: var(--zy-sp-3);
  grid-template-columns: repeat(3, minmax(0, 1fr));
}

.bim-ready-catalog__summary article {
  background: color-mix(in srgb, var(--zy-blue-50) 52%, var(--bim-panel));
  border: 1px solid color-mix(in srgb, var(--zy-blue-500) 16%, transparent);
  border-radius: 12px;
  display: grid;
  gap: 6px;
  min-height: 76px;
  padding: var(--zy-sp-3);
}

.bim-ready-catalog__summary span {
  color: var(--bim-muted);
  font-size: var(--zy-fs-xs);
}

.bim-ready-catalog__summary strong {
  color: var(--bim-text);
  font-size: var(--zy-fs-xl);
  line-height: 1.15;
}

.bim-ready-catalog__groups {
  display: grid;
  gap: var(--zy-sp-3);
}

.bim-ready-project {
  border: 1px solid var(--bim-line);
  border-radius: 12px;
  display: grid;
  gap: var(--zy-sp-3);
  padding: var(--zy-sp-3);
}

.bim-ready-project header strong {
  color: var(--bim-text);
  font-size: var(--zy-fs-lg);
  line-height: 1.25;
}

.bim-ready-project__models {
  display: grid;
  gap: 8px;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
}

.bim-ready-model {
  background: color-mix(in srgb, var(--bim-bg) 42%, var(--bim-panel));
  border: 1px solid var(--bim-line);
  border-radius: 10px;
  color: var(--bim-text);
  cursor: pointer;
  display: grid;
  gap: 6px;
  min-height: 104px;
  padding: 12px;
  text-align: left;
}

.bim-ready-model:hover,
.bim-ready-model:focus-visible {
  border-color: color-mix(in srgb, var(--zy-blue-500) 42%, transparent);
  box-shadow: var(--zy-shadow-sm);
  outline: none;
}

.bim-ready-model span {
  align-self: start;
  background: color-mix(in srgb, var(--zy-blue-500) 10%, var(--bim-panel));
  border-radius: 999px;
  color: var(--bim-accent);
  font-size: var(--zy-fs-xs);
  font-weight: var(--zy-fw-semi);
  justify-self: start;
  line-height: 1;
  padding: 5px 8px;
}

.bim-ready-model strong {
  color: var(--bim-text);
  font-size: var(--zy-fs-sm);
  line-height: 1.35;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

@media (max-width: 1280px) {
  .bim-collab-window-card {
    min-height: 960px;
  }
}

@media (max-width: 860px) {
  .bim-collab-hero,
  .bim-collab-window-card__header {
    display: grid;
  }

  .bim-collab-hero__actions {
    justify-content: flex-start;
  }

  .bim-ready-catalog__head,
  .bim-ready-project header {
    display: grid;
  }

  .bim-ready-catalog__summary,
  .bim-ready-project__models {
    grid-template-columns: 1fr;
  }

  .bim-collab-page {
    padding: var(--zy-sp-3);
  }
}
</style>

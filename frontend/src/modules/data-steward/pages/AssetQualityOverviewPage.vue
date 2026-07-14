<template>
  <section class="mvp-page quality-page">
    <div class="mvp-page__header">
      <div>
        <h1>数据质量</h1>
        <p>一期资产治理体检</p>
      </div>
      <div class="mvp-page__actions">
        <el-segmented v-model="sourceFilter" :options="sourceOptions" @change="loadPage" />
        <el-button :icon="Refresh" @click="loadPage">刷新</el-button>
      </div>
    </div>

    <section class="mvp-dashboard">
      <article v-for="item in cards" :key="item.label" class="mvp-stat mvp-stat--large">
        <span>{{ item.label }}</span>
        <strong>{{ item.value }}</strong>
        <em>{{ item.unit }}</em>
      </article>
    </section>

    <section v-if="isSuperAdmin" class="quality-panel reconciliation-panel">
      <div class="reconciliation-panel__heading">
        <div>
          <span class="reconciliation-panel__eyebrow">仅超级管理员</span>
          <h2>历史台账治理</h2>
          <p>先生成可复核草案，只记录匹配建议和业务引用；本页不会替换路径或退役历史台账。</p>
        </div>
        <div class="reconciliation-panel__actions">
          <el-select
            v-model="selectedProjectId"
            filterable
            placeholder="选择待治理项目"
            class="reconciliation-project-select"
            @change="handleGovernanceProjectChange"
          >
            <el-option
              v-for="project in governanceProjects"
              :key="project.projectId"
              :label="`${project.projectCode} · ${project.projectName}（待核 ${formatCount(project.missingCandidateCount)}）`"
              :value="project.projectId"
            />
          </el-select>
          <el-button :loading="governancePreviewLoading" :disabled="!selectedProjectId" @click="previewGovernance">
            预览草案
          </el-button>
          <el-button
            type="primary"
            :loading="governanceCreateLoading"
            :disabled="!governancePreview?.m3y2Eligible"
            @click="createGovernanceBatch"
          >
            生成治理草案
          </el-button>
          <el-button :icon="Refresh" :loading="governanceLoading" @click="refreshGovernance">刷新</el-button>
        </div>
      </div>

      <el-alert
        v-if="governancePreview && !governancePreview.m3y2Eligible"
        title="该项目尚未通过完整扫描门禁，只能先补齐巡检证据。"
        type="warning"
        :closable="false"
        show-icon
      />

      <div v-if="governanceSummary" class="reconciliation-summary">
        <div>
          <span>待治理记录</span>
          <strong>{{ formatCount(governanceSummary.totalCount) }}</strong>
        </div>
        <div>
          <span>唯一候选</span>
          <strong>{{ formatCount(governanceSummary.uniqueCount) }}</strong>
        </div>
        <div>
          <span>歧义候选</span>
          <strong>{{ formatCount(governanceSummary.ambiguousCount) }}</strong>
        </div>
        <div>
          <span>无匹配</span>
          <strong>{{ formatCount(governanceSummary.noMatchCount) }}</strong>
        </div>
        <div class="reconciliation-summary__blocked">
          <span>业务引用阻塞</span>
          <strong>{{ formatCount(governanceSummary.blockedCount) }}</strong>
        </div>
      </div>

      <div v-if="governanceBatches.length" class="reconciliation-toolbar">
        <div class="reconciliation-toolbar__group">
          <span>治理草案</span>
          <el-select v-model="selectedBatchId" class="reconciliation-batch-select" @change="handleBatchChange">
            <el-option
              v-for="batch in governanceBatches"
              :key="batch.batchId"
              :label="`#${batch.batchId} · ${batchStatusLabel(batch.status)} · ${formatDate(batch.createdAt)}`"
              :value="batch.batchId"
            />
          </el-select>
          <el-tag v-if="selectedBatch" :type="batchStatusTag(selectedBatch.status)">
            {{ batchStatusLabel(selectedBatch.status) }}
          </el-tag>
        </div>
        <el-popconfirm
          v-if="selectedBatch && selectedBatch.status !== 'CANCELED'"
          title="取消后保留草案和审计记录，但不能继续复核。确认取消吗？"
          width="280"
          @confirm="cancelGovernanceBatch"
        >
          <template #reference>
            <el-button text type="danger">取消草案</el-button>
          </template>
        </el-popconfirm>
      </div>

      <template v-if="selectedBatch">
        <div class="reconciliation-filters">
          <el-select v-model="governanceFilters.matchStatus" clearable placeholder="全部匹配状态" @change="resetGovernancePage">
            <el-option label="唯一候选" value="UNIQUE" />
            <el-option label="歧义候选" value="AMBIGUOUS" />
            <el-option label="无匹配" value="NO_MATCH" />
          </el-select>
          <el-select v-model="governanceFilters.reviewStatus" clearable placeholder="全部复核状态" @change="resetGovernancePage">
            <el-option label="待复核" value="PENDING" />
            <el-option label="已标记不处理" value="REJECTED" />
            <el-option label="业务引用阻塞" value="BLOCKED" />
          </el-select>
          <el-checkbox v-model="governanceFilters.blockedOnly" @change="resetGovernancePage">仅看业务引用阻塞</el-checkbox>
        </div>

        <el-table
          v-loading="governanceItemsLoading"
          :data="governanceItems"
          class="master-table"
          empty-text="当前筛选条件下暂无治理条目"
        >
          <el-table-column label="历史记录" min-width="260">
            <template #default="{ row }">
              <div class="reconciliation-file-cell">
                <strong>{{ row.sourceFileName }}</strong>
                <span>{{ formatBytes(row.sourceSizeBytes) }} · 文件 ID {{ row.sourceFileId }}</span>
                <small v-if="row.sourcePathHint">{{ row.sourcePathHint }}</small>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="匹配判断" width="120">
            <template #default="{ row }">
              <el-tag :type="matchStatusTag(row.matchStatus)">{{ matchStatusLabel(row.matchStatus) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="候选当前记录" min-width="220">
            <template #default="{ row }">
              <div v-if="row.candidateFileId" class="reconciliation-file-cell">
                <strong>{{ row.candidateFileName }}</strong>
                <span>文件 ID {{ row.candidateFileId }}</span>
              </div>
              <el-popover v-else-if="row.candidateCount > 0" placement="top" width="320" trigger="click">
                <template #reference>
                  <el-button text>{{ row.candidateCount }} 个候选，点击查看 ID</el-button>
                </template>
                <div class="candidate-id-list">{{ row.candidateFileIds.join('、') }}</div>
              </el-popover>
              <span v-else class="quality-muted">未找到当前记录</span>
            </template>
          </el-table-column>
          <el-table-column label="业务引用" min-width="210">
            <template #default="{ row }">
              <div v-if="row.blockCode" class="reference-tags">
                <el-tag v-if="row.ownershipReferenceCount" type="danger">归属 {{ row.ownershipReferenceCount }}</el-tag>
                <el-tag v-if="row.deliveryReferenceCount" type="danger">交付 {{ row.deliveryReferenceCount }}</el-tag>
                <el-tag v-if="row.modelReferenceCount" type="danger">模型 {{ row.modelReferenceCount }}</el-tag>
                <el-tag v-if="row.activeObjectVersionCount" type="danger">对象版本 {{ row.activeObjectVersionCount }}</el-tag>
              </div>
              <span v-else class="quality-muted">无业务引用</span>
            </template>
          </el-table-column>
          <el-table-column label="复核状态" width="140">
            <template #default="{ row }">
              <el-tag :type="reviewStatusTag(row.reviewStatus)">{{ reviewStatusLabel(row.reviewStatus) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="150" fixed="right">
            <template #default="{ row }">
              <el-button
                v-if="row.reviewStatus !== 'REJECTED'"
                text
                type="danger"
                :disabled="selectedBatch?.status === 'CANCELED'"
                @click="reviewGovernanceItem(row, 'REJECTED')"
              >
                标记不处理
              </el-button>
              <el-button
                v-else
                text
                :disabled="Boolean(row.blockCode) || selectedBatch?.status === 'CANCELED'"
                @click="reviewGovernanceItem(row, 'PENDING')"
              >
                恢复待复核
              </el-button>
            </template>
          </el-table-column>
        </el-table>

        <div class="reconciliation-pagination">
          <span>共 {{ formatCount(governanceItemsTotal) }} 条</span>
          <el-pagination
            v-model:current-page="governancePageNo"
            v-model:page-size="governancePageSize"
            layout="sizes, prev, pager, next"
            :page-sizes="[20, 50, 100]"
            :total="governanceItemsTotal"
            @current-change="loadGovernanceItems"
            @size-change="resetGovernancePage"
          />
        </div>
      </template>

      <el-empty
        v-else-if="selectedProjectId && !governanceLoading"
        :image-size="72"
        description="该项目尚未生成治理草案，可先执行只读预览。"
      />
    </section>

    <section class="quality-grid">
      <div class="quality-panel">
        <div class="quality-panel__header">
          <h2>体检项</h2>
          <span>{{ formatDate(overview?.latestAssetUpdatedAt) }}</span>
        </div>
        <el-table v-loading="loading" :data="overview?.metrics ?? []" class="master-table" empty-text="暂无体检结果">
          <el-table-column label="项目" min-width="160">
            <template #default="{ row }">
              <strong>{{ row.label }}</strong>
            </template>
          </el-table-column>
          <el-table-column label="级别" width="90">
            <template #default="{ row }">
              <el-tag :type="severityTag(row.severity)">{{ severityLabel(row.severity) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="数量" width="110" align="right">
            <template #default="{ row }">{{ formatCount(row.count) }}</template>
          </el-table-column>
          <el-table-column prop="description" label="说明" min-width="260" show-overflow-tooltip />
          <el-table-column label="操作" width="110" fixed="right">
            <template #default="{ row }">
              <el-button text :disabled="row.count <= 0" @click="openMetric(row.code)">治理</el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div class="quality-panel">
        <div class="quality-panel__header">
          <h2>风险项目</h2>
          <span>按风险信号排序</span>
        </div>
        <el-table
          v-loading="loading"
          :data="overview?.topRiskProjects ?? []"
          class="master-table"
          empty-text="暂无风险项目"
        >
          <el-table-column label="项目" min-width="220">
            <template #default="{ row }">
              <div class="quality-project-cell">
                <strong>{{ row.projectCode }}</strong>
                <span>{{ row.projectName }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="总风险" width="96" align="right">
            <template #default="{ row }">{{ formatCount(row.totalRiskCount) }}</template>
          </el-table-column>
          <el-table-column label="缺 checksum" width="120" align="right">
            <template #default="{ row }">{{ formatCount(row.missingChecksumCount) }}</template>
          </el-table-column>
          <el-table-column label="专业待完善" width="120" align="right">
            <template #default="{ row }">{{ formatCount(row.missingDisciplineCount) }}</template>
          </el-table-column>
          <el-table-column label="零大小" width="90" align="right">
            <template #default="{ row }">{{ formatCount(row.zeroSizeFileCount) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="250" fixed="right">
            <template #default="{ row }">
              <el-button
                v-if="row.missingChecksumCount > 0"
                text
                @click="openProjectIssue(row.projectId, 'MISSING_CHECKSUM')"
              >
                补 checksum
              </el-button>
              <el-button
                v-if="row.missingDisciplineCount > 0"
                text
                @click="openProjectIssue(row.projectId, 'MISSING_DISCIPLINE')"
              >
                完善专业
              </el-button>
              <el-button
                v-if="row.zeroSizeFileCount > 0"
                text
                @click="openProjectIssue(row.projectId, 'ZERO_SIZE_FILE')"
              >
                查零大小
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </section>

    <section class="quality-panel">
      <div class="quality-panel__header">
        <h2>最近治理事件</h2>
        <span>{{ formatDate(overview?.latestEventAt) }}</span>
      </div>
      <el-table v-loading="loading" :data="overview?.recentEvents ?? []" class="master-table" empty-text="暂无治理事件">
        <el-table-column prop="id" label="事件ID" width="100" />
        <el-table-column prop="eventType" label="类型" width="110" />
        <el-table-column prop="actionCode" label="动作" width="150" show-overflow-tooltip />
        <el-table-column prop="summary" label="摘要" min-width="360" show-overflow-tooltip />
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ formatDate(row.createdAt) }}</template>
        </el-table-column>
      </el-table>
    </section>
  </section>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Refresh } from '@element-plus/icons-vue';

import {
  cancelReconciliationGovernanceBatch,
  createReconciliationGovernanceBatch,
  fetchAssetQualityOverview,
  fetchReconciliationGovernanceBatches,
  fetchReconciliationGovernanceItems,
  fetchStorageReconciliationOverview,
  previewReconciliationGovernance,
  reviewReconciliationGovernanceItem,
  type AssetQualityOverview,
  type ReconciliationGovernanceBatch,
  type ReconciliationGovernanceItem,
  type ReconciliationGovernancePreview,
  type StorageReconciliationOverview
} from '@/modules/data-steward/api/dataSteward';
import { useAuthStore } from '@/stores/auth';

const router = useRouter();
const authStore = useAuthStore();
const loading = ref(false);
const sourceFilter = ref('REAL_NAS');
const overview = ref<AssetQualityOverview | null>(null);
const governanceLoading = ref(false);
const governancePreviewLoading = ref(false);
const governanceCreateLoading = ref(false);
const governanceItemsLoading = ref(false);
const reconciliationOverview = ref<StorageReconciliationOverview | null>(null);
const governancePreview = ref<ReconciliationGovernancePreview | null>(null);
const governanceBatches = ref<ReconciliationGovernanceBatch[]>([]);
const selectedProjectId = ref<number | null>(null);
const selectedBatchId = ref<number | null>(null);
const governanceItems = ref<ReconciliationGovernanceItem[]>([]);
const governanceItemsTotal = ref(0);
const governancePageNo = ref(1);
const governancePageSize = ref(20);
const governanceFilters = reactive({
  matchStatus: '',
  reviewStatus: '',
  blockedOnly: false
});
const sourceOptions = [
  { label: '真实NAS', value: 'REAL_NAS' },
  { label: '全部', value: 'ALL' }
];
const isSuperAdmin = computed(() => authStore.currentUser?.username?.toLowerCase() === 'admin');
const governanceProjects = computed(() => [...(reconciliationOverview.value?.projects ?? [])]
  .sort((left, right) => right.missingCandidateCount - left.missingCandidateCount));
const selectedBatch = computed(() => governanceBatches.value.find(
  (batch) => batch.batchId === selectedBatchId.value
) ?? null);
const governanceSummary = computed(() => selectedBatch.value ?? governancePreview.value);

const cards = computed(() => {
  const item = overview.value;
  return [
    { label: '风险信号', value: formatCount(item?.riskSignalCount), unit: '项' },
    { label: '待审核', value: formatCount(item?.pendingReviewCount), unit: '条' },
    { label: '失败扫描', value: formatCount(item?.failedScanCount), unit: '条' },
    { label: '缺 checksum', value: formatCount(item?.missingChecksumCount), unit: '份' },
    { label: '非标准待治理', value: formatCount(item?.nonstandardPendingCount), unit: '个' },
    { label: '最近事件', value: formatDate(item?.latestEventAt), unit: '时间' }
  ];
});

loadPage();

async function loadPage() {
  loading.value = true;
  try {
    const assetSource = sourceFilter.value === 'REAL_NAS' ? 'NAS_REAL*' : undefined;
    overview.value = await fetchAssetQualityOverview(undefined, assetSource);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '数据质量体检加载失败');
  } finally {
    loading.value = false;
  }
  if (isSuperAdmin.value) {
    await loadGovernanceProjects();
  }
}

async function loadGovernanceProjects() {
  governanceLoading.value = true;
  try {
    reconciliationOverview.value = await fetchStorageReconciliationOverview();
    const projects = governanceProjects.value;
    if (!projects.length) {
      selectedProjectId.value = null;
      governanceBatches.value = [];
      return;
    }
    const selectedStillExists = projects.some((project) => project.projectId === selectedProjectId.value);
    if (!selectedStillExists) {
      const currentProjectId = authStore.currentProjectId;
      selectedProjectId.value = projects.find((project) => project.projectId === currentProjectId)?.projectId
        ?? projects.find((project) => project.missingCandidateCount > 0)?.projectId
        ?? projects[0].projectId;
    }
    await loadGovernanceBatches();
  } catch (error) {
    ElMessage.error(errorMessage(error, '历史台账治理项目加载失败'));
  } finally {
    governanceLoading.value = false;
  }
}

async function handleGovernanceProjectChange() {
  governancePreview.value = null;
  selectedBatchId.value = null;
  governancePageNo.value = 1;
  governanceItems.value = [];
  governanceItemsTotal.value = 0;
  await loadGovernanceBatches();
}

async function loadGovernanceBatches(preferredBatchId?: number) {
  if (!selectedProjectId.value) return;
  governanceLoading.value = true;
  try {
    governanceBatches.value = await fetchReconciliationGovernanceBatches(selectedProjectId.value);
    const nextBatchId = preferredBatchId
      ?? (governanceBatches.value.some((batch) => batch.batchId === selectedBatchId.value)
        ? selectedBatchId.value
        : governanceBatches.value[0]?.batchId)
      ?? null;
    selectedBatchId.value = nextBatchId;
    if (nextBatchId) {
      await loadGovernanceItems();
    } else {
      governanceItems.value = [];
      governanceItemsTotal.value = 0;
    }
  } catch (error) {
    ElMessage.error(errorMessage(error, '治理草案列表加载失败'));
  } finally {
    governanceLoading.value = false;
  }
}

async function handleBatchChange() {
  governancePageNo.value = 1;
  await loadGovernanceItems();
}

async function loadGovernanceItems() {
  if (!selectedBatchId.value) return;
  governanceItemsLoading.value = true;
  try {
    const page = await fetchReconciliationGovernanceItems(selectedBatchId.value, {
      matchStatus: governanceFilters.matchStatus || undefined,
      reviewStatus: governanceFilters.reviewStatus || undefined,
      blockedOnly: governanceFilters.blockedOnly || undefined,
      pageNo: governancePageNo.value,
      pageSize: governancePageSize.value
    });
    governanceItems.value = page.items;
    governanceItemsTotal.value = page.total;
  } catch (error) {
    ElMessage.error(errorMessage(error, '治理条目加载失败'));
  } finally {
    governanceItemsLoading.value = false;
  }
}

async function resetGovernancePage() {
  governancePageNo.value = 1;
  await loadGovernanceItems();
}

async function previewGovernance() {
  if (!selectedProjectId.value) return;
  governancePreviewLoading.value = true;
  try {
    governancePreview.value = await previewReconciliationGovernance(selectedProjectId.value);
    ElMessage.success('只读预览完成，尚未生成或修改任何台账。');
  } catch (error) {
    ElMessage.error(errorMessage(error, '治理草案预览失败'));
  } finally {
    governancePreviewLoading.value = false;
  }
}

async function createGovernanceBatch() {
  if (!selectedProjectId.value || !governancePreview.value?.m3y2Eligible) return;
  try {
    await ElMessageBox.confirm(
      '将当前扫描证据保存为可复核草案。该操作不会替换路径、退役台账或改动 NAS 文件。',
      '生成治理草案',
      { confirmButtonText: '确认生成', cancelButtonText: '取消', type: 'warning' }
    );
  } catch {
    return;
  }
  governanceCreateLoading.value = true;
  try {
    const batch = await createReconciliationGovernanceBatch(selectedProjectId.value);
    await loadGovernanceBatches(batch.batchId);
    ElMessage.success(`治理草案 #${batch.batchId} 已就绪`);
  } catch (error) {
    ElMessage.error(errorMessage(error, '治理草案生成失败'));
  } finally {
    governanceCreateLoading.value = false;
  }
}

async function reviewGovernanceItem(
  item: ReconciliationGovernanceItem,
  reviewStatus: 'PENDING' | 'REJECTED'
) {
  const action = reviewStatus === 'REJECTED' ? '标记不处理' : '恢复待复核';
  try {
    await ElMessageBox.confirm(
      `${action}“${item.sourceFileName}”？此操作只更新草案复核状态。`,
      action,
      { confirmButtonText: '确认', cancelButtonText: '取消', type: 'warning' }
    );
  } catch {
    return;
  }
  try {
    await reviewReconciliationGovernanceItem(item.batchId, item.itemId, {
      reviewStatus,
      rowVersion: item.rowVersion
    });
    await loadGovernanceItems();
    await loadGovernanceBatches(item.batchId);
    ElMessage.success(`${action}完成`);
  } catch (error) {
    ElMessage.error(errorMessage(error, `${action}失败`));
  }
}

async function cancelGovernanceBatch() {
  if (!selectedBatchId.value) return;
  try {
    const batch = await cancelReconciliationGovernanceBatch(selectedBatchId.value);
    await loadGovernanceBatches(batch.batchId);
    ElMessage.success('治理草案已取消，记录和审计仍保留。');
  } catch (error) {
    ElMessage.error(errorMessage(error, '取消治理草案失败'));
  }
}

async function refreshGovernance() {
  governancePreview.value = null;
  await loadGovernanceProjects();
}

function openMetric(code: string) {
  if (code === 'FAILED_SCAN') {
    router.push({ name: 'data-steward-scans', query: { status: 'FAILED' } });
    return;
  }
  if (code === 'RUNNING_SCAN') {
    router.push({ name: 'data-steward-scans', query: { status: 'RUNNING' } });
    return;
  }
  if (code === 'PENDING_REVIEW') {
    router.push({ name: 'data-steward-scans', query: { hasPendingReview: 'true' } });
    return;
  }
  if (code === 'NONSTANDARD_PENDING') {
    router.push({ name: 'data-steward-nonstandard-directories', query: { governanceStatus: 'PENDING_AGENT' } });
    return;
  }
  if (code === 'NONSTANDARD_APPROVED') {
    router.push({ name: 'data-steward-nonstandard-directories', query: { governanceStatus: 'APPROVED_FOR_IMPORT' } });
    return;
  }

  const projectId = firstProjectIdForIssue(code);
  if (projectId) {
    openProjectIssue(projectId, code);
    return;
  }
  ElMessage.info('请先从风险项目列表进入具体项目');
}

function openProjectIssue(projectId: number, qualityIssue: string) {
  router.push({
    name: 'data-steward-asset-detail',
    params: { projectId },
    query: { qualityIssue }
  });
}

function firstProjectIdForIssue(code: string) {
  const projects = overview.value?.topRiskProjects ?? [];
  const matched = projects.find((item) => issueCount(item, code) > 0);
  return matched?.projectId;
}

function issueCount(project: AssetQualityOverview['topRiskProjects'][number], code: string) {
  const map: Record<string, number> = {
    MISSING_CHECKSUM: project.missingChecksumCount,
    MISSING_CONFIDENCE: project.missingConfidenceCount,
    MISSING_DISCIPLINE: project.missingDisciplineCount,
    MISSING_VERSION: project.missingVersionCount,
    MISSING_STORAGE_PATH: project.missingStoragePathCount,
    ZERO_SIZE_FILE: project.zeroSizeFileCount,
    PENDING_REVIEW: project.pendingReviewCount,
    FAILED_SCAN: project.failedScanCount
  };
  return map[code] ?? 0;
}

function formatCount(value: number | null | undefined) {
  return Number(value ?? 0).toLocaleString('zh-CN');
}

function formatDate(value: string | null | undefined) {
  if (!value) return '-';
  return new Intl.DateTimeFormat('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit'
  }).format(new Date(value));
}

function formatBytes(value: number | null | undefined) {
  const bytes = Number(value ?? 0);
  if (bytes < 1024) return `${bytes} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let size = bytes / 1024;
  let unitIndex = 0;
  while (size >= 1024 && unitIndex < units.length - 1) {
    size /= 1024;
    unitIndex += 1;
  }
  return `${size.toFixed(size >= 10 ? 1 : 2)} ${units[unitIndex]}`;
}

function matchStatusLabel(value: ReconciliationGovernanceItem['matchStatus']) {
  return { UNIQUE: '唯一候选', AMBIGUOUS: '歧义候选', NO_MATCH: '无匹配' }[value] ?? value;
}

function matchStatusTag(value: ReconciliationGovernanceItem['matchStatus']) {
  const tags: Record<ReconciliationGovernanceItem['matchStatus'], 'success' | 'warning' | 'info'> = {
    UNIQUE: 'success',
    AMBIGUOUS: 'warning',
    NO_MATCH: 'info'
  };
  return tags[value];
}

function reviewStatusLabel(value: ReconciliationGovernanceItem['reviewStatus']) {
  return { PENDING: '待复核', REJECTED: '不处理', BLOCKED: '引用阻塞' }[value] ?? value;
}

function reviewStatusTag(value: ReconciliationGovernanceItem['reviewStatus']) {
  const tags: Record<ReconciliationGovernanceItem['reviewStatus'], 'warning' | 'info' | 'danger'> = {
    PENDING: 'warning',
    REJECTED: 'info',
    BLOCKED: 'danger'
  };
  return tags[value];
}

function batchStatusLabel(value: ReconciliationGovernanceBatch['status']) {
  return { DRAFT: '待复核', REVIEWING: '复核中', CANCELED: '已取消' }[value] ?? value;
}

function batchStatusTag(value: ReconciliationGovernanceBatch['status']) {
  const tags: Record<ReconciliationGovernanceBatch['status'], 'warning' | 'success' | 'info'> = {
    DRAFT: 'warning',
    REVIEWING: 'success',
    CANCELED: 'info'
  };
  return tags[value];
}

function errorMessage(error: unknown, fallback: string) {
  if (typeof error === 'object' && error !== null && 'response' in error) {
    const response = (error as { response?: { data?: { message?: string } } }).response;
    if (response?.data?.message) return response.data.message;
  }
  return error instanceof Error && error.message ? error.message : fallback;
}

function severityLabel(value: string) {
  const labels: Record<string, string> = {
    HIGH: '高',
    MEDIUM: '中',
    LOW: '低',
    INFO: '提示'
  };
  return labels[value] ?? value;
}

function severityTag(value: string) {
  const tags: Record<string, 'danger' | 'warning' | 'info' | 'success'> = {
    HIGH: 'danger',
    MEDIUM: 'warning',
    LOW: 'info',
    INFO: 'success'
  };
  return tags[value] ?? 'info';
}
</script>

<style scoped>
.quality-page {
  min-width: 0;
}

.quality-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 18px;
}

.quality-panel {
  min-width: 0;
  display: grid;
  gap: 12px;
}

.quality-panel__header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
}

.quality-panel__header h2 {
  margin: 0;
  font-size: 18px;
}

.quality-panel__header span {
  color: var(--zy-muted);
  font-size: 13px;
}

.reconciliation-panel {
  gap: 18px;
  padding: 18px;
  border: 1px solid var(--zy-border);
  border-radius: 8px;
  background: var(--zy-surface);
}

.reconciliation-panel__heading,
.reconciliation-toolbar,
.reconciliation-pagination {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}

.reconciliation-panel__heading h2 {
  margin: 4px 0 6px;
  font-size: 20px;
}

.reconciliation-panel__heading p {
  max-width: 680px;
  margin: 0;
  color: var(--zy-muted);
  line-height: 1.6;
}

.reconciliation-panel__eyebrow {
  color: var(--zy-primary);
  font-size: 12px;
  font-weight: 700;
}

.reconciliation-panel__actions,
.reconciliation-toolbar__group,
.reconciliation-filters,
.reference-tags {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.reconciliation-project-select {
  width: min(360px, 38vw);
}

.reconciliation-batch-select {
  width: min(320px, 34vw);
}

.reconciliation-summary {
  display: grid;
  grid-template-columns: repeat(5, minmax(120px, 1fr));
  gap: 10px;
}

.reconciliation-summary > div {
  min-width: 0;
  padding: 14px 16px;
  border: 1px solid var(--zy-border);
  border-radius: 6px;
  background: var(--zy-surface-soft);
}

.reconciliation-summary span,
.reconciliation-summary strong {
  display: block;
}

.reconciliation-summary span {
  color: var(--zy-muted);
  font-size: 13px;
}

.reconciliation-summary strong {
  margin-top: 7px;
  font-size: 24px;
}

.reconciliation-summary__blocked strong {
  color: var(--el-color-danger);
}

.reconciliation-filters > .el-select {
  width: 180px;
}

.reconciliation-file-cell {
  min-width: 0;
  display: grid;
  gap: 4px;
}

.reconciliation-file-cell strong,
.reconciliation-file-cell span,
.reconciliation-file-cell small {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.reconciliation-file-cell span,
.reconciliation-file-cell small,
.quality-muted {
  color: var(--zy-muted);
  font-size: 12px;
}

.candidate-id-list {
  max-height: 180px;
  overflow: auto;
  color: var(--zy-text-secondary);
  line-height: 1.7;
  word-break: break-all;
}

.reconciliation-pagination > span {
  color: var(--zy-muted);
  font-size: 13px;
}

.quality-project-cell {
  min-width: 0;
  display: grid;
  gap: 4px;
}

.quality-project-cell strong,
.quality-project-cell span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.quality-project-cell span {
  color: var(--zy-muted);
}

@media (max-width: 1180px) {
  .quality-grid {
    grid-template-columns: 1fr;
  }

  .reconciliation-panel__heading {
    align-items: flex-start;
    flex-direction: column;
  }

  .reconciliation-summary {
    grid-template-columns: repeat(3, minmax(120px, 1fr));
  }
}

@media (max-width: 760px) {
  .reconciliation-panel__actions,
  .reconciliation-project-select,
  .reconciliation-batch-select {
    width: 100%;
  }

  .reconciliation-summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .reconciliation-toolbar,
  .reconciliation-pagination {
    align-items: flex-start;
    flex-direction: column;
  }
}
</style>

<template>
  <section class="mvp-page project-management-page">
    <header class="project-management-topbar">
      <div>
        <h1>项目管理</h1>
        <p>查看真实项目、经营属性和收藏状态；项目工作进入工作台继续处理。</p>
      </div>
      <div class="project-management-search">
        <el-input
          v-model.trim="keyword"
          clearable
          placeholder="搜索项目名称 / 编码 / 负责人"
          @keyup.enter="loadProjects"
          @clear="loadProjects"
        >
          <template #prefix>
            <el-icon><Search /></el-icon>
          </template>
        </el-input>
        <el-button :icon="Refresh" @click="loadProjects">刷新</el-button>
      </div>
    </header>

    <section class="project-management-kpis" aria-label="项目管理摘要">
      <article>
        <span>可管理项目</span>
        <strong>{{ formatCount(filteredProjects.length) }}</strong>
        <em>当前账号可访问</em>
      </article>
      <article>
        <span>已收藏</span>
        <strong>{{ formatCount(favoriteCount) }}</strong>
        <em>会出现在左侧“我的项目”</em>
      </article>
      <article>
        <span>总预算</span>
        <strong>{{ formatMoney(totalBudget) }}</strong>
        <em>来自项目属性</em>
      </article>
      <article>
        <span>平均进度</span>
        <strong>{{ averageProgress }}%</strong>
        <em>按主数据与交付状态估算</em>
      </article>
    </section>

    <section class="project-management-workbench" aria-label="项目管理工作台">
      <main class="project-management-board">
        <div class="project-management-board__toolbar">
          <div>
            <strong>项目清单</strong>
            <span>选择项目后，右侧维护项目属性；双击卡片可进入项目工作台。</span>
          </div>
          <div class="project-management-filters" aria-label="项目筛选">
            <el-button @click="openFeishuImportDialog">飞书导入</el-button>
            <el-segmented v-model="favoriteFilter" :options="favoriteOptions" />
            <el-select v-model="sourceFilter" placeholder="项目类型">
              <el-option label="全部项目" value="ALL" />
              <el-option label="真实 NAS 项目" value="REAL_NAS" />
              <el-option label="手工/API 项目" value="MANUAL" />
              <el-option label="样例/模板" value="SAMPLE_TEMPLATE" />
            </el-select>
            <el-select v-model="stageFilter" placeholder="项目阶段">
              <el-option label="全部阶段" value="ALL" />
              <el-option label="资产接入" value="ASSET" />
              <el-option label="工程主数据" value="MASTER_DATA" />
              <el-option label="交付闭环" value="DELIVERY" />
            </el-select>
          </div>
        </div>

        <section v-loading="loading" class="project-card-grid" aria-label="项目卡片">
          <article
            v-for="project in pagedProjects"
            :key="project.projectId"
            class="project-card"
            :class="{ 'is-active': activeProject?.projectId === project.projectId }"
            tabindex="0"
            @click="selectProject(project)"
            @dblclick="openProject(project)"
            @keyup.enter="openProject(project)"
          >
            <div
              class="project-card__cover"
              :style="{ backgroundImage: `url(${projectCoverImage})` }"
            >
              <button
                class="project-card__favorite"
                type="button"
                :aria-label="project.favorite ? '取消收藏项目' : '收藏项目'"
                @click.stop="toggleFavorite(project)"
              >
                <el-icon><StarFilled v-if="project.favorite" /><Star v-else /></el-icon>
              </button>
              <strong>{{ project.name }}</strong>
              <span>{{ project.code }}</span>
            </div>
            <div class="project-card__body">
              <div class="project-card__tags">
                <el-tag size="small" :type="isRealNasProject(project) ? 'success' : 'info'">
                  {{ projectSourceText(project) }}
                </el-tag>
                <el-tag size="small" effect="plain">{{ governanceStage(project).label }}</el-tag>
              </div>
              <dl class="project-card__metrics">
                <div>
                  <dt>预算</dt>
                  <dd>{{ formatMoney(project.businessProfile?.budgetAmount) }}</dd>
                </div>
                <div>
                  <dt>回款</dt>
                  <dd>{{ paymentProgressText(project) }}</dd>
                </div>
                <div>
                  <dt>计划交付</dt>
                  <dd>{{ formatDateOnly(project.businessProfile?.plannedDeliveryDate) }}</dd>
                </div>
                <div>
                  <dt>成员</dt>
                  <dd>{{ formatCount(project.membersSummary?.memberCount) }}</dd>
                </div>
              </dl>
              <div class="project-card__progress">
                <span>项目进度</span>
                <strong>{{ projectProgress(project) }}%</strong>
                <div><i :style="{ width: `${projectProgress(project)}%` }"></i></div>
              </div>
            </div>
          </article>

          <el-empty
            v-if="!loading && !pagedProjects.length"
            class="project-management-empty"
            description="当前筛选下没有项目"
          />
        </section>

        <div class="project-management-pagination">
          <el-pagination
            v-model:current-page="pageNo"
            v-model:page-size="pageSize"
            :page-sizes="[6, 9, 12, 24]"
            :total="filteredProjects.length"
            background
            layout="total, sizes, prev, pager, next"
          />
        </div>
      </main>

      <aside class="project-management-rail" aria-label="项目属性">
        <section v-if="activeProject" class="project-detail-card">
          <div
            class="project-detail-card__cover"
            :style="{ backgroundImage: `url(${projectCoverImage})` }"
          >
            <button
              class="project-card__favorite"
              type="button"
              :aria-label="activeProject.favorite ? '取消收藏项目' : '收藏项目'"
              @click.stop="toggleFavorite(activeProject)"
            >
              <el-icon><StarFilled v-if="activeProject.favorite" /><Star v-else /></el-icon>
            </button>
            <strong>{{ activeProject.name }}</strong>
            <span>{{ activeProject.code }} · {{ projectSourceText(activeProject) }}</span>
          </div>
          <div class="project-detail-card__body">
            <div class="project-detail-card__actions">
              <el-button type="primary" @click="openProject(activeProject)">进入项目</el-button>
              <el-button @click="openProjectFiles(activeProject)">文件管理</el-button>
              <el-button @click="openBusinessDialog(activeProject)">维护属性</el-button>
            </div>
            <dl class="project-detail-list">
              <div>
                <dt>负责人</dt>
                <dd>{{ activeProject.projectManagerName || '待维护' }}</dd>
              </div>
              <div>
                <dt>预算</dt>
                <dd>{{ formatMoney(activeProject.businessProfile?.budgetAmount) }}</dd>
              </div>
              <div>
                <dt>合同金额</dt>
                <dd>{{ formatMoney(activeProject.businessProfile?.contractAmount) }}</dd>
              </div>
              <div>
                <dt>回款进度</dt>
                <dd>{{ paymentProgressText(activeProject) }}</dd>
              </div>
              <div>
                <dt>计划交付</dt>
                <dd>{{ formatDateOnly(activeProject.businessProfile?.plannedDeliveryDate) }}</dd>
              </div>
              <div>
                <dt>项目文件</dt>
                <dd>{{ formatCount(activeProject.fileCount) }} 份</dd>
              </div>
            </dl>
            <div class="project-detail-progress">
              <span>整体进度</span>
              <strong>{{ projectProgress(activeProject) }}%</strong>
              <div><i :style="{ width: `${projectProgress(activeProject)}%` }"></i></div>
            </div>
          </div>
        </section>

        <section class="project-rail-panel">
          <div class="project-rail-panel__header">
            <strong>我的项目</strong>
            <span>收藏后会出现在左侧列表</span>
          </div>
          <button
            v-for="project in favoriteProjects"
            :key="`favorite-${project.projectId}`"
            type="button"
            class="project-rail-item"
            @click="selectProject(project)"
          >
            <span>{{ project.name }}</span>
            <em>{{ project.code }}</em>
          </button>
          <p v-if="!favoriteProjects.length" class="project-rail-empty">还没有收藏项目。</p>
        </section>
      </aside>
    </section>

    <el-dialog
      v-model="businessDialogVisible"
      :title="businessDialogTitle"
      width="720px"
      destroy-on-close
    >
      <el-alert
        v-if="businessProfile && !businessProfile.editable"
        type="warning"
        show-icon
        :closable="false"
        title="当前账号只有查看权限。项目属性需要项目管理员或超级管理员维护。"
      />
      <el-form v-loading="businessProfileLoading" class="business-form" label-position="top">
        <div class="business-form__grid">
          <el-form-item label="预算">
            <el-input-number v-model="businessForm.budgetAmount" :min="0" :precision="2" :disabled="!businessProfile?.editable" />
          </el-form-item>
          <el-form-item label="合同金额">
            <el-input-number v-model="businessForm.contractAmount" :min="0" :precision="2" :disabled="!businessProfile?.editable" />
          </el-form-item>
          <el-form-item label="已回款">
            <el-input-number v-model="businessForm.receivedAmount" :min="0" :precision="2" :disabled="!businessProfile?.editable" />
          </el-form-item>
          <el-form-item label="合同甲方">
            <el-input v-model="businessForm.contractClientName" maxlength="255" clearable :disabled="!businessProfile?.editable" />
          </el-form-item>
          <el-form-item label="项目进度">
            <el-input-number v-model="businessForm.projectProgressPercent" :min="0" :max="100" :precision="2" :disabled="!businessProfile?.editable" />
          </el-form-item>
          <el-form-item label="飞书回款进度">
            <el-input-number v-model="businessForm.sourcePaymentProgressPercent" :min="0" :max="100" :precision="2" :disabled="!businessProfile?.editable" />
          </el-form-item>
          <el-form-item label="回款状态">
            <el-select v-model="businessForm.paymentStatus" :disabled="!businessProfile?.editable">
              <el-option label="未设置" value="UNSET" />
              <el-option label="未开始" value="NOT_STARTED" />
              <el-option label="部分回款" value="PARTIAL" />
              <el-option label="已完成" value="COMPLETED" />
              <el-option label="逾期" value="OVERDUE" />
            </el-select>
          </el-form-item>
          <el-form-item label="预计回款日期">
            <el-date-picker v-model="businessForm.expectedPaymentDate" type="date" value-format="YYYY-MM-DD" :disabled="!businessProfile?.editable" />
          </el-form-item>
          <el-form-item label="计划交付日期">
            <el-date-picker v-model="businessForm.plannedDeliveryDate" type="date" value-format="YYYY-MM-DD" :disabled="!businessProfile?.editable" />
          </el-form-item>
          <el-form-item label="计划开始日期">
            <el-date-picker v-model="businessForm.plannedStartDate" type="date" value-format="YYYY-MM-DD" :disabled="!businessProfile?.editable" />
          </el-form-item>
          <el-form-item label="实际交付日期">
            <el-date-picker v-model="businessForm.actualDeliveryDate" type="date" value-format="YYYY-MM-DD" :disabled="!businessProfile?.editable" />
          </el-form-item>
          <el-form-item label="飞书记录 ID">
            <el-input v-model="businessForm.feishuRecordId" maxlength="128" clearable :disabled="!businessProfile?.editable" />
          </el-form-item>
        </div>
        <el-form-item label="阶段回款明细">
          <el-input
            v-model="businessForm.stagePaymentSummaryJson"
            type="textarea"
            :rows="2"
            maxlength="4000"
            show-word-limit
            placeholder="可保存飞书中的第一阶段、第二阶段等阶段回款明细，后续会用于自动任务和回款跟踪。"
            :disabled="!businessProfile?.editable"
          />
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="businessForm.businessRemark"
            type="textarea"
            :rows="3"
            maxlength="1000"
            show-word-limit
            :disabled="!businessProfile?.editable"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="businessDialogVisible = false">关闭</el-button>
        <el-button
          type="primary"
          :disabled="!businessProfile?.editable"
          :loading="businessSaving"
          @click="saveBusinessProfile"
        >
          保存项目属性
        </el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="feishuImportVisible"
      title="飞书项目统计表导入预览"
      width="960px"
      destroy-on-close
    >
      <el-alert
        type="info"
        show-icon
        :closable="false"
        title="先预览再导入：平台会用项目编号优先匹配项目，不会自动创建项目，也不会触碰 NAS 或对象存储文件。"
      />
      <section class="feishu-api-sync">
        <div>
          <strong>直接读取飞书多维表格</strong>
          <span>
            {{
              feishuSyncHealth
                ? (feishuSyncHealth.configured ? '飞书 API 已配置，可直接读取表格生成预览。' : `飞书 API ${feishuSyncHealth.status}：${feishuSyncHealth.unavailableReason || '请先配置应用凭证和表格信息'}`)
                : '正在检查飞书 API 配置状态...'
            }}
          </span>
        </div>
        <el-input-number
          v-model="feishuSyncMaxRecords"
          :min="1"
          :max="feishuSyncHealth?.maxRecords || 500"
          :step="50"
          controls-position="right"
        />
        <el-button
          type="primary"
          plain
          :loading="feishuApiLoading"
          :disabled="!feishuSyncHealth?.configured"
          @click="previewFeishuApiSync"
        >
          从飞书读取预览
        </el-button>
      </section>
      <section class="feishu-import-box">
        <label class="feishu-import-file">
          <span>选择飞书导出的 CSV / XLSX</span>
          <input type="file" accept=".csv,.xlsx,text/csv" @change="handleFeishuImportFileChange" />
          <em>{{ feishuImportFile?.name || '未选择文件，也可以在下方粘贴 CSV 文本' }}</em>
        </label>
        <el-input
          v-model="feishuImportText"
          type="textarea"
          :rows="5"
          placeholder="也可以粘贴飞书导出的 CSV 文本。表头建议包含：项目编号、项目名称、合同甲方、合同总额、币种、项目进度、回款进度。"
        />
        <div class="feishu-import-actions">
          <el-button @click="resetFeishuImport">清空</el-button>
          <el-button type="primary" :loading="feishuPreviewLoading" @click="previewFeishuImport">生成导入预览</el-button>
        </div>
      </section>

      <section v-if="feishuImportPreview" class="feishu-preview-summary">
        <article>
          <span>总行数</span>
          <strong>{{ feishuImportPreview.totalCount }}</strong>
        </article>
        <article>
          <span>已匹配</span>
          <strong>{{ feishuImportPreview.matchedCount }}</strong>
        </article>
        <article>
          <span>将更新</span>
          <strong>{{ feishuImportPreview.changedCount }}</strong>
        </article>
        <article>
          <span>未匹配/异常</span>
          <strong>{{ feishuImportPreview.unmatchedCount + feishuImportPreview.invalidCount }}</strong>
        </article>
      </section>

      <el-table
        v-if="feishuImportPreview"
        :data="feishuImportPreview.rows"
        max-height="360"
        size="small"
        class="feishu-preview-table"
      >
        <el-table-column prop="rowNo" label="行" width="64" />
        <el-table-column label="飞书项目" min-width="210">
          <template #default="{ row }">
            <strong>{{ row.projectName || '-' }}</strong>
            <span>{{ row.projectCode || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="平台匹配" min-width="210">
          <template #default="{ row }">
            <strong>{{ row.matchedProjectName || '未匹配' }}</strong>
            <span>{{ row.matchedProjectCode || row.errorMessage || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="动作" width="110">
          <template #default="{ row }">
            <el-tag :type="importActionType(row.action)" size="small">{{ importActionLabel(row.action) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="合同额 / 已回款" min-width="170">
          <template #default="{ row }">
            <span>{{ formatMoney(row.contractAmount, row.currencyCode || 'CNY') }}</span>
            <em>{{ formatMoney(row.receivedAmount, row.currencyCode || 'CNY') }}</em>
          </template>
        </el-table-column>
        <el-table-column label="回款状态" width="120">
          <template #default="{ row }">
            {{ paymentStatusLabel(row.paymentStatus) }}
          </template>
        </el-table-column>
        <el-table-column label="变化字段" min-width="180">
          <template #default="{ row }">
            <span>{{ row.changes?.length ? row.changes.join('、') : row.errorMessage || '无变化' }}</span>
          </template>
        </el-table-column>
      </el-table>

      <template #footer>
        <el-button @click="feishuImportVisible = false">关闭</el-button>
        <el-button
          type="primary"
          :disabled="!feishuImportPreview || !feishuImportPreview.changedCount"
          :loading="feishuApplyLoading"
          @click="applyFeishuImport"
        >
          确认导入 {{ feishuImportPreview?.changedCount || 0 }} 条
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Refresh, Search, Star, StarFilled } from '@element-plus/icons-vue';

import projectCoverImage from '@/assets/ux4/project-cover-reference.png';
import {
  applyProjectBusinessProfileFeishuSync,
  applyProjectBusinessProfileImport,
  fetchAssetProjects,
  fetchProjectBusinessProfileFeishuSyncHealth,
  fetchProjectBusinessProfile,
  previewProjectBusinessProfileFeishuSync,
  previewProjectBusinessProfileImport,
  setAssetProjectFavorite,
  updateProjectBusinessProfile,
  type AssetProject,
  type ProjectBusinessProfile,
  type ProjectBusinessProfileFeishuSyncHealth,
  type ProjectBusinessProfileImportResponse,
  type ProjectBusinessProfilePayload
} from '@/modules/data-steward/api/dataSteward';

const router = useRouter();
const loading = ref(false);
const projects = ref<AssetProject[]>([]);
const keyword = ref('');
const favoriteFilter = ref<'ALL' | 'FAVORITE' | 'UNFAVORITE'>('ALL');
const sourceFilter = ref('ALL');
const stageFilter = ref('ALL');
const pageNo = ref(1);
const pageSize = ref(9);
const activeProjectId = ref<number | null>(null);
const businessDialogVisible = ref(false);
const businessProfileLoading = ref(false);
const businessSaving = ref(false);
const businessProfile = ref<ProjectBusinessProfile | null>(null);
const activeBusinessProject = ref<AssetProject | null>(null);
const businessForm = ref<ProjectBusinessProfilePayload>(defaultBusinessForm());
const feishuImportVisible = ref(false);
const feishuImportText = ref('');
const feishuImportFile = ref<File | null>(null);
const feishuImportPreview = ref<ProjectBusinessProfileImportResponse | null>(null);
const feishuPreviewLoading = ref(false);
const feishuApplyLoading = ref(false);
const feishuApiLoading = ref(false);
const feishuImportSource = ref<'FILE' | 'API'>('FILE');
const feishuSyncHealth = ref<ProjectBusinessProfileFeishuSyncHealth | null>(null);
const feishuSyncMaxRecords = ref(200);

const favoriteOptions = [
  { label: '全部', value: 'ALL' },
  { label: '已收藏', value: 'FAVORITE' },
  { label: '未收藏', value: 'UNFAVORITE' }
];

const filteredProjects = computed(() => projects.value.filter((project) => {
  if (favoriteFilter.value === 'FAVORITE' && !project.favorite) return false;
  if (favoriteFilter.value === 'UNFAVORITE' && project.favorite) return false;
  if (sourceFilter.value !== 'ALL') {
    if (sourceFilter.value === 'REAL_NAS' && !isRealNasProject(project)) return false;
    if (sourceFilter.value !== 'REAL_NAS' && project.projectSource !== sourceFilter.value && project.projectCategory !== sourceFilter.value) return false;
  }
  if (stageFilter.value !== 'ALL' && governanceStage(project).key !== stageFilter.value) return false;
  return true;
}));

const pagedProjects = computed(() => {
  const start = (pageNo.value - 1) * pageSize.value;
  return filteredProjects.value.slice(start, start + pageSize.value);
});

const favoriteCount = computed(() => projects.value.filter((item) => item.favorite).length);
const favoriteProjects = computed(() => projects.value.filter((item) => item.favorite).slice(0, 6));
const activeProject = computed(() => (
  filteredProjects.value.find((item) => item.projectId === activeProjectId.value)
  ?? pagedProjects.value[0]
  ?? filteredProjects.value[0]
  ?? null
));
const totalBudget = computed(() => projects.value.reduce((sum, item) => sum + Number(item.businessProfile?.budgetAmount ?? 0), 0));
const averageProgress = computed(() => {
  if (!filteredProjects.value.length) return 0;
  const total = filteredProjects.value.reduce((sum, item) => sum + projectProgress(item), 0);
  return Math.round(total / filteredProjects.value.length);
});

const businessDialogTitle = computed(() => {
  const name = activeBusinessProject.value?.name ?? businessProfile.value?.projectName ?? '项目';
  return `${name} · 项目属性`;
});

loadProjects();

watch([favoriteFilter, sourceFilter, stageFilter, pageSize], () => {
  pageNo.value = 1;
  syncActiveProject();
});

async function loadProjects() {
  loading.value = true;
  try {
    projects.value = await fetchAssetProjects(keyword.value || undefined);
    pageNo.value = 1;
    syncActiveProject();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '项目管理加载失败');
    projects.value = [];
  } finally {
    loading.value = false;
  }
}

function syncActiveProject() {
  if (!filteredProjects.value.length) {
    activeProjectId.value = null;
    return;
  }
  if (!filteredProjects.value.some((item) => item.projectId === activeProjectId.value)) {
    activeProjectId.value = filteredProjects.value[0].projectId;
  }
}

function selectProject(project: AssetProject) {
  activeProjectId.value = project.projectId;
}

async function toggleFavorite(project: AssetProject) {
  const nextFavorite = !project.favorite;
  try {
    const updated = await setAssetProjectFavorite(project.projectId, nextFavorite);
    const index = projects.value.findIndex((item) => item.projectId === project.projectId);
    if (index >= 0) {
      projects.value.splice(index, 1, updated);
    }
    window.dispatchEvent(new CustomEvent('project-favorites-updated'));
    ElMessage.success(nextFavorite ? '已加入我的项目' : '已从我的项目移除');
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '收藏项目失败');
  }
}

function openProject(project: AssetProject) {
  router.push({ name: 'data-steward-asset-detail', params: { projectId: project.projectId } });
}

function openProjectFiles(project: AssetProject) {
  router.push({ name: 'data-steward-asset-detail', params: { projectId: project.projectId }, query: { tab: 'files' } });
}

async function openBusinessDialog(project: AssetProject) {
  activeBusinessProject.value = project;
  businessDialogVisible.value = true;
  businessProfileLoading.value = true;
  businessProfile.value = null;
  businessForm.value = defaultBusinessForm();
  try {
    const profile = await fetchProjectBusinessProfile(project.projectId);
      businessProfile.value = profile;
    businessForm.value = {
      budgetAmount: profile.budgetAmount,
      contractAmount: profile.contractAmount,
      receivedAmount: profile.receivedAmount,
      contractClientName: profile.contractClientName,
      projectProgressPercent: profile.projectProgressPercent,
      sourcePaymentProgressPercent: profile.sourcePaymentProgressPercent,
      paymentStatus: profile.paymentStatus || 'UNSET',
      expectedPaymentDate: profile.expectedPaymentDate,
      plannedStartDate: profile.plannedStartDate,
      plannedDeliveryDate: profile.plannedDeliveryDate,
      actualDeliveryDate: profile.actualDeliveryDate,
      currencyCode: profile.currencyCode || 'CNY',
      businessRemark: profile.businessRemark,
      stagePaymentSummaryJson: profile.stagePaymentSummaryJson,
      feishuRecordId: profile.feishuRecordId
    };
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '项目属性加载失败');
    businessDialogVisible.value = false;
  } finally {
    businessProfileLoading.value = false;
  }
}

async function saveBusinessProfile() {
  const project = activeBusinessProject.value;
  if (!project || !businessProfile.value?.editable) return;
  businessSaving.value = true;
  try {
    const profile = await updateProjectBusinessProfile(project.projectId, {
      ...businessForm.value,
      currencyCode: businessForm.value.currencyCode || 'CNY'
    });
    businessProfile.value = profile;
    await loadProjects();
    businessDialogVisible.value = false;
    ElMessage.success('项目属性已保存');
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存项目属性失败');
  } finally {
    businessSaving.value = false;
  }
}

function defaultBusinessForm(): ProjectBusinessProfilePayload {
  return {
    budgetAmount: null,
    contractAmount: null,
    receivedAmount: null,
    contractClientName: null,
    projectProgressPercent: null,
    sourcePaymentProgressPercent: null,
    paymentStatus: 'UNSET',
    expectedPaymentDate: null,
    plannedStartDate: null,
    plannedDeliveryDate: null,
    actualDeliveryDate: null,
    currencyCode: 'CNY',
    businessRemark: '',
    stagePaymentSummaryJson: null,
    feishuRecordId: null
  };
}

function openFeishuImportDialog() {
  feishuImportVisible.value = true;
  void loadFeishuSyncHealth();
}

function handleFeishuImportFileChange(event: Event) {
  const input = event.target as HTMLInputElement;
  feishuImportFile.value = input.files?.[0] ?? null;
  feishuImportPreview.value = null;
  feishuImportSource.value = 'FILE';
}

function resetFeishuImport() {
  feishuImportText.value = '';
  feishuImportFile.value = null;
  feishuImportPreview.value = null;
  feishuImportSource.value = 'FILE';
}

async function loadFeishuSyncHealth() {
  try {
    feishuSyncHealth.value = await fetchProjectBusinessProfileFeishuSyncHealth();
    if (feishuSyncHealth.value?.maxRecords) {
      feishuSyncMaxRecords.value = Math.min(feishuSyncMaxRecords.value, feishuSyncHealth.value.maxRecords);
    }
  } catch (error) {
    feishuSyncHealth.value = null;
  }
}

async function previewFeishuApiSync() {
  feishuApiLoading.value = true;
  try {
    const result = await previewProjectBusinessProfileFeishuSync(feishuSyncMaxRecords.value);
    feishuImportPreview.value = result.importPreview;
    feishuImportSource.value = 'API';
    ElMessage.success(`已从飞书读取 ${result.feishuRecordCount} 条记录并生成预览`);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '读取飞书多维表格失败');
  } finally {
    feishuApiLoading.value = false;
  }
}

async function previewFeishuImport() {
  if (!feishuImportFile.value && !feishuImportText.value.trim()) {
    ElMessage.warning('请先选择飞书导出文件，或粘贴 CSV 文本');
    return;
  }
  feishuPreviewLoading.value = true;
  try {
    feishuImportPreview.value = await previewProjectBusinessProfileImport({
      sourceName: feishuImportFile.value?.name || 'FEISHU_PROJECT_STATISTICS',
      file: feishuImportFile.value,
      csvText: feishuImportFile.value ? undefined : feishuImportText.value
    });
    feishuImportSource.value = 'FILE';
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '导入预览失败');
  } finally {
    feishuPreviewLoading.value = false;
  }
}

async function applyFeishuImport() {
  if (!feishuImportPreview.value?.changedCount) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认将 ${feishuImportPreview.value.changedCount} 条飞书项目属性写入平台？未匹配和异常行会自动跳过。`,
      '确认导入项目属性',
      { type: 'warning', confirmButtonText: '确认导入', cancelButtonText: '再检查一下' }
    );
  } catch {
    return;
  }
  feishuApplyLoading.value = true;
  try {
    const result = feishuImportSource.value === 'API'
      ? (await applyProjectBusinessProfileFeishuSync(feishuSyncMaxRecords.value)).importPreview
      : await applyProjectBusinessProfileImport({
        sourceName: feishuImportFile.value?.name || 'FEISHU_PROJECT_STATISTICS',
        file: feishuImportFile.value,
        csvText: feishuImportFile.value ? undefined : feishuImportText.value
      });
    feishuImportPreview.value = result;
    await loadProjects();
    ElMessage.success(`已导入 ${result.appliedCount} 条项目属性`);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '确认导入失败');
  } finally {
    feishuApplyLoading.value = false;
  }
}

function importActionLabel(action: string) {
  if (action === 'CREATE') return '新增属性';
  if (action === 'UPDATE') return '更新';
  if (action === 'UNCHANGED') return '无变化';
  return '跳过';
}

function importActionType(action: string) {
  if (action === 'CREATE') return 'success';
  if (action === 'UPDATE') return 'warning';
  if (action === 'UNCHANGED') return 'info';
  return 'danger';
}

function isRealNasProject(project: AssetProject) {
  return project.projectCategory === 'REAL_NAS_PROJECT' || project.projectSource === 'REAL_NAS';
}

function governanceStage(project: AssetProject) {
  if (project.onboardingStatus === 'GOVERNANCE_READY') return { key: 'DELIVERY', label: '交付闭环' };
  if (project.onboardingStatus === 'MASTERDATA_INITIALIZED') return { key: 'DELIVERY', label: '交付准备' };
  if (project.onboardingStatus === 'ASSETS_REGISTERED') return { key: 'MASTER_DATA', label: '主数据确认' };
  return { key: 'ASSET', label: '资产接入' };
}

function projectProgress(project: AssetProject) {
  if (project.onboardingStatus === 'GOVERNANCE_READY') return 86;
  if (project.onboardingStatus === 'MASTERDATA_INITIALIZED') return 62;
  if (project.onboardingStatus === 'ASSETS_REGISTERED') return 42;
  if (Number(project.fileCount ?? 0) > 0) return 22;
  return 8;
}

function paymentProgressText(project: AssetProject) {
  const percent = Number(project.businessProfile?.paymentProgressPercent ?? 0);
  const status = project.businessProfile?.paymentStatus || 'UNSET';
  if (status === 'UNSET' && percent === 0) return '待维护';
  return `${Math.min(percent, 100).toLocaleString('zh-CN', { maximumFractionDigits: 1 })}%`;
}

function paymentStatusLabel(value: string | null | undefined) {
  if (value === 'NOT_STARTED') return '未开始';
  if (value === 'PARTIAL') return '部分回款';
  if (value === 'COMPLETED') return '已完成';
  if (value === 'OVERDUE') return '逾期';
  return '未设置';
}

function projectSourceText(project: AssetProject) {
  if (project.projectCategory === 'REAL_NAS_PROJECT' || project.projectSource === 'REAL_NAS') return '真实 NAS';
  if (project.projectCategory === 'SAMPLE_TEMPLATE') return '样例/模板';
  if (project.projectCategory === 'TEST_PROJECT') return '测试';
  if (project.projectSource === 'MANUAL') return '手工创建';
  return '项目';
}

function formatCount(value: number | null | undefined) {
  return Number(value ?? 0).toLocaleString('zh-CN');
}

function formatMoney(value: number | null | undefined, currency = 'CNY') {
  const amount = Number(value ?? 0);
  if (!amount) return '待维护';
  const suffix = currency === 'CNY' ? '' : ` ${currency}`;
  if (Math.abs(amount) >= 10000) {
    return `${(amount / 10000).toLocaleString('zh-CN', { maximumFractionDigits: 2 })} 万${suffix}`;
  }
  return `${amount.toLocaleString('zh-CN', { maximumFractionDigits: 0 })}${suffix}`;
}

function formatDateOnly(value: string | null | undefined) {
  if (!value) return '待维护';
  return new Intl.DateTimeFormat('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit'
  }).format(new Date(`${value}T00:00:00`));
}
</script>

<style scoped>
.project-management-page {
  gap: 14px;
  container-type: inline-size;
}

.project-management-topbar {
  display: grid;
  grid-template-columns: minmax(260px, 1fr) minmax(360px, 560px);
  gap: 18px;
  align-items: end;
  padding: 20px 22px;
  border: 1px solid var(--ux4-border-soft);
  border-radius: 14px;
  background:
    radial-gradient(circle at 10% 12%, rgba(37, 99, 235, 0.1), transparent 34%),
    linear-gradient(135deg, oklch(0.995 0.005 255), oklch(0.975 0.014 250));
  box-shadow: var(--ux4-shadow-card);
}

.project-management-topbar h1 {
  margin: 0 0 6px;
  color: var(--ux4-text-strong);
  font-size: 24px;
  line-height: 1.25;
  font-weight: 750;
  letter-spacing: 0;
}

.project-management-topbar p {
  max-width: 64ch;
  margin: 0;
  color: var(--ux4-text-muted);
  font-size: 13px;
  line-height: 1.65;
}

.project-management-search {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 10px;
  align-items: center;
}

.project-management-kpis {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.project-management-kpis article {
  display: grid;
  gap: 5px;
  min-width: 0;
  padding: 14px 16px;
  border: 1px solid var(--ux4-border-soft);
  border-radius: 12px;
  background: var(--ux4-surface);
  box-shadow: var(--ux4-shadow-card);
}

.project-management-kpis span,
.project-management-kpis em {
  min-width: 0;
  color: var(--ux4-text-muted);
  font-size: 12px;
  font-style: normal;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.project-management-kpis strong {
  min-width: 0;
  color: var(--ux4-text-strong);
  font-size: 24px;
  line-height: 1.1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.project-management-workbench {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(320px, 360px);
  gap: 14px;
  align-items: start;
  min-width: 0;
}

.project-management-board,
.project-management-rail,
.project-detail-card,
.project-rail-panel {
  min-width: 0;
}

.project-management-board {
  display: grid;
  gap: 14px;
  padding: 14px;
  border: 1px solid var(--ux4-border-soft);
  border-radius: 14px;
  background: var(--ux4-surface);
  box-shadow: var(--ux4-shadow-card);
  overflow: hidden;
}

.project-management-board__toolbar {
  display: grid;
  grid-template-columns: minmax(220px, 1fr) auto;
  gap: 14px;
  align-items: center;
}

.project-management-board__toolbar strong {
  display: block;
  color: var(--ux4-text-strong);
  font-size: 17px;
  line-height: 1.35;
}

.project-management-board__toolbar span {
  display: block;
  margin-top: 4px;
  color: var(--ux4-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.project-management-board .project-card-grid {
  grid-template-columns: repeat(2, minmax(240px, 1fr));
}

.project-management-pagination {
  display: flex;
  justify-content: flex-end;
  padding-top: 2px;
}

.project-management-rail {
  display: grid;
  gap: 14px;
  position: sticky;
  top: 82px;
}

.project-detail-card,
.project-rail-panel {
  overflow: hidden;
  border: 1px solid var(--ux4-border-soft);
  border-radius: 14px;
  background: var(--ux4-surface);
  box-shadow: var(--ux4-shadow-card);
}

.project-detail-card__cover {
  position: relative;
  min-height: 150px;
  display: grid;
  align-content: end;
  gap: 5px;
  padding: 18px;
  background-position: center;
  background-size: cover;
  isolation: isolate;
}

.project-detail-card__cover::before {
  content: "";
  position: absolute;
  inset: 0;
  z-index: -1;
  background:
    linear-gradient(90deg, rgba(17, 48, 112, 0.78), rgba(17, 48, 112, 0.1)),
    linear-gradient(180deg, rgba(19, 36, 72, 0.02), rgba(19, 36, 72, 0.4));
}

.project-detail-card__cover strong {
  color: oklch(0.99 0.004 255);
  font-size: 20px;
  line-height: 1.3;
  font-weight: 760;
}

.project-detail-card__cover span {
  color: oklch(0.91 0.025 255);
  font-size: 12px;
}

.project-detail-card__body {
  display: grid;
  gap: 14px;
  padding: 14px;
}

.project-detail-card__actions {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.project-detail-card__actions .el-button:first-child {
  grid-column: 1 / -1;
}

.project-detail-list {
  display: grid;
  gap: 0;
  margin: 0;
}

.project-detail-list div {
  display: grid;
  grid-template-columns: 88px minmax(0, 1fr);
  gap: 12px;
  min-height: 38px;
  align-items: center;
  border-bottom: 1px solid var(--ux4-border-soft);
}

.project-detail-list div:last-child {
  border-bottom: 0;
}

.project-detail-list dt {
  color: var(--ux4-text-muted);
  font-size: 12px;
}

.project-detail-list dd {
  min-width: 0;
  margin: 0;
  color: var(--ux4-text-strong);
  font-size: 13px;
  font-weight: 650;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.project-detail-progress {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 8px;
  align-items: center;
  padding: 12px;
  border-radius: 12px;
  background: oklch(0.972 0.016 255);
}

.project-detail-progress span {
  color: var(--ux4-text-muted);
  font-size: 12px;
}

.project-detail-progress strong {
  color: var(--ux4-text-strong);
  font-size: 18px;
}

.project-detail-progress div {
  grid-column: 1 / -1;
  height: 7px;
  overflow: hidden;
  border-radius: 999px;
  background: oklch(0.9 0.018 255);
}

.project-detail-progress i {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: oklch(0.55 0.2 258);
}

.project-rail-panel {
  display: grid;
  gap: 8px;
  padding: 14px;
}

.project-rail-panel__header {
  display: grid;
  gap: 4px;
  margin-bottom: 2px;
}

.project-rail-panel__header strong {
  color: var(--ux4-text-strong);
  font-size: 15px;
}

.project-rail-panel__header span,
.project-rail-empty {
  color: var(--ux4-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.project-rail-item {
  appearance: none;
  display: grid;
  gap: 4px;
  min-width: 0;
  border: 1px solid var(--ux4-border-soft);
  border-radius: 10px;
  background: oklch(0.988 0.006 255);
  color: var(--ux4-text);
  cursor: pointer;
  font-family: inherit;
  padding: 10px 12px;
  text-align: left;
}

.project-rail-item:hover {
  border-color: var(--ux4-blue-border);
  background: var(--ux4-blue-soft);
}

.project-rail-item span,
.project-rail-item em {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.project-rail-item span {
  color: var(--ux4-text-strong);
  font-size: 13px;
  font-weight: 700;
}

.project-rail-item em {
  color: var(--ux4-text-muted);
  font-size: 12px;
  font-style: normal;
}

.project-management-hero {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(360px, 520px);
  gap: 18px;
  align-items: end;
  padding: 22px 24px;
  border: 1px solid var(--ux4-border-soft);
  border-radius: 14px;
  background:
    radial-gradient(circle at 16% 10%, rgba(37, 99, 235, 0.12), transparent 36%),
    linear-gradient(135deg, oklch(0.99 0.006 255), oklch(0.965 0.018 248));
  box-shadow: var(--ux4-shadow-card);
}

.project-management-hero h1 {
  margin: 8px 0 6px;
  color: var(--ux4-text-strong);
  font-size: 26px;
  line-height: 1.25;
  font-weight: 750;
  letter-spacing: 0;
}

.project-management-hero p {
  max-width: 68ch;
  margin: 0;
  color: var(--ux4-text-muted);
  font-size: 14px;
  line-height: 1.7;
}

.project-management-hero__tools {
  display: flex;
  gap: 10px;
  align-items: center;
}

.project-management-summary {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.project-management-summary article,
.project-card,
.project-table-panel {
  border: 1px solid var(--ux4-border-soft);
  border-radius: 14px;
  background: var(--ux4-surface);
  box-shadow: var(--ux4-shadow-card);
}

.project-management-summary article {
  display: grid;
  gap: 6px;
  padding: 16px;
}

.project-management-summary span,
.project-management-summary em {
  color: var(--ux4-text-muted);
  font-size: 12px;
  font-style: normal;
}

.project-management-summary strong {
  color: var(--ux4-text-strong);
  font-size: 26px;
  line-height: 1.1;
}

.project-management-filters {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  padding: 12px;
  border: 1px solid var(--ux4-border-soft);
  border-radius: 12px;
  background: oklch(0.992 0.005 255);
}

.project-card-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(260px, 1fr));
  gap: 14px;
  min-height: 260px;
}

.project-card {
  overflow: hidden;
  cursor: pointer;
  transition:
    border-color var(--ux4-motion-base) var(--ux4-ease),
    box-shadow var(--ux4-motion-base) var(--ux4-ease),
    transform var(--ux4-motion-base) var(--ux4-ease);
}

.project-card:hover,
.project-card:focus-visible,
.project-card.is-active {
  border-color: var(--ux4-blue-border);
  box-shadow: var(--ux4-shadow-raised);
}

.project-card:hover,
.project-card:focus-visible {
  transform: translateY(-2px);
}

.project-card:focus-visible {
  outline: 3px solid var(--ux4-focus);
  outline-offset: 2px;
}

.project-card__cover {
  position: relative;
  min-height: 132px;
  display: grid;
  align-content: end;
  gap: 4px;
  padding: 18px;
  background-position: center;
  background-size: cover;
  isolation: isolate;
}

.project-card__cover::before {
  content: "";
  position: absolute;
  inset: 0;
  z-index: -1;
  background:
    linear-gradient(90deg, rgba(17, 48, 112, 0.78), rgba(17, 48, 112, 0.08)),
    linear-gradient(180deg, rgba(19, 36, 72, 0.04), rgba(19, 36, 72, 0.35));
}

.project-card__cover strong {
  max-width: 18em;
  color: oklch(0.99 0.004 255);
  font-size: 19px;
  line-height: 1.3;
}

.project-card__cover span {
  color: oklch(0.91 0.025 255);
  font-size: 12px;
}

.project-card__favorite {
  position: absolute;
  top: 12px;
  right: 12px;
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  border: 1px solid rgba(255, 255, 255, 0.45);
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.18);
  color: oklch(0.99 0.006 255);
  cursor: pointer;
}

.project-card__body {
  display: grid;
  gap: 14px;
  padding: 16px;
}

.project-card__tags,
.project-card__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.project-card__metrics {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin: 0;
}

.project-card__metrics div {
  min-width: 0;
  padding: 10px;
  border-radius: 10px;
  background: oklch(0.975 0.01 255);
}

.project-card__metrics dt {
  color: var(--ux4-text-muted);
  font-size: 12px;
}

.project-card__metrics dd {
  margin: 5px 0 0;
  color: var(--ux4-text-strong);
  font-size: 14px;
  font-weight: 700;
}

.project-card__progress {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 8px;
  align-items: center;
}

.project-card__progress span {
  color: var(--ux4-text-muted);
  font-size: 12px;
}

.project-card__progress strong {
  color: var(--ux4-text-strong);
}

.project-card__progress div,
.project-table-progress span {
  grid-column: 1 / -1;
  height: 7px;
  overflow: hidden;
  border-radius: 999px;
  background: oklch(0.92 0.018 255);
}

.project-card__progress i,
.project-table-progress i {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: oklch(0.55 0.2 258);
}

.project-table-panel {
  overflow: hidden;
}

.project-table-panel__header {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  align-items: center;
  padding: 16px 18px;
  border-bottom: 1px solid var(--ux4-border-soft);
}

.project-table-panel__header strong {
  color: var(--ux4-text-strong);
  font-size: 18px;
}

.project-table-panel__header p {
  margin: 4px 0 0;
  color: var(--ux4-text-muted);
  font-size: 12px;
}

.project-table-name {
  display: grid;
  gap: 4px;
}

.project-table-name strong {
  color: var(--ux4-text-strong);
}

.project-table-name span {
  color: var(--ux4-text-muted);
  font-size: 12px;
}

.project-table-progress {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 8px;
  align-items: center;
}

.project-table-progress span {
  grid-column: auto;
}

.project-table-progress em {
  color: var(--ux4-text-muted);
  font-size: 12px;
  font-style: normal;
}

.business-form {
  margin-top: 14px;
}

.business-form__grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.business-form :deep(.el-input-number),
.business-form :deep(.el-date-editor.el-input),
.business-form :deep(.el-select) {
  width: 100%;
}

.project-management-empty {
  grid-column: 1 / -1;
  min-height: 260px;
}

.feishu-api-sync {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 150px auto;
  gap: 12px;
  align-items: center;
  margin-top: 14px;
  padding: 14px;
  border: 1px solid var(--ux4-border-soft);
  border-radius: 14px;
  background: linear-gradient(135deg, oklch(0.985 0.012 245), oklch(0.97 0.018 220));
}

.feishu-api-sync div {
  display: grid;
  gap: 5px;
}

.feishu-api-sync strong {
  color: var(--ux4-text-strong);
  font-size: 14px;
}

.feishu-api-sync span {
  color: var(--ux4-text-muted);
  font-size: 12px;
  line-height: 1.6;
}

.feishu-api-sync :deep(.el-input-number) {
  width: 100%;
}

.feishu-import-box {
  display: grid;
  gap: 12px;
  margin-top: 14px;
}

.feishu-import-file {
  display: grid;
  gap: 8px;
  padding: 14px;
  border: 1px dashed var(--ux4-border-strong);
  border-radius: 12px;
  background: oklch(0.98 0.008 255);
  cursor: pointer;
}

.feishu-import-file span {
  color: var(--ux4-text-strong);
  font-weight: 700;
}

.feishu-import-file em {
  color: var(--ux4-text-muted);
  font-size: 12px;
  font-style: normal;
}

.feishu-import-file input {
  width: 100%;
}

.feishu-import-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
}

.feishu-preview-summary {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin: 16px 0 12px;
}

.feishu-preview-summary article {
  display: grid;
  gap: 4px;
  padding: 12px;
  border: 1px solid var(--ux4-border-soft);
  border-radius: 10px;
  background: var(--ux4-surface-muted);
}

.feishu-preview-summary span {
  color: var(--ux4-text-muted);
  font-size: 12px;
}

.feishu-preview-summary strong {
  color: var(--ux4-text-strong);
  font-size: 22px;
}

.feishu-preview-table strong,
.feishu-preview-table span,
.feishu-preview-table em {
  display: block;
}

.feishu-preview-table strong {
  color: var(--ux4-text-strong);
}

.feishu-preview-table span,
.feishu-preview-table em {
  margin-top: 3px;
  color: var(--ux4-text-muted);
  font-size: 12px;
  font-style: normal;
}

@media (max-width: 1320px) {
  .project-management-workbench {
    grid-template-columns: 1fr;
  }

  .project-management-rail {
    position: static;
    grid-template-columns: minmax(0, 1fr) minmax(280px, 360px);
  }

  .project-management-hero,
  .project-management-summary,
  .project-card-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .feishu-api-sync {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 920px) {
  .project-management-topbar,
  .project-management-kpis,
  .project-management-board__toolbar,
  .project-management-rail,
  .project-management-board .project-card-grid,
  .project-management-search {
    grid-template-columns: 1fr;
  }

  .project-management-filters {
    justify-content: stretch;
  }

  .project-management-filters :deep(.el-segmented),
  .project-management-filters :deep(.el-select) {
    width: 100%;
  }

  .project-management-hero,
  .project-management-summary,
  .project-card-grid,
  .business-form__grid {
    grid-template-columns: 1fr;
  }

  .project-management-hero__tools,
  .project-table-panel__header {
    flex-direction: column;
    align-items: stretch;
  }
}
</style>

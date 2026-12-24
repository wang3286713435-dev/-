<template>
  <section ref="pageRootRef" class="mvp-page project-management-page">
    <header class="project-management-topbar">
      <div>
        <h1>项目总览</h1>
        <p>统筹全公司项目档案、NAS 接入状态、经营摘要与协同入口。</p>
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
        <div class="project-management-search__actions">
          <el-button :icon="Refresh" @click="loadProjects">刷新</el-button>
          <el-button v-if="isSuperAdmin" type="primary" :icon="Plus" @click="newProjectKind = null; fileManagerOpen = true">新增项目</el-button>
        </div>
      </div>
    </header>

    <section v-if="fileManagerOpen && isSuperAdmin" class="project-file-onboarding" aria-label="新增 NAS 项目">
      <header>
        <div>
          <h2>{{ !newProjectKind ? '新增项目' : newProjectKind === 'EMPTY_FOLDER' ? '选择空白项目文件夹' : '选择已有项目文件夹' }}</h2>
          <p>{{ !newProjectKind ? '选择创建方式，然后选择文件夹并填写项目属性。' : '选择 NAS 文件夹并填写属性，项目编号由平台自动生成。文件接入会在后台继续。' }}</p>
        </div>
        <div>
          <el-button v-if="newProjectKind" @click="newProjectKind = null">更改创建方式</el-button>
          <el-button @click="fileManagerOpen = false">返回项目清单</el-button>
        </div>
      </header>
      <div v-if="!newProjectKind" class="project-creation-choices">
        <article>
          <el-button type="primary" @click="newProjectKind = 'EXISTING_FOLDER'">添加已有项目</el-button>
          <p>选择已有资料的项目文件夹，自动建立目录树并接入文件。</p>
        </article>
        <article>
          <el-button @click="newProjectKind = 'EMPTY_FOLDER'">新增空白项目</el-button>
          <p>选择一个空文件夹，保存项目属性，等待后续文件加入。</p>
        </article>
      </div>
      <NasProjectInitializationPanel v-else :key="newProjectKind" creation-mode auto-discover
        :creation-kind="newProjectKind" @run-started="loadProjects" />
    </section>

    <template v-if="!fileManagerOpen || !isSuperAdmin">
    <section class="project-management-kpis" aria-label="项目管理摘要">
      <article>
        <span>可管理项目</span>
        <strong>{{ formatCount(filteredProjects.length) }}</strong>
        <em>当前账号可访问</em>
      </article>
      <article>
        <span>已收藏</span>
        <strong>{{ formatCount(favoriteCount) }}</strong>
        <em>已固定至左侧“收藏项目”</em>
      </article>
      <article>
        <span>可见合同总额</span>
        <strong>{{ formatMoney(totalContractAmount) }}</strong>
        <em>仅统计当前账号可见金额</em>
      </article>
      <article>
        <span>平均进度</span>
        <strong>{{ averageProgress === null ? '暂无数据' : projectProgressLabel(averageProgress) }}</strong>
        <em>仅统计已填写项目进度的项目</em>
      </article>
    </section>

    <section class="project-management-workbench" aria-label="项目管理工作台">
      <main class="project-management-board">
        <div class="project-management-board__toolbar">
          <div>
            <strong>项目清单</strong>
            <span>共 {{ formatCount(filteredProjects.length) }} 个可访问项目</span>
          </div>
        </div>

        <section v-loading="loading" class="project-card-grid" aria-label="项目卡片">
          <article
            v-for="project in pagedProjects"
            :key="project.projectId"
            class="project-card"
            role="link"
            tabindex="0"
            @click.left="openProjectFiles(project)"
            @contextmenu.stop.prevent="openProjectMenu(project, $event)"
            @keyup.enter="openProjectFiles(project)"
            @keydown.shift.f10.prevent="openProjectMenuFromKeyboard(project, $event)"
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
              <button
                class="project-card__detail"
                type="button"
                aria-label="打开项目操作菜单"
                title="项目操作"
                @click.stop="openProjectMenu(project, $event)"
              >
                <el-icon><MoreFilled /></el-icon>
              </button>
              <strong>{{ project.name }}</strong>
              <span>{{ project.displayCode || project.code }}</span>
            </div>
            <div class="project-card__body">
              <div class="project-card__tags">
                <el-tag size="small" effect="plain">{{ governanceStage(project).label }}</el-tag>
              </div>
              <div class="project-card__mobile-status">
                <span>{{ formatCount(project.fileCount) }} 份文件</span>
                <span>{{ formatCount(project.modelCount) }} 个模型</span>
                <span>{{ governanceStage(project).label }}</span>
              </div>
              <dl class="project-card__metrics">
                <div>
                  <dt>{{ canViewFinancialProfile(project) ? '合同额' : '计划交付' }}</dt>
                  <dd>{{ primaryAmountText(project) }}</dd>
                </div>
                <div>
                  <dt>{{ canViewFinancialProfile(project) ? '回款' : '项目文件' }}</dt>
                  <dd>{{ paymentOrFileText(project) }}</dd>
                </div>
                <div>
                  <dt>{{ canViewFinancialProfile(project) ? '甲方' : '项目进度' }}</dt>
                  <dd>{{ clientOrProgressText(project) }}</dd>
                </div>
                <div>
                  <dt>成员</dt>
                  <dd>{{ formatCount(project.membersSummary?.memberCount) }}</dd>
                </div>
              </dl>
              <div class="project-card__progress">
                <span>项目进度</span>
                <strong>{{ projectProgressLabel(project.businessProfile?.projectProgressPercent) }}</strong>
                <div role="progressbar" aria-label="项目进度" :aria-valuemin="0" :aria-valuemax="100"
                  :aria-valuenow="projectProgress(project) ?? undefined" :aria-valuetext="projectProgressLabel(project.businessProfile?.projectProgressPercent)">
                  <i :style="{ width: `${projectProgress(project) ?? 0}%` }"></i>
                </div>
              </div>
              <div v-if="project.canEnterCollaboration" class="project-card__actions">
                <el-button
                  type="primary"
                  text
                  class="project-card__collab-btn"
                  :loading="collaborationLaunchingProjectId === project.projectId"
                  @click.stop="openCollaboration(project)"
                >
                  项目协同
                </el-button>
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
            :page-sizes="[12, 24, 48]"
            :total="filteredProjects.length"
            background
            layout="total, sizes, prev, pager, next"
          />
        </div>
      </main>

    </section>

    </template>

    <Teleport to="body">
      <div
        v-if="projectContextMenu"
        ref="projectContextMenuElement"
        class="project-context-menu"
        role="menu"
        aria-label="项目操作"
        :style="{ left: `${projectContextMenu.x}px`, top: `${projectContextMenu.y}px` }"
        @pointerdown.stop
        @contextmenu.prevent
        @keydown.esc.stop.prevent="closeProjectMenu"
      >
        <button type="button" role="menuitem" @click="openProjectContextTarget('overview')">
          <el-icon><DataBoard /></el-icon>
          <span>项目总览</span>
        </button>
        <button
          type="button"
          role="menuitem"
          :disabled="!canViewFinancialProfile(projectContextMenu.project)"
          @click="openProjectContextTarget('contract')"
        >
          <el-icon><Tickets /></el-icon>
          <span>
            合同配置
            <small v-if="!canViewFinancialProfile(projectContextMenu.project)">需要项目管理权限</small>
          </span>
        </button>
        <button
          type="button"
          role="menuitem"
          :disabled="!projectContextMenu.project.canEnterCollaboration"
          @click="openProjectContextTarget('collaboration')"
        >
          <el-icon><Connection /></el-icon>
          <span>
            项目协同
            <small v-if="!projectContextMenu.project.canEnterCollaboration">当前角色不可进入</small>
          </span>
        </button>
      </div>
    </Teleport>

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
      <section class="feishu-binding-box">
        <div class="feishu-binding-box__header">
          <div>
            <strong>项目映射绑定</strong>
            <span>飞书是合同项目名，NAS 可能是本地简称；绑定后同步会优先按这条关系写入平台项目。</span>
          </div>
          <el-button
            plain
            :loading="feishuBindingLoading"
            :disabled="!feishuSyncHealth?.configured"
            @click="loadFeishuBindings"
          >
            读取绑定列表
          </el-button>
          <el-button
            plain
            :loading="feishuBoundPreviewLoading"
            :disabled="!feishuSyncHealth?.configured"
            @click="previewBoundFeishuSync"
          >
            预览已绑定差异
          </el-button>
          <el-button
            type="primary"
            plain
            :loading="feishuBoundApplyLoading"
            :disabled="!feishuSyncHealth?.configured"
            @click="applyBoundFeishuSync"
          >
            同步已绑定属性
          </el-button>
          <el-button
            plain
            :loading="feishuWritebackPreviewLoading"
            :disabled="!feishuSyncHealth?.configured"
            @click="previewBoundFeishuWriteback"
          >
            预览回填飞书
          </el-button>
          <el-button
            type="warning"
            plain
            :loading="feishuWritebackApplyLoading"
            :disabled="!feishuSyncHealth?.configured || !feishuWritebackPreview?.changedCount"
            @click="applyBoundFeishuWriteback"
          >
            回填飞书表
          </el-button>
        </div>
        <el-table
          v-if="feishuBindingRows.length"
          :data="feishuBindingRows"
          max-height="260"
          size="small"
          class="feishu-binding-table"
        >
          <el-table-column label="飞书合同项目" min-width="240">
            <template #default="{ row }">
              <strong>{{ row.projectName || '-' }}</strong>
              <span>{{ row.projectCode || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="绑定到平台项目" min-width="260">
            <template #default="{ row }">
              <el-select
                v-model="feishuBindingSelections[row.feishuRecordId || '']"
                filterable
                clearable
                placeholder="选择本地项目"
                size="small"
                :disabled="!row.feishuRecordId"
              >
                <el-option
                  v-for="project in projects"
                  :key="project.projectId"
                  :label="`${project.name}（${project.code}）`"
                  :value="project.projectId"
                />
              </el-select>
              <span v-if="row.boundProjectName">当前：{{ row.boundProjectName }} / {{ row.boundProjectCode }}</span>
              <span v-else>尚未绑定，导入时不会自动写入。</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag :type="row.bindingStatus === 'BOUND' ? 'success' : 'warning'" size="small">
                {{ row.bindingStatus === 'BOUND' ? '已绑定' : '未绑定' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="170" fixed="right">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :disabled="!row.feishuRecordId || !feishuBindingSelections[row.feishuRecordId]"
                @click="bindFeishuRow(row)"
              >
                绑定
              </el-button>
              <el-button
                link
                type="danger"
                :disabled="row.bindingStatus !== 'BOUND' || !row.feishuRecordId"
                @click="unbindFeishuRow(row)"
              >
                解绑
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </section>
      <section v-if="feishuWritebackPreview" class="feishu-writeback-box">
        <div class="feishu-preview-summary">
          <article>
            <span>已绑定项目</span>
            <strong>{{ feishuWritebackPreview.totalCount }}</strong>
          </article>
          <article>
            <span>将回填</span>
            <strong>{{ feishuWritebackPreview.changedCount }}</strong>
          </article>
          <article>
            <span>已回填</span>
            <strong>{{ feishuWritebackPreview.appliedCount }}</strong>
          </article>
          <article>
            <span>失败</span>
            <strong>{{ feishuWritebackPreview.failedCount }}</strong>
          </article>
        </div>
        <el-table
          :data="feishuWritebackPreview.rows"
          max-height="220"
          size="small"
          class="feishu-preview-table"
        >
          <el-table-column label="平台项目" min-width="210">
            <template #default="{ row }">
              <strong>{{ row.projectName || '-' }}</strong>
              <span>{{ row.projectCode || row.feishuRecordId || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="回填动作" width="110">
            <template #default="{ row }">
              <el-tag :type="writebackActionType(row.action)" size="small">{{ writebackActionLabel(row.action) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="变化字段" min-width="220">
            <template #default="{ row }">
              <span>{{ row.changes?.length ? row.changes.join('、') : row.errorMessage || '无变化' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="回款风险" min-width="220">
            <template #default="{ row }">
              <span>{{ row.riskMessage || '暂无催款提醒' }}</span>
              <em v-if="row.notificationPlaceholder">{{ row.notificationPlaceholder }}</em>
            </template>
          </el-table-column>
        </el-table>
      </section>
      <section v-if="feishuPaymentRisks.length" class="feishu-risk-box">
        <header>
          <strong>回款风险提示</strong>
          <span>当前只生成提醒占位，不会自动给员工发通知。</span>
        </header>
        <article v-for="risk in feishuPaymentRisks.slice(0, 4)" :key="`${risk.projectId}-${risk.expectedPaymentDate}`">
          <el-tag :type="risk.riskLevel === 'OVERDUE' ? 'danger' : 'warning'" size="small">
            {{ risk.riskLevel === 'OVERDUE' ? '已逾期' : '即将到期' }}
          </el-tag>
          <div>
            <strong>{{ risk.projectName }}</strong>
            <span>{{ risk.reminderMessage }}</span>
          </div>
        </article>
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
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Connection, DataBoard, MoreFilled, Plus, Refresh, Search, Star, StarFilled, Tickets } from '@element-plus/icons-vue';
import NasProjectInitializationPanel from '@/modules/data-steward/components/NasProjectInitializationPanel.vue';
import {
  animateAppleEntrance,
  attachApplePressFeedback
} from '@/modules/core/motion/appleMotion';
import { useAuthStore } from '@/stores/auth';
import type { NasProjectCreationKind } from '@zhuoyu/platform-contracts';

import projectCoverImage from '@/assets/ux4/project-cover-reference.png';
import { issueCollaborationLaunchTicket } from '@/modules/core/api/collaboration';
import { projectCardNavigationTarget } from '@/modules/data-steward/utils/projectCardNavigation';
import { averageProjectProgress, projectProgressLabel, projectProgressValue } from '../utils/projectManagementProgress';
import {
  applyBoundProjectBusinessProfileFeishuSync,
  applyBoundProjectBusinessProfileFeishuWriteback,
  applyProjectBusinessProfileFeishuSync,
  applyProjectBusinessProfileImport,
  bindProjectBusinessProfileFeishuRecord,
  fetchAssetProjects,
  fetchProjectBusinessProfileFeishuBindings,
  fetchProjectBusinessProfileFeishuPaymentRisks,
  fetchProjectBusinessProfileFeishuSyncHealth,
  previewBoundProjectBusinessProfileFeishuWriteback,
  previewBoundProjectBusinessProfileFeishuSync,
  previewProjectBusinessProfileFeishuSync,
  previewProjectBusinessProfileImport,
  setAssetProjectFavorite,
  unbindProjectBusinessProfileFeishuRecord,
  type AssetProject,
  type ProjectBusinessProfileFeishuBindingRow,
  type ProjectBusinessProfileFeishuWritebackResponse,
  type ProjectBusinessProfilePaymentRiskReminder,
  type ProjectBusinessProfileFeishuSyncHealth,
  type ProjectBusinessProfileImportResponse
} from '@/modules/data-steward/api/dataSteward';

const router = useRouter();
const authStore = useAuthStore();
const isSuperAdmin = computed(() => (authStore.currentUser?.systemRoleCodes ?? []).includes('SUPER_ADMIN'));
const fileManagerOpen = ref(false);
const newProjectKind = ref<NasProjectCreationKind | null>(null);
const loading = ref(false);
const projects = ref<AssetProject[]>([]);
const keyword = ref('');
const pageNo = ref(1);
const pageSize = ref(12);
const collaborationLaunchingProjectId = ref<number | null>(null);
const projectContextMenu = ref<{
  project: AssetProject;
  x: number;
  y: number;
} | null>(null);
const projectContextMenuElement = ref<HTMLElement | null>(null);
const feishuImportVisible = ref(false);
const feishuImportText = ref('');
const feishuImportFile = ref<File | null>(null);
const feishuImportPreview = ref<ProjectBusinessProfileImportResponse | null>(null);
const feishuPreviewLoading = ref(false);
const feishuApplyLoading = ref(false);
const feishuApiLoading = ref(false);
const feishuBoundPreviewLoading = ref(false);
const feishuBoundApplyLoading = ref(false);
const feishuWritebackPreviewLoading = ref(false);
const feishuWritebackApplyLoading = ref(false);
const feishuImportSource = ref<'FILE' | 'API' | 'BOUND_API'>('FILE');
const feishuSyncHealth = ref<ProjectBusinessProfileFeishuSyncHealth | null>(null);
const feishuSyncMaxRecords = ref(200);
const feishuBindingLoading = ref(false);
const feishuBindingRows = ref<ProjectBusinessProfileFeishuBindingRow[]>([]);
const feishuBindingSelections = ref<Record<string, number | null>>({});
const feishuWritebackPreview = ref<ProjectBusinessProfileFeishuWritebackResponse | null>(null);
const feishuPaymentRisks = ref<ProjectBusinessProfilePaymentRiskReminder[]>([]);

const filteredProjects = computed(() => projects.value);

const pagedProjects = computed(() => {
  const start = (pageNo.value - 1) * pageSize.value;
  return filteredProjects.value.slice(start, start + pageSize.value);
});

const favoriteCount = computed(() => projects.value.filter((item) => item.favorite).length);
const totalContractAmount = computed(() => projects.value.reduce((sum, item) => {
  if (!canViewFinancialProfile(item)) return sum;
  const profile = item.businessProfile;
  return sum + Number(profile?.contractAmount ?? profile?.budgetAmount ?? 0);
}, 0));
const averageProgress = computed(() => averageProjectProgress(
  filteredProjects.value.map(item => item.businessProfile?.projectProgressPercent)
));

loadProjects();

watch(pageSize, () => {
  pageNo.value = 1;
});

async function loadProjects() {
  loading.value = true;
  try {
    projects.value = await fetchAssetProjects(keyword.value || undefined);
    pageNo.value = 1;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '项目管理加载失败');
    projects.value = [];
  } finally {
    loading.value = false;
  }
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
  router.push(projectCardNavigationTarget(project.projectId, 'DETAIL'));
}

function openProjectFiles(project: AssetProject) {
  router.push(projectCardNavigationTarget(project.projectId, 'DETAIL'));
}

async function openCollaboration(project: AssetProject) {
  if (!project.canEnterCollaboration) return;
  if (collaborationLaunchingProjectId.value !== null) return;
  collaborationLaunchingProjectId.value = project.projectId;
  try {
    const ticket = await issueCollaborationLaunchTicket(project.projectId);
    window.location.assign(ticket.launchUrl);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '无法进入项目协同');
  } finally {
    collaborationLaunchingProjectId.value = null;
  }
}

function openProjectMenu(project: AssetProject, event: MouseEvent) {
  event.preventDefault();
  projectContextMenu.value = projectMenuAt(project, event.clientX, event.clientY);
  void focusProjectMenu();
}

function openProjectMenuFromKeyboard(project: AssetProject, event: KeyboardEvent) {
  const element = event.currentTarget instanceof HTMLElement ? event.currentTarget : null;
  const rect = element?.getBoundingClientRect();
  projectContextMenu.value = projectMenuAt(
    project,
    rect ? rect.left + 24 : 24,
    rect ? rect.top + 48 : 24
  );
  void focusProjectMenu();
}

async function focusProjectMenu() {
  await nextTick();
  projectContextMenuElement.value
    ?.querySelector<HTMLButtonElement>('button:not(:disabled)')
    ?.focus();
}

function projectMenuAt(project: AssetProject, x: number, y: number) {
  const margin = 12;
  const width = 236;
  const height = 174;
  return {
    project,
    x: Math.max(margin, Math.min(x, window.innerWidth - width - margin)),
    y: Math.max(margin, Math.min(y, window.innerHeight - height - margin))
  };
}

function closeProjectMenu() {
  projectContextMenu.value = null;
}

function openProjectContextTarget(target: 'overview' | 'contract' | 'collaboration') {
  const project = projectContextMenu.value?.project;
  if (!project) return;
  closeProjectMenu();
  if (target === 'overview') {
    openProject(project);
    return;
  }
  if (target === 'contract') {
    if (!canViewFinancialProfile(project)) return;
    router.push({
      name: 'data-steward-asset-detail',
      params: { projectId: project.projectId },
      query: { tab: 'contract' }
    });
    return;
  }
  void openCollaboration(project);
}

const pageRootRef = ref<HTMLElement | null>(null);
const motionCleanups: Array<() => void> = [];
let cleanupCardsMotion: (() => void) | null = null;

function playProjectCardsEntrance() {
  void nextTick(() => {
    cleanupCardsMotion?.();
    cleanupCardsMotion = animateAppleEntrance(pageRootRef.value, '.project-card', {
      stagger: 0.045,
      y: 16,
      scale: 0.985,
      duration: 0.48
    });
  });
}

onMounted(() => {
  document.addEventListener('pointerdown', closeProjectMenu);
  window.addEventListener('resize', closeProjectMenu);
  window.addEventListener('scroll', closeProjectMenu, true);
  motionCleanups.push(
    animateAppleEntrance(pageRootRef.value, '.project-management-kpis article', {
      stagger: 0.055,
      y: 14,
      scale: 0.985,
      duration: 0.48
    }),
    attachApplePressFeedback(
      pageRootRef.value,
      '.project-card, .project-management-kpis article'
    )
  );
  playProjectCardsEntrance();
});

onBeforeUnmount(() => {
  cleanupCardsMotion?.();
  while (motionCleanups.length) {
    motionCleanups.pop()?.();
  }
  document.removeEventListener('pointerdown', closeProjectMenu);
  window.removeEventListener('resize', closeProjectMenu);
  window.removeEventListener('scroll', closeProjectMenu, true);
});

watch(
  () => pagedProjects.value.map((item) => item.projectId).join(','),
  (signature) => {
    if (signature) playProjectCardsEntrance();
  }
);

watch(() => router.currentRoute.value.fullPath, closeProjectMenu);
watch(isSuperAdmin, allowed => { if (!allowed) fileManagerOpen.value = false; });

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
    if (feishuSyncHealth.value?.configured) {
      void loadFeishuBindings();
      void loadFeishuPaymentRisks();
    }
  } catch (error) {
    feishuSyncHealth.value = null;
  }
}

async function loadFeishuPaymentRisks() {
  try {
    feishuPaymentRisks.value = await fetchProjectBusinessProfileFeishuPaymentRisks();
  } catch {
    feishuPaymentRisks.value = [];
  }
}

async function loadFeishuBindings() {
  feishuBindingLoading.value = true;
  try {
    const result = await fetchProjectBusinessProfileFeishuBindings(feishuSyncMaxRecords.value);
    feishuBindingRows.value = result.rows || [];
    const nextSelections: Record<string, number | null> = {};
    for (const row of feishuBindingRows.value) {
      if (row.feishuRecordId) {
        nextSelections[row.feishuRecordId] = row.boundProjectId;
      }
    }
    feishuBindingSelections.value = nextSelections;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '读取飞书项目映射失败');
  } finally {
    feishuBindingLoading.value = false;
  }
}

async function refreshFeishuAfterBinding() {
  await loadFeishuBindings();
  if (feishuImportSource.value === 'API' && feishuImportPreview.value) {
    await previewFeishuApiSync();
  }
}

async function bindFeishuRow(row: ProjectBusinessProfileFeishuBindingRow) {
  if (!row.feishuRecordId) {
    return;
  }
  const projectId = feishuBindingSelections.value[row.feishuRecordId];
  if (!projectId) {
    ElMessage.warning('请先选择要绑定的平台项目');
    return;
  }
  const project = projects.value.find((item) => item.projectId === projectId);
  try {
    await ElMessageBox.confirm(
      `确认把飞书项目「${row.projectName || row.projectCode || row.feishuRecordId}」绑定到平台项目「${project?.name || projectId}」？`,
      '确认项目映射',
      { type: 'warning', confirmButtonText: '确认绑定', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await bindProjectBusinessProfileFeishuRecord({ feishuRecordId: row.feishuRecordId, projectId });
    ElMessage.success('项目映射已绑定');
    await refreshFeishuAfterBinding();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '绑定失败');
  }
}

async function unbindFeishuRow(row: ProjectBusinessProfileFeishuBindingRow) {
  if (!row.feishuRecordId) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认解除飞书项目「${row.projectName || row.projectCode || row.feishuRecordId}」和平台项目的绑定？`,
      '解除项目映射',
      { type: 'warning', confirmButtonText: '确认解绑', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await unbindProjectBusinessProfileFeishuRecord(row.feishuRecordId);
    ElMessage.success('项目映射已解绑');
    await refreshFeishuAfterBinding();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '解绑失败');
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

async function previewBoundFeishuSync() {
  feishuBoundPreviewLoading.value = true;
  try {
    const result = await previewBoundProjectBusinessProfileFeishuSync(feishuSyncMaxRecords.value);
    feishuImportPreview.value = result.importPreview;
    feishuImportSource.value = 'BOUND_API';
    ElMessage.success(`已检查 ${result.importPreview.totalCount} 条已绑定飞书记录`);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '预览已绑定项目差异失败');
  } finally {
    feishuBoundPreviewLoading.value = false;
  }
}

async function applyBoundFeishuSync() {
  try {
    await ElMessageBox.confirm(
      '只会同步已经人工绑定的飞书项目记录；未绑定项目不会写入平台。确认继续？',
      '同步已绑定项目属性',
      { type: 'warning', confirmButtonText: '确认同步', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  feishuBoundApplyLoading.value = true;
  try {
    const result = await applyBoundProjectBusinessProfileFeishuSync(feishuSyncMaxRecords.value);
    feishuImportPreview.value = result.importPreview;
    feishuImportSource.value = 'BOUND_API';
    await loadProjects();
    await loadFeishuBindings();
    ElMessage.success(`已同步 ${result.importPreview.appliedCount} 条已绑定项目属性`);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '同步已绑定项目属性失败');
  } finally {
    feishuBoundApplyLoading.value = false;
  }
}

async function previewBoundFeishuWriteback() {
  feishuWritebackPreviewLoading.value = true;
  try {
    feishuWritebackPreview.value = await previewBoundProjectBusinessProfileFeishuWriteback(feishuSyncMaxRecords.value);
    feishuPaymentRisks.value = feishuWritebackPreview.value.reminders || [];
    ElMessage.success(`已生成 ${feishuWritebackPreview.value.totalCount} 条平台回填飞书预览`);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '预览回填飞书失败');
  } finally {
    feishuWritebackPreviewLoading.value = false;
  }
}

async function applyBoundFeishuWriteback() {
  if (!feishuWritebackPreview.value?.changedCount) {
    ElMessage.warning('没有需要回填飞书的变化');
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认把 ${feishuWritebackPreview.value.changedCount} 条平台项目属性回填到已绑定飞书记录？这会修改飞书多维表格。`,
      '确认回填飞书',
      { type: 'warning', confirmButtonText: '确认回填', cancelButtonText: '再检查一下' }
    );
  } catch {
    return;
  }
  feishuWritebackApplyLoading.value = true;
  try {
    feishuWritebackPreview.value = await applyBoundProjectBusinessProfileFeishuWriteback(feishuSyncMaxRecords.value);
    feishuPaymentRisks.value = feishuWritebackPreview.value.reminders || [];
    await loadProjects();
    await loadFeishuBindings();
    ElMessage.success(`已回填 ${feishuWritebackPreview.value.appliedCount} 条飞书记录`);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '回填飞书失败');
  } finally {
    feishuWritebackApplyLoading.value = false;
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
      : feishuImportSource.value === 'BOUND_API'
        ? (await applyBoundProjectBusinessProfileFeishuSync(feishuSyncMaxRecords.value)).importPreview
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

function writebackActionLabel(action: string) {
  if (action === 'UPDATE') return '待回填';
  if (action === 'UPDATED') return '已回填';
  if (action === 'UNCHANGED') return '无变化';
  if (action === 'FAILED') return '失败';
  return '跳过';
}

function writebackActionType(action: string) {
  if (action === 'UPDATED') return 'success';
  if (action === 'UPDATE') return 'warning';
  if (action === 'UNCHANGED') return 'info';
  return 'danger';
}

function governanceStage(project: AssetProject) {
  if ((project.assetSource ?? '').toUpperCase() === 'TEMPORARY') {
    return { key: 'DIRECT_OBJECT', label: 'MinIO 直存 · 临时项目' };
  }
  if (project.onboardingStatus === 'GOVERNANCE_READY') return { key: 'DELIVERY', label: '交付闭环' };
  if (project.onboardingStatus === 'MASTERDATA_INITIALIZED') return { key: 'DELIVERY', label: '交付准备' };
  if (project.onboardingStatus === 'ASSETS_REGISTERED') return { key: 'MASTER_DATA', label: '主数据确认' };
  return { key: 'ASSET', label: '资产接入' };
}

function projectProgress(project: AssetProject) {
  return projectProgressValue(project.businessProfile?.projectProgressPercent);
}

function paymentProgressText(project: AssetProject) {
  if (!canViewFinancialProfile(project)) {
    return projectProgressLabel(project.businessProfile?.projectProgressPercent);
  }
  const percent = paymentProgressValue(project);
  const status = project.businessProfile?.paymentStatus || 'UNSET';
  if (status === 'UNSET' && percent === 0) return '待维护';
  return `${percent.toLocaleString('zh-CN', { maximumFractionDigits: 1 })}%`;
}

function paymentProgressValue(project: AssetProject) {
  if (!canViewFinancialProfile(project)) {
    return projectProgress(project) ?? 0;
  }
  const percent = Number(project.businessProfile?.paymentProgressPercent ?? 0);
  return Math.min(Math.max(Number.isFinite(percent) ? percent : 0, 0), 100);
}

function primaryAmountText(project: AssetProject) {
  if (!canViewFinancialProfile(project)) {
    return formatDateOnly(project.businessProfile?.plannedDeliveryDate);
  }
  const profile = project.businessProfile;
  return formatMoney(profile?.contractAmount ?? profile?.budgetAmount, profile?.currencyCode || 'CNY');
}

function clientNameText(project: AssetProject) {
  if (!canViewFinancialProfile(project)) {
    return formatDateOnly(project.businessProfile?.plannedDeliveryDate);
  }
  return project.businessProfile?.contractClientName || '待维护';
}

function canViewFinancialProfile(project: AssetProject | null | undefined) {
  return project?.businessProfile?.financialVisible === true;
}

function paymentOrFileText(project: AssetProject) {
  return canViewFinancialProfile(project)
    ? paymentProgressText(project)
    : `${formatCount(project.fileCount)} 份`;
}

function clientOrProgressText(project: AssetProject) {
  return canViewFinancialProfile(project)
    ? clientNameText(project)
    : projectProgressLabel(project.businessProfile?.projectProgressPercent);
}

function receivedOrMemberText(project: AssetProject) {
  return canViewFinancialProfile(project)
    ? formatMoney(project.businessProfile?.receivedAmount)
    : `${formatCount(project.membersSummary?.memberCount)} 人`;
}

function paymentOrPermissionText(project: AssetProject) {
  return canViewFinancialProfile(project)
    ? paymentProgressText(project)
    : '仅管理可见';
}

function paymentStatusLabel(value: string | null | undefined) {
  if (value === 'NOT_STARTED') return '未开始';
  if (value === 'PARTIAL') return '部分回款';
  if (value === 'COMPLETED') return '已完成';
  if (value === 'OVERDUE') return '逾期';
  return '未设置';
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
.project-file-onboarding { padding: 20px; background: var(--el-bg-color); border: 1px solid var(--el-border-color-light); border-radius: 8px; }
.project-file-onboarding > header { display: flex; flex-wrap: wrap; align-items: flex-start; justify-content: space-between; gap: 16px; margin-bottom: 24px; }
.project-file-onboarding h2 { margin: 0 0 8px; font-size: 20px; }
.project-file-onboarding p { margin: 0; max-width: 65ch; color: var(--el-text-color-secondary); line-height: 1.6; }
.project-creation-choices { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(260px, 100%), 1fr)); gap: 16px; }
.project-creation-choices article { padding: 20px; border: 1px solid var(--el-border-color-light); border-radius: 8px; }
.project-creation-choices p { margin-top: 12px; font-size: 13px; }
.project-management-page {
  gap: 14px;
  container-type: inline-size;
}

.project-management-topbar {
  display: grid;
  grid-template-columns: minmax(260px, 1fr) minmax(360px, 560px);
  gap: 18px;
  align-items: end;
  padding: 22px 24px;
  border: 1px solid rgba(255, 255, 255, 0.82);
  border-radius: 20px;
  background: rgba(255, 255, 255, 0.74);
  -webkit-backdrop-filter: saturate(185%) blur(26px);
  backdrop-filter: saturate(185%) blur(26px);
  box-shadow: var(--apple-glass-shadow);
}

.project-management-topbar h1 {
  margin: 0 0 6px;
  color: #1d1d1f;
  font-size: 26px;
  line-height: 1.22;
  font-weight: 680;
  letter-spacing: -0.025em;
}

.project-management-topbar p {
  max-width: 64ch;
  margin: 0;
  color: #6e6e73;
  font-size: 13.5px;
  line-height: 1.6;
}

.project-management-search {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 10px;
  align-items: center;
}

.project-management-search__actions { display: flex; flex-wrap: wrap; gap: 10px; }
.project-management-search__actions :deep(.el-button + .el-button) { margin-left: 0; }

.project-management-kpis {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}

.project-management-kpis article {
  display: grid;
  gap: 6px;
  min-width: 0;
  padding: 18px 20px;
  border: 1px solid rgba(255, 255, 255, 0.82);
  border-radius: 18px;
  background: rgba(255, 255, 255, 0.74);
  -webkit-backdrop-filter: saturate(185%) blur(24px);
  backdrop-filter: saturate(185%) blur(24px);
  box-shadow: var(--apple-glass-shadow);
  transition:
    transform 260ms cubic-bezier(0.22, 1, 0.36, 1),
    box-shadow 260ms cubic-bezier(0.22, 1, 0.36, 1),
    background-color 220ms ease;
}

.project-management-kpis article:hover {
  background: rgba(255, 255, 255, 0.86);
  box-shadow: var(--apple-glass-shadow-hover);
  transform: translateY(-2px);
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
  font-size: 26px;
  line-height: 1.15;
  font-variant-numeric: tabular-nums;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.project-management-workbench {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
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
  gap: 16px;
  padding: 18px;
  border: 1px solid rgba(255, 255, 255, 0.8);
  border-radius: 22px;
  background: rgba(255, 255, 255, 0.64);
  -webkit-backdrop-filter: saturate(185%) blur(24px);
  backdrop-filter: saturate(185%) blur(24px);
  box-shadow: var(--apple-glass-shadow);
  overflow: hidden;
}

.project-management-board__toolbar {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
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
  border: 1px solid rgba(255, 255, 255, 0.86);
  border-radius: 20px;
  background: rgba(255, 255, 255, 0.82);
  -webkit-backdrop-filter: saturate(185%) blur(20px);
  backdrop-filter: saturate(185%) blur(20px);
  box-shadow: var(--apple-glass-shadow);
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
.project-card:focus-visible {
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
    linear-gradient(90deg, rgba(12, 34, 82, 0.84), rgba(17, 48, 112, 0.2)),
    linear-gradient(180deg, rgba(15, 29, 60, 0.08), rgba(12, 26, 56, 0.48));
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

.project-card__detail {
  position: absolute;
  top: 12px;
  right: 54px;
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  border: 1px solid rgba(255, 255, 255, 0.45);
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.18);
  color: oklch(0.99 0.006 255);
  cursor: pointer;
}

.project-card__favorite:hover,
.project-card__favorite:focus-visible,
.project-card__detail:hover,
.project-card__detail:focus-visible {
  background: rgba(255, 255, 255, 0.3);
  outline: 2px solid rgba(255, 255, 255, 0.9);
  outline-offset: 1px;
}

.project-card__body {
  display: grid;
  gap: 14px;
  padding: 16px;
}

.project-context-menu {
  position: fixed;
  z-index: 3000;
  width: 236px;
  padding: 6px;
  border: 1px solid rgba(255, 255, 255, 0.85);
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.84);
  -webkit-backdrop-filter: saturate(195%) blur(32px);
  backdrop-filter: saturate(195%) blur(32px);
  box-shadow: 0 22px 54px rgba(15, 23, 42, 0.16), 0 0 0 1px rgba(15, 23, 42, 0.06);
}

.project-context-menu button {
  width: 100%;
  min-height: 44px;
  display: grid;
  grid-template-columns: 22px minmax(0, 1fr);
  gap: 10px;
  align-items: center;
  padding: 8px 10px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--ux4-text-strong);
  text-align: left;
  cursor: pointer;
}

.project-context-menu button:hover,
.project-context-menu button:focus-visible {
  background: var(--ux4-blue-soft);
  outline: 0;
}

.project-context-menu button:disabled {
  color: var(--ux4-text-muted);
  cursor: not-allowed;
  opacity: 0.68;
}

.project-context-menu button span {
  display: grid;
  gap: 2px;
  min-width: 0;
  font-size: 13px;
  font-weight: 650;
}

.project-context-menu button small {
  color: var(--ux4-text-muted);
  font-size: 11px;
  font-weight: 400;
}

.project-card__tags,
.project-card__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.project-card__mobile-status {
  display: none;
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
  font-variant-numeric: tabular-nums;
}

.project-card__actions {
  justify-content: flex-end;
  padding-top: 2px;
  border-top: 1px dashed var(--ux4-border-soft);
}

.project-card__collab-btn {
  border-radius: 999px;
  background: var(--ux4-blue-soft);
  padding: 6px 14px;
  font-weight: 600;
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
  font-variant-numeric: tabular-nums;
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

.feishu-binding-box {
  display: grid;
  gap: 12px;
  margin-top: 14px;
  padding: 14px;
  border: 1px solid var(--ux4-border-soft);
  border-radius: 14px;
  background: var(--ux4-surface);
}

.feishu-binding-box__header {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  align-items: flex-start;
}

.feishu-binding-box__header div {
  display: grid;
  gap: 5px;
}

.feishu-binding-box__header strong {
  color: var(--ux4-text-strong);
  font-size: 14px;
}

.feishu-binding-box__header span {
  color: var(--ux4-text-muted);
  font-size: 12px;
  line-height: 1.6;
}

.feishu-binding-table strong,
.feishu-binding-table span {
  display: block;
}

.feishu-binding-table strong {
  color: var(--ux4-text-strong);
}

.feishu-binding-table span {
  margin-top: 3px;
  color: var(--ux4-text-muted);
  font-size: 12px;
}

.feishu-binding-table :deep(.el-select) {
  width: 100%;
}

.feishu-writeback-box,
.feishu-risk-box {
  display: grid;
  gap: 12px;
  margin-top: 14px;
  padding: 14px;
  border: 1px solid var(--ux4-border-soft);
  border-radius: 14px;
  background: oklch(0.985 0.01 250);
}

.feishu-risk-box header {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  align-items: center;
}

.feishu-risk-box header strong {
  color: var(--ux4-text-strong);
}

.feishu-risk-box header span {
  color: var(--ux4-text-muted);
  font-size: 12px;
}

.feishu-risk-box article {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: 10px;
  align-items: flex-start;
  padding: 10px;
  border-radius: 10px;
  background: var(--ux4-surface);
}

.feishu-risk-box article div,
.feishu-preview-table div {
  display: grid;
  gap: 4px;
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

@media (max-width: 767px) {
  .project-management-topbar {
    gap: 12px;
    padding-top: 12px;
  }

  .project-management-topbar h1 {
    font-size: 24px;
  }

  .project-management-kpis {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .project-management-kpis article {
    min-height: 92px;
    padding: 12px;
  }

  .project-management-kpis strong {
    font-size: 22px;
  }

  .project-card-grid {
    gap: 12px;
  }

  .project-card__cover {
    min-height: 118px;
    padding: 14px;
  }

  .project-card__cover strong {
    font-size: 17px;
  }

  .project-card__body {
    gap: 12px;
    padding: 14px;
  }

  .project-card__mobile-status {
    display: grid;
    gap: 8px;
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .project-card__mobile-status span {
    background: oklch(0.972 0.018 255);
    border-radius: 999px;
    color: var(--ux4-text);
    font-size: 12px;
    overflow: hidden;
    padding: 6px 8px;
    text-align: center;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .project-card__metrics {
    grid-template-columns: 1fr;
  }

  .project-management-rail {
    display: none;
  }

  .project-management-pagination {
    overflow-x: auto;
  }

  .project-management-pagination :deep(.el-pagination__sizes) {
    display: none;
  }
}
</style>

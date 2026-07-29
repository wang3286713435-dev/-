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
        <span>可见合同总额</span>
        <strong>{{ formatMoney(totalContractAmount) }}</strong>
        <em>仅统计当前账号可见金额</em>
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
        </div>

        <section v-loading="loading" class="project-card-grid" aria-label="项目卡片">
          <article
            v-for="project in pagedProjects"
            :key="project.projectId"
            class="project-card"
            :class="{ 'is-active': activeProject?.projectId === project.projectId }"
            tabindex="0"
            @click="handleProjectCardClick(project)"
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
                <el-tag v-if="project.businessProfile?.profileSource === 'FEISHU'" size="small" type="primary" effect="plain">
                  飞书已同步
                </el-tag>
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
                <span>{{ canViewFinancialProfile(project) ? '回款进度' : '项目进度' }}</span>
                <strong>{{ paymentProgressText(project) }}</strong>
                <div><i :style="{ width: `${paymentProgressValue(project)}%` }"></i></div>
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
              <el-button
                v-if="activeProject.canEnterCollaboration"
                type="success"
                :loading="collaborationLaunchingProjectId === activeProject.projectId"
                @click="openCollaboration(activeProject)"
              >
                项目协同
              </el-button>
              <el-button @click="openProjectFiles(activeProject)">文件管理</el-button>
              <el-button @click="openBusinessDialog(activeProject)">维护属性</el-button>
            </div>
            <dl class="project-detail-list">
              <div>
                <dt>{{ canViewFinancialProfile(activeProject) ? '合同甲方' : '计划交付' }}</dt>
                <dd>{{ clientNameText(activeProject) }}</dd>
              </div>
              <div>
                <dt>{{ canViewFinancialProfile(activeProject) ? '合同金额' : '项目进度' }}</dt>
                <dd>{{ primaryAmountText(activeProject) }}</dd>
              </div>
              <div>
                <dt>{{ canViewFinancialProfile(activeProject) ? '已回款' : '成员' }}</dt>
                <dd>{{ receivedOrMemberText(activeProject) }}</dd>
              </div>
              <div>
                <dt>{{ canViewFinancialProfile(activeProject) ? '回款进度' : '数据权限' }}</dt>
                <dd>{{ paymentOrPermissionText(activeProject) }}</dd>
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
              <span>{{ canViewFinancialProfile(activeProject) ? '回款进度' : '项目进度' }}</span>
              <strong>{{ paymentProgressText(activeProject) }}</strong>
              <div><i :style="{ width: `${paymentProgressValue(activeProject)}%` }"></i></div>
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
import { computed, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Refresh, Search, Star, StarFilled } from '@element-plus/icons-vue';

import projectCoverImage from '@/assets/ux4/project-cover-reference.png';
import { issueCollaborationLaunchTicket } from '@/modules/core/api/collaboration';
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
  fetchProjectBusinessProfile,
  previewBoundProjectBusinessProfileFeishuWriteback,
  previewBoundProjectBusinessProfileFeishuSync,
  previewProjectBusinessProfileFeishuSync,
  previewProjectBusinessProfileImport,
  setAssetProjectFavorite,
  unbindProjectBusinessProfileFeishuRecord,
  updateProjectBusinessProfile,
  type AssetProject,
  type ProjectBusinessProfileFeishuBindingRow,
  type ProjectBusinessProfileFeishuWritebackResponse,
  type ProjectBusinessProfilePaymentRiskReminder,
  type ProjectBusinessProfile,
  type ProjectBusinessProfileFeishuSyncHealth,
  type ProjectBusinessProfileImportResponse,
  type ProjectBusinessProfilePayload
} from '@/modules/data-steward/api/dataSteward';

const router = useRouter();
const loading = ref(false);
const projects = ref<AssetProject[]>([]);
const keyword = ref('');
const pageNo = ref(1);
const pageSize = ref(12);
const activeProjectId = ref<number | null>(null);
const collaborationLaunchingProjectId = ref<number | null>(null);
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
const favoriteProjects = computed(() => projects.value.filter((item) => item.favorite).slice(0, 6));
const activeProject = computed(() => (
  filteredProjects.value.find((item) => item.projectId === activeProjectId.value)
  ?? pagedProjects.value[0]
  ?? filteredProjects.value[0]
  ?? null
));
const totalContractAmount = computed(() => projects.value.reduce((sum, item) => {
  if (!canViewFinancialProfile(item)) return sum;
  const profile = item.businessProfile;
  return sum + Number(profile?.contractAmount ?? profile?.budgetAmount ?? 0);
}, 0));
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

watch(pageSize, () => {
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

function handleProjectCardClick(project: AssetProject) {
  if (window.matchMedia('(max-width: 767px)').matches) {
    openProject(project);
    return;
  }
  selectProject(project);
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
  router.push({ name: 'data-steward-asset-detail', params: { projectId: project.projectId }, query: { tab: 'dashboard' } });
}

function openProjectFiles(project: AssetProject) {
  router.push({ name: 'data-steward-asset-detail', params: { projectId: project.projectId }, query: { tab: 'files' } });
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
  if (!canViewFinancialProfile(project)) {
    return `${projectProgress(project)}%`;
  }
  const percent = paymentProgressValue(project);
  const status = project.businessProfile?.paymentStatus || 'UNSET';
  if (status === 'UNSET' && percent === 0) return '待维护';
  return `${percent.toLocaleString('zh-CN', { maximumFractionDigits: 1 })}%`;
}

function paymentProgressValue(project: AssetProject) {
  if (!canViewFinancialProfile(project)) {
    return projectProgress(project);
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
    : `${projectProgress(project)}%`;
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

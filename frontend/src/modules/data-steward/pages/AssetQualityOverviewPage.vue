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

    <section v-if="ambiguityProjectId" class="quality-panel ambiguity-panel">
      <div class="ambiguity-panel__heading">
        <div>
          <span class="reconciliation-panel__eyebrow">项目管理员</span>
          <h2>文件位置待确认</h2>
        </div>
        <el-button :icon="Refresh" :loading="ambiguityLoading" @click="loadAmbiguities">刷新</el-button>
      </div>

      <el-empty
        v-if="!ambiguityLoading && !ambiguityItems.length"
        description="当前没有待确认文件"
        :image-size="72"
      />
      <article v-for="item in ambiguityItems" :key="item.itemId" class="ambiguity-item">
        <div class="ambiguity-item__source">
          <strong>{{ item.sourceFileName }}</strong>
          <span>{{ formatBytes(item.sourceSizeBytes) }}</span>
        </div>
        <el-radio-group v-model="ambiguitySelections[item.itemId]" class="ambiguity-candidates">
          <el-radio
            v-for="candidate in item.candidates"
            :key="candidate.fileId"
            :value="candidate.fileId"
            border
          >
            <span class="ambiguity-candidate">
              <strong>{{ candidate.fileName }}</strong>
              <small>{{ candidate.logicalDirectory }} · {{ formatBytes(candidate.sizeBytes) }}</small>
            </span>
          </el-radio>
        </el-radio-group>
        <el-button
          type="primary"
          :loading="ambiguitySubmittingId === item.itemId"
          :disabled="!ambiguitySelections[item.itemId]"
          @click="submitAmbiguity(item)"
        >
          确认对应文件
        </el-button>
      </article>
      <el-pagination
        v-if="ambiguityTotal > ambiguityPageSize"
        v-model:current-page="ambiguityPageNo"
        :page-size="ambiguityPageSize"
        :total="ambiguityTotal"
        layout="prev, pager, next"
        @current-change="loadAmbiguities"
      />
    </section>

    <section v-if="canViewFileGovernance" class="quality-panel file-governance-panel">
      <div class="file-governance-panel__heading">
        <div>
          <span class="reconciliation-panel__eyebrow">资产治理</span>
          <h2>文件来源与对象化</h2>
          <p>集中处理来源歧义、对象修复和需要项目管理员确认的文件治理组。</p>
        </div>
        <el-button
          :icon="Refresh"
          :loading="fileGovernanceLoading"
          @click="refreshFileGovernance"
        >
          刷新
        </el-button>
      </div>

      <div class="file-governance-summary" role="status" aria-live="polite">
        <div>
          <span>治理组</span>
          <strong>{{ formatCount(fileGovernanceTotalGroups) }}</strong>
        </div>
        <div>
          <span>受影响文件</span>
          <strong>{{ formatCount(fileGovernanceAffectedFileCount) }}</strong>
        </div>
        <div>
          <span>每项目人工目标</span>
          <strong>不超过 {{ formatCount(fileGovernanceManualGroupTarget) }} 组</strong>
        </div>
      </div>

      <el-alert
        v-if="fileGovernanceOverTarget"
        :title="fileGovernanceOverTargetTitle"
        type="warning"
        :closable="false"
        show-icon
      />

      <div class="file-governance-filters">
        <el-select
          v-model="fileGovernanceFilters.projectId"
          clearable
          filterable
          :placeholder="isSuperAdmin ? '全部可见项目' : '全部可管理项目'"
          @change="resetFileGovernancePage"
        >
          <el-option
            v-for="project in fileGovernanceProjectOptions"
            :key="project.projectId"
            :label="`${project.projectCode} · ${project.projectName}`"
            :value="project.projectId"
          />
        </el-select>
        <el-select
          v-model="fileGovernanceFilters.status"
          clearable
          placeholder="全部状态"
          @change="resetFileGovernancePage"
        >
          <el-option
            v-for="option in fileGovernanceStatusOptions"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
        <el-select
          v-model="fileGovernanceFilters.disposition"
          clearable
          placeholder="全部处置"
          @change="resetFileGovernancePage"
        >
          <el-option
            v-for="option in fileGovernanceDispositionOptions"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
      </div>

      <el-table
        v-loading="fileGovernanceLoading"
        :data="fileGovernanceItems"
        class="master-table file-governance-table--desktop"
        empty-text="当前筛选条件下暂无文件治理组"
        row-key="groupId"
      >
        <el-table-column label="项目" min-width="190">
          <template #default="{ row }">
            <div class="file-governance-project">
              <strong>{{ row.projectCode }}</strong>
              <span>{{ row.projectName }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="治理组" min-width="230">
          <template #default="{ row }">
            <div class="file-governance-file">
              <strong>{{ row.representativeFileName }}</strong>
              <span>{{ formatCount(row.affectedFileCount) }} 个受影响文件 · {{ formatCount(row.candidateCount) }} 个候选</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="问题与置信度" width="160">
          <template #default="{ row }">
            <div class="file-governance-tags">
              <el-tag :type="fileGovernanceIssueTag(row.issueType)" size="small">
                {{ fileGovernanceIssueLabel(row.issueType) }}
              </el-tag>
              <el-tag :type="fileGovernanceConfidenceTag(row.confidence)" size="small" effect="plain">
                {{ fileGovernanceConfidenceLabel(row.confidence) }}
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="原因" min-width="260">
          <template #default="{ row }">
            <span class="file-governance-copy">{{ row.reason || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="建议动作" min-width="210">
          <template #default="{ row }">
            <span class="file-governance-copy">{{ row.suggestedAction || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="130">
          <template #default="{ row }">
            <el-tag :type="fileGovernanceStatusTag(row.status)" size="small">
              {{ fileGovernanceStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="最近证据" width="170">
          <template #default="{ row }">{{ formatDate(row.lastEvidenceAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="190" fixed="right">
          <template #default="{ row }">
            <div class="file-governance-row-actions">
              <el-button text :icon="View" @click="openFileGovernanceDetails(row)">展开详情</el-button>
              <el-dropdown
                v-if="fileGovernanceActions(row).length"
                trigger="click"
                @command="handleFileGovernanceActionCommand(row, $event)"
              >
                <el-button text type="primary">
                  整改
                  <el-icon><ArrowDown /></el-icon>
                </el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item
                      v-for="action in fileGovernanceActions(row)"
                      :key="action"
                      :command="action"
                    >
                      {{ fileGovernanceActionLabel(action) }}
                    </el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
              <span v-else class="quality-muted">暂无可用动作</span>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <div v-loading="fileGovernanceLoading" class="file-governance-mobile-list">
        <el-empty
          v-if="!fileGovernanceLoading && !fileGovernanceItems.length"
          description="当前筛选条件下暂无文件治理组"
          :image-size="72"
        >
          <el-button :icon="Refresh" @click="refreshFileGovernance">刷新</el-button>
        </el-empty>
        <article
          v-for="row in fileGovernanceItems"
          :key="row.groupId"
          class="file-governance-mobile-item"
        >
          <div class="file-governance-mobile-item__header">
            <div>
              <strong>{{ row.representativeFileName }}</strong>
              <span>{{ row.projectCode }} · {{ row.projectName }}</span>
            </div>
            <el-tag :type="fileGovernanceStatusTag(row.status)" size="small">
              {{ fileGovernanceStatusLabel(row.status) }}
            </el-tag>
          </div>
          <div class="file-governance-mobile-item__meta">
            <span>{{ formatCount(row.affectedFileCount) }} 个受影响文件</span>
            <span>{{ formatCount(row.candidateCount) }} 个候选</span>
            <span>{{ fileGovernanceConfidenceLabel(row.confidence) }}</span>
          </div>
          <div class="file-governance-mobile-item__copy">
            <span>原因</span>
            <p>{{ row.reason || '-' }}</p>
          </div>
          <div class="file-governance-mobile-item__copy">
            <span>建议动作</span>
            <p>{{ row.suggestedAction || '-' }}</p>
          </div>
          <div class="file-governance-mobile-item__actions">
            <el-button text :icon="View" @click="openFileGovernanceDetails(row)">展开详情</el-button>
            <el-dropdown
              v-if="fileGovernanceActions(row).length"
              trigger="click"
              @command="handleFileGovernanceActionCommand(row, $event)"
            >
              <el-button text type="primary">
                整改
                <el-icon><ArrowDown /></el-icon>
              </el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item
                    v-for="action in fileGovernanceActions(row)"
                    :key="action"
                    :command="action"
                  >
                    {{ fileGovernanceActionLabel(action) }}
                  </el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </div>
        </article>
      </div>

      <div class="file-governance-pagination">
        <span>共 {{ formatCount(fileGovernanceTotalGroups) }} 组，影响 {{ formatCount(fileGovernanceAffectedFileCount) }} 个文件</span>
        <el-pagination
          v-model:current-page="fileGovernancePageNo"
          v-model:page-size="fileGovernancePageSize"
          layout="sizes, prev, pager, next"
          :page-sizes="[20, 50, 100]"
          :total="fileGovernanceTotalGroups"
          @current-change="loadFileSourceGovernanceGroups"
          @size-change="handleFileGovernancePageSizeChange"
        />
      </div>
    </section>

    <el-drawer
      v-if="canViewFileGovernance"
      v-model="fileGovernanceDrawerVisible"
      title="文件来源与对象化详情"
      size="min(680px, 96vw)"
    >
      <div v-loading="fileGovernanceDetailLoading" class="file-governance-detail">
        <el-alert
          v-if="fileGovernanceDetailError"
          :title="fileGovernanceDetailError"
          type="error"
          :closable="false"
          show-icon
        />
        <template v-if="selectedFileGovernanceGroup">
          <div class="file-governance-detail__heading">
            <div>
              <strong>{{ selectedFileGovernanceGroup.representativeFileName }}</strong>
              <span>{{ selectedFileGovernanceGroup.projectCode }} · {{ selectedFileGovernanceGroup.projectName }}</span>
            </div>
            <el-tag :type="fileGovernanceStatusTag(selectedFileGovernanceGroup.status)">
              {{ fileGovernanceStatusLabel(selectedFileGovernanceGroup.status) }}
            </el-tag>
          </div>

          <div class="file-governance-detail__summary">
            <div>
              <span>受影响文件</span>
              <strong>{{ formatCount(selectedFileGovernanceGroup.affectedFileCount) }}</strong>
            </div>
            <div>
              <span>候选</span>
              <strong>{{ formatCount(selectedFileGovernanceGroup.candidateCount) }}</strong>
            </div>
            <div>
              <span>置信度</span>
              <strong>{{ fileGovernanceConfidenceLabel(selectedFileGovernanceGroup.confidence) }}</strong>
            </div>
          </div>

          <div class="file-governance-detail__block">
            <span>明确原因</span>
            <p>{{ selectedFileGovernanceGroup.reason || '-' }}</p>
          </div>
          <div class="file-governance-detail__block">
            <span>建议动作</span>
            <p>{{ selectedFileGovernanceGroup.suggestedAction || '-' }}</p>
          </div>
          <div v-if="selectedFileGovernanceDetail?.aggregationReason" class="file-governance-detail__block">
            <span>聚合依据</span>
            <p>{{ selectedFileGovernanceDetail.aggregationReason }}</p>
          </div>
          <div class="file-governance-detail__evidence">
            <span>最近证据</span>
            <strong>{{ formatDate(selectedFileGovernanceGroup.lastEvidenceAt) }}</strong>
          </div>

          <div v-if="selectedFileGovernanceCandidates.length" class="file-governance-detail__list">
            <h3>候选文件</h3>
            <ul>
              <li v-for="candidate in selectedFileGovernanceCandidates" :key="candidate.candidateId">
                <strong>{{ candidate.fileName }}</strong>
                <span>{{ candidate.reason || fileGovernanceConfidenceLabel(candidate.confidence || '') }}</span>
              </li>
            </ul>
          </div>

          <div v-if="selectedFileGovernanceMembers.length" class="file-governance-detail__list">
            <h3>受影响成员</h3>
            <ul>
              <li v-for="member in selectedFileGovernanceMembers" :key="member.memberId">
                <strong>{{ member.fileName }}</strong>
                <span>{{ member.reason || fileGovernanceStatusLabel(member.status || '') }}</span>
              </li>
            </ul>
          </div>

          <div v-if="fileGovernanceActions(selectedFileGovernanceGroup).length" class="file-governance-detail__actions">
            <el-button
              v-for="action in fileGovernanceActions(selectedFileGovernanceGroup)"
              :key="action"
              :type="action === 'CONFIRM_SOFT_RETIREMENT' ? 'danger' : 'primary'"
              :plain="action !== 'CONFIRM_SOFT_RETIREMENT'"
              @click="openFileGovernanceResolve(selectedFileGovernanceGroup, action)"
            >
              {{ fileGovernanceActionLabel(action) }}
            </el-button>
          </div>
        </template>
      </div>
    </el-drawer>

    <el-dialog
      v-if="canViewFileGovernance"
      v-model="fileGovernanceResolveVisible"
      :title="fileGovernanceResolveAction ? fileGovernanceActionLabel(fileGovernanceResolveAction) : '整改确认'"
      width="min(560px, 94vw)"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <div v-if="fileGovernanceResolveTarget" class="file-governance-resolve">
        <el-alert
          :title="fileGovernanceResolveHint"
          type="warning"
          :closable="false"
          show-icon
        />
        <div class="file-governance-resolve__context">
          <strong>{{ fileGovernanceResolveTarget.representativeFileName }}</strong>
          <span>{{ fileGovernanceResolveTarget.projectCode }} · {{ fileGovernanceResolveTarget.projectName }}</span>
          <span>影响 {{ formatCount(fileGovernanceResolveTarget.affectedFileCount) }} 个文件</span>
        </div>
        <el-form label-position="top">
          <el-form-item v-if="fileGovernanceResolveAction === 'CONFIRM_RELOCATION'" label="对应候选">
            <el-select
              v-model="fileGovernanceResolveCandidateId"
              filterable
              placeholder="请选择确认对应的候选文件"
            >
              <el-option
                v-for="candidate in fileGovernanceResolveCandidates"
                :key="candidate.candidateId"
                :label="candidate.fileName"
                :value="candidate.candidateId"
              />
            </el-select>
            <span v-if="!fileGovernanceResolveCandidates.length" class="file-governance-resolve__help">
              当前详情没有可确认候选，请刷新证据后再试。
            </span>
          </el-form-item>
          <el-form-item label="备注（选填）">
            <el-input
              v-model="fileGovernanceResolveNote"
              type="textarea"
              :rows="3"
              maxlength="500"
              show-word-limit
              placeholder="填写判断依据或交接说明"
            />
          </el-form-item>
        </el-form>
        <el-alert
          v-if="fileGovernanceResolveError"
          :title="fileGovernanceResolveError"
          type="error"
          :closable="false"
          show-icon
        />
      </div>
      <template #footer>
        <el-button @click="fileGovernanceResolveVisible = false">取消</el-button>
        <el-button
          :type="fileGovernanceResolveAction === 'CONFIRM_SOFT_RETIREMENT' ? 'danger' : 'primary'"
          :loading="fileGovernanceResolving"
          :disabled="!fileGovernanceResolveReady"
          @click="submitFileGovernanceResolve"
        >
          进入二次确认
        </el-button>
      </template>
    </el-dialog>

    <section v-if="isSuperAdmin" class="quality-panel reconciliation-panel">
      <div class="reconciliation-panel__heading">
        <div>
          <span class="reconciliation-panel__eyebrow">仅超级管理员</span>
          <h2>历史台账治理</h2>
          <p>先复核匹配证据；只有人工确认的唯一重复记录，才可小批预览并二次确认软退役。</p>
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
          <el-button text :disabled="!selectedBatchId" @click="openExecutionDrawer">执行记录</el-button>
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
            <el-option label="已确认重复" value="APPROVED" />
            <el-option label="已软退役" value="RETIRED" />
            <el-option label="已回滚" value="ROLLED_BACK" />
          </el-select>
          <el-checkbox v-model="governanceFilters.blockedOnly" @change="resetGovernancePage">仅看业务引用阻塞</el-checkbox>
        </div>

        <div class="soft-retirement-toolbar">
          <div>
            <strong>已选 {{ selectedGovernanceItems.length }} 条</strong>
            <span>仅处理当前页已勾选记录，每批最多 100 条</span>
          </div>
          <div class="soft-retirement-toolbar__actions">
            <el-button
              :disabled="!pendingSelectedItems.length"
              :loading="governanceReviewLoading"
              @click="approveSelectedItems"
            >
              确认重复
            </el-button>
            <el-button
              :disabled="!approvedSelectionReady"
              :loading="softRetirementPreviewLoading"
              @click="previewSoftRetirement"
            >
              预览软退役
            </el-button>
            <el-button
              type="danger"
              plain
              :disabled="!softRetirementExecutable"
              :loading="softRetirementExecuting"
              @click="executeSoftRetirement"
            >
              执行软退役
            </el-button>
          </div>
        </div>

        <el-alert
          v-if="softRetirementPreview"
          :title="`只读预览：${softRetirementPreview.eligibleCount} 条可执行，${softRetirementPreview.blockedCount} 条已阻断`"
          :type="softRetirementPreview.blockedCount ? 'warning' : 'success'"
          :closable="false"
          show-icon
        >
          <template #default>预览没有修改台账，也没有读取或改动 NAS 文件内容。</template>
        </el-alert>

        <el-table
          ref="governanceTableRef"
          v-loading="governanceItemsLoading"
          :data="governanceItems"
          class="master-table"
          empty-text="当前筛选条件下暂无治理条目"
          row-key="itemId"
          @selection-change="handleGovernanceSelectionChange"
        >
          <el-table-column type="selection" width="46" :selectable="isGovernanceItemSelectable" />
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
          <el-table-column label="操作" width="210" fixed="right">
            <template #default="{ row }">
              <el-button
                v-if="row.reviewStatus === 'PENDING' && isGovernanceItemApprovable(row)"
                text
                type="primary"
                :disabled="selectedBatch?.status === 'CANCELED'"
                @click="reviewGovernanceItem(row, 'APPROVED')"
              >
                确认重复
              </el-button>
              <el-button
                v-if="!['REJECTED', 'RETIRED', 'ROLLED_BACK'].includes(row.reviewStatus)"
                text
                type="danger"
                :disabled="selectedBatch?.status === 'CANCELED'"
                @click="reviewGovernanceItem(row, 'REJECTED')"
              >
                标记不处理
              </el-button>
              <el-button
                v-if="row.reviewStatus === 'REJECTED'"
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

      <el-drawer v-model="executionDrawerVisible" title="软退役执行记录" size="min(720px, 92vw)">
        <div v-loading="executionLoading" class="execution-list">
          <el-empty v-if="!executionLoading && !softRetirementExecutions.length" description="暂无执行记录" />
          <article
            v-for="execution in softRetirementExecutions"
            :key="execution.executionId"
            class="execution-record"
          >
            <div class="execution-record__header">
              <div>
                <strong>执行 #{{ execution.executionId }}</strong>
                <span>{{ formatDate(execution.executedAt) }} · {{ execution.itemCount }} 条</span>
              </div>
              <el-tag :type="executionStatusTag(execution.status)">
                {{ executionStatusLabel(execution.status) }}
              </el-tag>
            </div>
            <p v-if="execution.failureReason" class="execution-record__failure">{{ execution.failureReason }}</p>
            <ul v-if="execution.items.length" class="execution-record__items">
              <li v-for="item in execution.items" :key="item.executionItemId">
                <span>{{ item.sourceFileName }}</span>
                <small>{{ item.status === 'ROLLED_BACK' ? '已恢复旧台账状态' : '旧台账已软退役' }}</small>
              </li>
            </ul>
            <div v-if="execution.status === 'SUCCEEDED'" class="execution-record__actions">
              <el-button text type="danger" @click="rollbackSoftRetirement(execution)">回滚本次执行</el-button>
            </div>
          </article>
        </div>
      </el-drawer>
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
import { computed, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ArrowDown, Refresh, View } from '@element-plus/icons-vue';

import {
  cancelReconciliationGovernanceBatch,
  createReconciliationGovernanceBatch,
  executeReconciliationSoftRetirement,
  fetchAssetQualityOverview,
  fetchFileSourceGovernanceGroup,
  fetchFileSourceGovernanceGroups,
  fetchReconciliationGovernanceBatches,
  fetchReconciliationGovernanceItems,
  fetchRelocationAmbiguities,
  fetchReconciliationSoftRetirementExecutions,
  fetchStorageReconciliationOverview,
  previewReconciliationSoftRetirement,
  previewReconciliationGovernance,
  reviewReconciliationGovernanceItem,
  resolveFileSourceGovernanceGroup,
  resolveRelocationAmbiguity,
  rollbackReconciliationSoftRetirement,
  type AssetQualityOverview,
  type FileSourceGovernanceAction,
  type FileSourceGovernanceCandidateId,
  type FileSourceGovernanceGroup,
  type FileSourceGovernanceGroupDetail,
  type ReconciliationGovernanceBatch,
  type ReconciliationGovernanceItem,
  type ReconciliationGovernancePreview,
  type RelocationAmbiguityItem,
  type ReconciliationSoftRetirementExecution,
  type ReconciliationSoftRetirementPreview,
  type StorageReconciliationOverview
} from '@/modules/data-steward/api/dataSteward';
import { useAuthStore } from '@/stores/auth';

const router = useRouter();
const route = useRoute();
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
const governanceTableRef = ref<{ clearSelection: () => void } | null>(null);
const selectedGovernanceItems = ref<ReconciliationGovernanceItem[]>([]);
const governanceReviewLoading = ref(false);
const softRetirementPreviewLoading = ref(false);
const softRetirementExecuting = ref(false);
const softRetirementPreview = ref<ReconciliationSoftRetirementPreview | null>(null);
const softRetirementExecutions = ref<ReconciliationSoftRetirementExecution[]>([]);
const executionDrawerVisible = ref(false);
const executionLoading = ref(false);
const governanceItemsTotal = ref(0);
const governancePageNo = ref(1);
const governancePageSize = ref(20);
const governanceFilters = reactive({
  matchStatus: '',
  reviewStatus: '',
  blockedOnly: false
});
const ambiguityLoading = ref(false);
const ambiguitySubmittingId = ref<number | null>(null);
const ambiguityItems = ref<RelocationAmbiguityItem[]>([]);
const ambiguitySelections = reactive<Record<number, number | undefined>>({});
const ambiguityPageNo = ref(1);
const ambiguityPageSize = 20;
const ambiguityTotal = ref(0);
const fileGovernanceLoading = ref(false);
const fileGovernanceItems = ref<FileSourceGovernanceGroup[]>([]);
const fileGovernanceTotalGroups = ref(0);
const fileGovernanceAffectedFileCount = ref(0);
const fileGovernanceManualGroupTarget = ref(100);
const fileGovernanceOverTarget = ref(false);
const fileGovernancePageNo = ref(1);
const fileGovernancePageSize = ref(20);
const fileGovernanceFilters = reactive({
  projectId: routePositiveInteger(route.query.projectId),
  status: routeQueryString(route.query.status) ?? '',
  disposition: routeQueryString(route.query.disposition) ?? ''
});
const fileGovernanceDetails = reactive<Record<string, FileSourceGovernanceGroupDetail>>({});
const fileGovernanceDrawerVisible = ref(false);
const fileGovernanceDetailLoading = ref(false);
const fileGovernanceDetailError = ref('');
const selectedFileGovernanceGroupId = ref<string | null>(null);
const fileGovernanceResolveVisible = ref(false);
const fileGovernanceResolveTarget = ref<FileSourceGovernanceGroup | null>(null);
const fileGovernanceResolveAction = ref<FileSourceGovernanceAction | null>(null);
const fileGovernanceResolveCandidateId = ref<FileSourceGovernanceCandidateId | null>(null);
const fileGovernanceResolveNote = ref('');
const fileGovernanceResolveError = ref('');
const fileGovernanceResolving = ref(false);
let fileGovernanceRequestSequence = 0;
let fileGovernanceDetailRequestSequence = 0;
const sourceOptions = [
  { label: '真实NAS', value: 'REAL_NAS' },
  { label: '全部', value: 'ALL' }
];
const fileGovernanceStatusOptions = [
  { label: '等待确认', value: 'PENDING' },
  { label: '已自动处理', value: 'AUTO_RESOLVED' },
  { label: '已暂缓', value: 'DEFERRED' },
  { label: '已解决', value: 'RESOLVED' }
];
const fileGovernanceDispositionOptions = [
  { label: '等待项目治理', value: 'GOVERNANCE_REQUIRED' },
  { label: '等待来源稳定', value: 'WAIT_SOURCE_STABILITY' },
  { label: '可自动重试', value: 'AUTO_RETRY' },
  { label: '重分类后重试', value: 'RECLASSIFY_AND_RETRY' },
  { label: '对象修复', value: 'OBJECT_REPAIR_REQUIRED' },
  { label: '项目已熔断', value: 'PROJECT_CIRCUIT_OPEN' },
  { label: '全局已暂停', value: 'GLOBAL_PAUSED' }
];
const fileGovernanceActionValues = new Set<FileSourceGovernanceAction>([
  'CONFIRM_RELOCATION',
  'MARK_INDEPENDENT_COPY',
  'REQUEST_RESCAN',
  'CONFIRM_SOFT_RETIREMENT',
  'DEFER'
]);
const isSuperAdmin = computed(() => authStore.currentUser?.username?.toLowerCase() === 'admin');
const fileGovernanceAdminProjects = computed(() => (authStore.currentUser?.projects ?? [])
  .filter((project) => project.roleCode === 'PROJECT_ADMIN'));
const canViewFileGovernance = computed(() =>
  isSuperAdmin.value || fileGovernanceAdminProjects.value.length > 0
);
const ambiguityProjectId = computed(() => {
  const raw = Array.isArray(route.query.ambiguityProjectId)
    ? route.query.ambiguityProjectId[0]
    : route.query.ambiguityProjectId;
  const parsed = Number(raw);
  return Number.isInteger(parsed) && parsed > 0 ? parsed : null;
});
const fileGovernanceRouteGroupId = computed(() => routeQueryString(route.query.groupId) ?? null);
const fileGovernanceRouteContextKey = computed(() => [
  routeQueryString(route.query.projectId) ?? '',
  routeQueryString(route.query.status) ?? '',
  routeQueryString(route.query.disposition) ?? '',
  fileGovernanceRouteGroupId.value ?? ''
].join('|'));
const fileGovernanceProjectOptions = computed(() => {
  const options = new Map<number, { projectId: number; projectCode: string; projectName: string }>();
  const projects = isSuperAdmin.value
    ? authStore.currentUser?.projects ?? []
    : fileGovernanceAdminProjects.value;
  for (const project of projects) {
    options.set(project.id, {
      projectId: project.id,
      projectCode: project.code,
      projectName: project.name
    });
  }
  if (isSuperAdmin.value) {
    for (const item of fileGovernanceItems.value) {
      options.set(item.projectId, {
        projectId: item.projectId,
        projectCode: item.projectCode,
        projectName: item.projectName
      });
    }
  }
  return [...options.values()].sort((left, right) =>
    `${left.projectCode}${left.projectName}`.localeCompare(`${right.projectCode}${right.projectName}`, 'zh-CN')
  );
});
const selectedFileGovernanceGroup = computed<FileSourceGovernanceGroup | null>(() => {
  const groupId = selectedFileGovernanceGroupId.value;
  if (!groupId) return null;
  return fileGovernanceDetails[groupId]
    ?? fileGovernanceItems.value.find((item) => item.groupId === groupId)
    ?? null;
});
const selectedFileGovernanceDetail = computed(() => {
  const groupId = selectedFileGovernanceGroupId.value;
  return groupId ? fileGovernanceDetails[groupId] ?? null : null;
});
const selectedFileGovernanceCandidates = computed(() => selectedFileGovernanceDetail.value?.candidates ?? []);
const selectedFileGovernanceMembers = computed(() => selectedFileGovernanceDetail.value?.members ?? []);
const fileGovernanceResolveCandidates = computed(() => {
  const groupId = fileGovernanceResolveTarget.value?.groupId;
  return groupId ? fileGovernanceDetails[groupId]?.candidates ?? [] : [];
});
const fileGovernanceResolveReady = computed(() => {
  if (!fileGovernanceResolveTarget.value || !fileGovernanceResolveAction.value || fileGovernanceResolving.value) {
    return false;
  }
  return fileGovernanceResolveAction.value !== 'CONFIRM_RELOCATION'
    || fileGovernanceResolveCandidateId.value !== null;
});
const fileGovernanceResolveHint = computed(() => {
  const action = fileGovernanceResolveAction.value;
  if (!action) return '提交前将再次确认，后端会复核权限、证据和行版本。';
  return {
    CONFIRM_RELOCATION: '确认候选只会更新平台来源对应关系，不会移动、删除或重命名文件。',
    MARK_INDEPENDENT_COPY: '该组将保留为独立业务副本，不会与其他文件记录合并。',
    REQUEST_RESCAN: '平台将请求重新巡检并等待新证据，不会直接改动文件台账。',
    CONFIRM_SOFT_RETIREMENT: '仅确认符合门禁的历史重复台账软退役，不会删除 NAS 或对象存储字节。',
    DEFER: '该治理组将暂缓处理，其他健康文件仍可继续对象化。'
  }[action];
});
const fileGovernanceOverTargetTitle = computed(() => {
  const project = fileGovernanceProjectOptions.value.find(
    (item) => item.projectId === fileGovernanceFilters.projectId
  );
  const scope = project ? `${project.projectCode} · ${project.projectName}` : '当前可见范围';
  return `${scope}超过每项目 ${formatCount(fileGovernanceManualGroupTarget.value)} 组人工目标，需要管理员集中处理；${formatCount(fileGovernanceAffectedFileCount.value)} 个受影响文件仍完整保留。`;
});
const governanceProjects = computed(() => [...(reconciliationOverview.value?.projects ?? [])]
  .sort((left, right) => right.missingCandidateCount - left.missingCandidateCount));
const selectedBatch = computed(() => governanceBatches.value.find(
  (batch) => batch.batchId === selectedBatchId.value
) ?? null);
const governanceSummary = computed(() => selectedBatch.value ?? governancePreview.value);
const pendingSelectedItems = computed(() => selectedGovernanceItems.value.filter(
  (item) => item.reviewStatus === 'PENDING'
));
const approvedSelectionReady = computed(() => selectedGovernanceItems.value.length > 0
  && selectedGovernanceItems.value.length <= 100
  && selectedGovernanceItems.value.every((item) => item.reviewStatus === 'APPROVED')
  && selectedBatch.value?.status !== 'CANCELED');
const softRetirementExecutable = computed(() => {
  const preview = softRetirementPreview.value;
  if (!preview || !approvedSelectionReady.value || preview.blockedCount > 0) return false;
  if (preview.batchVersion !== selectedBatch.value?.batchVersion) return false;
  const selectedIds = selectedGovernanceItems.value.map((item) => item.itemId).sort((a, b) => a - b);
  const previewIds = preview.rows.map((item) => item.itemId).sort((a, b) => a - b);
  return selectedIds.join(',') === previewIds.join(',');
});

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
    const requests: Array<Promise<unknown>> = [loadQualityOverview(assetSource)];
    if (isSuperAdmin.value) {
      requests.push(loadGovernanceProjects());
    }
    if (ambiguityProjectId.value) {
      requests.push(loadAmbiguities());
    }
    if (canViewFileGovernance.value) {
      requests.push(loadFileSourceGovernanceGroups());
    }
    await Promise.allSettled(requests);
  } finally {
    loading.value = false;
  }
  if (canViewFileGovernance.value && fileGovernanceRouteGroupId.value) {
    await openFileGovernanceDetails(fileGovernanceRouteGroupId.value);
  }
}

async function loadQualityOverview(assetSource?: string) {
  try {
    overview.value = await fetchAssetQualityOverview(undefined, assetSource);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '数据质量体检加载失败');
  }
}

watch(ambiguityProjectId, async (projectId, previousProjectId) => {
  if (projectId === previousProjectId) return;
  ambiguityPageNo.value = 1;
  ambiguityItems.value = [];
  ambiguityTotal.value = 0;
  if (projectId) {
    await loadAmbiguities();
  }
});

watch(fileGovernanceRouteContextKey, async (nextContext, previousContext) => {
  if (nextContext === previousContext) return;
  if (!canViewFileGovernance.value) {
    closeFileGovernanceUi();
    return;
  }
  fileGovernanceFilters.projectId = normalizeFileGovernanceProjectId(
    routePositiveInteger(route.query.projectId)
  );
  fileGovernanceFilters.status = routeQueryString(route.query.status) ?? '';
  fileGovernanceFilters.disposition = routeQueryString(route.query.disposition) ?? '';
  fileGovernancePageNo.value = 1;
  await loadFileSourceGovernanceGroups();
  if (fileGovernanceRouteGroupId.value) {
    await openFileGovernanceDetails(fileGovernanceRouteGroupId.value);
  } else {
    fileGovernanceDrawerVisible.value = false;
    selectedFileGovernanceGroupId.value = null;
  }
});

async function loadAmbiguities() {
  if (!ambiguityProjectId.value) return;
  ambiguityLoading.value = true;
  try {
    const page = await fetchRelocationAmbiguities(ambiguityProjectId.value, {
      pageNo: ambiguityPageNo.value,
      pageSize: ambiguityPageSize
    });
    ambiguityItems.value = page.items;
    ambiguityTotal.value = page.total;
    for (const item of page.items) {
      if (!item.candidates.some((candidate) => candidate.fileId === ambiguitySelections[item.itemId])) {
        ambiguitySelections[item.itemId] = undefined;
      }
    }
  } catch (error) {
    ElMessage.error(errorMessage(error, '待确认文件加载失败'));
  } finally {
    ambiguityLoading.value = false;
  }
}

async function submitAmbiguity(item: RelocationAmbiguityItem) {
  const candidateFileId = ambiguitySelections[item.itemId];
  if (!ambiguityProjectId.value || !candidateFileId) return;
  try {
    await ElMessageBox.confirm(
      '确认后只更新平台台账对应关系，不会移动、删除或改名任何文件。',
      '确认对应文件',
      { type: 'warning', confirmButtonText: '确认提交', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  ambiguitySubmittingId.value = item.itemId;
  try {
    await resolveRelocationAmbiguity(
      ambiguityProjectId.value,
      item.batchId,
      item.itemId,
      { candidateFileId, rowVersion: item.rowVersion }
    );
    ElMessage.success('文件对应关系已确认');
    await loadAmbiguities();
  } catch (error) {
    ElMessage.error(errorMessage(error, '文件对应关系提交失败'));
  } finally {
    ambiguitySubmittingId.value = null;
  }
}

async function loadFileSourceGovernanceGroups() {
  if (!canViewFileGovernance.value) return;
  fileGovernanceFilters.projectId = normalizeFileGovernanceProjectId(
    fileGovernanceFilters.projectId
  );
  const requestSequence = ++fileGovernanceRequestSequence;
  fileGovernanceLoading.value = true;
  try {
    const page = await fetchFileSourceGovernanceGroups({
      projectId: fileGovernanceFilters.projectId ?? undefined,
      status: fileGovernanceFilters.status || undefined,
      disposition: fileGovernanceFilters.disposition || undefined,
      pageNo: fileGovernancePageNo.value,
      pageSize: fileGovernancePageSize.value
    });
    if (requestSequence !== fileGovernanceRequestSequence) return;
    fileGovernanceItems.value = page.items ?? [];
    fileGovernanceTotalGroups.value = Number(page.totalGroups ?? 0);
    fileGovernanceAffectedFileCount.value = Number(page.affectedFileCount ?? 0);
    fileGovernanceManualGroupTarget.value = Number(page.manualGroupTarget ?? 100);
    fileGovernanceOverTarget.value = Boolean(page.overTarget);
  } catch (error) {
    if (requestSequence !== fileGovernanceRequestSequence) return;
    ElMessage.error(errorMessage(error, '文件来源与对象化治理组加载失败'));
  } finally {
    if (requestSequence === fileGovernanceRequestSequence) {
      fileGovernanceLoading.value = false;
    }
  }
}

async function refreshFileGovernance() {
  await loadFileSourceGovernanceGroups();
  if (fileGovernanceDrawerVisible.value && selectedFileGovernanceGroupId.value) {
    await loadFileGovernanceDetail(selectedFileGovernanceGroupId.value);
  }
}

async function resetFileGovernancePage() {
  fileGovernancePageNo.value = 1;
  fileGovernanceDrawerVisible.value = false;
  selectedFileGovernanceGroupId.value = null;
  await loadFileSourceGovernanceGroups();
}

async function handleFileGovernancePageSizeChange() {
  fileGovernancePageNo.value = 1;
  await loadFileSourceGovernanceGroups();
}

async function openFileGovernanceDetails(group: FileSourceGovernanceGroup | string) {
  if (!canViewFileGovernance.value) return;
  const groupId = typeof group === 'string' ? group : group.groupId;
  selectedFileGovernanceGroupId.value = groupId;
  fileGovernanceDrawerVisible.value = true;
  fileGovernanceDetailError.value = '';
  await loadFileGovernanceDetail(groupId);
}

async function loadFileGovernanceDetail(groupId: string) {
  if (!canViewFileGovernance.value) return null;
  const requestSequence = ++fileGovernanceDetailRequestSequence;
  fileGovernanceDetailLoading.value = true;
  fileGovernanceDetailError.value = '';
  try {
    const detail = await fetchFileSourceGovernanceGroup(groupId);
    fileGovernanceDetails[groupId] = detail;
    return detail;
  } catch (error) {
    const message = errorMessage(error, '文件治理组详情加载失败');
    if (requestSequence === fileGovernanceDetailRequestSequence) {
      fileGovernanceDetailError.value = message;
    }
    return null;
  } finally {
    if (requestSequence === fileGovernanceDetailRequestSequence) {
      fileGovernanceDetailLoading.value = false;
    }
  }
}

function handleFileGovernanceActionCommand(
  group: FileSourceGovernanceGroup,
  command: string | number | object
) {
  if (typeof command !== 'string' || !isFileGovernanceAction(command)) return;
  if (!fileGovernanceActions(group).includes(command)) return;
  void openFileGovernanceResolve(group, command);
}

async function openFileGovernanceResolve(
  group: FileSourceGovernanceGroup,
  action: FileSourceGovernanceAction
) {
  if (!canViewFileGovernance.value) return;
  if (!fileGovernanceActions(group).includes(action)) return;
  let latestGroup: FileSourceGovernanceGroup = fileGovernanceDetails[group.groupId] ?? group;
  if (!fileGovernanceDetails[group.groupId]) {
    const detail = await loadFileGovernanceDetail(group.groupId);
    if (detail) latestGroup = detail;
  }
  if (!fileGovernanceActions(latestGroup).includes(action)) {
    ElMessage.warning('该动作已不在后端允许范围内，请刷新治理组后重试。');
    return;
  }
  fileGovernanceResolveTarget.value = latestGroup;
  fileGovernanceResolveAction.value = action;
  const candidates = fileGovernanceDetails[group.groupId]?.candidates ?? [];
  fileGovernanceResolveCandidateId.value = action === 'CONFIRM_RELOCATION' && candidates.length === 1
    ? candidates[0].candidateId
    : null;
  fileGovernanceResolveNote.value = '';
  fileGovernanceResolveError.value = '';
  fileGovernanceResolveVisible.value = true;
}

async function submitFileGovernanceResolve() {
  if (!canViewFileGovernance.value) return;
  const target = fileGovernanceResolveTarget.value;
  const action = fileGovernanceResolveAction.value;
  if (!target || !action || !fileGovernanceResolveReady.value) return;
  if (!fileGovernanceActions(target).includes(action)) {
    fileGovernanceResolveError.value = '该动作已不在后端允许范围内，请刷新后重试。';
    return;
  }
  try {
    await ElMessageBox.confirm(
      fileGovernanceConfirmMessage(target, action),
      '二次确认',
      {
        type: 'warning',
        confirmButtonText: '确认提交',
        cancelButtonText: '返回检查'
      }
    );
  } catch {
    return;
  }

  fileGovernanceResolving.value = true;
  fileGovernanceResolveError.value = '';
  try {
    const note = fileGovernanceResolveNote.value.trim();
    const detail = await resolveFileSourceGovernanceGroup(target.groupId, {
      action,
      rowVersion: target.rowVersion,
      ...(action === 'CONFIRM_RELOCATION' && fileGovernanceResolveCandidateId.value !== null
        ? { candidateId: fileGovernanceResolveCandidateId.value }
        : {}),
      ...(note ? { note } : {})
    });
    fileGovernanceDetails[target.groupId] = detail;
    fileGovernanceResolveTarget.value = detail;
    fileGovernanceResolveVisible.value = false;
    await loadFileSourceGovernanceGroups();
    ElMessage.success(`${fileGovernanceActionLabel(action)}已提交`);
  } catch (error) {
    fileGovernanceResolveError.value = errorMessage(error, `${fileGovernanceActionLabel(action)}失败`);
  } finally {
    fileGovernanceResolving.value = false;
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
  clearGovernanceSelection();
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
  clearGovernanceSelection();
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
    clearGovernanceSelection();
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
  reviewStatus: 'PENDING' | 'REJECTED' | 'APPROVED'
) {
  const action = reviewStatus === 'REJECTED'
    ? '标记不处理'
    : reviewStatus === 'APPROVED' ? '确认重复' : '恢复待复核';
  const explanation = reviewStatus === 'APPROVED'
    ? '确认后仅获得进入软退役预览的资格，不会立即修改旧台账或文件。'
    : '此操作只更新草案复核状态。';
  try {
    await ElMessageBox.confirm(
      `${action}“${item.sourceFileName}”？${explanation}`,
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

function handleGovernanceSelectionChange(rows: ReconciliationGovernanceItem[]) {
  selectedGovernanceItems.value = rows.slice(0, 100);
  softRetirementPreview.value = null;
}

function clearGovernanceSelection() {
  selectedGovernanceItems.value = [];
  softRetirementPreview.value = null;
  governanceTableRef.value?.clearSelection();
}

function isGovernanceItemApprovable(item: ReconciliationGovernanceItem) {
  const references = item.ownershipReferenceCount + item.deliveryReferenceCount
    + item.modelReferenceCount + item.activeObjectVersionCount;
  return item.matchStatus === 'UNIQUE'
    && item.candidateCount === 1
    && Boolean(item.candidateFileId)
    && !item.blockCode
    && references === 0
    && ['SOURCE_MISSING_CONFIRMED', 'SOURCE_RELOCATED_CANDIDATE'].includes(item.sourceStateBefore);
}

function isGovernanceItemSelectable(item: ReconciliationGovernanceItem) {
  return selectedBatch.value?.status !== 'CANCELED'
    && ['PENDING', 'APPROVED'].includes(item.reviewStatus)
    && isGovernanceItemApprovable(item);
}

async function approveSelectedItems() {
  const items = pendingSelectedItems.value;
  if (!items.length) return;
  try {
    await ElMessageBox.confirm(
      `确认将所选 ${items.length} 条唯一匹配记录标记为“确认重复”？这一步不会软退役台账，也不会改动 NAS 文件。`,
      '批量确认重复',
      { confirmButtonText: '确认重复', cancelButtonText: '取消', type: 'warning' }
    );
  } catch {
    return;
  }
  governanceReviewLoading.value = true;
  try {
    for (const item of items) {
      await reviewReconciliationGovernanceItem(item.batchId, item.itemId, {
        reviewStatus: 'APPROVED',
        rowVersion: item.rowVersion
      });
    }
    await loadGovernanceBatches(selectedBatchId.value ?? undefined);
    ElMessage.success(`${items.length} 条记录已确认重复，可重新勾选后执行只读预览。`);
  } catch (error) {
    await loadGovernanceBatches(selectedBatchId.value ?? undefined);
    ElMessage.error(errorMessage(error, '批量确认重复失败'));
  } finally {
    governanceReviewLoading.value = false;
  }
}

async function previewSoftRetirement() {
  if (!selectedBatch.value || !approvedSelectionReady.value) return;
  softRetirementPreviewLoading.value = true;
  try {
    softRetirementPreview.value = await previewReconciliationSoftRetirement(selectedBatch.value.batchId, {
      itemIds: selectedGovernanceItems.value.map((item) => item.itemId),
      batchVersion: selectedBatch.value.batchVersion,
      requestId: createRequestId()
    });
    const preview = softRetirementPreview.value;
    if (preview.blockedCount > 0) {
      ElMessage.warning('预览发现证据变化，当前批次不可执行，请刷新后重新复核。');
    } else {
      ElMessage.success(`只读预览通过：${preview.eligibleCount} 条可进入人工确认执行。`);
    }
  } catch (error) {
    softRetirementPreview.value = null;
    ElMessage.error(errorMessage(error, '软退役预览失败'));
  } finally {
    softRetirementPreviewLoading.value = false;
  }
}

async function executeSoftRetirement() {
  const batch = selectedBatch.value;
  const preview = softRetirementPreview.value;
  if (!batch || !preview || !softRetirementExecutable.value) return;
  try {
    await ElMessageBox.confirm(
      `将软退役 ${preview.eligibleCount} 条已确认的旧台账记录。操作只做数据库软删除并保留回滚快照，不会移动、删除、改名或覆盖 NAS/MinIO 文件。`,
      '二次确认软退役',
      { confirmButtonText: '确认执行', cancelButtonText: '取消', type: 'warning' }
    );
  } catch {
    return;
  }
  softRetirementExecuting.value = true;
  try {
    const execution = await executeReconciliationSoftRetirement(batch.batchId, {
      itemIds: preview.rows.map((item) => item.itemId),
      batchVersion: preview.batchVersion,
      requestId: preview.requestId
    });
    ElMessage.success(`执行 #${execution.executionId} 已完成，共软退役 ${execution.itemCount} 条旧台账。`);
    await loadGovernanceBatches(batch.batchId);
    await openExecutionDrawer();
  } catch (error) {
    ElMessage.error(errorMessage(error, '软退役执行失败，平台未执行部分成功'));
  } finally {
    softRetirementExecuting.value = false;
  }
}

async function openExecutionDrawer() {
  if (!selectedBatchId.value) return;
  executionDrawerVisible.value = true;
  executionLoading.value = true;
  try {
    softRetirementExecutions.value = await fetchReconciliationSoftRetirementExecutions(selectedBatchId.value);
  } catch (error) {
    ElMessage.error(errorMessage(error, '执行记录加载失败'));
  } finally {
    executionLoading.value = false;
  }
}

async function rollbackSoftRetirement(execution: ReconciliationSoftRetirementExecution) {
  try {
    await ElMessageBox.confirm(
      `回滚执行 #${execution.executionId}，恢复其中 ${execution.itemCount} 条旧台账状态？如记录或业务引用已变化，后端会拒绝回滚。`,
      '确认回滚',
      { confirmButtonText: '确认回滚', cancelButtonText: '取消', type: 'warning' }
    );
  } catch {
    return;
  }
  executionLoading.value = true;
  try {
    await rollbackReconciliationSoftRetirement(execution.executionId, {
      executionVersion: execution.executionVersion,
      requestId: createRequestId()
    });
    ElMessage.success(`执行 #${execution.executionId} 已回滚。`);
    await loadGovernanceBatches(execution.batchId);
    await openExecutionDrawer();
  } catch (error) {
    ElMessage.error(errorMessage(error, '回滚失败'));
  } finally {
    executionLoading.value = false;
  }
}

function createRequestId() {
  const cryptoApi = typeof globalThis.crypto === 'undefined' ? null : globalThis.crypto;
  if (cryptoApi && typeof cryptoApi.randomUUID === 'function') {
    return cryptoApi.randomUUID();
  }
  const bytes = new Uint8Array(16);
  if (cryptoApi) {
    cryptoApi.getRandomValues(bytes);
  } else {
    for (let index = 0; index < bytes.length; index += 1) {
      bytes[index] = Math.floor(Math.random() * 256);
    }
  }
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const value = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
  return `${value.slice(0, 8)}-${value.slice(8, 12)}-${value.slice(12, 16)}-${value.slice(16, 20)}-${value.slice(20)}`;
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

function routeQueryString(value: unknown) {
  if (Array.isArray(value)) return value[0] ? String(value[0]) : undefined;
  return value === undefined || value === null || value === '' ? undefined : String(value);
}

function routePositiveInteger(value: unknown) {
  const parsed = Number(routeQueryString(value));
  return Number.isInteger(parsed) && parsed > 0 ? parsed : null;
}

function normalizeFileGovernanceProjectId(projectId: number | null) {
  if (projectId === null || isSuperAdmin.value) return projectId;
  return fileGovernanceAdminProjects.value.some((project) => project.id === projectId)
    ? projectId
    : null;
}

function closeFileGovernanceUi() {
  fileGovernanceDrawerVisible.value = false;
  selectedFileGovernanceGroupId.value = null;
  fileGovernanceResolveVisible.value = false;
  fileGovernanceResolveTarget.value = null;
  fileGovernanceResolveAction.value = null;
  fileGovernanceResolveCandidateId.value = null;
}

function isFileGovernanceAction(value: unknown): value is FileSourceGovernanceAction {
  return typeof value === 'string'
    && fileGovernanceActionValues.has(value as FileSourceGovernanceAction);
}

function fileGovernanceActions(group: FileSourceGovernanceGroup) {
  return Array.isArray(group.allowedActions)
    ? group.allowedActions.filter(isFileGovernanceAction)
    : [];
}

function fileGovernanceActionLabel(action: FileSourceGovernanceAction) {
  return {
    CONFIRM_RELOCATION: '确认改名或移动',
    MARK_INDEPENDENT_COPY: '标记为独立副本',
    REQUEST_RESCAN: '要求重新巡检',
    CONFIRM_SOFT_RETIREMENT: '确认历史台账软退役',
    DEFER: '暂缓处理'
  }[action];
}

function fileGovernanceConfirmMessage(
  group: FileSourceGovernanceGroup,
  action: FileSourceGovernanceAction
) {
  if (action === 'CONFIRM_RELOCATION') {
    const candidate = fileGovernanceResolveCandidates.value.find(
      (item) => item.candidateId === fileGovernanceResolveCandidateId.value
    );
    return `确认将“${group.representativeFileName}”对应到候选“${candidate?.fileName ?? '已选候选'}”？平台不会移动、删除或重命名文件。`;
  }
  if (action === 'CONFIRM_SOFT_RETIREMENT') {
    return `确认对该组 ${formatCount(group.affectedFileCount)} 个受影响文件提交历史重复台账软退役？后端会逐项复核引用、证据和行版本，不会删除文件字节。`;
  }
  return `确认对“${group.representativeFileName}”执行“${fileGovernanceActionLabel(action)}”？后端会重新校验项目权限、证据和行版本。`;
}

function fileGovernanceIssueLabel(value: string) {
  return ({
    RELOCATION_AMBIGUITY: '移动对应歧义',
    SOURCE_RELOCATION_AMBIGUITY: '移动对应歧义',
    SOURCE_REPLACEMENT_AMBIGUITY: '旧来源多候选',
    INDEPENDENT_COPY_AMBIGUITY: '独立副本待确认',
    SOURCE_MISSING: '来源缺失',
    SOURCE_UNSTABLE: '来源变化中',
    DUPLICATE_LEDGER: '历史重复台账',
    SOFT_RETIREMENT_CANDIDATE: '软退役候选',
    STALE_UNREFERENCED_LEDGER: '历史空台账待闭环',
    OBJECT_REPAIR_REQUIRED: '对象待修复',
    RETRYABLE_FAILURE: '可恢复失败',
    UNCLASSIFIED_FAILURE: '失败待分类',
    OBJECTIFICATION_SOURCE_UNREADABLE: '源文件不可读',
    OBJECTIFICATION_SOURCE_CHANGED: '源文件持续变化',
    OBJECTIFICATION_CHECKSUM_CONFLICT: '文件指纹待核对',
    OBJECTIFICATION_RETRY_EXHAUSTED: '自动重试已耗尽',
    OBJECTIFICATION_LEDGER_CONFLICT: '文件台账冲突'
  }[value] ?? value) || '-';
}

function fileGovernanceIssueTag(value: string) {
  if (['OBJECT_REPAIR_REQUIRED', 'SOURCE_MISSING', 'OBJECTIFICATION_SOURCE_UNREADABLE'].includes(value)) return 'danger';
  if (['RELOCATION_AMBIGUITY', 'SOURCE_RELOCATION_AMBIGUITY', 'SOURCE_UNSTABLE', 'OBJECTIFICATION_SOURCE_CHANGED'].includes(value)) {
    return 'warning';
  }
  return 'info';
}

function fileGovernanceConfidenceLabel(value: string) {
  return ({ HIGH: '高置信度', MEDIUM: '中置信度', LOW: '低置信度' }[value] ?? value) || '-';
}

function fileGovernanceConfidenceTag(value: string) {
  if (value === 'HIGH') return 'success';
  if (value === 'MEDIUM') return 'warning';
  return 'info';
}

function fileGovernanceStatusLabel(value: string) {
  return ({
    PENDING: '等待确认',
    WAITING_ADMIN_CONFIRMATION: '等待项目管理员',
    AUTO_RESOLVED: '已自动处理',
    DEFERRED: '已暂缓',
    RESOLVED: '已解决',
    INVALIDATED: '证据已失效',
    STALE: '等待刷新'
  }[value] ?? value) || '-';
}

function fileGovernanceStatusTag(value: string) {
  if (['RESOLVED', 'AUTO_RESOLVED'].includes(value)) return 'success';
  if (['PENDING', 'WAITING_ADMIN_CONFIRMATION', 'STALE'].includes(value)) return 'warning';
  return 'info';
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
  return {
    PENDING: '待复核',
    REJECTED: '不处理',
    BLOCKED: '引用阻塞',
    APPROVED: '已确认重复',
    RETIRED: '已软退役',
    ROLLED_BACK: '已回滚'
  }[value] ?? value;
}

function reviewStatusTag(value: ReconciliationGovernanceItem['reviewStatus']) {
  const tags: Record<ReconciliationGovernanceItem['reviewStatus'], 'warning' | 'info' | 'danger' | 'success'> = {
    PENDING: 'warning',
    REJECTED: 'info',
    BLOCKED: 'danger',
    APPROVED: 'success',
    RETIRED: 'info',
    ROLLED_BACK: 'success'
  };
  return tags[value];
}

function executionStatusLabel(value: ReconciliationSoftRetirementExecution['status']) {
  return {
    EXECUTING: '执行中',
    SUCCEEDED: '已软退役',
    FAILED: '执行失败',
    ROLLED_BACK: '已回滚'
  }[value] ?? value;
}

function executionStatusTag(value: ReconciliationSoftRetirementExecution['status']) {
  const tags: Record<
    ReconciliationSoftRetirementExecution['status'],
    'warning' | 'success' | 'danger' | 'info'
  > = {
    EXECUTING: 'warning',
    SUCCEEDED: 'success',
    FAILED: 'danger',
    ROLLED_BACK: 'info'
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

.file-governance-panel {
  gap: 16px;
  padding: 20px 0;
  border-top: 1px solid var(--zy-border);
  border-bottom: 1px solid var(--zy-border);
}

.file-governance-panel__heading,
.file-governance-pagination,
.file-governance-detail__heading,
.file-governance-detail__evidence {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}

.file-governance-panel__heading h2 {
  margin: 4px 0 6px;
  font-size: 20px;
}

.file-governance-panel__heading p {
  max-width: 720px;
  margin: 0;
  color: var(--zy-muted);
  line-height: 1.6;
}

.file-governance-summary {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  overflow: hidden;
  border: 1px solid var(--zy-border);
  border-radius: 6px;
  background: var(--zy-surface-soft);
}

.file-governance-summary > div {
  min-width: 0;
  min-height: 82px;
  padding: 14px 16px;
  border-right: 1px solid var(--zy-border);
}

.file-governance-summary > div:last-child {
  border-right: 0;
}

.file-governance-summary span,
.file-governance-summary strong {
  display: block;
}

.file-governance-summary span {
  color: var(--zy-muted);
  font-size: 13px;
}

.file-governance-summary strong {
  margin-top: 8px;
  font-size: 24px;
  line-height: 1.2;
}

.file-governance-summary > div:last-child strong {
  font-size: 17px;
}

.file-governance-filters {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.file-governance-filters > .el-select:first-child {
  width: min(320px, 34vw);
}

.file-governance-filters > .el-select:not(:first-child) {
  width: 210px;
}

.file-governance-project,
.file-governance-file {
  min-width: 0;
  display: grid;
  gap: 4px;
}

.file-governance-project strong,
.file-governance-project span,
.file-governance-file strong,
.file-governance-file span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.file-governance-project span,
.file-governance-file span {
  color: var(--zy-muted);
  font-size: 12px;
}

.file-governance-tags,
.file-governance-row-actions,
.file-governance-detail__actions,
.file-governance-mobile-item__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.file-governance-copy {
  display: -webkit-box;
  overflow: hidden;
  line-height: 1.55;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.file-governance-mobile-list {
  display: none;
}

.file-governance-pagination > span {
  color: var(--zy-muted);
  font-size: 13px;
}

.file-governance-detail {
  min-height: 180px;
  display: grid;
  align-content: start;
  gap: 16px;
}

.file-governance-detail__heading > div {
  min-width: 0;
  display: grid;
  gap: 4px;
}

.file-governance-detail__heading strong {
  overflow-wrap: anywhere;
  font-size: 18px;
}

.file-governance-detail__heading span,
.file-governance-detail__evidence span,
.file-governance-detail__block > span {
  color: var(--zy-muted);
  font-size: 13px;
}

.file-governance-detail__summary {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  overflow: hidden;
  border: 1px solid var(--zy-border);
  border-radius: 6px;
}

.file-governance-detail__summary > div {
  min-width: 0;
  padding: 12px 14px;
  border-right: 1px solid var(--zy-border);
}

.file-governance-detail__summary > div:last-child {
  border-right: 0;
}

.file-governance-detail__summary span,
.file-governance-detail__summary strong {
  display: block;
}

.file-governance-detail__summary span {
  color: var(--zy-muted);
  font-size: 12px;
}

.file-governance-detail__summary strong {
  margin-top: 5px;
  font-size: 18px;
}

.file-governance-detail__block {
  padding: 12px 0;
  border-bottom: 1px solid var(--zy-border);
}

.file-governance-detail__block p {
  margin: 5px 0 0;
  line-height: 1.65;
  overflow-wrap: anywhere;
}

.file-governance-detail__list h3 {
  margin: 0 0 8px;
  font-size: 15px;
}

.file-governance-detail__list ul {
  max-height: 260px;
  margin: 0;
  padding: 0;
  overflow: auto;
  border-top: 1px solid var(--zy-border);
  list-style: none;
}

.file-governance-detail__list li {
  display: grid;
  gap: 4px;
  padding: 10px 0;
  border-bottom: 1px solid var(--zy-border);
}

.file-governance-detail__list li strong {
  overflow-wrap: anywhere;
}

.file-governance-detail__list li span {
  color: var(--zy-muted);
  font-size: 12px;
  line-height: 1.5;
}

.file-governance-detail__actions {
  padding-top: 4px;
}

.file-governance-resolve {
  display: grid;
  gap: 16px;
}

.file-governance-resolve__context {
  display: grid;
  gap: 4px;
  padding: 12px 14px;
  border: 1px solid var(--zy-border);
  border-radius: 6px;
  background: var(--zy-surface-soft);
}

.file-governance-resolve__context strong {
  overflow-wrap: anywhere;
}

.file-governance-resolve__context span,
.file-governance-resolve__help {
  color: var(--zy-muted);
  font-size: 12px;
}

.file-governance-resolve :deep(.el-select) {
  width: 100%;
}

.ambiguity-panel {
  padding: 18px;
  border: 1px solid var(--zy-border);
  border-radius: 8px;
  background: var(--zy-surface);
}

.ambiguity-panel__heading,
.ambiguity-item {
  display: flex;
  align-items: center;
  gap: 14px;
}

.ambiguity-panel__heading {
  justify-content: space-between;
}

.ambiguity-panel__heading h2 {
  margin: 4px 0 0;
  font-size: 20px;
}

.ambiguity-item {
  padding: 14px 0;
  border-top: 1px solid var(--zy-border);
}

.ambiguity-item__source {
  width: min(300px, 28vw);
  min-width: 180px;
  display: grid;
  gap: 4px;
}

.ambiguity-item__source strong,
.ambiguity-item__source span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ambiguity-item__source span,
.ambiguity-candidate small {
  color: var(--zy-muted);
  font-size: 12px;
}

.ambiguity-candidates {
  min-width: 0;
  flex: 1;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.ambiguity-candidates :deep(.el-radio) {
  width: 100%;
  height: auto;
  min-height: 52px;
  margin: 0;
  padding: 8px 12px;
}

.ambiguity-candidate {
  min-width: 0;
  display: grid;
  gap: 3px;
}

.ambiguity-candidate strong,
.ambiguity-candidate small {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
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

.soft-retirement-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 14px;
  border: 1px solid var(--zy-border);
  border-radius: 6px;
  background: var(--zy-surface-soft);
}

.soft-retirement-toolbar > div:first-child {
  min-width: 0;
  display: grid;
  gap: 3px;
}

.soft-retirement-toolbar span {
  color: var(--zy-muted);
  font-size: 12px;
}

.soft-retirement-toolbar__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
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

.execution-list {
  min-height: 160px;
  display: grid;
  align-content: start;
  gap: 12px;
}

.execution-record {
  padding: 14px;
  border: 1px solid var(--zy-border);
  border-radius: 6px;
  background: var(--zy-surface);
}

.execution-record__header,
.execution-record__actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.execution-record__header > div {
  min-width: 0;
  display: grid;
  gap: 3px;
}

.execution-record__header span,
.execution-record__items small {
  color: var(--zy-muted);
  font-size: 12px;
}

.execution-record__items {
  max-height: 240px;
  margin: 12px 0 0;
  padding: 0;
  overflow: auto;
  list-style: none;
}

.execution-record__items li {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  padding: 8px 0;
  border-top: 1px solid var(--zy-border);
}

.execution-record__items span {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.execution-record__failure {
  margin: 10px 0 0;
  color: var(--el-color-danger);
  font-size: 13px;
}

.execution-record__actions {
  margin-top: 10px;
  justify-content: flex-end;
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

  .file-governance-panel__heading,
  .reconciliation-panel__heading {
    align-items: flex-start;
    flex-direction: column;
  }

  .reconciliation-summary {
    grid-template-columns: repeat(3, minmax(120px, 1fr));
  }
}

@media (max-width: 760px) {
  .file-governance-panel {
    padding: 16px 0;
  }

  .file-governance-panel__heading > .el-button,
  .file-governance-filters,
  .file-governance-filters > .el-select:first-child,
  .file-governance-filters > .el-select:not(:first-child) {
    width: 100%;
  }

  .file-governance-filters {
    display: grid;
    grid-template-columns: 1fr;
  }

  .file-governance-summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .file-governance-summary > div:nth-child(2) {
    border-right: 0;
  }

  .file-governance-summary > div:last-child {
    grid-column: 1 / -1;
    border-top: 1px solid var(--zy-border);
  }

  .file-governance-table--desktop {
    display: none;
  }

  .file-governance-mobile-list {
    min-height: 80px;
    display: grid;
    gap: 10px;
  }

  .file-governance-mobile-item {
    min-width: 0;
    padding: 14px;
    border: 1px solid var(--zy-border);
    border-radius: 6px;
    background: var(--zy-surface);
  }

  .file-governance-mobile-item__header {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 12px;
  }

  .file-governance-mobile-item__header > div {
    min-width: 0;
    display: grid;
    gap: 4px;
  }

  .file-governance-mobile-item__header strong {
    overflow-wrap: anywhere;
  }

  .file-governance-mobile-item__header span,
  .file-governance-mobile-item__copy > span {
    color: var(--zy-muted);
    font-size: 12px;
  }

  .file-governance-mobile-item__meta {
    display: flex;
    gap: 8px 12px;
    margin-top: 12px;
    color: var(--zy-muted);
    font-size: 12px;
    flex-wrap: wrap;
  }

  .file-governance-mobile-item__copy {
    margin-top: 12px;
  }

  .file-governance-mobile-item__copy p {
    margin: 4px 0 0;
    line-height: 1.55;
    overflow-wrap: anywhere;
  }

  .file-governance-mobile-item__actions {
    justify-content: flex-end;
    margin-top: 10px;
    padding-top: 8px;
    border-top: 1px solid var(--zy-border);
  }

  .file-governance-pagination {
    align-items: flex-start;
    flex-direction: column;
    overflow-x: auto;
  }

  .file-governance-pagination :deep(.el-pagination__sizes) {
    display: none;
  }

  .file-governance-detail__summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .file-governance-detail__summary > div:nth-child(2) {
    border-right: 0;
  }

  .file-governance-detail__summary > div:last-child {
    grid-column: 1 / -1;
    border-top: 1px solid var(--zy-border);
  }

  .file-governance-detail__actions > .el-button {
    margin-left: 0;
  }

  .ambiguity-item {
    align-items: stretch;
    flex-direction: column;
  }

  .ambiguity-item__source {
    width: 100%;
  }

  .ambiguity-candidates {
    grid-template-columns: 1fr;
  }

  .reconciliation-panel__actions,
  .reconciliation-project-select,
  .reconciliation-batch-select {
    width: 100%;
  }

  .reconciliation-summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .reconciliation-toolbar,
  .reconciliation-pagination,
  .soft-retirement-toolbar {
    align-items: flex-start;
    flex-direction: column;
  }
}
</style>

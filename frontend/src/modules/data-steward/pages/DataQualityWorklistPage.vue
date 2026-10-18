<template>
  <section class="quality-worklist">
    <header class="quality-worklist__header">
      <div>
        <span class="quality-worklist__eyebrow">资产治理</span>
        <h1>数据质量</h1>
        <p>处理文件来源、重复台账和对象修复问题。</p>
      </div>
      <div class="quality-worklist__header-actions">
        <span v-if="refreshing" class="quality-worklist__refreshing">正在更新</span>
        <el-button v-if="canOpenDiagnostics" text @click="openDiagnostics">高级诊断</el-button>
        <el-button :icon="Refresh" :loading="refreshing" @click="refresh">刷新</el-button>
      </div>
    </header>

    <el-alert
      v-if="loadState === 'error'"
      :title="loadError || '数据质量暂时无法加载'"
      type="error"
      :closable="false"
      show-icon
    >
      <template #default>
        <el-button text type="primary" @click="refresh">重新加载</el-button>
      </template>
    </el-alert>

    <section v-if="hasSnapshot" class="quality-worklist__metrics" aria-label="治理概览">
      <article>
        <span>待治理问题组</span>
        <strong>{{ formatCount(totalGroups) }}</strong>
      </article>
      <article>
        <span>受影响文件</span>
        <strong>{{ formatCount(affectedFileCount) }}</strong>
      </article>
      <article>
        <span>当前页可直接处理</span>
        <strong>{{ formatCount(actionableCount) }}</strong>
      </article>
      <article>
        <span>当前页需补充证据</span>
        <strong>{{ formatCount(evidenceRequiredCount) }}</strong>
      </article>
    </section>

    <section class="quality-worklist__surface">
      <div class="quality-worklist__toolbar">
        <el-select
          v-model="filters.projectId"
          clearable
          filterable
          placeholder="选择项目"
          @change="resetPage"
        >
          <el-option
            v-for="project in projectOptions"
            :key="project.id"
            :label="`${project.code} · ${project.name}`"
            :value="project.id"
          />
        </el-select>
        <el-select v-model="filters.status" clearable placeholder="问题状态" @change="resetPage">
          <el-option label="待处理" value="PENDING" />
          <el-option label="等待重新检查" value="WAITING_RESCAN" />
          <el-option label="已暂缓" value="DEFERRED" />
        </el-select>
        <el-select v-model="filters.disposition" clearable placeholder="处理方式" @change="resetPage">
          <el-option label="确认移动" value="CONFIRM_RELOCATION" />
          <el-option label="独立副本" value="MARK_INDEPENDENT_COPY" />
          <el-option label="软退役" value="CONFIRM_SOFT_RETIREMENT" />
          <el-option label="补充证据" value="REQUEST_RESCAN" />
        </el-select>
      </div>

      <div v-if="loadState === 'loading' && !hasSnapshot" class="quality-worklist__loading">
        <el-skeleton :rows="6" animated />
      </div>

      <el-empty
        v-else-if="loadState === 'empty'"
        description="当前没有待治理问题"
        :image-size="76"
      />

      <template v-else-if="hasSnapshot">
        <el-table
          :data="items"
          row-key="groupId"
          class="quality-worklist__table"
          empty-text="当前筛选条件下没有待治理问题"
        >
          <el-table-column label="项目" min-width="170">
            <template #default="{ row }">
              <div class="quality-worklist__project">
                <strong>{{ row.projectName }}</strong>
                <span>{{ row.projectCode }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="文件" min-width="220">
            <template #default="{ row }">
              <div class="quality-worklist__file">
                <strong>{{ row.representativeFileName }}</strong>
                <span>{{ formatCount(row.affectedFileCount) }} 个文件 · {{ formatCount(row.candidateCount) }} 个候选</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="问题" width="150">
            <template #default="{ row }">
              <el-tag :type="issueTagType(row.issueType)" effect="plain">
                {{ issueLabel(row.issueType) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="原因" min-width="240" prop="reason" show-overflow-tooltip />
          <el-table-column label="建议" min-width="220" prop="suggestedAction" show-overflow-tooltip />
          <el-table-column label="状态" width="130">
            <template #default="{ row }">
              <el-tag :type="statusTagType(row.status)">{{ statusLabel(row.status) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="110" fixed="right">
            <template #default="{ row }">
              <el-button type="primary" text @click="openDetails(row)">处理</el-button>
            </template>
          </el-table-column>
        </el-table>

        <div class="quality-worklist__mobile-list">
          <article v-for="row in items" :key="row.groupId" class="quality-worklist__mobile-item">
            <div>
              <strong>{{ row.representativeFileName }}</strong>
              <span>{{ row.projectName }}</span>
            </div>
            <p>{{ row.reason || '等待补充问题证据' }}</p>
            <footer>
              <el-tag :type="issueTagType(row.issueType)" effect="plain">{{ issueLabel(row.issueType) }}</el-tag>
              <el-button type="primary" text @click="openDetails(row)">处理</el-button>
            </footer>
          </article>
        </div>

        <footer class="quality-worklist__pagination">
          <span>共 {{ formatCount(totalGroups) }} 组</span>
          <el-pagination
            v-model:current-page="pageNo"
            v-model:page-size="pageSize"
            :page-sizes="[20, 50, 100]"
            :total="totalGroups"
            layout="sizes, prev, pager, next"
            @current-change="loadGroups"
            @size-change="handlePageSizeChange"
          />
        </footer>
      </template>
    </section>

    <el-drawer v-model="drawerVisible" title="治理问题" size="min(660px, 96vw)" destroy-on-close>
      <div v-loading="detailLoading" class="quality-worklist__drawer">
        <el-alert v-if="detailError" :title="detailError" type="error" :closable="false" show-icon />
        <template v-if="selectedGroup">
          <header>
            <div>
              <strong>{{ selectedGroup.representativeFileName }}</strong>
              <span>{{ selectedGroup.projectName }} · {{ selectedGroup.projectCode }}</span>
            </div>
            <el-tag :type="statusTagType(selectedGroup.status)">{{ statusLabel(selectedGroup.status) }}</el-tag>
          </header>

          <dl>
            <div>
              <dt>问题原因</dt>
              <dd>{{ selectedGroup.reason || '尚未形成明确原因' }}</dd>
            </div>
            <div>
              <dt>建议处理</dt>
              <dd>{{ selectedGroup.suggestedAction || '请检查来源文件和候选证据' }}</dd>
            </div>
          </dl>

          <section v-if="selectedCandidates.length" class="quality-worklist__evidence">
            <h3>候选文件</h3>
            <el-radio-group v-model="selectedCandidateId">
              <el-radio v-for="candidate in selectedCandidates" :key="candidate.candidateId" :value="candidate.candidateId" border>
                <span>{{ candidate.fileName }}</span>
              </el-radio>
            </el-radio-group>
          </section>

          <section v-if="selectedMembers.length" class="quality-worklist__evidence">
            <h3>受影响文件</h3>
            <ul>
              <li v-for="member in selectedMembers" :key="member.memberId">
                <strong>{{ member.fileName }}</strong>
                <span>{{ member.reason || statusLabel(member.status || '') }}</span>
              </li>
            </ul>
          </section>

          <el-alert
            v-if="!primaryActions.length && secondaryActions.includes('REQUEST_RESCAN')"
            title="平台暂时无法自动确认，请先核对来源文件或补充候选证据。"
            type="warning"
            :closable="false"
            show-icon
          />

          <el-input v-model="resolutionNote" type="textarea" :rows="3" placeholder="处理备注（可选）" />

          <div class="quality-worklist__actions">
            <el-button
              v-for="action in primaryActions"
              :key="action"
              :type="action === 'CONFIRM_SOFT_RETIREMENT' ? 'danger' : 'primary'"
              :loading="resolving"
              :disabled="action === 'CONFIRM_RELOCATION' && !selectedCandidateId"
              @click="resolve(action)"
            >
              {{ actionLabel(action) }}
            </el-button>
            <el-button
              v-if="secondaryActions.includes('REQUEST_RESCAN')"
              :loading="resolving"
              @click="resolve('REQUEST_RESCAN')"
            >
              源文件已恢复，重新检查
            </el-button>
            <el-button
              v-if="secondaryActions.includes('DEFER')"
              text
              :loading="resolving"
              @click="resolve('DEFER')"
            >
              暂缓处理
            </el-button>
          </div>
        </template>
      </div>
    </el-drawer>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Refresh } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { useRoute, useRouter } from 'vue-router';

import {
  fetchFileSourceGovernanceGroup,
  fetchFileSourceGovernanceGroups,
  resolveFileSourceGovernanceGroup,
  type FileSourceGovernanceAction,
  type FileSourceGovernanceCandidate,
  type FileSourceGovernanceGroup,
  type FileSourceGovernanceGroupDetail,
  type FileSourceGovernanceGroupsPage,
  type FileSourceGovernanceMember
} from '@/modules/data-steward/api/dataSteward';
import {
  readQualityWorklistSnapshot,
  writeQualityWorklistSnapshot
} from '@/modules/data-steward/state/viewSnapshots';
import { useAuthStore } from '@/stores/auth';

type LoadState = 'idle' | 'loading' | 'ready' | 'empty' | 'error';

const authStore = useAuthStore();
const route = useRoute();
const router = useRouter();
const cachedQualitySnapshot = readQualityWorklistSnapshot(authStore.currentUser?.userId);
const loadState = ref<LoadState>(cachedQualitySnapshot ? 'ready' : 'idle');
const loadError = ref('');
const refreshing = ref(false);
const items = ref<FileSourceGovernanceGroup[]>(cachedQualitySnapshot?.items ?? []);
const totalGroups = ref(cachedQualitySnapshot?.totalGroups ?? 0);
const affectedFileCount = ref(cachedQualitySnapshot?.affectedFileCount ?? 0);
const pageNo = ref(cachedQualitySnapshot?.pageNo ?? 1);
const pageSize = ref(cachedQualitySnapshot?.pageSize ?? 20);
const drawerVisible = ref(false);
const detailLoading = ref(false);
const detailError = ref('');
const selectedGroup = ref<FileSourceGovernanceGroupDetail | null>(null);
const selectedCandidateId = ref<string | null>(null);
const resolutionNote = ref('');
const resolving = ref(false);
const filters = reactive<{ projectId: number | null; status: string; disposition: string }>({
  projectId: null,
  status: '',
  disposition: ''
});

const permissions = computed(() => authStore.currentUser?.permissions ?? []);
const canOpenDiagnostics = computed(() => (
  permissions.value.includes('CORE_USER_MANAGE')
  || permissions.value.includes('CORE_PROJECT_ROLE_MANAGE')
));
const projectOptions = computed(() => authStore.currentUser?.projects ?? []);
const hasSnapshot = computed(() => loadState.value === 'ready' || (refreshing.value && items.value.length > 0));
const actionableCount = computed(() => items.value.filter((item) => primaryActionsFor(item).length > 0).length);
const evidenceRequiredCount = computed(() => items.value.filter((item) => (
  primaryActionsFor(item).length === 0 && actionsFor(item).includes('REQUEST_RESCAN')
)).length);
const selectedCandidates = computed<FileSourceGovernanceCandidate[]>(() => selectedGroup.value?.candidates ?? []);
const selectedMembers = computed<FileSourceGovernanceMember[]>(() => selectedGroup.value?.members ?? []);
const primaryActions = computed(() => selectedGroup.value ? primaryActionsFor(selectedGroup.value) : []);
const secondaryActions = computed(() => selectedGroup.value ? secondaryActionsFor(selectedGroup.value) : []);

onMounted(async () => {
  await loadGroups();
  const requestedGroupId = typeof route.query.groupId === 'string' ? route.query.groupId : '';
  if (requestedGroupId) await openDetails(requestedGroupId);
});

async function loadGroups() {
  const firstLoad = !cachedQualitySnapshot && items.value.length === 0;
  if (firstLoad) loadState.value = 'loading';
  refreshing.value = true;
  loadError.value = '';
  try {
    const page = await fetchFileSourceGovernanceGroups({
      projectId: filters.projectId ?? undefined,
      status: filters.status || undefined,
      disposition: filters.disposition || undefined,
      pageNo: pageNo.value,
      pageSize: pageSize.value
    });
    items.value = page.items ?? [];
    totalGroups.value = Number(page.totalGroups ?? 0);
    affectedFileCount.value = Number(page.affectedFileCount ?? 0);
    if (!filters.projectId && !filters.status && !filters.disposition && pageNo.value === 1) {
      writeQualityWorklistSnapshot(authStore.currentUser?.userId, page);
    }
    loadState.value = totalGroups.value > 0 ? 'ready' : 'empty';
  } catch (error) {
    loadError.value = errorMessage(error, '数据质量暂时无法加载');
    loadState.value = cachedQualitySnapshot ? 'ready' : 'error';
  } finally {
    refreshing.value = false;
  }
}

async function refresh() {
  await loadGroups();
  if (drawerVisible.value && selectedGroup.value) {
    await loadDetails(selectedGroup.value.groupId);
  }
}

async function resetPage() {
  pageNo.value = 1;
  drawerVisible.value = false;
  selectedGroup.value = null;
  await loadGroups();
}

async function handlePageSizeChange() {
  pageNo.value = 1;
  await loadGroups();
}

async function openDetails(group: FileSourceGovernanceGroup | string) {
  drawerVisible.value = true;
  detailError.value = '';
  const groupId = typeof group === 'string' ? group : group.groupId;
  if (typeof group !== 'string') selectedGroup.value = group as FileSourceGovernanceGroupDetail;
  await loadDetails(groupId);
}

async function loadDetails(groupId: string) {
  detailLoading.value = true;
  try {
    selectedGroup.value = await fetchFileSourceGovernanceGroup(groupId);
    selectedCandidateId.value = selectedGroup.value.candidates?.length === 1
      ? selectedGroup.value.candidates[0].candidateId
      : null;
    resolutionNote.value = '';
  } catch (error) {
    detailError.value = errorMessage(error, '治理问题详情加载失败');
  } finally {
    detailLoading.value = false;
  }
}

async function resolve(action: FileSourceGovernanceAction) {
  const group = selectedGroup.value;
  if (!group || !actionsFor(group).includes(action)) return;
  if (action === 'CONFIRM_RELOCATION' && !selectedCandidateId.value) {
    ElMessage.warning('请先选择对应候选文件');
    return;
  }
  try {
    await ElMessageBox.confirm(confirmMessage(group, action), '二次确认', {
      type: action === 'CONFIRM_SOFT_RETIREMENT' ? 'warning' : 'info',
      confirmButtonText: '确认提交',
      cancelButtonText: '返回检查'
    });
  } catch {
    return;
  }

  resolving.value = true;
  try {
    const note = resolutionNote.value.trim();
    selectedGroup.value = await resolveFileSourceGovernanceGroup(group.groupId, {
      action,
      rowVersion: group.rowVersion,
      ...(action === 'CONFIRM_RELOCATION' && selectedCandidateId.value
        ? { candidateId: selectedCandidateId.value }
        : {}),
      ...(note ? { note } : {})
    });
    ElMessage.success(`${actionLabel(action)}已提交`);
    drawerVisible.value = false;
    await loadGroups();
  } catch (error) {
    ElMessage.error(errorMessage(error, `${actionLabel(action)}失败`));
  } finally {
    resolving.value = false;
  }
}

function openDiagnostics() {
  router.push({ name: 'data-steward-quality-diagnostics' });
}

function actionsFor(group: FileSourceGovernanceGroup) {
  return Array.isArray(group.allowedActions) ? group.allowedActions : [];
}

function primaryActionsFor(group: FileSourceGovernanceGroup) {
  return actionsFor(group).filter((action) => !['REQUEST_RESCAN', 'DEFER'].includes(action));
}

function secondaryActionsFor(group: FileSourceGovernanceGroup) {
  return actionsFor(group).filter((action) => ['REQUEST_RESCAN', 'DEFER'].includes(action));
}

function actionLabel(action: FileSourceGovernanceAction) {
  return ({
    CONFIRM_RELOCATION: '确认文件已移动',
    MARK_INDEPENDENT_COPY: '标记为独立副本',
    REQUEST_RESCAN: '源文件已恢复，重新检查',
    CONFIRM_SOFT_RETIREMENT: '软退役重复台账',
    DEFER: '暂缓处理'
  })[action];
}

function confirmMessage(group: FileSourceGovernanceGroup, action: FileSourceGovernanceAction) {
  if (action === 'REQUEST_RESCAN') {
    return `确认“${group.representativeFileName}”的来源已恢复，并请求平台重新检查？此操作不代表问题已经修复。`;
  }
  if (action === 'CONFIRM_SOFT_RETIREMENT') {
    return `确认软退役该组重复台账？平台会复核引用和版本，不会删除文件内容。`;
  }
  return `确认对“${group.representativeFileName}”执行“${actionLabel(action)}”？`;
}

function issueLabel(value: string) {
  return ({
    RELOCATION_AMBIGUITY: '移动歧义',
    SOURCE_RELOCATION_AMBIGUITY: '移动歧义',
    SOURCE_REPLACEMENT_AMBIGUITY: '旧来源多候选',
    INDEPENDENT_COPY_AMBIGUITY: '副本待确认',
    SOURCE_MISSING: '来源缺失',
    SOURCE_UNSTABLE: '来源变化',
    DUPLICATE_LEDGER: '重复台账',
    SOFT_RETIREMENT_CANDIDATE: '软退役候选',
    OBJECT_REPAIR_REQUIRED: '对象待修复',
    RETRYABLE_FAILURE: '可恢复失败'
  } as Record<string, string>)[value] ?? '待核对';
}

function issueTagType(value: string) {
  if (value.includes('REPAIR') || value.includes('MISSING')) return 'danger';
  if (value.includes('RELOCATION') || value.includes('AMBIGUITY')) return 'warning';
  return 'info';
}

function statusLabel(value: string) {
  return ({
    PENDING: '待处理',
    OPEN: '待处理',
    WAITING_RESCAN: '等待检查',
    WAIT_SOURCE_STABILITY: '等待稳定',
    DEFERRED: '已暂缓',
    RESOLVED: '已处理',
    COMPLETED: '已处理'
  } as Record<string, string>)[value] ?? (value || '待处理');
}

function statusTagType(value: string) {
  if (['RESOLVED', 'COMPLETED'].includes(value)) return 'success';
  if (['WAITING_RESCAN', 'WAIT_SOURCE_STABILITY', 'DEFERRED'].includes(value)) return 'warning';
  return 'danger';
}

function formatCount(value: number | null | undefined) {
  return Number(value ?? 0).toLocaleString('zh-CN');
}

function errorMessage(error: unknown, fallback: string) {
  return error instanceof Error && error.message ? error.message : fallback;
}
</script>

<style scoped>
.quality-worklist {
  display: grid;
  gap: 16px;
  min-width: 0;
  padding: 20px 24px 36px;
}

.quality-worklist__header,
.quality-worklist__header-actions,
.quality-worklist__toolbar,
.quality-worklist__pagination,
.quality-worklist__drawer > header,
.quality-worklist__actions {
  display: flex;
  align-items: center;
}

.quality-worklist__header {
  justify-content: space-between;
  gap: 20px;
}

.quality-worklist__header h1 {
  margin: 3px 0 4px;
  color: #172033;
  font-size: 24px;
  letter-spacing: 0;
}

.quality-worklist__header p,
.quality-worklist__project span,
.quality-worklist__file span,
.quality-worklist__drawer header span {
  color: #6d778b;
}

.quality-worklist__header p {
  margin: 0;
  font-size: 14px;
}

.quality-worklist__eyebrow {
  color: #2563eb;
  font-size: 12px;
  font-weight: 700;
}

.quality-worklist__header-actions,
.quality-worklist__actions {
  gap: 8px;
  flex-wrap: wrap;
}

.quality-worklist__refreshing {
  color: #7a8599;
  font-size: 12px;
}

.quality-worklist__metrics {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  border: 1px solid #dbe3ef;
  border-radius: 8px;
  background: #fff;
}

.quality-worklist__metrics article {
  min-width: 0;
  padding: 18px 20px;
  border-right: 1px solid #e8edf4;
}

.quality-worklist__metrics article:last-child {
  border-right: 0;
}

.quality-worklist__metrics span,
.quality-worklist__metrics strong {
  display: block;
}

.quality-worklist__metrics span {
  color: #6d778b;
  font-size: 13px;
}

.quality-worklist__metrics strong {
  margin-top: 6px;
  color: #172033;
  font-size: 25px;
  letter-spacing: 0;
}

.quality-worklist__surface {
  min-width: 0;
  overflow: hidden;
  border: 1px solid #dbe3ef;
  border-radius: 8px;
  background: #fff;
}

.quality-worklist__toolbar {
  gap: 10px;
  padding: 14px 16px;
  border-bottom: 1px solid #e8edf4;
}

.quality-worklist__toolbar :deep(.el-select) {
  width: 210px;
}

.quality-worklist__loading {
  padding: 24px;
}

.quality-worklist__project,
.quality-worklist__file {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.quality-worklist__project strong,
.quality-worklist__file strong {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.quality-worklist__project span,
.quality-worklist__file span {
  font-size: 12px;
}

.quality-worklist__pagination {
  justify-content: space-between;
  gap: 16px;
  padding: 14px 16px;
  border-top: 1px solid #e8edf4;
  color: #6d778b;
  font-size: 13px;
}

.quality-worklist__mobile-list {
  display: none;
}

.quality-worklist__drawer {
  display: grid;
  gap: 18px;
}

.quality-worklist__drawer > header {
  justify-content: space-between;
  gap: 16px;
}

.quality-worklist__drawer header > div {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.quality-worklist__drawer dl {
  display: grid;
  gap: 12px;
  margin: 0;
}

.quality-worklist__drawer dl > div {
  padding: 14px;
  border-left: 3px solid #2563eb;
  background: #f6f8fb;
}

.quality-worklist__drawer dt {
  margin-bottom: 5px;
  color: #6d778b;
  font-size: 12px;
}

.quality-worklist__drawer dd {
  margin: 0;
  color: #263248;
  line-height: 1.65;
}

.quality-worklist__evidence h3 {
  margin: 0 0 10px;
  font-size: 14px;
}

.quality-worklist__evidence :deep(.el-radio-group) {
  display: grid;
  gap: 8px;
}

.quality-worklist__evidence :deep(.el-radio) {
  width: 100%;
  margin: 0;
}

.quality-worklist__evidence ul {
  display: grid;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.quality-worklist__evidence li {
  display: grid;
  gap: 3px;
  padding: 10px 12px;
  border: 1px solid #e1e7f0;
}

.quality-worklist__evidence li span {
  color: #6d778b;
  font-size: 12px;
}

@media (max-width: 900px) {
  .quality-worklist {
    padding: 16px;
  }

  .quality-worklist__metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .quality-worklist__metrics article:nth-child(2) {
    border-right: 0;
  }

  .quality-worklist__metrics article:nth-child(-n + 2) {
    border-bottom: 1px solid #e8edf4;
  }

  .quality-worklist__toolbar {
    display: grid;
    grid-template-columns: 1fr;
  }

  .quality-worklist__toolbar :deep(.el-select) {
    width: 100%;
  }

  .quality-worklist__table {
    display: none;
  }

  .quality-worklist__mobile-list {
    display: grid;
  }

  .quality-worklist__mobile-item {
    display: grid;
    gap: 10px;
    padding: 14px 16px;
    border-bottom: 1px solid #e8edf4;
  }

  .quality-worklist__mobile-item > div {
    display: grid;
    gap: 3px;
  }

  .quality-worklist__mobile-item span,
  .quality-worklist__mobile-item p {
    color: #6d778b;
    font-size: 13px;
  }

  .quality-worklist__mobile-item p {
    margin: 0;
    line-height: 1.55;
  }

  .quality-worklist__mobile-item footer {
    display: flex;
    align-items: center;
    justify-content: space-between;
  }

  .quality-worklist__pagination {
    align-items: flex-start;
    flex-direction: column;
  }
}

@media (max-width: 600px) {
  .quality-worklist__header {
    align-items: flex-start;
    flex-direction: column;
  }

  .quality-worklist__header-actions {
    width: 100%;
    justify-content: flex-end;
  }

  .quality-worklist__metrics strong {
    font-size: 21px;
  }
}
</style>

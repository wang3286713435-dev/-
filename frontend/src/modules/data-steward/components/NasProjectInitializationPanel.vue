<template>
  <section class="nas-initialization" aria-label="项目文件接入" :aria-busy="state.busy">
    <header class="nas-initialization__toolbar">
      <span v-if="state.discovery">{{ state.discovery.projects.length }} 个项目文件夹 · 更新于 {{ dateText(state.discovery.observedAt) }}</span>
      <span v-else>正在准备项目文件夹列表</span>
      <el-button :icon="Refresh" :loading="state.busy" @click="discover">刷新文件夹</el-button>
    </header>
    <el-alert v-if="state.error" :title="state.error" type="error" :closable="false" show-icon role="alert" />
    <div class="nas-initialization__workspace">
      <nav class="nas-initialization__projects" aria-label="NAS 项目列表">
        <el-empty v-if="!state.discovery?.projects.length" description="暂无发现结果" :image-size="64" />
        <button v-for="item in state.discovery?.projects ?? []" :key="item.candidateHandle" type="button"
          :aria-pressed="state.selectedHandle === item.candidateHandle" :disabled="state.busy"
          @click="inspect(item.candidateHandle)">
          <el-icon aria-hidden="true"><Folder /></el-icon>
          <span>{{ item.name }}</span>
          <small v-if="!item.identityAvailable">身份待核验</small>
        </button>
      </nav>
      <section class="nas-initialization__detail" aria-label="项目预检与运行">
        <el-empty v-if="!state.preflight" :description="state.busy ? '正在预检' : '请选择项目进行预检'" :image-size="64" />
        <template v-else>
          <header class="nas-initialization__project-heading">
            <h3>{{ state.preflight.name }}</h3>
            <el-tag effect="plain">{{ state.run && state.preflight.disposition === 'NEW_PROJECT' ? '已创建项目' : dispositionText(state.preflight.disposition) }}</el-tag>
          </header>
          <p v-if="preflightReason" class="nas-initialization__reason">{{ preflightReason }}</p>
          <dl class="nas-initialization__facts">
            <div v-if="!state.run"><dt>预检有效至</dt><dd>{{ dateText(state.preflight.proofExpiresAt) }}</dd></div>
            <div><dt>来源状态</dt><dd>{{ state.run || state.preflight.projectHandle ? '已关联平台项目' : '待创建平台项目' }}</dd></div>
          </dl>
          <el-form label-position="top" @submit.prevent>
            <template v-if="state.preflight.disposition === 'NEW_PROJECT'">
              <p v-if="creationKind === 'EMPTY_FOLDER'" class="nas-initialization__scope">请选择已有的空文件夹。创建时会检查目录，并写入项目属性文件。</p>
              <el-form-item label="项目名称" required>
                <el-input v-model.trim="attributes.projectName" :maxlength="255" :disabled="state.busy || Boolean(state.run)" />
              </el-form-item>
              <div class="nas-initialization__attribute-grid">
                <el-form-item label="项目进度（%）">
                  <el-input-number v-model="attributes.projectProgressPercent" :min="0" :max="100" :precision="2"
                    :controls="false" placeholder="未设置" :disabled="state.busy || Boolean(state.run)" />
                </el-form-item>
                <el-form-item label="项目预算（元）">
                  <el-input-number v-model="attributes.budgetAmount" :min="0" :precision="2" :controls="false"
                    placeholder="未设置" :disabled="state.busy || Boolean(state.run)" />
                </el-form-item>
              </div>
              <el-form-item label="甲方">
                <el-input v-model.trim="attributes.contractClientName" :maxlength="255" placeholder="选填"
                  :disabled="state.busy || Boolean(state.run)" />
              </el-form-item>
              <div class="nas-initialization__attribute-grid">
                <el-form-item label="计划开始日期">
                  <el-date-picker v-model="attributes.plannedStartDate" type="date" value-format="YYYY-MM-DD"
                    placeholder="选填" :disabled="state.busy || Boolean(state.run)" />
                </el-form-item>
                <el-form-item label="计划交付日期">
                  <el-date-picker v-model="attributes.plannedDeliveryDate" type="date" value-format="YYYY-MM-DD"
                    placeholder="选填" :disabled="state.busy || Boolean(state.run)" />
                </el-form-item>
              </div>
              <p v-if="!datesValid" class="nas-initialization__error" role="alert">计划交付日期不能早于开始日期。</p>
              <p class="nas-initialization__scope">项目编号自动生成；属性保存至项目文件夹中的“项目属性.json”。</p>
            </template>
            <el-form-item v-if="state.preflight.disposition === 'NEW_PROJECT'" label="项目负责人账号" required>
              <el-select v-model="managerUserId" filterable clearable :loading="employeesLoading" :disabled="state.busy || Boolean(state.run)"
                placeholder="选择公司员工账号" aria-label="项目负责人账号">
                <el-option v-for="option in employees" :key="option.userId" :value="option.userId"
                  :label="`${option.displayName}（${option.username}）`" />
              </el-select>
              <p v-if="employeeError" class="nas-initialization__error" role="alert">{{ employeeError }}</p>
              <el-button v-if="employeeError" text :icon="Refresh" @click="loadEmployees">重新加载账号</el-button>
            </el-form-item>
            <el-form-item v-if="!creationMode" label="运行方式">
              <el-select v-model="mode" :disabled="state.busy || !state.preflight.projectHandle" aria-label="运行方式">
                <el-option label="初始化" value="INITIALIZE" />
                <el-option label="增量对账" value="RECONCILE" />
                <el-option label="重新接入并保留历史" value="REBUILD" />
              </el-select>
            </el-form-item>
          </el-form>
          <div class="nas-initialization__actions">
            <el-button :disabled="state.busy" :icon="Refresh" @click="inspect(state.preflight.candidateHandle)">重新预检</el-button>
            <el-button v-if="state.preflight.disposition === 'RENAME_REVIEW' && state.preflight.projectHandle" :disabled="state.busy" @click="rebind">确认目录重绑</el-button>
            <el-button type="primary" :disabled="!canStart" :loading="state.busy" @click="start">{{ panel.hasActiveRun() ? '正在接入' : state.proofRequiresRefresh ? '需重新检查' : state.preflight.disposition === 'NEW_PROJECT' ? '创建项目并接入文件' : creationMode ? '已是平台项目' : mode === 'REBUILD' ? '重新接入' : '开始同步' }}</el-button>
          </div>
          <section v-if="state.run" class="nas-initialization__run" aria-label="初始化运行状态" aria-live="polite">
            <header><h4>本次文件接入</h4></header>
            <ProjectIngestionProgress v-if="progressSnapshot" :snapshot="progressSnapshot" :stale="Boolean(state.error)" :load-error="state.error" />
            <details>
            <summary>详细统计</summary>
            <dl class="nas-initialization__counts">
              <div><dt>已观察</dt><dd>{{ count(state.run.progress.observed) }}</dd></div>
              <div><dt>符合条件</dt><dd>{{ count(state.run.progress.eligible) }}</dd></div>
              <div><dt>已对象化</dt><dd>{{ count(state.run.progress.objectified) }}</dd></div>
              <div><dt>已验证</dt><dd>{{ count(state.run.progress.verified) }}</dd></div>
              <div><dt>等待源文件稳定</dt><dd>{{ count(state.run.progress.waiting) }}</dd></div>
              <div><dt>排除</dt><dd>{{ count(state.run.progress.excluded) }}</dd></div>
              <div><dt>问题</dt><dd>{{ count(state.run.progress.problem) }}</dd></div>
              <div><dt>已观察数据量</dt><dd>{{ nasByteCount(state.run.progress.observedBytes) }}</dd></div>
              <div><dt>已验证数据量</dt><dd>{{ nasByteCount(state.run.progress.verifiedBytes) }}</dd></div>
              <template v-if="state.run.deferred?.capacity">
                <div><dt>当前单文件处理上限</dt><dd>{{ nasByteCount(state.run.deferred.capacity.maxFileBytes) }}</dd></div>
                <div><dt>暂缓文件最大数据量</dt><dd>{{ nasByteCount(state.run.deferred.capacity.largestDeferredFileBytes) }}</dd></div>
                <div><dt>管理员配置项</dt><dd><code>{{ state.run.deferred.capacity.configurationKey }}</code></dd></div>
              </template>
            </dl>
            </details>
            <p class="nas-initialization__scope">文件完成验证后才会成为平台可用文件；未完成项会继续显示处理状态。</p>
            <div class="nas-initialization__actions">
              <el-button v-if="projectNavigationPath" type="primary" @click="router.push(projectNavigationPath)">查看项目文件</el-button>
              <el-button :icon="Refresh" :disabled="state.busy" @click="panel.refreshRun()">刷新状态</el-button>
              <el-button v-if="state.run.canPause" :disabled="state.busy" @click="panel.pause()">暂停接入</el-button>
              <el-button v-if="state.run.canRetry" :disabled="state.busy" @click="panel.retryFailed()">重试失败文件</el-button>
              <el-button v-if="state.run.canCancel" :disabled="state.busy" @click="cancel">取消运行</el-button>
              <el-button v-if="state.run.canResume" :disabled="state.busy" @click="resume">恢复运行</el-button>
            </div>
          </section>
          <section v-if="historyState.project" class="nas-initialization__history" aria-label="初始化运行历史" :aria-busy="historyState.busy">
            <header>
              <h4>运行历史</h4>
              <el-button :icon="Refresh" :loading="historyState.busy" @click="history.refresh()">刷新历史</el-button>
            </header>
            <p v-if="historyState.error" class="nas-initialization__error" role="alert">{{ historyState.error }}</p>
            <el-empty v-if="historyState.loaded && !historyState.items.length" description="暂无运行记录" :image-size="48" />
            <ol v-else>
              <li v-for="item in historyState.items" :key="item.runHandle">
                <header><strong>第 {{ item.generation }} 代 · {{ modeText(item.mode) }}</strong><el-tag :type="runTone(item.status)">{{ statusText(item.status) }}</el-tag></header>
                <p>{{ phaseText(item.phase) }} · 已验证 {{ count(item.progress.verified) }} / 符合条件 {{ count(item.progress.eligible) }}</p>
                <time :datetime="item.updatedAt">{{ dateText(item.updatedAt) }}</time>
              </li>
            </ol>
            <el-button v-if="historyState.nextBeforeGeneration !== null" :icon="ArrowDown" :disabled="historyState.busy" @click="history.more()">更早记录</el-button>
          </section>
        </template>
      </section>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ArrowDown, Folder, Refresh } from '@element-plus/icons-vue';
import { ElMessageBox } from 'element-plus';
import type { NasInitializationMode, NasInitializationPhase, NasProjectCreationKind } from '@zhuoyu/platform-contracts';
import ProjectIngestionProgress from './ProjectIngestionProgress.vue';
import { toProjectIngestionSnapshot } from '../utils/nasInitializationProgress';
import { fetchEmployees } from '@/modules/core/api/employees';
import type { EmployeeSummary } from '@/modules/core/api/types';
import * as api from '@/modules/data-steward/api/nasInitialization';
import { createNasInitializationPanel } from '@/modules/data-steward/utils/nasInitializationPanel';
import { nasByteCount } from '@/modules/data-steward/utils/nasInitializationPresentation';
import { nasInitializationPanelReason } from '@/modules/data-steward/utils/nasInitializationPanelView';
import { createNasInitializationHistory } from '@/modules/data-steward/utils/nasInitializationHistory';

const panel = createNasInitializationPanel({ discover: api.discoverNasProjects, preflight: api.preflightNasProject,
  initialize: api.initializeNasProject, getRun: api.getNasInitializationRun, cancel: api.cancelNasInitializationRun,
  resume: api.resumeNasInitializationRun, rebind: api.rebindNasProject, pause: api.pauseNasInitializationRun,
  retryFailed: api.retryFailedNasInitializationRun, key: () => `nas-${crypto.randomUUID()}`, now: () => Date.now() });
const { state } = panel;
const preflightReason = computed(() => nasInitializationPanelReason(state));
const router = useRouter();
const projectNavigationPath = computed(() => {
  const path = state.run?.projectNavigationPath;
  if (typeof path !== 'string' || !/^\/data-steward\/assets\/[1-9]\d*$/.test(path)) return null;
  return Number.isSafeInteger(Number(path.split('/').pop())) ? path : null;
});
const progressSnapshot = computed(() => state.run ? toProjectIngestionSnapshot(state.run) : null);
const props = withDefaults(defineProps<{ creationMode?: boolean; autoDiscover?: boolean; creationKind?: NasProjectCreationKind }>(), {
  creationMode: false, autoDiscover: false, creationKind: 'EXISTING_FOLDER'
});
const emit = defineEmits<{ 'run-started': [] }>();
const history = createNasInitializationHistory({ list: api.getNasInitializationHistory });
const historyState = history.state;
watch([() => state.run?.projectHandle ?? state.preflight?.projectHandle ?? null, () => state.run?.runHandle ?? null, () => state.run?.status ?? null],
  ([project], prior) => {
    if (project !== prior?.[0]) void history.select(project);
    else if (project) void history.refresh();
  }, { immediate: true });
const mode = ref<NasInitializationMode>('INITIALIZE');
const managerUserId = ref<number | null>(null);
const attributes = reactive({ projectName: '', projectProgressPercent: undefined as number | undefined,
  budgetAmount: undefined as number | undefined, contractClientName: '',
  plannedStartDate: null as string | null, plannedDeliveryDate: null as string | null });
const datesValid = computed(() => !attributes.plannedStartDate || !attributes.plannedDeliveryDate
  || attributes.plannedDeliveryDate >= attributes.plannedStartDate);
const employees = ref<EmployeeSummary[]>([]);
const employeesLoading = ref(false);
const employeeError = ref('');
let alive = true;
let employeeEpoch = 0;
let poll: ReturnType<typeof setInterval> | undefined;
const canStart = computed(() => (!props.creationMode || state.preflight?.disposition === 'NEW_PROJECT')
  && (state.preflight?.disposition !== 'NEW_PROJECT' || Boolean(attributes.projectName.trim()) && datesValid.value)
  && !state.busy && !state.proofRequiresRefresh && !panel.hasActiveRun() && Boolean(state.preflight && (state.preflight.canInitialize
  || (state.preflight.canCreateProject && Number.isSafeInteger(managerUserId.value) && Number(managerUserId.value) > 0))));

async function discover() { managerUserId.value = null; await panel.discover(); }
async function inspect(handle: string) {
  managerUserId.value = null; mode.value = 'INITIALIZE';
  await panel.inspect(handle);
  Object.assign(attributes, { projectName: state.preflight?.name ?? '', projectProgressPercent: undefined,
    budgetAmount: undefined, contractClientName: '', plannedStartDate: null, plannedDeliveryDate: null });
  if (alive && state.preflight?.disposition === 'NEW_PROJECT') await loadEmployees();
}
async function loadEmployees() {
  const request = ++employeeEpoch;
  employeesLoading.value = true; employeeError.value = '';
  try {
    const result = await fetchEmployees({ status: 'ACTIVE', accountType: 'COMPANY' });
    if (alive && request === employeeEpoch) employees.value = result.filter(item => item.status === 'ACTIVE');
  } catch (error) {
    if (alive && request === employeeEpoch) { employees.value = []; employeeError.value = error instanceof Error ? error.message : '员工账号加载失败'; }
  } finally { if (alive && request === employeeEpoch) employeesLoading.value = false; }
}
async function start() {
  if (!canStart.value || !state.preflight) return;
  const handle = state.preflight.candidateHandle;
  const selectedMode = mode.value;
  const manager = managerUserId.value;
  try {
    if (selectedMode === 'REBUILD') {
      const name = state.preflight.name;
      await ElMessageBox.prompt(`请输入项目名称“${name}”确认重建影子代次。原 NAS 文件及历史资产不会删除。`, '确认项目重建', {
        inputValidator: value => value === name || '项目名称不一致', confirmButtonText: '确认重建', cancelButtonText: '取消'
      });
    }
    if (!alive || state.preflight?.candidateHandle !== handle) return;
    await panel.start(selectedMode, manager, state.preflight.disposition === 'NEW_PROJECT' ? {
      creationKind: props.creationKind,
      projectAttributes: { projectName: attributes.projectName.trim(), projectProgressPercent: attributes.projectProgressPercent ?? null,
        budgetAmount: attributes.budgetAmount ?? null, currencyCode: 'CNY', contractClientName: attributes.contractClientName.trim() || null,
        plannedStartDate: attributes.plannedStartDate || null, plannedDeliveryDate: attributes.plannedDeliveryDate || null }
    } : undefined);
    if (alive && state.run && !state.error) emit('run-started');
  } catch { /* Dialog cancellation does not issue a command. */ }
}
async function cancel() {
  const run = state.run?.runHandle;
  try {
    await ElMessageBox.confirm('取消当前运行？已保存的证据和历史资产将保留。', '取消运行', { confirmButtonText: '取消运行', cancelButtonText: '返回' });
    if (alive && state.run?.runHandle === run) await panel.cancel();
  } catch { /* Dialog cancellation does not issue a command. */ }
}
async function resume() {
  const handle = state.preflight?.candidateHandle;
  if (!handle) return;
  await panel.inspect(handle);
  if (alive) await panel.resume();
}
async function rebind() {
  const proof = state.preflight;
  if (!proof || proof.disposition !== 'RENAME_REVIEW') return;
  try {
    await ElMessageBox.prompt(`请输入项目名称“${proof.name}”确认目录重绑。原目录身份将被保留，旧代次不能继续写入。`, '确认目录重绑', {
      inputValidator: value => value === proof.name || '项目名称不一致', confirmButtonText: '确认重绑', cancelButtonText: '取消'
    });
    if (alive && state.preflight?.candidateHandle === proof.candidateHandle) await panel.rebind();
  } catch { /* Dialog cancellation does not issue a command. */ }
}
function count(value: number) { return value.toLocaleString('zh-CN'); }
function dateText(value: string) { const date = new Date(value); return Number.isNaN(date.getTime()) ? '-' : date.toLocaleString('zh-CN', { hour12: false }); }
function dispositionText(value: string) { return ({ NEW_PROJECT: '新项目', EXISTING_PROJECT: '已有项目', RENAME_REVIEW: '来源变更待复核', BLOCKED: '预检未通过' } as Record<string, string>)[value] ?? value; }
function statusText(value: string) { return ({ QUEUED: '排队', RUNNING: '运行中', PAUSING: '正在暂停', PAUSED: '已暂停', CANCELLED: '已取消', FAILED: '失败', COMPLETED_WITH_ISSUES: '部分完成', COMPLETED: '已完成' } as Record<string, string>)[value] ?? '状态待确认'; }
function phaseText(value: NasInitializationPhase) { return ({ DISCOVER: '发现项目', INVENTORY: '扫描目录', STABILIZE: '等待稳定', RECONCILE: '核对台账', OBJECTIFY: '对象化', VERIFY: '验证', SWITCH: '切换视图', HEALTHY: '运行完成' })[value]; }
function modeText(value: string) { return ({ INITIALIZE: '初始化', RECONCILE: '增量对账', REBUILD: '重建' } as Record<string, string>)[value] ?? ''; }
function runTone(value: string): 'success' | 'danger' | 'warning' | 'info' { return value === 'COMPLETED' ? 'success' : value === 'FAILED' ? 'danger' : ['RUNNING', 'PAUSING', 'COMPLETED_WITH_ISSUES'].includes(value) ? 'warning' : 'info'; }
onMounted(() => {
  if (props.autoDiscover) void discover();
  poll = setInterval(() => {
    if (document.visibilityState !== 'visible' || !state.run || !['QUEUED', 'RUNNING', 'PAUSING'].includes(state.run.status)) return;
    void panel.refreshRun();
  }, 5000);
});
onUnmounted(() => { alive = false; ++employeeEpoch; if (poll) clearInterval(poll); panel.dispose(); history.dispose(); });
</script>

<style scoped>
.nas-initialization { display: grid; gap: 16px; min-width: 0; }
.nas-initialization__toolbar, .nas-initialization__project-heading, .nas-initialization__run header { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px; }
.nas-initialization__toolbar > span, .nas-initialization__reason, .nas-initialization__scope { color: var(--el-text-color-secondary); font-size: 13px; overflow-wrap: anywhere; }
.nas-initialization__workspace { display: grid; grid-template-columns: minmax(180px, 30%) minmax(0, 1fr); gap: 24px; }
.nas-initialization__projects { display: flex; flex-direction: column; gap: 4px; max-height: 65vh; overflow-y: auto; min-width: 0; padding-right: 12px; border-right: 1px solid var(--el-border-color-light); }
.nas-initialization__projects button { display: flex; flex: 0 0 auto; align-items: center; flex-wrap: wrap; gap: 8px; min-height: 44px; width: 100%; border: 1px solid transparent; border-radius: 4px; padding: 10px; background: transparent; color: var(--el-text-color-primary); text-align: left; cursor: pointer; }
.nas-initialization__projects button span { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.nas-initialization__projects button[aria-pressed="true"] { background: var(--el-color-primary-light-9); border-color: var(--el-color-primary-light-5); }
.nas-initialization__projects button:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: -2px; }
.nas-initialization__projects button:disabled { cursor: wait; }
.nas-initialization__projects small { width: 100%; padding-left: 22px; color: var(--el-text-color-secondary); }
.nas-initialization__detail { min-width: 0; }
.nas-initialization__attribute-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(180px, 100%), 1fr)); gap: 12px; }
.nas-initialization__attribute-grid :deep(.el-input-number), .nas-initialization__attribute-grid :deep(.el-date-editor) { width: 100%; }
.nas-initialization h3 { margin: 0; font-size: 18px; overflow-wrap: anywhere; }
.nas-initialization h4 { margin: 0; font-size: 15px; }
.nas-initialization__facts, .nas-initialization__counts { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; margin: 16px 0; }
.nas-initialization dt { color: var(--el-text-color-secondary); font-size: 12px; }
.nas-initialization dd { margin: 4px 0 0; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.nas-initialization__actions { display: flex; flex-wrap: wrap; gap: 8px; }
.nas-initialization__actions :deep(.el-button + .el-button) { margin-left: 0; }
.nas-initialization__run { margin-top: 24px; padding-top: 20px; border-top: 1px solid var(--el-border-color-light); }
.nas-initialization__run > p { font-size: 13px; overflow-wrap: anywhere; }
.nas-initialization__history { margin-top: 24px; padding-top: 20px; border-top: 1px solid var(--el-border-color-light); }
.nas-initialization__history header { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px; }
.nas-initialization__history ol { list-style: none; margin: 12px 0; padding: 0; }
.nas-initialization__history li { padding: 12px 0; border-bottom: 1px solid var(--el-border-color-light); overflow-wrap: anywhere; }
.nas-initialization__history strong { font-size: 14px; }
.nas-initialization__history p, .nas-initialization__history time { font-size: 12px; color: var(--el-text-color-secondary); }
.nas-initialization__history p { margin: 8px 0; }
.nas-initialization__error { margin: 4px 0; color: var(--el-color-danger); overflow-wrap: anywhere; }
.nas-initialization :deep(.el-select) { width: 100%; }
.nas-initialization :deep(.el-button) { min-height: 40px; }
@media (max-width: 640px) {
  .nas-initialization__workspace { grid-template-columns: minmax(0, 1fr); gap: 16px; }
  .nas-initialization__projects { max-height: 220px; padding: 0 0 12px; border-right: 0; border-bottom: 1px solid var(--el-border-color-light); }
  .nas-initialization :deep(.el-button) { min-height: 44px; }
}
</style>

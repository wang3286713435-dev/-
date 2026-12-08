<template>
  <section class="bim-lw-dashboard" aria-label="项目轻量化统计">
    <section class="bim-lw-dashboard__automation" aria-label="轻量化自动化状态">
      <div class="bim-lw-dashboard__automation-copy">
        <span class="bim-lw-dashboard__eyebrow">后台自动化</span>
        <strong>{{ automation.effectiveEnabled ? '本项目已自动轻量化' : '本项目自动轻量化未生效' }}</strong>
        <span>
          手工优先 {{ queue.manualHighWaiting }} 项 · 自动等待 {{ queue.autoNormalWaiting }} 项
        </span>
      </div>
      <button
        v-if="canModifyProjectPolicy"
        type="button"
        class="secondary-button bim-lw-dashboard__policy-button"
        :disabled="policyUpdating"
        :aria-pressed="automation.projectEnabled ? 'true' : 'false'"
        @click="$emit('updatePolicy', !automation.projectEnabled)"
      >{{ policyUpdating ? '保存中…' : (automation.projectEnabled ? '停用本项目自动化' : '启用本项目自动化') }}</button>
      <span v-else class="bim-lw-dashboard__policy-note">当前账号仅可查看</span>
    </section>

    <section class="bim-lw-dashboard__workers" aria-label="轻量化 Worker 状态">
      <article
        v-if="executionCapability"
        class="bim-lw-dashboard__worker"
        :data-state="executionCapability.availability"
        role="status"
      >
        <span class="bim-lw-dashboard__worker-dot" aria-hidden="true" />
        <div>
          <strong>Mac 转换</strong>
          <span>{{ MAC_STATE_LABELS[executionCapability.availability] }}</span>
        </div>
        <span v-if="executionCapability.maxConcurrent !== null" class="tabular-nums">
          并发上限 {{ executionCapability.maxConcurrent }}
        </span>
      </article>
      <template v-else>
        <div v-if="workers.length === 0" class="bim-lw-dashboard__worker-empty">
          暂无已登记的轻量化节点
        </div>
        <article
          v-for="worker in workers"
          :key="worker.nodeHandle"
          class="bim-lw-dashboard__worker"
          :data-state="worker.status"
        >
          <span class="bim-lw-dashboard__worker-dot" aria-hidden="true" />
          <div>
            <strong>{{ worker.displayName }}</strong>
            <span>{{ workerStateLabel(worker.status) }} · {{ worker.sourceFormats.join(' / ') }}</span>
          </div>
          <span class="tabular-nums">
            {{ worker.activeAttempts }}/{{ worker.maxConcurrency }} 处理中
          </span>
        </article>
      </template>
    </section>

    <dl v-if="!queueOnly" class="bim-lw-dashboard__ledger">
      <div>
        <dt>IFC</dt>
        <dd class="tabular-nums">{{ summary.ifcTotal }}</dd>
      </div>
      <div>
        <dt>RVT</dt>
        <dd class="tabular-nums">{{ summary.rvtTotal }}</dd>
      </div>
      <div>
        <dt>未轻量化</dt>
        <dd class="tabular-nums">{{ summary.notLightweighted }}</dd>
      </div>
      <div>
        <dt>等待中</dt>
        <dd class="tabular-nums">{{ summary.queued }}</dd>
      </div>
      <div>
        <dt>转换中</dt>
        <dd class="tabular-nums">{{ summary.running }}</dd>
      </div>
      <div>
        <dt>已就绪</dt>
        <dd class="tabular-nums">{{ summary.ready }}</dd>
      </div>
      <div>
        <dt>失败</dt>
        <dd class="tabular-nums">{{ summary.failed }}</dd>
      </div>
      <div>
        <dt>源文件未就绪</dt>
        <dd class="tabular-nums">{{ summary.sourceNotReady }}</dd>
      </div>
    </dl>

    <p v-if="queueOnly" class="bim-lw-dashboard__policy-note">转换任务：等待 {{ summary.queued }} · 转换中 {{ summary.running }} · 失败 {{ summary.failed }}（完整项目任务统计）</p>

    <div class="bim-lw-dashboard__table-wrap">
      <table>
        <thead>
          <tr>
            <th scope="col">模型文件</th>
            <th scope="col">格式</th>
            <th scope="col">状态与进度</th>
            <th scope="col">操作</th>
          </tr>
        </thead>
        <tbody v-if="displayedItems.length > 0">
          <tr
            v-for="item in displayedItems"
            :key="item.fileId"
            :class="{ 'bim-lw-dashboard__row--actionable': canActivate(item) }"
            @dblclick="$emit('activate', item)"
          >
            <td>
              <strong class="bim-lw-dashboard__file-name">{{ item.fileName }}</strong>
              <span v-if="item.failureSummary" class="bim-lw-dashboard__failure">
                {{ item.failureSummary }}
              </span>
            </td>
            <td><span class="bim-lw-dashboard__format">{{ item.sourceFormat }}</span></td>
            <td>
              <span
                v-if="item.state === 'QUEUED'"
                class="bim-lw-dashboard__queue-position"
              >
                {{ item.queuePosition ? `队列第 ${item.queuePosition} 位` : '等待领取' }}
                <small>{{ priorityLabel(item.priorityClass) }}</small>
              </span>
              <BimProgressStrip
                v-else-if="item.state === 'RUNNING'"
                :progress="item"
              />
              <span v-else class="bim-lw-dashboard__state" :data-state="item.state">
                {{ stateLabel(item.state) }}
              </span>
            </td>
            <td>
              <button
                v-if="item.state === 'READY' && can(item, 'VIEW_MODEL')"
                type="button"
                class="secondary-button"
                @click.stop="$emit('open', item)"
              >打开预览</button>
              <button
                v-else-if="item.state === 'NOT_LIGHTWEIGHTED' && can(item, 'SUBMIT_LIGHTWEIGHT')"
                type="button"
                class="secondary-button"
                @click.stop="$emit('submit', item)"
              >加入队列</button>
              <button
                v-else-if="item.state === 'QUEUED' && canPrioritize(item)"
                type="button"
                class="secondary-button"
                :disabled="prioritizingFileId === item.fileId"
                @click.stop="$emit('prioritize', item)"
              >{{ prioritizingFileId === item.fileId ? '插队中…' : '优先处理' }}</button>
              <button
                v-else-if="can(item, 'RETRY_LIGHTWEIGHT')"
                type="button"
                class="secondary-button"
                @click.stop="$emit('retry', item)"
              >重新轻量化</button>
            </td>
          </tr>
        </tbody>
        <tbody v-else>
          <tr>
            <td colspan="4" class="bim-lw-dashboard__empty">{{ queueOnly ? (hasMore ? '当前页暂无队列记录，可加载更多' : (hasQueueRecords ? '任务统计中仍有记录，当前已加载列表无对应项，请刷新核对。' : '当前项目暂无等待、转换中或失败的任务。')) : '暂无符合条件的模型文件' }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <div v-if="hasMore" class="bim-lw-dashboard__more">
      <button
        type="button"
        class="secondary-button"
        :disabled="loadingMore"
        @click="$emit('loadMore')"
      >{{ loadingMore ? '加载中…' : (queueOnly ? '继续扫描任务页' : '加载更多') }}</button>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import type {
  AutomationPolicyView,
  ProjectBimLwQueueSummary,
  WorkerNodeView
} from '@zhuoyu/platform-contracts';

import BimProgressStrip from './BimProgressStrip.vue';
import type { ProjectMacExecutionCapability } from './project-mac-execution-capability';
import type {
  BimLwProjectAllowedAction,
  BimLwProjectItemState,
  BimLwProjectItemView,
  BimLwProjectSummaryView
} from './bim-lw-project-dashboard-controller';

const props = withDefaults(defineProps<{
  summary: BimLwProjectSummaryView;
  automation: AutomationPolicyView;
  queue: ProjectBimLwQueueSummary;
  workers: readonly WorkerNodeView[];
  executionCapability?: ProjectMacExecutionCapability | null;
  items: readonly BimLwProjectItemView[];
  hasMore: boolean;
  loadingMore: boolean;
  policyUpdating: boolean;
  prioritizingFileId: string | null;
  queueOnly?: boolean;
}>(), { queueOnly: false });

const displayedItems = computed(() => props.queueOnly ? props.items.filter(item =>
  ['QUEUED', 'RUNNING', 'FAILED'].includes(item.state) || (item.state === 'QUEUE_PAUSED' && Boolean(item.jobId?.trim()))
) : props.items);
const hasQueueRecords = computed(() => props.summary.queued + props.summary.running + props.summary.failed > 0);

defineEmits<{
  activate: [item: BimLwProjectItemView];
  open: [item: BimLwProjectItemView];
  submit: [item: BimLwProjectItemView];
  retry: [item: BimLwProjectItemView];
  prioritize: [item: BimLwProjectItemView];
  updatePolicy: [enabled: boolean];
  loadMore: [];
}>();

const canModifyProjectPolicy = computed(() =>
  props.automation.modifiableScopes.includes('PROJECT')
);

const STATE_LABELS: Readonly<Record<BimLwProjectItemState, string>> = {
  NOT_LIGHTWEIGHTED: '未轻量化',
  QUEUED: '等待中',
  RUNNING: '转换中',
  READY: '已就绪',
  FAILED: '转换失败',
  SOURCE_NOT_READY: '源文件未就绪',
  UNSUPPORTED: '暂不支持',
  QUEUE_PAUSED: '队列已暂停'
};

const WORKER_STATE_LABELS: Readonly<Record<WorkerNodeView['status'], string>> = {
  ACTIVE: '运行中',
  PAUSED: '已暂停',
  DRAINING: '排空中',
  OFFLINE: '离线'
};

const MAC_STATE_LABELS: Readonly<Record<ProjectMacExecutionCapability['availability'], string>> = {
  AVAILABLE: '可领取任务',
  BUSY: '转换或清理中',
  PAUSED: '已暂停',
  UNAVAILABLE: '暂不可接单',
  UNKNOWN: '运行状态待确认'
};

function stateLabel(state: BimLwProjectItemState): string {
  return STATE_LABELS[state];
}

function can(
  item: BimLwProjectItemView,
  action: BimLwProjectAllowedAction
): boolean {
  return item.allowedActions.includes(action);
}

function canActivate(item: BimLwProjectItemView): boolean {
  return (item.state === 'READY' && can(item, 'VIEW_MODEL'))
    || can(item, 'SUBMIT_LIGHTWEIGHT');
}

function canPrioritize(item: BimLwProjectItemView): boolean {
  return can(item, 'VIEW_MODEL')
    && can(item, 'SUBMIT_LIGHTWEIGHT')
    && item.priorityClass !== 'MANUAL_HIGH';
}

function workerStateLabel(state: WorkerNodeView['status']): string {
  return WORKER_STATE_LABELS[state];
}

function priorityLabel(
  priority: BimLwProjectItemView['priorityClass']
): string {
  if (priority === 'MANUAL_HIGH') return '手工优先';
  if (priority === 'AUTO_NORMAL') return '自动队列';
  return '历史任务';
}
</script>

<style scoped>
.bim-lw-dashboard {
  min-width: 0;
}

.bim-lw-dashboard__automation {
  align-items: center;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 10px;
  display: flex;
  gap: 16px;
  justify-content: space-between;
  margin-bottom: 12px;
  padding: 14px 16px;
}

.bim-lw-dashboard__automation-copy,
.bim-lw-dashboard__worker > div {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.bim-lw-dashboard__automation-copy > span,
.bim-lw-dashboard__worker span,
.bim-lw-dashboard__policy-note {
  color: var(--zy-muted);
  font-size: 12px;
  line-height: 1.45;
}

.bim-lw-dashboard__eyebrow {
  color: var(--zy-blue) !important;
  font-weight: 650;
}

.bim-lw-dashboard__policy-button {
  min-height: 44px;
  white-space: nowrap;
}

.bim-lw-dashboard__workers {
  display: grid;
  gap: 8px;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  margin-bottom: 12px;
}

.bim-lw-dashboard__worker,
.bim-lw-dashboard__worker-empty {
  align-items: center;
  background: var(--zy-soft);
  border: 1px solid var(--zy-line);
  border-radius: 9px;
  display: grid;
  gap: 10px;
  grid-template-columns: auto minmax(0, 1fr) auto;
  min-height: 54px;
  padding: 10px 12px;
}

.bim-lw-dashboard__worker-empty {
  color: var(--zy-muted);
  display: block;
  font-size: 13px;
}

.bim-lw-dashboard__worker-dot {
  background: #94a3b8;
  border-radius: 50%;
  height: 9px;
  width: 9px;
}

.bim-lw-dashboard__worker[data-state='ACTIVE'] .bim-lw-dashboard__worker-dot,
.bim-lw-dashboard__worker[data-state='AVAILABLE'] .bim-lw-dashboard__worker-dot {
  background: var(--zy-success);
}

.bim-lw-dashboard__worker[data-state='DRAINING'] .bim-lw-dashboard__worker-dot {
  background: #d97706;
}

.bim-lw-dashboard__worker[data-state='OFFLINE'] .bim-lw-dashboard__worker-dot,
.bim-lw-dashboard__worker[data-state='UNAVAILABLE'] .bim-lw-dashboard__worker-dot {
  background: var(--zy-danger);
}

.bim-lw-dashboard__ledger {
  align-items: stretch;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 10px;
  display: grid;
  grid-template-columns: repeat(8, minmax(88px, 1fr));
  margin: 0;
  overflow-x: auto;
}

.bim-lw-dashboard__ledger > div {
  min-width: 88px;
  padding: 11px 14px;
}

.bim-lw-dashboard__ledger > div + div {
  border-left: 1px solid var(--zy-line);
}

.bim-lw-dashboard__ledger dt {
  color: var(--zy-muted);
  font-size: 12px;
  line-height: 1.4;
}

.bim-lw-dashboard__ledger dd {
  color: var(--zy-text);
  font-size: 18px;
  font-weight: 650;
  line-height: 1.35;
  margin: 2px 0 0;
}

.bim-lw-dashboard__table-wrap {
  border: 1px solid var(--zy-line);
  border-radius: 10px;
  margin-top: 14px;
  overflow: auto;
}

.bim-lw-dashboard table {
  border-collapse: collapse;
  min-width: 760px;
  width: 100%;
}

.bim-lw-dashboard th,
.bim-lw-dashboard td {
  border-bottom: 1px solid var(--zy-line);
  padding: 11px 14px;
  text-align: left;
  vertical-align: middle;
}

.bim-lw-dashboard th {
  background: var(--zy-soft);
  color: var(--zy-muted);
  font-size: 12px;
  font-weight: 600;
}

.bim-lw-dashboard tbody tr:last-child td {
  border-bottom: 0;
}

.bim-lw-dashboard__row--actionable {
  cursor: pointer;
}

.bim-lw-dashboard__row--actionable:hover {
  background: #f7faff;
}

.bim-lw-dashboard__file-name,
.bim-lw-dashboard__failure {
  display: block;
}

.bim-lw-dashboard__file-name {
  font-size: 14px;
  line-height: 1.45;
  max-width: 44ch;
  overflow-wrap: anywhere;
}

.bim-lw-dashboard__failure {
  color: var(--zy-danger);
  font-size: 12px;
  margin-top: 3px;
  max-width: 58ch;
}

.bim-lw-dashboard__format,
.bim-lw-dashboard__state,
.bim-lw-dashboard__queue-position {
  border-radius: 999px;
  display: inline-flex;
  font-size: 12px;
  line-height: 1;
  padding: 6px 9px;
  white-space: nowrap;
}

.bim-lw-dashboard__queue-position {
  background: #fff8e6;
  color: #9a6700;
  gap: 5px;
}

.bim-lw-dashboard__queue-position small {
  font-size: 11px;
  opacity: 0.78;
}

.bim-lw-dashboard__format {
  background: var(--zy-soft);
  color: var(--zy-muted);
}

.bim-lw-dashboard__state {
  background: var(--zy-soft);
  color: var(--zy-text);
}

.bim-lw-dashboard__state[data-state='READY'] {
  background: #e8f7ef;
  color: var(--zy-success);
}

.bim-lw-dashboard__state[data-state='FAILED'] {
  background: #fff1f0;
  color: var(--zy-danger);
}

.bim-lw-dashboard__empty {
  color: var(--zy-muted);
  padding: 42px 18px !important;
  text-align: center !important;
}

.bim-lw-dashboard__more {
  display: flex;
  justify-content: center;
  padding-top: 14px;
}

@media (max-width: 760px) {
  .bim-lw-dashboard__automation {
    align-items: stretch;
    flex-direction: column;
  }

  .bim-lw-dashboard__policy-button {
    width: 100%;
  }

  .bim-lw-dashboard__ledger {
    grid-template-columns: repeat(8, 104px);
  }
}
</style>

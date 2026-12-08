<template>
  <section class="bim-lw-dashboard" aria-label="项目轻量化统计">
    <dl class="bim-lw-dashboard__ledger">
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
        <tbody v-if="items.length > 0">
          <tr
            v-for="item in items"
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
              <span v-if="item.state === 'QUEUED' && item.queuePosition" class="bim-lw-dashboard__state">
                队列第 {{ item.queuePosition }} 位
              </span>
              <BimProgressStrip
                v-if="item.state === 'QUEUED' || item.state === 'RUNNING'"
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
                v-else-if="item.state === 'NOT_LIGHTWEIGHTED' && item.sourceRevisionId && can(item, 'SUBMIT_LIGHTWEIGHT')"
                type="button"
                class="secondary-button"
                @click.stop="$emit('submit', item)"
              >加入队列</button>
              <button
                v-else-if="item.state === 'FAILED' && item.sourceRevisionId && item.jobId && can(item, 'RETRY_LIGHTWEIGHT')"
                type="button"
                class="secondary-button"
                @click.stop="$emit('retry', item)"
              >重新轻量化</button>
              <span v-else-if="item.state === 'FAILED' && !item.failureSummary">请在项目文件中查看原文件。</span>
            </td>
          </tr>
        </tbody>
        <tbody v-else>
          <tr>
            <td colspan="4" class="bim-lw-dashboard__empty">暂无符合条件的模型文件</td>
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
      >{{ loadingMore ? '加载中…' : '加载更多' }}</button>
    </div>
  </section>
</template>

<script setup lang="ts">
import BimProgressStrip from './BimProgressStrip.vue';
import type {
  BimLwProjectAllowedAction,
  BimLwProjectItemState,
  BimLwProjectItemView,
  BimLwProjectSummaryView
} from './bim-lw-project-dashboard-controller';

defineProps<{
  summary: BimLwProjectSummaryView;
  items: readonly BimLwProjectItemView[];
  hasMore: boolean;
  loadingMore: boolean;
}>();

defineEmits<{
  activate: [item: BimLwProjectItemView];
  open: [item: BimLwProjectItemView];
  submit: [item: BimLwProjectItemView];
  retry: [item: BimLwProjectItemView];
  loadMore: [];
}>();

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
    || (item.state === 'NOT_LIGHTWEIGHTED' && Boolean(item.sourceRevisionId) && can(item, 'SUBMIT_LIGHTWEIGHT'));
}
</script>

<style scoped>
.bim-lw-dashboard {
  min-width: 0;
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
.bim-lw-dashboard__state {
  border-radius: 999px;
  display: inline-flex;
  font-size: 12px;
  line-height: 1;
  padding: 6px 9px;
  white-space: nowrap;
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
  .bim-lw-dashboard__ledger {
    grid-template-columns: repeat(8, 104px);
  }
}
</style>

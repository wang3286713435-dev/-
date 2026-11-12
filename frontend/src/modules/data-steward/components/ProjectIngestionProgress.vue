<template>
  <section
    class="project-ingestion-progress"
    :class="{ 'is-compact': compact, 'is-stale': view.stale }"
    aria-label="项目文件接入进度"
  >
    <header class="project-ingestion-progress__header">
      <strong>文件接入</strong>
      <span role="status" aria-live="polite" aria-atomic="true">
        <el-tag :type="view.tone" size="small" effect="plain">
          {{ view.stale ? '上次状态：' : '' }}{{ view.stateLabel }}
        </el-tag>
      </span>
      <slot name="actions" />
    </header>

    <p v-if="view.notice" class="project-ingestion-progress__notice" role="status">
      {{ view.notice }}
    </p>
    <p class="project-ingestion-progress__discovery">{{ view.discoveryText }}</p>
    <p v-if="view.inventoryNotice" class="project-ingestion-progress__inventory-note">{{ view.inventoryNotice }}</p>

    <div class="project-ingestion-progress__measures">
      <div class="project-ingestion-progress__measure">
        <div class="project-ingestion-progress__measure-heading">
          <span>文件可用进度</span>
          <strong>{{ view.files.percentageLabel }}</strong>
        </div>
        <div
          class="project-ingestion-progress__track"
          :class="{ 'is-complete': view.completed && !view.stale }"
          role="progressbar"
          aria-label="已验证可用文件占本轮文件总量"
          :aria-valuemin="0"
          :aria-valuemax="100"
          :aria-valuenow="view.files.percentage ?? undefined"
          :aria-valuetext="view.files.description"
        >
          <span v-if="view.files.percentage !== null" :style="{ width: `${view.files.percentage}%` }" />
        </div>
        <p>{{ view.files.description }}</p>
      </div>

      <div v-if="!compact" class="project-ingestion-progress__measure">
        <div class="project-ingestion-progress__measure-heading">
          <span>数据量进度</span>
          <strong>{{ percentLabel(view.bytes.percentage, snapshot.totalBytes === 0 && view.valid) }}</strong>
        </div>
        <div
          v-if="snapshot.totalBytes !== 0"
          class="project-ingestion-progress__track"
          :class="{ 'is-complete': view.completed && !view.stale }"
          role="progressbar"
          aria-label="已验证字节占本轮字节总量"
          :aria-valuemin="0"
          :aria-valuemax="100"
          :aria-valuenow="view.bytes.percentage ?? undefined"
          :aria-valuetext="view.bytes.description"
        >
          <span v-if="view.bytes.percentage !== null" :style="{ width: `${view.bytes.percentage}%` }" />
        </div>
        <p>{{ view.bytes.description }}</p>
      </div>
    </div>

    <p v-if="compact" class="project-ingestion-progress__bytes">{{ view.bytes.description }}</p>

    <dl v-if="view.valid" class="project-ingestion-progress__counts">
      <div><dt>等待源文件稳定</dt><dd>{{ count(snapshot.waitingFiles) }}</dd></div>
      <div><dt>暂缓处理</dt><dd>{{ view.deferred.files === null ? '待确认' : count(view.deferred.files) }}</dd></div>
      <div :class="{ 'has-errors': snapshot.failedFiles > 0 }">
        <dt>需处理</dt><dd>{{ count(snapshot.failedFiles) }}</dd>
      </div>
      <div><dt>规则排除</dt><dd>{{ count(snapshot.excludedFiles) }}</dd></div>
    </dl>
    <div v-if="view.deferred.notice || view.deferred.reasons.length" class="project-ingestion-progress__deferred" role="status">
      <p v-if="view.deferred.notice">{{ view.deferred.notice }}</p>
      <ul v-else>
        <li v-for="reason in view.deferred.reasons" :key="reason.label">
          {{ reason.label }}：{{ count(reason.files) }} 个<span v-if="reason.nextRetryLabel"> · {{ reason.nextRetryLabel }}</span>
        </li>
      </ul>
    </div>

    <p v-if="snapshot.lastError" class="project-ingestion-progress__error">{{ snapshot.lastError }}</p>
    <footer class="project-ingestion-progress__footer">
      <span v-if="phaseLabel">{{ phaseLabel }}</span>
      <time v-if="updatedAtLabel" :datetime="snapshot.updatedAt || undefined">更新于 {{ updatedAtLabel }}</time>
      <span v-else>更新时间待确认</span>
    </footer>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import {
  buildProjectIngestionProgress,
  type ProjectIngestionSnapshot
} from '../utils/projectIngestionProgress';

const props = withDefaults(defineProps<{
  snapshot: ProjectIngestionSnapshot;
  stale?: boolean;
  loadError?: string | null;
  compact?: boolean;
}>(), { stale: false, loadError: null, compact: false });

const view = computed(() => buildProjectIngestionProgress(props.snapshot, {
  stale: props.stale,
  loadError: props.loadError
}));

const phaseLabels: Record<string, string> = {
  QUEUED: '等待后台开始', DISCOVER: '清点并校验目录', DISCOVERING: '清点并校验目录', INVENTORY: '清点并校验目录',
  STABILIZE: '等待源文件稳定', WAITING_SOURCE_STABILITY: '等待源文件稳定',
  RECONCILE: '登记目录与文件', OBJECTIFYING: '存入对象存储', OBJECTIFY: '存入对象存储',
  VERIFYING: '核对入库结果', VERIFY: '核对入库结果', COMPLETED: '本轮接入结束',
  HEALTHY: '本轮接入结束'
};
const phaseLabel = computed(() => phaseLabels[props.snapshot.phase] || '');
const updatedAtLabel = computed(() => {
  if (!props.snapshot.updatedAt) return '';
  const date = new Date(props.snapshot.updatedAt);
  return Number.isNaN(date.getTime()) ? '' : date.toLocaleString('zh-CN', { hour12: false });
});

function percentLabel(value: number | null, zeroBytes = false): string {
  if (zeroBytes) return '0 B';
  return value === null ? '总量待确认' : `${value.toLocaleString('zh-CN', { maximumFractionDigits: 1 })}%`;
}

function count(value: number): string {
  return value.toLocaleString('zh-CN');
}
</script>

<style scoped>
.project-ingestion-progress {
  color: var(--el-text-color-primary);
  min-width: 0;
  font-size: 0.875rem;
}

.project-ingestion-progress__header,
.project-ingestion-progress__measure-heading,
.project-ingestion-progress__footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0.5rem 0.75rem;
}

.project-ingestion-progress__header > strong { margin-right: auto; font-size: 1rem; }
.project-ingestion-progress__discovery { margin: 0.75rem 0; color: var(--el-text-color-regular); }
.project-ingestion-progress__inventory-note { margin: 0.5rem 0; color: var(--el-text-color-secondary); font-size: 0.8125rem; line-height: 1.6; }
.project-ingestion-progress__bytes { margin: 0.5rem 0 0; color: var(--el-text-color-regular); font-size: 0.8125rem; }
.project-ingestion-progress__measures { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 1.25rem; }
.project-ingestion-progress__measure { min-width: 0; }
.project-ingestion-progress__measure-heading { justify-content: space-between; }
.project-ingestion-progress__measure-heading strong { font-variant-numeric: tabular-nums; }
.project-ingestion-progress__measure p { margin: 0.5rem 0 0; color: var(--el-text-color-regular); font-size: 0.8125rem; overflow-wrap: anywhere; }
.project-ingestion-progress__track { height: 0.5rem; margin-top: 0.5rem; overflow: hidden; border-radius: var(--el-border-radius-round); background: var(--el-fill-color); }
.project-ingestion-progress__track > span { display: block; height: 100%; background: var(--el-color-primary); }
.project-ingestion-progress__track.is-complete > span { background: var(--el-color-success); }
.is-stale .project-ingestion-progress__track > span { background: var(--el-color-info); }
.project-ingestion-progress__counts { display: flex; flex-wrap: wrap; gap: 0.5rem 1.25rem; margin: 1rem 0 0; padding: 0; }
.project-ingestion-progress__counts > div { display: flex; gap: 0.4rem; }
.project-ingestion-progress__counts dt { color: var(--el-text-color-regular); }
.project-ingestion-progress__counts dd { margin: 0; font-weight: 600; font-variant-numeric: tabular-nums; }
.project-ingestion-progress__counts .has-errors { color: var(--el-color-danger); }
.project-ingestion-progress__deferred { margin-top: 0.75rem; color: var(--el-text-color-regular); overflow-wrap: anywhere; line-height: 1.6; }
.project-ingestion-progress__deferred p { margin: 0; }
.project-ingestion-progress__deferred ul { margin: 0; padding-left: 1.25rem; }
.project-ingestion-progress__notice,
.project-ingestion-progress__error { margin: 0.75rem 0; padding: 0.625rem 0.75rem; border: 1px solid var(--el-border-color); border-radius: var(--el-border-radius-base); background: var(--el-fill-color-light); overflow-wrap: anywhere; line-height: 1.5; }
.project-ingestion-progress__error { color: var(--el-color-danger); }
.project-ingestion-progress__footer { margin-top: 0.875rem; color: var(--el-text-color-secondary); font-size: 0.75rem; }
.is-compact .project-ingestion-progress__measures { grid-template-columns: minmax(0, 1fr); }
.is-compact .project-ingestion-progress__counts { gap: 0.5rem 0.875rem; margin-top: 0.75rem; font-size: 0.75rem; }

@media (max-width: 640px) {
  .project-ingestion-progress__measures { grid-template-columns: minmax(0, 1fr); gap: 1rem; }
}
</style>

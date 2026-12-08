<template>
  <section
    class="bim-progress-strip"
    :data-freshness="presentation.freshness"
    role="status"
    aria-live="polite"
    aria-label="模型轻量化进度"
  >
    <div class="bim-progress-strip__copy">
      <strong>{{ presentation.label }}</strong>
      <span>{{ presentation.detail }}</span>
    </div>

    <strong
      v-if="presentation.determinate"
      class="bim-progress-strip__percent tabular-nums"
    >{{ percentLabel }}</strong>

    <progress
      v-if="presentation.determinate"
      class="bim-progress-strip__bar"
      :value="presentation.percent ?? 0"
      max="100"
      :aria-valuenow="presentation.percent ?? undefined"
      :aria-label="`${presentation.label} ${percentLabel}`"
    >{{ percentLabel }}</progress>
    <div
      v-else
      class="bim-progress-strip__indeterminate"
      aria-hidden="true"
    ><span /></div>

    <time
      v-if="presentation.updatedAt"
      class="bim-progress-strip__updated"
      :datetime="presentation.updatedAt"
    >更新于 {{ updatedTimeLabel }}</time>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue';

import {
  presentBimConversionProgress,
  type BimConversionProgressSource
} from './bim-progress-presentation';

const props = defineProps<{
  progress: BimConversionProgressSource;
}>();

const now = ref(Date.now());
const clock = window.setInterval(() => {
  now.value = Date.now();
}, 1_000);
const presentation = computed(() =>
  presentBimConversionProgress(props.progress, now.value)
);
const percentLabel = computed(() => {
  const value = presentation.value.percent;
  if (value === null) return '';
  return `${Number.isInteger(value) ? value : value.toFixed(2).replace(/0+$/, '')}%`;
});
const updatedTimeLabel = computed(() => {
  const value = presentation.value.updatedAt;
  if (!value) return '';
  return new Intl.DateTimeFormat('zh-CN', {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false
  }).format(new Date(value));
});

onBeforeUnmount(() => window.clearInterval(clock));
</script>

<style scoped>
.bim-progress-strip {
  background: #f8fbff;
  border: 1px solid #cfdded;
  border-radius: 10px;
  display: grid;
  gap: 8px 12px;
  grid-template-columns: minmax(0, 1fr) auto;
  padding: 14px 16px;
  text-align: left;
  width: 100%;
}

.bim-progress-strip__copy {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.bim-progress-strip__copy strong {
  color: var(--zy-ink);
  font-size: 14px;
  line-height: 1.35;
}

.bim-progress-strip__copy span,
.bim-progress-strip__updated {
  color: var(--zy-muted);
  font-size: 12px;
  line-height: 1.4;
}

.bim-progress-strip__percent {
  align-self: center;
  color: var(--zy-blue);
  font-size: 14px;
}

.bim-progress-strip__bar,
.bim-progress-strip__indeterminate {
  grid-column: 1 / -1;
  height: 6px;
  width: 100%;
}

.bim-progress-strip__bar {
  accent-color: var(--zy-blue);
}

.bim-progress-strip__indeterminate {
  background: #dce7f3;
  border-radius: 999px;
  overflow: hidden;
  position: relative;
}

.bim-progress-strip__indeterminate span {
  animation: bim-progress-sweep 1.3s ease-in-out infinite;
  background: linear-gradient(90deg, transparent, var(--zy-blue), transparent);
  border-radius: inherit;
  height: 100%;
  left: -35%;
  position: absolute;
  width: 35%;
}

.bim-progress-strip__updated {
  grid-column: 1 / -1;
}

.bim-progress-strip[data-freshness='STALE'] {
  background: #fffaf0;
  border-color: #e8c98a;
}

@keyframes bim-progress-sweep {
  to { transform: translateX(390%); }
}

@media (max-width: 540px) {
  .bim-progress-strip { border-radius: 8px; padding: 12px; }
}

@media (prefers-reduced-motion: reduce) {
  .bim-progress-strip__indeterminate span {
    animation: none;
    left: 0;
    opacity: 0.7;
    width: 42%;
  }
}
</style>

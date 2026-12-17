<template>
  <section
    id="team-panel-units"
    class="unit-panel"
    role="tabpanel"
    aria-labelledby="team-tab-units"
    :aria-busy="state === 'loading'"
  >
    <header class="unit-panel__heading">
      <div>
        <h2>项目单位</h2>
        <p v-if="state === 'ready'"><span class="tabular-nums">{{ units.length }}</span> 个</p>
      </div>
      <div class="unit-panel__actions">
        <button
          class="unit-button unit-button--secondary"
          type="button"
          :disabled="state === 'loading'"
          @click="loadUnits"
        >
          刷新
        </button>
      </div>
    </header>

    <ul v-if="state === 'loading'" class="unit-list unit-list--loading" role="status" aria-live="polite">
      <li v-for="index in 3" :key="index" class="unit-card unit-card--skeleton" aria-hidden="true">
        <span /><span />
      </li>
      <li class="sr-only">正在读取项目单位…</li>
    </ul>

    <div v-else-if="state === 'error'" class="unit-state" role="alert">
      <h3>单位信息加载失败</h3>
      <p>{{ errorMessage }}</p>
      <button class="unit-button unit-button--primary" type="button" @click="loadUnits">重新加载</button>
    </div>

    <div v-else-if="units.length === 0" class="unit-state">
      <h3>暂无项目单位</h3>
      <p>请联系项目负责人维护单位。</p>
      <button class="unit-button unit-button--secondary" type="button" @click="loadUnits">重新加载</button>
    </div>

    <ul v-else class="unit-list" aria-label="当前项目单位">
      <li v-for="unit in units" :key="unit.unitId" class="unit-card">
        <div class="unit-card__identity">
          <strong>{{ unit.unitName }}</strong>
          <span>{{ unitTypeLabel(unit.unitType) }}</span>
        </div>
        <div class="unit-card__controls">
          <span :class="unit.status === 'ACTIVE' ? 'unit-status--active' : 'unit-status--disabled'">
            {{ unit.status === 'ACTIVE' ? '有效' : '已停用' }}
          </span>
        </div>
      </li>
    </ul>
  </section>
</template>

<script setup lang="ts">
import { onUnmounted, ref, watch } from 'vue';

import { friendlyCollaborationError } from '@/api/collaboration';
import { listProjectUnits } from '@/api/team';
import type {
  ActiveCollaborationWorkspace,
  CollaborationProjectUnit
} from '@/types/collaboration';

const props = defineProps<{
  workspace: ActiveCollaborationWorkspace;
}>();

const emit = defineEmits<{
  'request-error': [error: unknown];
}>();

const UNIT_TYPE_LABELS: Readonly<Record<string, string>> = {
  OWNER: '建设单位',
  DESIGN: '设计单位',
  CONSTRUCTOR: '施工单位',
  SUPERVISOR: '监理单位',
  CONSULTANT: '咨询单位',
  OTHER: '参建单位'
};

const state = ref<'loading' | 'ready' | 'error'>('loading');
const units = ref<CollaborationProjectUnit[]>([]);
const errorMessage = ref('');
let loadVersion = 0;

watch(
  () => [props.workspace.projectId, props.workspace.expiresAt],
  () => { void loadUnits(); },
  { immediate: true }
);

onUnmounted(() => { loadVersion += 1; });

async function loadUnits(): Promise<void> {
  const version = ++loadVersion;
  state.value = 'loading';
  errorMessage.value = '';
  try {
    const loaded = await listProjectUnits(props.workspace);
    if (version !== loadVersion) return;
    units.value = loaded;
    state.value = 'ready';
  } catch (error) {
    if (version !== loadVersion) return;
    errorMessage.value = friendlyCollaborationError(error);
    state.value = 'error';
    emit('request-error', error);
  }
}

function unitTypeLabel(unitType?: string): string {
  return (unitType && UNIT_TYPE_LABELS[unitType]) || '参建单位';
}
</script>

<style scoped>
.unit-panel { display: grid; gap: 16px; }
.unit-panel__heading { align-items: center; display: flex; gap: 12px; justify-content: space-between; }
.unit-panel__heading h2 { font-size: 18px; margin: 0; }
.unit-panel__heading p { color: var(--zy-muted); font-size: 13px; margin: 4px 0 0; }
.unit-list { display: grid; gap: 10px; list-style: none; margin: 0; padding: 0; }
.unit-card {
  align-items: center; background: var(--zy-surface); border: 1px solid var(--zy-line);
  border-radius: 10px; display: flex; gap: 12px; justify-content: space-between; padding: 14px 16px;
}
.unit-card--skeleton span { background: #e8eef6; border-radius: 6px; display: block; height: 18px; width: 40%; }
.unit-card__identity { display: grid; gap: 4px; }
.unit-card__identity span { color: var(--zy-muted); font-size: 13px; }
.unit-status--active { color: #157347; font-size: 13px; font-weight: 600; }
.unit-status--disabled { color: var(--zy-danger); font-size: 13px; font-weight: 600; }
.unit-button {
  border: 1px solid var(--zy-line-strong); border-radius: 8px; cursor: pointer; font: inherit;
  font-size: 14px; font-weight: 600; min-height: 40px; padding: 0 14px;
}
.unit-button--primary { background: var(--zy-blue); border-color: var(--zy-blue); color: #fff; }
.unit-button--secondary { background: var(--zy-surface); color: var(--zy-ink); }
.unit-state { display: grid; gap: 8px; justify-items: start; padding: 16px 0; }
.unit-state h3, .unit-state p { margin: 0; }
.unit-state p { color: var(--zy-muted); font-size: 14px; }
</style>

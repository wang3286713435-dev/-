<template>
  <FileActivityMenus
    v-if="scope"
    :key="scope.sessionKey"
    :workspace="scope.workspace"
    :queue-count="activeRows.length"
    :completed-signal="completedSignal"
    :read-file-notices="scope.canReadFiles"
    :show-queue="scope.canReadIfc"
    :has-new-ifc-outcome="newIfcOutcome"
    queue-title="轻量化队列"
    @notices-opened="acknowledgeOutcome"
  >
    <template #queue>
      <div class="ifc-activity" :aria-busy="activity.loading && !activity.data">
        <p v-if="activity.unavailable" role="status">
          暂时未能读取轻量化队列。
          <button type="button" class="secondary-button" @click="refresh">重试</button>
        </p>
        <p v-else-if="!activity.data" role="status">正在读取轻量化队列…</p>
        <p v-else-if="!activeRows.length">暂无等待或转换中的任务</p>
        <ul v-else aria-label="我的轻量化任务">
          <li v-for="row in activeRows" :key="row.id">
            <strong>{{ row.title }}</strong>
            <span>{{ statusLabel[row.status] }}</span>
            <p v-if="row.message">{{ row.message }}</p>
            <progress v-if="row.status === 'RUNNING' && row.progressPercent !== null"
              :aria-label="`${row.title}转换进度`" :value="row.progressPercent" max="100" />
          </li>
        </ul>
      </div>
    </template>
    <template v-if="scope.canReadIfc" #supplemental-notices>
      <section class="ifc-activity" aria-label="轻量化结果">
        <p class="ifc-activity__label">轻量化结果</p>
        <p v-if="activity.unavailable" role="status">暂时未能读取转换结果。<button type="button" class="secondary-button" @click="refresh">重试</button></p>
        <p v-else-if="!activity.data" role="status">正在读取转换结果…</p>
        <p v-else-if="!results.length">暂无转换结果</p>
        <ul v-else aria-label="我的轻量化结果">
          <li v-for="row in results" :key="row.id">
            <strong>{{ row.title }}</strong>
            <span>{{ statusLabel[row.status] }}</span>
            <p v-if="row.message">{{ row.message }}</p>
            <time :datetime="row.updatedAt">{{ formatTime(row.updatedAt) }}</time>
          </li>
        </ul>
      </section>
    </template>
  </FileActivityMenus>
  <p class="ifc-activity-announcement" role="status">{{ announcement }}</p>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, shallowRef, watch } from 'vue';
import { readIfcActivity, type IfcActivity } from '@/api/ifc-activity';
import FileActivityMenus from '@/components/files/FileActivityMenus.vue';
import { getCollaborationAuthEpoch } from '@/lib/collaboration-auth-epoch';
import { hasProjectPermission } from '@/lib/project-roles';
import { projectWorkspaceLifecycleStore } from '@/stores/useProjectWorkspaceLifecycleStore';
import { createIfcActivityFeed, projectIfcOutcomeTracker, type IfcActivityFeedState } from './ifc-activity-feed';

const props = defineProps<{ projectId: number; permissions?: string[] }>();
const scope = computed(() => {
  const current = projectWorkspaceLifecycleStore.active.value;
  if (!current || current.projectId !== props.projectId) return null;
  const permissions = [...current.permissions];
  const allow = (module: string) => hasProjectPermission(permissions, module, 'VIEW')
    && hasProjectPermission(props.permissions, module, 'VIEW');
  const canReadFiles = allow('FILE');
  const canReadIfc = allow('BIM');
  return canReadFiles || canReadIfc ? { ...current, canReadFiles, canReadIfc, authEpoch: getCollaborationAuthEpoch() } : null;
});
type Scope = NonNullable<typeof scope.value>;
const activity = shallowRef<IfcActivityFeedState<IfcActivity[]>>({ data: null, loading: false, unavailable: false });
const announcement = shallowRef('');
const newIfcOutcome = shallowRef(false);
const feed = createIfcActivityFeed<Scope, IfcActivity[]>(
  (current, signal) => readIfcActivity(current.projectId, signal),
  (next) => {
    activity.value = next;
    const current = scope.value;
    if (next.loading) return;
    if (!next.data || !current?.canReadIfc || current.authEpoch !== getCollaborationAuthEpoch()) {
      newIfcOutcome.value = false;
      announcement.value = '';
      return;
    }
    const { changed, pending } = projectIfcOutcomeTracker.observe(current.authEpoch, current.projectId, next.data);
    newIfcOutcome.value = pending;
    if (changed.length) {
      const row = changed[0];
      announcement.value = changed.length > 1 ? `${changed.length} 个轻量化任务有新结果`
        : `${row.title}：${row.status === 'READY' ? '转换完成' : '转换失败'}`;
    }
  }
);
const runningOrQueued = (row: IfcActivity) => row.status === 'RUNNING' || row.status === 'QUEUED';
const activeRows = computed(() => activity.value.data?.filter(runningOrQueued) ?? []);
const results = computed(() => activity.value.data?.filter((row) => !runningOrQueued(row)) ?? []);
const completedSignal = shallowRef(0);
const statusLabel: Record<IfcActivity['status'], string> = {
  QUEUED: '等待转换', RUNNING: '正在转换', READY: '转换完成', FAILED: '转换失败', CANCELLED: '已取消'
};
const formatter = new Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' });
const formatTime = (value: string) => formatter.format(new Date(value));
let timer: number | undefined;
let mounted = false;

function clearTimer() {
  window.clearTimeout(timer);
  timer = undefined;
}
function syncPolling() {
  clearTimer();
  const current = scope.value;
  if (!mounted || document.visibilityState === 'hidden' || !current?.canReadIfc
    || !(Date.parse(current.workspace.expiresAt) > Date.now())) {
    feed.setScope(null);
    return;
  }
  feed.setScope(current);
  void feed.refresh();
  timer = window.setTimeout(syncPolling, activeRows.value.length ? 8_000 : 25_000);
}
function refresh() {
  if (scope.value?.canReadIfc && document.visibilityState !== 'hidden') void feed.refresh(true);
}
function matchesProject(event: Event) {
  return scope.value !== null && (event as CustomEvent<{ projectId?: number }>).detail?.projectId === scope.value.projectId;
}
function onQueueChanged(event: Event) {
  if (matchesProject(event)) refresh();
}
function onFileAvailable(event: Event) {
  if (scope.value?.canReadFiles && matchesProject(event)) completedSignal.value += 1;
}
function acknowledgeOutcome() {
  const current = scope.value;
  if (current?.canReadIfc && current.authEpoch === getCollaborationAuthEpoch()) {
    projectIfcOutcomeTracker.acknowledge(current.authEpoch, current.projectId);
  }
  newIfcOutcome.value = false;
}

watch(scope, () => {
  announcement.value = '';
  newIfcOutcome.value = false;
  syncPolling();
}, { flush: 'sync' });
onMounted(() => {
  mounted = true;
  document.addEventListener('visibilitychange', syncPolling);
  window.addEventListener('collab:ifc-queue-changed', onQueueChanged);
  window.addEventListener('collab-file-upload-available', onFileAvailable);
  syncPolling();
});
onBeforeUnmount(() => {
  mounted = false;
  feed.setScope(null);
  clearTimer();
  document.removeEventListener('visibilitychange', syncPolling);
  window.removeEventListener('collab:ifc-queue-changed', onQueueChanged);
  window.removeEventListener('collab-file-upload-available', onFileAvailable);
});
</script>

<style scoped>
.ifc-activity { padding: .75rem; font-size: .875rem; }
.ifc-activity p { margin: .25rem 0; overflow-wrap: anywhere; }
.ifc-activity__label { font-weight: 700; }
.ifc-activity ul { list-style: none; padding: 0; margin: .35rem 0 0; }
.ifc-activity li { padding: .55rem 0; border-block-start: 1px solid var(--line, oklch(92% .014 252)); }
.ifc-activity li strong { display: block; overflow-wrap: anywhere; }
.ifc-activity li time { font-size: .75rem; color: var(--text-muted, oklch(45% .023 252)); }
.ifc-activity progress { width: 100%; height: .4rem; accent-color: var(--accent, oklch(55% .21 259)); }
.ifc-activity-announcement { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); white-space: nowrap; }
</style>

<template>
  <FileActivityMenus
    v-if="scope"
    :key="scope.sessionKey"
    :workspace="scope.workspace"
    :queue-count="totalQueueCount"
    :completed-signal="completedSignal"
    :read-file-notices="scope.canReadFiles"
    :show-queue="scope.canReadIfc || scope.canReadFiles"
    :has-new-ifc-outcome="newIfcOutcome"
    queue-title="队列"
    @notices-opened="acknowledgeOutcome"
  >
    <template #queue>
      <div class="ifc-activity" :aria-busy="activity.loading && !activity.data && !hasLocalTransfers">
        <section v-if="hasLocalTransfers" class="ifc-activity__section" aria-label="文件传输">
          <p class="ifc-activity__label">文件传输</p>
          <TransferCenter
            embedded
            :uploads="uploadRows"
            :downloads="downloadRows"
            @retry-upload="retryUpload"
            @reconfirm-upload="reconfirmUpload"
            @discard-upload="discardUpload"
            @locate-directory="locateDirectory"
            @resolve-conflict="resolveConflict"
          />
        </section>

        <section class="ifc-activity__section" :aria-label="scope.canReadIfc ? '轻量化与后台任务' : '后台任务'">
          <p v-if="hasLocalTransfers && (activeServerRows.length || activity.unavailable)" class="ifc-activity__label">
            {{ scope.canReadIfc ? '模型轻量化与后台任务' : '后台任务' }}
          </p>
          <p v-if="activity.unavailable" role="status">
            暂时未能读取队列。
            <button type="button" class="secondary-button" @click="refresh">重试</button>
          </p>
          <p v-else-if="!activity.data && !hasLocalTransfers" role="status">正在读取轻量化队列…</p>
          <p v-else-if="!activeServerRows.length && !hasLocalTransfers">暂无等待或转换中的任务</p>
          <ul v-else-if="activeServerRows.length" aria-label="我的轻量化与后台任务">
            <li v-for="row in activeServerRows" :key="row.id">
              <strong>{{ row.title }}</strong>
              <span>{{ rowStatusLabel(row) }}</span>
              <p v-if="row.message && row.message !== row.title">{{ row.message }}</p>
              <progress v-if="row.status === 'RUNNING' && row.progressPercent !== null"
                :aria-label="`${row.title}进度`" :value="row.progressPercent" max="100" />
            </li>
          </ul>
        </section>
      </div>
    </template>
    <template v-if="scope.canReadIfc || results.length > 0" #supplemental-notices>
      <section class="ifc-activity" :aria-label="scope.canReadIfc ? '轻量化结果' : '最近任务结果'">
        <p class="ifc-activity__label">{{ scope.canReadIfc ? '轻量化结果' : '最近任务结果' }}</p>
        <p v-if="activity.unavailable" role="status">暂时未能读取任务结果。<button type="button" class="secondary-button" @click="refresh">重试</button></p>
        <p v-else-if="!activity.data" role="status">正在读取转换结果…</p>
        <p v-else-if="!results.length">暂无转换结果</p>
        <ul v-else aria-label="我的任务结果">
          <li v-for="row in results" :key="row.id">
            <strong>{{ row.title }}</strong>
            <span>{{ rowStatusLabel(row) }}</span>
            <p v-if="row.message && row.message !== row.title">{{ row.message }}</p>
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
import type { UnifiedFileConflictAction } from '@/api/unified-file-command-port';
import FileActivityMenus from '@/components/files/FileActivityMenus.vue';
import { useProjectTransfers } from '@/components/files/project-transfer-scope';
import TransferCenter from '@/components/files/transfer-ui/TransferCenter.vue';
import { isUploadPending } from '@/components/files/transfer-ui/transfer-center-presentation';
import type { TransferUploadRow } from '@/components/files/transfer-ui/transfer-center-types';
import { getCollaborationAuthEpoch } from '@/lib/collaboration-auth-epoch';
import { hasProjectPermission } from '@/lib/project-roles';
import { projectWorkspaceLifecycleStore } from '@/stores/useProjectWorkspaceLifecycleStore';
import { createIfcActivityFeed, projectIfcOutcomeTracker, type IfcActivityFeedState } from './ifc-activity-feed';

const props = defineProps<{ projectId: number; permissions?: string[] }>();
const transferScope = useProjectTransfers();
const transfers = computed(() => {
  const candidate = transferScope?.transfers.value ?? null;
  const boundProjectId = transferScope?.authority.workspaceSession.value?.projectId;
  return candidate && boundProjectId === props.projectId ? candidate : null;
});
const directoryBinding = computed(() => {
  const boundProjectId = transferScope?.authority.workspaceSession.value?.projectId;
  return boundProjectId === props.projectId ? transferScope?.directoryBinding?.value ?? null : null;
});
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

const uploadRows = computed<TransferUploadRow[]>(() => (transfers.value?.uploads.items ?? []).map((item) => ({
  id: item.id,
  name: item.name,
  status: item.state === 'HASHING' ? 'PREPARING'
    : item.state === 'SCANNING' || item.state === 'COMMITTING' ? 'VERIFYING'
    : item.state,
  progress: item.progress,
  detail: item.errorMessage,
  sizeBytes: item.sizeBytes,
  relativePath: item.relativePath,
  canRetry: item.canRetry,
  targetDirectoryId: item.targetDirectoryId,
  canReconfirm: directoryBinding.value?.directory?.id === item.targetDirectoryId,
  canResolveConflict: item.state === 'WAITING_FOR_CONFLICT' && item.entryOrdinal !== null,
  skipOnly: item.skipOnly
})));
const downloadRows = computed(() => transfers.value?.downloads.rows ?? []);
const hasLocalTransfers = computed(() => uploadRows.value.length > 0 || downloadRows.value.length > 0);
const localPendingCount = computed(() =>
  uploadRows.value.filter(isUploadPending).length
  + downloadRows.value.filter(({ status }) => status === 'PREPARING').length
);

const availableUploadIds = computed(() => uploadRows.value.filter(({ status }) => status === 'AVAILABLE').map(({ id }) => id));
watch([transfers, availableUploadIds], ([current, available], [previous, before]) => {
  if (!current || current !== previous) return;
  const settled = new Set(before);
  const projectId = transferScope?.authority.workspaceSession.value?.projectId;
  if (projectId && available.some((id) => !settled.has(id))) {
    window.dispatchEvent(new CustomEvent('collab-file-upload-available', {
      detail: { projectId }
    }));
  }
});

function retryUpload(id: string): void {
  const upload = transfers.value?.uploads.items.find(row => row.id === id && row.canRetry);
  if (upload) void transfers.value?.uploads.retry(upload.batchId);
}

function resolveConflict(id: string, action: UnifiedFileConflictAction): void {
  const upload = transfers.value?.uploads.items.find(row => row.id === id);
  if (upload?.entryOrdinal != null) void transfers.value?.uploads.resolveConflict(upload.batchId, upload.entryOrdinal, action);
}

function reconfirmUpload(id: string): void {
  const directory = directoryBinding.value?.directory ?? null;
  const workspace = transferScope?.authority.workspaceSession.value ?? null;
  const upload = transfers.value?.uploads.items.find(row => row.id === id);
  if (!directory || !workspace || !upload || upload.targetDirectoryId !== directory.id) return;
  transfers.value?.uploads.reconfirm(upload.batchId, workspace, directory.id, directory.rowVersion);
}

function discardUpload(id: string): void {
  const upload = transfers.value?.uploads.items.find(row => row.id === id);
  if (upload) transfers.value?.uploads.discard(upload.batchId);
}

function locateDirectory(directoryId: string): void {
  directoryBinding.value?.locateDirectory(directoryId);
}

const isModelActivityItem = (row: IfcActivity) => !row.id.startsWith('fup_') && !row.id.startsWith('ftask_');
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
    const modelRows = next.data.filter(isModelActivityItem);
    const { changed, pending } = projectIfcOutcomeTracker.observe(current.authEpoch, current.projectId, modelRows);
    newIfcOutcome.value = pending;
    if (changed.length) {
      const row = changed[0];
      announcement.value = changed.length > 1 ? `${changed.length} 个轻量化任务有新结果`
        : `${row.title}：${row.status === 'READY' ? '转换完成' : '转换失败'}`;
    }
  }
);
const runningOrQueued = (row: IfcActivity) => row.status === 'RUNNING' || row.status === 'QUEUED';
const activeServerRows = computed(() => {
  const localSessionId = transfers.value?.uploads.activeSessionId;
  const localPrefix = localSessionId ? `fup_${localSessionId}:` : null;
  return (activity.value.data ?? []).filter((row) =>
    runningOrQueued(row) && (!localPrefix || !row.id.startsWith(localPrefix))
  );
});
const totalQueueCount = computed(() => localPendingCount.value + activeServerRows.value.length);
const results = computed(() => (activity.value.data ?? []).filter((row) => !runningOrQueued(row)));
const completedSignal = shallowRef(0);
const statusLabel: Record<IfcActivity['status'], string> = {
  QUEUED: '等待转换', RUNNING: '正在转换', READY: '转换完成', FAILED: '转换失败', CANCELLED: '已取消'
};
const fileStatusLabel: Record<IfcActivity['status'], string> = {
  QUEUED: '等待处理', RUNNING: '进行中', READY: '已完成', FAILED: '失败', CANCELLED: '已取消'
};
const rowStatusLabel = (row: IfcActivity) => isModelActivityItem(row) ? statusLabel[row.status] : fileStatusLabel[row.status];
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
  if (!mounted || document.visibilityState === 'hidden' || !(current?.canReadIfc || current?.canReadFiles)
    || !(Date.parse(current.workspace.expiresAt) > Date.now())) {
    feed.setScope(null);
    return;
  }
  feed.setScope(current);
  void feed.refresh();
  timer = window.setTimeout(syncPolling, activeServerRows.value.length || localPendingCount.value > 0 ? 8_000 : 25_000);
}
function refresh() {
  if ((scope.value?.canReadIfc || scope.value?.canReadFiles) && document.visibilityState !== 'hidden') {
    void feed.refresh(true);
  }
}
function matchesProject(event: Event) {
  return scope.value !== null && (event as CustomEvent<{ projectId?: number }>).detail?.projectId === scope.value.projectId;
}
function onQueueChanged(event: Event) {
  if (matchesProject(event)) refresh();
}
function onFileAvailable(event: Event) {
  if (scope.value?.canReadFiles && matchesProject(event)) {
    completedSignal.value += 1;
    refresh();
  }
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
.ifc-activity { padding: .75rem; font-size: .875rem; display: grid; gap: .65rem; }
.ifc-activity__section { display: grid; gap: .35rem; }
.ifc-activity__section + .ifc-activity__section { padding-top: .55rem; border-block-start: 1px solid var(--line, oklch(92% .014 252)); }
.ifc-activity p { margin: .25rem 0; overflow-wrap: anywhere; }
.ifc-activity__label { font-weight: 700; }
.ifc-activity ul { list-style: none; padding: 0; margin: .35rem 0 0; }
.ifc-activity li { padding: .55rem 0; border-block-start: 1px solid var(--line, oklch(92% .014 252)); }
.ifc-activity li strong { display: block; overflow-wrap: anywhere; }
.ifc-activity li time { font-size: .75rem; color: var(--text-muted, oklch(45% .023 252)); }
.ifc-activity progress { width: 100%; height: .4rem; accent-color: var(--accent, oklch(55% .21 259)); }
.ifc-activity-announcement { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); white-space: nowrap; }
</style>

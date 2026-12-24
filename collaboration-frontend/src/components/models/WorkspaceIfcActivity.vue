<template>
  <FileActivityMenus
    v-if="scope"
    :key="scope.sessionKey"
    :workspace="scope.workspace"
    :queue-count="totalActiveCount"
    :show-queue="scope.canReadIfc || scope.canReadFiles"
    :has-new-outcome="newIfcOutcome"
    queue-title="队列"
    @opened="acknowledgeOutcome"
  >
    <template #queue>
      <div class="ifc-activity" :aria-busy="activity.loading && !activity.data && !hasLocalTransfers">
        <div class="ifc-activity__tabs" role="tablist" aria-label="队列分类">
          <span ref="tabPillRef" class="ifc-activity__tab-pill" aria-hidden="true" />
          <button
            ref="activeTabBtnRef"
            type="button"
            role="tab"
            class="ifc-activity__tab"
            :class="{ 'is-active': activeTab === 'active' }"
            :aria-selected="activeTab === 'active'"
            @click="activeTab = 'active'"
          >
            进行中<span v-if="totalActiveCount" class="tabular-nums">（{{ totalActiveCount }}）</span>
          </button>
          <button
            ref="completedTabBtnRef"
            type="button"
            role="tab"
            class="ifc-activity__tab"
            :class="{ 'is-active': activeTab === 'completed' }"
            :aria-selected="activeTab === 'completed'"
            @click="activeTab = 'completed'"
          >
            最近完成<span v-if="totalCompletedCount" class="tabular-nums">（{{ totalCompletedCount }}）</span>
          </button>
        </div>

        <template v-if="activeTab === 'active'">
          <section v-if="activeUploadRows.length || activeDownloadRows.length" class="ifc-activity__section" aria-label="文件传输">
            <p class="ifc-activity__label">文件传输</p>
            <p v-if="cancelError" class="ifc-activity__error" role="alert">{{ cancelError }}</p>
            <TransferCenter
              embedded
              :uploads="activeUploadRows"
              :downloads="activeDownloadRows"
              @retry-upload="retryUpload"
              @cancel-upload="cancelLocalUpload"
              @dismiss-upload="dismissUpload"
              @highlight-conflict="highlightConflictFile"
              @reconfirm-upload="reconfirmUpload"
              @discard-upload="discardUpload"
              @locate-directory="locateDirectory"
              @resolve-conflict="resolveConflict"
            />
          </section>

          <section v-if="activeLongTasks.length" class="ifc-activity__section" aria-label="打包与文件后台任务">
            <p class="ifc-activity__label">文件后台任务</p>
            <p v-if="longTaskError" class="ifc-activity__error" role="alert">{{ longTaskError }}</p>
            <ul class="ifc-activity__list">
              <li v-for="task in activeLongTasks" :key="task.taskId">
                <div class="ifc-activity__row-head">
                  <strong>{{ longTaskLabel(task) }}</strong>
                  <span>{{ longTaskStateLabel(task.state) }}</span>
                </div>
                <p v-if="task.totalItems > 0" class="tabular-nums">
                  进度 {{ task.completedItems }} / {{ task.totalItems }}
                </p>
                <div class="ifc-activity__row-actions">
                  <button
                    v-if="task.cancellable"
                    type="button"
                    class="secondary-button"
                    :disabled="longTaskBusyId === task.taskId"
                    @click="cancelLongTask(task.taskId)"
                  >取消</button>
                </div>
              </li>
            </ul>
          </section>

          <section class="ifc-activity__section" :aria-label="scope.canReadIfc ? '轻量化与后台任务' : '后台任务'">
            <p v-if="(activeUploadRows.length || activeDownloadRows.length || activeLongTasks.length) && (activeServerRows.length || activity.unavailable)" class="ifc-activity__label">
              {{ scope.canReadIfc ? '模型轻量化与后台任务' : '后台任务' }}
            </p>
            <p v-if="cancelError && !activeUploadRows.length && !activeDownloadRows.length" class="ifc-activity__error" role="alert">{{ cancelError }}</p>
            <p v-if="activity.unavailable" role="status">
              暂时未能读取队列。
              <button type="button" class="secondary-button" @click="refresh">重试</button>
            </p>
            <p v-else-if="!activity.data && !activeUploadRows.length && !activeDownloadRows.length && !activeLongTasks.length" role="status">
              正在读取任务队列…
            </p>
            <p v-else-if="totalActiveCount === 0" class="ifc-activity__empty">
              暂无进行中的上传、打包或轻量化任务
            </p>
            <ul v-else-if="activeServerRows.length" class="ifc-activity__list" aria-label="我的轻量化与后台任务">
              <li v-for="row in activeServerRows" :key="row.id">
                <div class="ifc-activity__row-head">
                  <strong>{{ row.title }}</strong>
                  <span>{{ rowStatusLabel(row) }}</span>
                </div>
                <p v-if="row.message && row.message !== row.title">{{ row.message }}</p>
                <div
                  v-if="(row.status === 'RUNNING' || row.status === 'QUEUED') && row.progressPercent !== null"
                  class="ifc-activity__progress"
                >
                  <progress
                    :aria-label="`${row.title}进度`"
                    :value="row.progressPercent"
                    max="100"
                  />
                  <span class="ifc-activity__progress-pct tabular-nums">{{ row.progressPercent }}%</span>
                </div>
                <div
                  v-if="serverUploadSessionId(row) && transfers?.cancelUploadSession"
                  class="ifc-activity__row-actions"
                >
                  <button
                    type="button"
                    class="secondary-button"
                    :disabled="cancellingSessionId === serverUploadSessionId(row)"
                    @click="cancelServerUpload(serverUploadSessionId(row)!)"
                  >{{ cancellingSessionId === serverUploadSessionId(row) ? '正在取消…' : '取消上传' }}</button>
                </div>
              </li>
            </ul>
          </section>
        </template>

        <template v-else>
          <section v-if="completedLongTasks.length" class="ifc-activity__section" aria-label="已完成文件任务">
            <p class="ifc-activity__label">打包与文件任务</p>
            <p v-if="longTaskError" class="ifc-activity__error" role="alert">{{ longTaskError }}</p>
            <ul class="ifc-activity__list">
              <li v-for="task in completedLongTasks" :key="task.taskId">
                <div class="ifc-activity__row-head">
                  <strong>{{ longTaskLabel(task) }}</strong>
                  <span>{{ longTaskStateLabel(task.state) }}</span>
                </div>
                <p v-if="task.failures.length > 0" class="ifc-activity__error">{{ task.failures[0]?.message }}</p>
                <div v-if="task.taskType === 'ZIP' && task.state === 'SUCCEEDED'" class="ifc-activity__row-actions">
                  <button
                    type="button"
                    class="primary-button"
                    :disabled="longTaskBusyId === task.taskId"
                    @click="downloadZipTask(task.taskId)"
                  >下载压缩包</button>
                </div>
              </li>
            </ul>
          </section>

          <section v-if="completedUploadRows.length || completedDownloadRows.length" class="ifc-activity__section" aria-label="最近传输记录">
            <p class="ifc-activity__label">本地传输记录</p>
            <TransferCenter
              embedded
              :uploads="completedUploadRows"
              :downloads="completedDownloadRows"
              @retry-upload="retryUpload"
              @reconfirm-upload="reconfirmUpload"
              @discard-upload="discardUpload"
              @locate-directory="locateDirectory"
              @resolve-conflict="resolveConflict"
            />
          </section>

          <section class="ifc-activity__section" :aria-label="scope.canReadIfc ? '轻量化结果' : '最近任务结果'">
            <p v-if="(completedLongTasks.length || completedUploadRows.length || completedDownloadRows.length) && results.length" class="ifc-activity__label">
              {{ scope.canReadIfc ? '轻量化与服务端结果' : '服务端任务结果' }}
            </p>
            <p v-if="activity.unavailable" role="status">
              暂时未能读取任务结果。<button type="button" class="secondary-button" @click="refresh">重试</button>
            </p>
            <p v-else-if="!activity.data && !completedLongTasks.length && !completedUploadRows.length" role="status">
              正在读取最近结果…
            </p>
            <p v-else-if="totalCompletedCount === 0" class="ifc-activity__empty">暂无最近完成记录</p>
            <ul v-else-if="results.length" class="ifc-activity__list" aria-label="我的任务结果">
              <li v-for="row in results" :key="row.id">
                <div class="ifc-activity__row-head">
                  <strong>{{ row.title }}</strong>
                  <span>{{ rowStatusLabel(row) }}</span>
                </div>
                <p v-if="row.message && row.message !== row.title">{{ row.message }}</p>
                <time :datetime="row.updatedAt">{{ formatTime(row.updatedAt) }}</time>
              </li>
            </ul>
          </section>
        </template>
      </div>
    </template>
  </FileActivityMenus>
  <p class="ifc-activity-announcement" role="status">{{ announcement }}</p>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue';
import type { UnifiedFileFileTask } from '@zhuoyu/platform-contracts';
import { readIfcActivity, type IfcActivity } from '@/api/ifc-activity';
import type { UnifiedFileConflictAction } from '@/api/unified-file-command-port';
import FileActivityMenus from '@/components/files/FileActivityMenus.vue';
import { useProjectTransfers } from '@/components/files/project-transfer-scope';
import TransferCenter from '@/components/files/transfer-ui/TransferCenter.vue';
import { isUploadPending } from '@/components/files/transfer-ui/transfer-center-presentation';
import type { TransferUploadRow } from '@/components/files/transfer-ui/transfer-center-types';
import { animateSegmentedPill } from '@/lib/apple-motion';
import { getCollaborationAuthEpoch } from '@/lib/collaboration-auth-epoch';
import { hasProjectPermission } from '@/lib/project-roles';
import { projectWorkspaceLifecycleStore } from '@/stores/useProjectWorkspaceLifecycleStore';
import { createIfcActivityFeed, projectIfcOutcomeTracker, type IfcActivityFeedState } from './ifc-activity-feed';

const props = defineProps<{ projectId: number; permissions?: string[] }>();
const activeTab = ref<'active' | 'completed'>('active');
const tabPillRef = ref<HTMLElement | null>(null);
const activeTabBtnRef = ref<HTMLButtonElement | null>(null);
const completedTabBtnRef = ref<HTMLButtonElement | null>(null);
let stopTabPill: (() => void) | null = null;

function updateTabPill(immediate = false): void {
  const target = activeTab.value === 'active' ? activeTabBtnRef.value : completedTabBtnRef.value;
  stopTabPill?.();
  stopTabPill = animateSegmentedPill(tabPillRef.value, target, immediate);
}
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
  canCancel: item.state !== 'TARGET_REQUIRES_CONFIRMATION'
    && item.state !== 'AVAILABLE'
    && item.state !== 'FAILED'
    && item.state !== 'SKIPPED'
    && item.state !== 'CANCELLED',
  canDismiss: item.state === 'FAILED',
  conflictFileId: item.conflictFileId ?? null,
  conflictFileName: item.conflictFileName ?? null,
  targetDirectoryId: item.targetDirectoryId,
  canReconfirm: directoryBinding.value?.directory?.id === item.targetDirectoryId,
  canResolveConflict: item.state === 'WAITING_FOR_CONFLICT' && item.entryOrdinal !== null,
  skipOnly: item.skipOnly
})));
const activeUploadRows = computed(() => uploadRows.value.filter((row) => isUploadPending(row) || row.status === 'FAILED'));
const completedUploadRows = computed(() => uploadRows.value.filter((row) => !isUploadPending(row) && row.status !== 'FAILED'));

const downloadRows = computed(() => transfers.value?.downloads.rows ?? []);
const activeDownloadRows = computed(() => downloadRows.value.filter(({ status }) => status === 'PREPARING'));
const completedDownloadRows = computed(() => downloadRows.value.filter(({ status }) => status !== 'PREPARING'));

const TERMINAL_TASK_STATES = new Set(['SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED']);
const localLongTasks = computed(() => transfers.value?.longTasks?.tasks ?? []);
const activeLongTasks = computed(() => localLongTasks.value.filter((task) => !TERMINAL_TASK_STATES.has(task.state)));
const completedLongTasks = computed(() => localLongTasks.value.filter((task) => TERMINAL_TASK_STATES.has(task.state)));
const longTaskBusyId = computed(() => transfers.value?.longTasks?.busyTaskId ?? null);
const longTaskError = computed(() => transfers.value?.longTasks?.errorMessage ?? null);
const localLongTaskIds = computed(() => new Set(localLongTasks.value.map((task) => task.taskId)));

const hasLocalTransfers = computed(() =>
  uploadRows.value.length > 0 || downloadRows.value.length > 0 || localLongTasks.value.length > 0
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
  const upload = transfers.value?.uploads.items.find((row) => row.id === id && row.canRetry);
  if (!upload) return;
  if (transfers.value?.uploads.retryItem?.(id)) return;
  void transfers.value?.uploads.retry(upload.batchId);
}

function dismissUpload(id: string): void {
  transfers.value?.uploads.dismiss?.(id);
}

function highlightConflictFile(payload: { fileId: string; directoryId?: string; fileName: string }): void {
  directoryBinding.value?.highlightFile?.(payload);
}

function resolveConflict(id: string, action: UnifiedFileConflictAction): void {
  const upload = transfers.value?.uploads.items.find((row) => row.id === id);
  if (upload?.entryOrdinal != null) void transfers.value?.uploads.resolveConflict(upload.batchId, upload.entryOrdinal, action);
}

function reconfirmUpload(id: string): void {
  const directory = directoryBinding.value?.directory ?? null;
  const workspace = transferScope?.authority.workspaceSession.value ?? null;
  const upload = transfers.value?.uploads.items.find((row) => row.id === id);
  if (!directory || !workspace || !upload || upload.targetDirectoryId !== directory.id) return;
  transfers.value?.uploads.reconfirm(upload.batchId, workspace, directory.id, directory.rowVersion);
}

function discardUpload(id: string): void {
  const upload = transfers.value?.uploads.items.find((row) => row.id === id);
  if (upload) transfers.value?.uploads.discard(upload.batchId);
}

function locateDirectory(directoryId: string): void {
  directoryBinding.value?.locateDirectory(directoryId);
}

const cancellingSessionId = shallowRef<string | null>(null);
const cancelError = shallowRef<string | null>(null);

function serverUploadSessionId(row: IfcActivity): string | null {
  if (!row.id.startsWith('fup_')) return null;
  const separator = row.id.indexOf(':', 'fup_'.length);
  if (separator <= 'fup_'.length) return null;
  return row.id.slice('fup_'.length, separator);
}

async function cancelLocalUpload(id: string): Promise<void> {
  const upload = transfers.value?.uploads.items.find((row) => row.id === id);
  if (!upload || !transfers.value?.uploads.cancel) return;
  cancelError.value = null;
  try {
    await transfers.value.uploads.cancel(upload.batchId);
    refresh();
  } catch (error) {
    cancelError.value = error instanceof Error && error.message.trim()
      ? error.message
      : '取消上传失败，请稍后重试';
  }
}

async function cancelServerUpload(sessionId: string): Promise<void> {
  const cancel = transfers.value?.cancelUploadSession;
  if (!cancel || cancellingSessionId.value) return;
  cancelError.value = null;
  cancellingSessionId.value = sessionId;
  try {
    await cancel(sessionId);
    refresh();
  } catch (error) {
    cancelError.value = error instanceof Error && error.message.trim()
      ? error.message
      : '取消上传失败，请稍后重试';
  } finally {
    if (cancellingSessionId.value === sessionId) cancellingSessionId.value = null;
  }
}

function cancelLongTask(taskId: string): void {
  void transfers.value?.longTasks?.cancel(taskId);
}

function downloadZipTask(taskId: string): void {
  void transfers.value?.longTasks?.downloadZip(taskId);
}

function longTaskLabel(task: UnifiedFileFileTask): string {
  const labels: Record<string, string> = {
    ZIP: '打包下载（ZIP）',
    DIRECTORY_COPY: '复制文件夹',
    BATCH_MOVE: '批量移动',
    BATCH_COPY: '批量复制',
    BATCH_TRASH: '批量移入回收站'
  };
  return labels[task.taskType] ?? '文件后台任务';
}

function longTaskStateLabel(state: string): string {
  const labels: Record<string, string> = {
    PENDING: '排队中',
    RUNNING: '执行中',
    SUCCEEDED: '已完成',
    FAILED: '失败',
    CANCELLED: '已取消',
    EXPIRED: '已过期'
  };
  return labels[state] ?? state;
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
      announcement.value = changed.length > 1
        ? `${changed.length} 个轻量化任务有新结果`
        : `${row.title}：${row.status === 'READY' ? '转换完成' : '转换失败'}`;
    }
  }
);

const runningOrQueued = (row: IfcActivity) => row.status === 'RUNNING' || row.status === 'QUEUED';
const isShadowedByLocalTask = (row: IfcActivity) => {
  const localSessionId = transfers.value?.uploads.activeSessionId;
  if (localSessionId && row.id.startsWith(`fup_${localSessionId}:`)) return true;
  if (row.id.startsWith('ftask_')) {
    const taskId = row.id.slice('ftask_'.length);
    if (localLongTaskIds.value.has(taskId)) return true;
  }
  return false;
};

const activeServerRows = computed(() =>
  (activity.value.data ?? []).filter((row) => runningOrQueued(row) && !isShadowedByLocalTask(row))
);
const results = computed(() =>
  (activity.value.data ?? []).filter((row) => !runningOrQueued(row) && !isShadowedByLocalTask(row))
);

const totalActiveCount = computed(() =>
  activeUploadRows.value.length
  + activeDownloadRows.value.length
  + activeLongTasks.value.length
  + activeServerRows.value.length
);
const totalCompletedCount = computed(() =>
  completedLongTasks.value.length
  + completedUploadRows.value.length
  + completedDownloadRows.value.length
  + results.value.length
);

const statusLabel: Record<IfcActivity['status'], string> = {
  QUEUED: '等待转换', RUNNING: '正在转换', READY: '转换完成', FAILED: '转换失败', CANCELLED: '已取消'
};
const fileStatusLabel: Record<IfcActivity['status'], string> = {
  QUEUED: '等待处理', RUNNING: '进行中', READY: '已完成', FAILED: '失败', CANCELLED: '已取消'
};
const rowStatusLabel = (row: IfcActivity) => (isModelActivityItem(row) ? statusLabel[row.status] : fileStatusLabel[row.status]);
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
  timer = window.setTimeout(syncPolling, totalActiveCount.value > 0 ? 3_000 : 25_000);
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
  if (scope.value?.canReadFiles && matchesProject(event)) refresh();
}
function acknowledgeOutcome() {
  const current = scope.value;
  if (current?.canReadIfc && current.authEpoch === getCollaborationAuthEpoch()) {
    projectIfcOutcomeTracker.acknowledge(current.authEpoch, current.projectId);
  }
  newIfcOutcome.value = false;
  if (totalActiveCount.value === 0 && totalCompletedCount.value > 0) {
    activeTab.value = 'completed';
  }
  void nextTick(() => updateTabPill(true));
}

watch(activeTab, () => {
  void nextTick(() => updateTabPill(false));
});

watch(scope, () => {
  announcement.value = '';
  newIfcOutcome.value = false;
  activeTab.value = 'active';
  syncPolling();
}, { flush: 'sync' });

onMounted(() => {
  mounted = true;
  document.addEventListener('visibilitychange', syncPolling);
  window.addEventListener('collab:ifc-queue-changed', onQueueChanged);
  window.addEventListener('collab-file-upload-available', onFileAvailable);
  syncPolling();
  void nextTick(() => updateTabPill(true));
});
onBeforeUnmount(() => {
  mounted = false;
  feed.setScope(null);
  clearTimer();
  stopTabPill?.();
  stopTabPill = null;
  document.removeEventListener('visibilitychange', syncPolling);
  window.removeEventListener('collab:ifc-queue-changed', onQueueChanged);
  window.removeEventListener('collab-file-upload-available', onFileAvailable);
});
</script>

<style scoped>
.ifc-activity { padding: .65rem .75rem .75rem; font-size: .875rem; display: grid; gap: .65rem; }
.ifc-activity__tabs {
  display: grid; grid-template-columns: 1fr 1fr; gap: 2px; position: relative;
  background: rgba(15, 23, 42, 0.06); border-radius: 10px; padding: 3px;
}
.ifc-activity__tab-pill {
  position: absolute; top: 3px; bottom: 3px; left: 0; border-radius: 7px; opacity: 0;
  background: #ffffff; box-shadow: 0 2px 6px rgba(15, 23, 42, 0.08), 0 1px 2px rgba(15, 23, 42, 0.04);
  pointer-events: none; z-index: 0;
}
.ifc-activity__tab {
  position: relative; z-index: 1;
  border: 0; border-radius: 7px; background: transparent; color: var(--zy-muted, #6e6e73);
  cursor: pointer; font: inherit; font-size: .8125rem; font-weight: 600; min-height: 32px; padding: 4px 8px;
  transition: color 180ms var(--zy-ease-apple, ease);
}
.ifc-activity__tab.is-active {
  color: var(--zy-navy, #1d1d1f);
}
.ifc-activity__section { display: grid; gap: .35rem; }
.ifc-activity__section + .ifc-activity__section { padding-top: .55rem; border-block-start: 1px solid var(--zy-line, #e2e8f0); }
.ifc-activity p { margin: .25rem 0; overflow-wrap: anywhere; }
.ifc-activity__label { font-weight: 700; font-size: .8125rem; color: var(--zy-muted, #475569); }
.ifc-activity__empty { color: var(--zy-muted, #64748b); text-align: center; padding: 1rem .5rem; }
.ifc-activity__error { color: var(--zy-danger, #dc2626); font-size: .8125rem; }
.ifc-activity__list { list-style: none; padding: 0; margin: .25rem 0 0; }
.ifc-activity__list li { padding: .55rem 0; border-block-start: 1px solid var(--zy-line, #e2e8f0); display: grid; gap: 4px; }
.ifc-activity__row-head { display: flex; justify-content: space-between; align-items: baseline; gap: 8px; }
.ifc-activity__row-head strong { overflow-wrap: anywhere; font-size: .875rem; }
.ifc-activity__row-head span { flex: none; font-size: .75rem; color: var(--zy-muted, #64748b); }
.ifc-activity__row-actions { display: flex; gap: 8px; margin-top: 4px; }
.ifc-activity__row-actions button { min-height: 32px; padding: 0 10px; font-size: .8125rem; }
.ifc-activity__list time { font-size: .75rem; color: var(--zy-muted, #64748b); }
.ifc-activity__progress { display: flex; align-items: center; gap: 8px; }
.ifc-activity__progress progress { flex: 1; width: auto; height: .4rem; accent-color: var(--zy-blue, #2563eb); }
.ifc-activity__progress-pct { flex: none; min-width: 34px; text-align: right; font-size: .75rem; font-weight: 600; color: var(--zy-blue, #2563eb); }
.ifc-activity progress { width: 100%; height: .4rem; accent-color: var(--zy-blue, #2563eb); }
.ifc-activity-announcement { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); white-space: nowrap; }
</style>

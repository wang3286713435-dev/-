<template>
  <FileActivityMenus
    v-if="activityMenus && transfers && workspace"
    :workspace="workspace"
    :queue-count="queueCount"
    :show-notices="false"
    queue-title="文件传输队列"
  >
    <template #queue><TransferCenter embedded v-bind="queueRows" v-on="queueActions" /></template>
  </FileActivityMenus>
  <TransferCenter
    v-else-if="!activityMenus && transfers"
    v-bind="queueRows"
    v-on="queueActions"
    :notices="notices"
    @read-notices="transfers.uploads.markNoticesRead()"
  />
</template>

<script setup lang="ts">
import { computed, watch } from 'vue';
import type { UnifiedFileConflictAction } from '@/api/unified-file-command-port';
import FileActivityMenus from './FileActivityMenus.vue';
import TransferCenter from './transfer-ui/TransferCenter.vue';
import { isUploadPending } from './transfer-ui/transfer-center-presentation';
import type { TransferNotice, TransferUploadRow } from './transfer-ui/transfer-center-types';
import { useProjectTransfers } from './project-transfer-scope';

const emit = defineEmits<{ locateDirectory: [directoryId: string] }>();
const props = defineProps<{ directory?: { id: string; rowVersion: number } | null; activityMenus?: boolean }>();
const scope = useProjectTransfers();
const transfers = computed(() => scope?.transfers.value ?? null);
const workspace = computed(() => scope?.authority.workspaceSession.value ?? null);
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
  canReconfirm: props.directory?.id === item.targetDirectoryId,
  canResolveConflict: item.state === 'WAITING_FOR_CONFLICT' && item.entryOrdinal !== null,
  skipOnly: item.skipOnly
})));

const queueRows = computed(() => ({ uploads: uploadRows.value, downloads: transfers.value?.downloads.rows ?? [] }));
const queueCount = computed(() => uploadRows.value.filter(isUploadPending).length
  + queueRows.value.downloads.filter(({ status }) => status === 'PREPARING').length);
const queueActions = {
  retryUpload,
  reconfirmUpload,
  discardUpload,
  locateDirectory: (directoryId: string) => emit('locateDirectory', directoryId),
  resolveConflict
};
const availableIds = computed(() => uploadRows.value.filter(({ status }) => status === 'AVAILABLE').map(({ id }) => id));
watch([transfers, availableIds], ([current, available], [previous, before]) => {
  if (!props.activityMenus || !current || current !== previous) return;
  const settled = new Set(before);
  // This only requests a server refresh. Neither queue rows nor their local
  // batch notices are a notification or an authorization to mark one read.
  if (workspace.value && available.some((id) => !settled.has(id))) {
    window.dispatchEvent(new CustomEvent('collab-file-upload-available', {
      detail: { projectId: workspace.value.projectId }
    }));
  }
});

const notices = computed<TransferNotice[]>(() => (transfers.value?.uploads.notices ?? []).map((notice) => ({
  id: notice.id,
  title: notice.failed || notice.skipped || notice.cancelled || notice.verificationPending || notice.outcomePending ? '上传批次已结束' : '上传完成',
  summary: [`${notice.available} 个可用`, notice.failed ? `${notice.failed} 个失败` : '',
    notice.skipped ? `${notice.skipped} 个跳过` : '', notice.cancelled ? `${notice.cancelled} 个已取消` : '',
    notice.verificationPending ? `${notice.verificationPending} 个已入库待核对` : '',
    notice.outcomePending ? `${notice.outcomePending} 个上传结果待核对` : '']
    .filter(Boolean).join(' · '),
  unread: notice.unread,
  targetDirectoryId: notice.targetDirectoryId
})));

function retryUpload(id: string): void {
  const upload = transfers.value?.uploads.items.find(row => row.id === id && row.canRetry);
  if (upload) void transfers.value?.uploads.retry(upload.batchId);
}

function resolveConflict(id: string, action: UnifiedFileConflictAction): void {
  const upload = transfers.value?.uploads.items.find(row => row.id === id);
  if (upload?.entryOrdinal != null) void transfers.value?.uploads.resolveConflict(upload.batchId, upload.entryOrdinal, action);
}

function reconfirmUpload(id: string): void {
  const directory = props.directory;
  const workspace = scope?.authority.workspaceSession.value;
  const upload = transfers.value?.uploads.items.find(row => row.id === id);
  if (!directory || !workspace || !upload || upload.targetDirectoryId !== directory.id) return;
  transfers.value?.uploads.reconfirm(upload.batchId, workspace, directory.id, directory.rowVersion);
}

function discardUpload(id: string): void {
  const upload = transfers.value?.uploads.items.find(row => row.id === id);
  if (upload) transfers.value?.uploads.discard(upload.batchId);
}
</script>

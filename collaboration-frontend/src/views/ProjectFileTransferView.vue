<template><RouterView /></template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, provide, ref, shallowReactive, shallowRef, watch } from 'vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { createUnifiedFileCommandPort } from '@/api/unified-file-command-port';
import { createUnifiedFileBrowserReadPort, issueCollaborationFileDownloadDecision, readUnifiedFileDetail } from '@/api/unified-file-browser-read-port';
import { friendlyCollaborationError } from '@/api/collaboration';
import { validateFileBrowserPage } from '@/api/file-manager-read';
import { normalizeFileBrowserQuery } from '@/components/files/file-browser-state';
import { projectTransferKey, type ProjectTransferDirectoryBinding, type ProjectTransfers } from '@/components/files/project-transfer-scope';
import { browserDownloadDecision, handoffFileDownload, ProjectDownloadQueue } from '@/components/files/transfer-download';
import { ProjectUploadQueue, selectDropVersionTarget } from '@/components/files/upload/project-upload-queue';
import { clearUploadRecoveryReceipt, createUploadRecoveryReceipt, readUploadRecoveryReceipt, saveUploadRecoveryReceipt } from '@/components/files/upload/file-upload-recovery';
import { isExpiredOrCancelledUploadSession, isTerminalUploadReceipt } from '@/components/files/upload/project-transfer-receipt';
import { ApiError } from '@/lib/api';
import { isWorkspaceSessionInvalid } from '@/lib/session';
import { hasProjectPermission } from '@/lib/project-roles';

const authority = useProjectWorkspace();
const transfers = shallowRef<ProjectTransfers | null>(null);
const directoryBinding = shallowRef<ProjectTransferDirectoryBinding | null>(null);
const revalidatedQueueGeneration = ref(0);
provide(projectTransferKey, { authority, transfers, directoryBinding });

watch(() => [authority.pageState.value === 'ready' ? authority.workspaceSession.value : null,
  revalidatedQueueGeneration.value] as const, ([workspace], _, onCleanup) => {
  clearTransfers();
  if (!workspace) return;
  const isCurrent = () => authority.pageState.value === 'ready'
    && authority.projectId.value === workspace.projectId && authority.workspaceSession.value === workspace;
  const port = createUnifiedFileCommandPort(undefined, { runOperation: authority.withWorkspaceOperation });
  const readPort = createUnifiedFileBrowserReadPort();
  let ownedReceipt: string | null = null;
  let releasedBatchCheck: Promise<void> | null = null;
  const canAppendDropVersions = () => isCurrent() && authority.context.value?.projectId === workspace.projectId
    && hasProjectPermission(authority.context.value?.permissions, 'FILE', 'UPLOAD_VERSION');
  const releaseOwnedReceipt = (sessionId: string | null, requiresTerminalRead: boolean) => {
    const storage = recoveryStorage();
    if (!isCurrent() || !storage || !sessionId || sessionId !== ownedReceipt) return;
    const receipt = readUploadRecoveryReceipt(storage, workspace.projectId);
    if (!receipt || receipt.sessionId !== sessionId) return;
    const clear = () => {
      if (isCurrent() && ownedReceipt === sessionId && readUploadRecoveryReceipt(storage, workspace.projectId)?.sessionId === sessionId) {
        clearUploadRecoveryReceipt(storage, workspace.projectId);
        ownedReceipt = null;
      }
    };
    if (!requiresTerminalRead) clear();
    else return releasedBatchCheck = port.readUpload(workspace, sessionId).then((session) => {
      if (isTerminalUploadReceipt(session, receipt)) clear();
    }).catch(() => { /* Uncertain outcomes retain the original session. */ });
  };
  const uploads = shallowReactive(new ProjectUploadQueue({
    port,
    isCurrent,
    onSessionInvalid(error) {
      if (isCurrent()) void authority.recoverWorkspaceSession(error).then((recovered) => {
        if (recovered && isCurrent()) revalidatedQueueGeneration.value++;
      });
    },
    onBatchReleased: result => { void releaseOwnedReceipt(result.sessionId, result.failed > 0); },
    onDropSessionReleased: (sessionId, state) => releaseOwnedReceipt(sessionId, state === 'FAILED'),
    canAppendDropVersions: scope => scope === workspace && canAppendDropVersions(),
    async findDropVersion(scope, draft, file) {
      if (scope !== workspace || !isCurrent()) throw new Error('项目会话已变化，文件未发送。');
      const query = normalizeFileBrowserQuery({ projectId: workspace.projectId,
        directoryId: draft.browserDirectoryId === undefined ? draft.targetDirectoryId : draft.browserDirectoryId,
        page: 1, pageSize: 50, keyword: file.name, searchScope: 'CURRENT', fileKind: '' });
      if (query.keyword !== file.name) return null; // A non-exact search must take the non-overwriting generic path.
      const page = await authority.withWorkspaceOperation(async () => {
        if (!isCurrent()) throw new Error('项目会话已变化，文件未发送。');
        return validateFileBrowserPage(workspace, query, await readPort.readPage(workspace, query));
      });
      if (!isCurrent()) throw new Error('项目会话已变化，文件未发送。');
      return selectDropVersionTarget(page, draft, file, draft.canAppendVersions === true && canAppendDropVersions());
    },
    async readDropVersionDetail(scope, fileId) {
      return authority.withWorkspaceOperation(() => {
        if (scope !== workspace || !isCurrent()) throw new Error('项目会话已变化，未继续读取。');
        return readUnifiedFileDetail(workspace, fileId);
      });
    },
    async validateTarget(draft) {
      await releasedBatchCheck;
      if (!isCurrent() || draft.workspace !== workspace) return null;
      const storage = recoveryStorage();
      const existingReceipt = storage && readUploadRecoveryReceipt(storage, workspace.projectId);
      if (existingReceipt) {
        if (draft.clearExistingRecovery === true) {
          clearUploadRecoveryReceipt(storage, workspace.projectId);
          if (ownedReceipt === existingReceipt.sessionId) ownedReceipt = null;
        } else {
          let staleOrTerminal = false;
          try {
            const existingSession = await authority.withWorkspaceOperation(() =>
              port.readUpload(workspace, existingReceipt.sessionId)
            );
            staleOrTerminal = isTerminalUploadReceipt(existingSession, existingReceipt)
              || isExpiredOrCancelledUploadSession(existingSession);
          } catch (error) {
            if (isWorkspaceSessionInvalid(error)) throw error;
            if (error instanceof ApiError && (error.status === 404 || error.status === 410)) {
              staleOrTerminal = true;
            }
          }
          if (!isCurrent() || draft.workspace !== workspace) return null;
          if (staleOrTerminal) {
            clearUploadRecoveryReceipt(storage, workspace.projectId);
            if (ownedReceipt === existingReceipt.sessionId) ownedReceipt = null;
          } else {
            throw new Error('该项目还有可以恢复的上传，请点击「确认目录并继续」忽略旧记录并上传，或先在文件页恢复原上传。');
          }
        }
      }
      const query = normalizeFileBrowserQuery({ projectId: workspace.projectId,
        directoryId: draft.browserDirectoryId === undefined ? draft.targetDirectoryId : draft.browserDirectoryId, pageSize: 25 });
      const page = validateFileBrowserPage(workspace, query,
        await authority.withWorkspaceOperation(() => readPort.readPage(workspace, query)));
      const access = page.currentDirectoryAccess;
      return isCurrent() && access.identity.directoryId === draft.targetDirectoryId
        && access.rowVersion === draft.expectedTargetRowVersion && access.allowedActions.includes('UPLOAD')
        ? workspace : null;
    }
  }));
  const stopReceiptWatch = watch(() => uploads.activeSessionId, (sessionId) => {
    if (!sessionId) return;
    void port.readUpload(workspace, sessionId).then((session) => {
      if (!isCurrent() || uploads.activeSessionId !== sessionId) return;
      const receipt = createUploadRecoveryReceipt(session);
      const storage = recoveryStorage();
      if (!storage || !receipt || receipt.sessionId !== sessionId || receipt.projectId !== workspace.projectId) return;
      const existing = readUploadRecoveryReceipt(storage, workspace.projectId);
      if ((!existing || existing.sessionId === sessionId) && saveUploadRecoveryReceipt(storage, receipt)) {
        ownedReceipt = sessionId;
      }
    }).catch(() => { /* The active file stays associated with its original session. */ });
  });
  onCleanup(stopReceiptWatch);
  const downloads = shallowReactive(new ProjectDownloadQueue({
    async issue(target, idempotencyKey) {
      try {
        return browserDownloadDecision(await authority.withWorkspaceOperation(() => issueCollaborationFileDownloadDecision(
          workspace, target.fileId, target.requestRevisionId ?? null, idempotencyKey
        )));
      } catch (error) {
        if (isCurrent() && isWorkspaceSessionInvalid(error)) void authority.recoverWorkspaceSession(error);
        throw error;
      }
    },
    handoff: handoffFileDownload,
    isCurrent,
    errorText: friendlyCollaborationError
  }));
  transfers.value = { uploads, downloads };
}, { immediate: true, flush: 'sync' });

onMounted(() => window.addEventListener('beforeunload', warnBeforeUnloading));
onBeforeUnmount(() => {
  window.removeEventListener('beforeunload', warnBeforeUnloading);
  clearTransfers();
});

function warnBeforeUnloading(event: BeforeUnloadEvent): void {
  if (!transfers.value?.uploads.hasActiveWork) return;
  event.preventDefault();
  event.returnValue = true;
}

function clearTransfers(): void {
  transfers.value?.uploads.dispose();
  transfers.value?.downloads.reset();
  transfers.value = null;
  directoryBinding.value = null;
}

function recoveryStorage(): Storage | null {
  try { return window.sessionStorage; } catch { return null; }
}

</script>

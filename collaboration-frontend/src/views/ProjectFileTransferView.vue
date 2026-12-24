<template><RouterView /></template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, provide, ref, shallowReactive, shallowRef, watch } from 'vue';
import type { UnifiedFileFileTask } from '@zhuoyu/platform-contracts';

import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { createUnifiedFileCommandPort } from '@/api/unified-file-command-port';
import {
  createUnifiedFileBrowserReadPort,
  issueCollaborationFileDownloadDecision,
  readUnifiedFileDetail
} from '@/api/unified-file-browser-read-port';
import { friendlyCollaborationError } from '@/api/collaboration';
import { validateFileBrowserPage } from '@/api/file-manager-read';
import { normalizeFileBrowserQuery } from '@/components/files/file-browser-state';
import { FileLongTaskController } from '@/components/files/file-long-task-controller';
import {
  projectTransferKey,
  type ProjectLongTaskQueue,
  type ProjectTransferDirectoryBinding,
  type ProjectTransfers
} from '@/components/files/project-transfer-scope';
import { browserDownloadDecision, handoffFileDownload, ProjectDownloadQueue } from '@/components/files/transfer-download';
import { ProjectUploadQueue, selectDropVersionTarget } from '@/components/files/upload/project-upload-queue';
import { hasProjectPermission } from '@/lib/project-roles';
import { isWorkspaceSessionInvalid } from '@/lib/session';

const authority = useProjectWorkspace();
const transfers = shallowRef<ProjectTransfers | null>(null);
const directoryBinding = shallowRef<ProjectTransferDirectoryBinding | null>(null);
const revalidatedQueueGeneration = ref(0);
provide(projectTransferKey, { authority, transfers, directoryBinding });

let taskPollTimer: number | null = null;

watch(() => [authority.pageState.value === 'ready' ? authority.workspaceSession.value : null,
  revalidatedQueueGeneration.value] as const, ([workspace], _, onCleanup) => {
  clearTransfers();
  if (!workspace) return;
  const isCurrent = () => authority.pageState.value === 'ready'
    && authority.projectId.value === workspace.projectId && authority.workspaceSession.value === workspace;
  const port = createUnifiedFileCommandPort(undefined, { runOperation: authority.withWorkspaceOperation });
  const readPort = createUnifiedFileBrowserReadPort();
  const canAppendDropVersions = () => isCurrent() && authority.context.value?.projectId === workspace.projectId
    && hasProjectPermission(authority.context.value?.permissions, 'FILE', 'UPLOAD_VERSION');

  const uploads = shallowReactive(new ProjectUploadQueue({
    port,
    isCurrent,
    onSessionInvalid(error) {
      if (isCurrent()) {
        void authority.recoverWorkspaceSession(error).then((recovered) => {
          if (recovered && isCurrent()) revalidatedQueueGeneration.value++;
        });
      }
    },
    canAppendDropVersions: (scope) => scope === workspace && canAppendDropVersions(),
    async findDirectoryDuplicate(scope, draft, file) {
      if (scope !== workspace || !isCurrent()) return null;
      const query = normalizeFileBrowserQuery({
        projectId: workspace.projectId,
        directoryId: draft.browserDirectoryId === undefined ? draft.targetDirectoryId : draft.browserDirectoryId,
        page: 1,
        pageSize: 50,
        keyword: file.name,
        searchScope: 'CURRENT',
        fileKind: ''
      });
      if (query.keyword !== file.name) return null;
      const page = await authority.withWorkspaceOperation(async () => {
        if (!isCurrent()) throw new Error('项目会话已变化，文件未发送。');
        return validateFileBrowserPage(workspace, query, await readPort.readPage(workspace, query));
      });
      if (!isCurrent()) return null;
      const match = page.files.find((item) => item.name === file.name && item.access.lifecycleState === 'ACTIVE');
      const fileId = match?.access.identity.fileId;
      return match && fileId ? { fileId, name: match.name } : null;
    },
    async findDropVersion(scope, draft, file) {
      if (scope !== workspace || !isCurrent()) throw new Error('项目会话已变化，文件未发送。');
      const query = normalizeFileBrowserQuery({
        projectId: workspace.projectId,
        directoryId: draft.browserDirectoryId === undefined ? draft.targetDirectoryId : draft.browserDirectoryId,
        page: 1,
        pageSize: 50,
        keyword: file.name,
        searchScope: 'CURRENT',
        fileKind: ''
      });
      if (query.keyword !== file.name) return null;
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
      if (!isCurrent() || draft.workspace !== workspace) return null;
      const query = normalizeFileBrowserQuery({
        projectId: workspace.projectId,
        directoryId: draft.browserDirectoryId === undefined ? draft.targetDirectoryId : draft.browserDirectoryId,
        pageSize: 25
      });
      const page = validateFileBrowserPage(
        workspace,
        query,
        await authority.withWorkspaceOperation(() => readPort.readPage(workspace, query))
      );
      const access = page.currentDirectoryAccess;
      return isCurrent() && access.identity.directoryId === draft.targetDirectoryId
        && access.rowVersion === draft.expectedTargetRowVersion && access.allowedActions.includes('UPLOAD')
        ? workspace
        : null;
    }
  }));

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

  const longTaskController = new FileLongTaskController(workspace, port);
  const longTaskState = shallowReactive<{
    tasks: UnifiedFileFileTask[];
    busyTaskId: string | null;
    errorMessage: string | null;
  }>({
    tasks: [],
    busyTaskId: null,
    errorMessage: null
  });

  function syncLongTasks(): void {
    longTaskState.tasks = longTaskController.tasks;
  }

  function stopLongTaskPolling(): void {
    if (taskPollTimer !== null) {
      window.clearInterval(taskPollTimer);
      taskPollTimer = null;
    }
  }

  function startLongTaskPolling(): void {
    if (taskPollTimer !== null) return;
    taskPollTimer = window.setInterval(() => {
      if (!isCurrent()) {
        stopLongTaskPolling();
        return;
      }
      const activeTasks = longTaskController.tasks.filter((task) => longTaskController.shouldPoll(task.taskId));
      if (!activeTasks.length) {
        stopLongTaskPolling();
        return;
      }
      for (const task of activeTasks) {
        void refreshLongTask(task.taskId, true);
      }
    }, 2500);
  }

  async function refreshLongTask(taskId: string, silent = false): Promise<void> {
    if (!isCurrent() || (longTaskState.busyTaskId && !silent)) return;
    if (!silent) longTaskState.busyTaskId = taskId;
    longTaskState.errorMessage = null;
    try {
      if (await longTaskController.refresh(taskId)) {
        syncLongTasks();
      }
    } catch (error) {
      if (!silent) longTaskState.errorMessage = friendlyCollaborationError(error);
    } finally {
      if (!silent && longTaskState.busyTaskId === taskId) longTaskState.busyTaskId = null;
    }
  }

  const longTasks: ProjectLongTaskQueue = {
    get tasks() { return longTaskState.tasks; },
    get busyTaskId() { return longTaskState.busyTaskId; },
    get errorMessage() { return longTaskState.errorMessage; },
    add(task: UnifiedFileFileTask) {
      if (!isCurrent() || !longTaskController.add(task)) return;
      syncLongTasks();
      startLongTaskPolling();
      window.dispatchEvent(new CustomEvent('collab:ifc-queue-changed', {
        detail: { projectId: workspace.projectId }
      }));
    },
    refresh: (taskId: string) => refreshLongTask(taskId, false),
    async cancel(taskId: string) {
      if (!isCurrent() || longTaskState.busyTaskId) return;
      longTaskState.busyTaskId = taskId;
      longTaskState.errorMessage = null;
      try {
        if (await longTaskController.cancel(taskId)) syncLongTasks();
      } catch (error) {
        longTaskState.errorMessage = friendlyCollaborationError(error);
      } finally {
        if (longTaskState.busyTaskId === taskId) longTaskState.busyTaskId = null;
      }
    },
    async downloadZip(taskId: string) {
      if (!isCurrent() || longTaskState.busyTaskId) return;
      longTaskState.busyTaskId = taskId;
      longTaskState.errorMessage = null;
      try {
        const ticket = await longTaskController.createZipDownloadTicket(taskId);
        handoffFileDownload(ticket.contentPath);
      } catch (error) {
        longTaskState.errorMessage = friendlyCollaborationError(error);
      } finally {
        if (longTaskState.busyTaskId === taskId) longTaskState.busyTaskId = null;
      }
    }
  };

  async function cancelUploadSession(sessionId: string): Promise<void> {
    if (!workspace || !isCurrent()) return;
    const currentWorkspace = workspace;
    await authority.withWorkspaceOperation(() => port.changeUploadState(currentWorkspace, sessionId, 'cancel'));
    if (isCurrent() && typeof window !== 'undefined') {
      window.dispatchEvent(new CustomEvent('collab:ifc-queue-changed', {
        detail: { projectId: currentWorkspace.projectId }
      }));
    }
  }

  onCleanup(() => {
    stopLongTaskPolling();
    longTaskController.clear();
  });

  transfers.value = { uploads, downloads, longTasks, cancelUploadSession };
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
  if (taskPollTimer !== null) {
    window.clearInterval(taskPollTimer);
    taskPollTimer = null;
  }
  transfers.value?.uploads.dispose();
  transfers.value?.downloads.reset();
  transfers.value = null;
  directoryBinding.value = null;
}
</script>

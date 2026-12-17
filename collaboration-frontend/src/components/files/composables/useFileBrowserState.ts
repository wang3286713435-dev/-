import { computed, nextTick, ref, shallowReactive, type Ref } from 'vue';
import { friendlyCollaborationError } from '@/api/collaboration';
import { createUnifiedFileBrowserReadPort } from '@/api/unified-file-browser-read-port';
import type { UnifiedFileCommandPort } from '@/api/unified-file-command-port';
import { isWorkspaceSessionInvalid } from '@/lib/session';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { FileBrowserDirectory, FileBrowserFile } from '@/types/file-manager';
import { FileBrowserController } from '../file-browser-controller';
import type { FileDirectoryNode } from '../file-browser-state';
import { UnifiedFileChangePoller } from '../file-change-poller';
import { takeFileModelPreviewReturnState } from '../file-model-preview-return-state';

export type UploadTargetCapture = {
  workspace: ActiveCollaborationWorkspace;
  directoryId: string;
  browserDirectoryId: string | null;
  rowVersion: number;
  name: string;
};

export function useFileBrowserState(options: {
  getWorkspace: () => ActiveCollaborationWorkspace;
  commandPort: UnifiedFileCommandPort;
  isActive: () => boolean;
  onSessionInvalid: (message: string) => void;
  onBeforeDirectoryChange: () => void;
  onClearBatchSelection: () => void;
  onRevealFileDetail: (file: FileBrowserFile) => void;
  onCloseDetail: () => void;
  getOriginalFileTarget: () => { fileId: string; revisionId: string } | null | undefined;
  getTransferDirectoryId: () => string | null | undefined;
}) {
  const controller = shallowReactive(
    new FileBrowserController(options.getWorkspace(), createUnifiedFileBrowserReadPort())
  );
  const keywordDraft = ref('');
  const fileKind = ref('');
  const browserError: Ref<string | null> = ref(null);
  const directoryDrawerOpen = ref(false);

  let searchRevealGeneration = 0;
  let searchRevealFileId: string | null = null;
  let changePoller: UnifiedFileChangePoller | null = null;

  const canCreateDirectory = computed(() =>
    !controller.query.keyword
    && controller.page.currentDirectoryAccess.allowedActions.includes('CREATE_DIR')
    && Number.isSafeInteger(controller.page.currentDirectoryAccess.rowVersion)
  );
  const currentDirectoryName = computed(() =>
    controller.page.location.breadcrumbs.at(-1)?.name ?? '项目文件'
  );
  const canUpload = computed(() => Boolean(captureUploadTarget()));
  const transferUploadDirectory = computed(() => {
    const access = controller.page.currentDirectoryAccess;
    return canUpload.value && access.identity.directoryId && typeof access.rowVersion === 'number'
      ? { id: access.identity.directoryId, rowVersion: access.rowVersion }
      : null;
  });

  function handleBrowserError(error: unknown): void {
    if (!options.isActive()) return;
    const message = friendlyCollaborationError(error);
    if (isWorkspaceSessionInvalid(error)) {
      options.onSessionInvalid(message);
      return;
    }
    browserError.value = message;
  }

  function run(operation: () => Promise<void>): void {
    browserError.value = null;
    void operation().catch((error) => handleBrowserError(error));
  }

  function captureUploadTarget(): UploadTargetCapture | null {
    const workspace = options.getWorkspace();
    const { page, query, loading } = controller;
    const directory = page.currentDirectoryAccess;
    const directoryId = directory.identity.directoryId;
    const rowVersion = directory.rowVersion;
    if (
      loading
      || query.keyword.trim()
      || !(Date.parse(workspace.expiresAt) > Date.now())
      || page.projectId !== String(workspace.projectId)
      || query.projectId !== workspace.projectId
      || page.location.directoryId !== query.directoryId
      || !directoryId
      || (page.location.directoryId !== null && page.location.directoryId !== directoryId)
      || directory.projectId !== page.projectId
      || directory.resourceType !== 'DIRECTORY'
      || directory.lifecycleState !== 'ACTIVE'
      || !directory.allowedActions.includes('UPLOAD')
      || typeof rowVersion !== 'number'
      || !Number.isSafeInteger(rowVersion)
      || rowVersion < 0
    ) {
      return null;
    }
    return {
      workspace,
      directoryId,
      rowVersion,
      browserDirectoryId: page.location.directoryId,
      name: currentDirectoryName.value
    };
  }

  function startFileChangePolling(workspace: ActiveCollaborationWorkspace): void {
    stopFileChangePolling();
    const projectId = workspace.projectId;
    const poller = new UnifiedFileChangePoller({
      readChanges: (cursor) => options.commandPort.readChanges(workspace, cursor, 100),
      refresh: async () => {
        if (!options.isActive() || options.getWorkspace().projectId !== projectId) return;
        await controller.refreshAll();
      },
      onError: (error) => {
        if (!options.isActive() || options.getWorkspace().projectId !== projectId) return;
        if (isWorkspaceSessionInvalid(error)) {
          options.onSessionInvalid(friendlyCollaborationError(error));
          stopFileChangePolling();
          return;
        }
        browserError.value = `自动同步暂时不可用，已保留当前文件列表。${friendlyCollaborationError(error)}`;
      }
    });
    poller.setVisible(document.visibilityState !== 'hidden');
    changePoller = poller;
    poller.start();
  }

  function stopFileChangePolling(): void {
    changePoller?.stop();
    changePoller = null;
  }

  function handleVisibilityChange(): void {
    changePoller?.setVisible(document.visibilityState !== 'hidden');
  }

  async function locateOriginalFile(target: { fileId: string; revisionId: string }): Promise<void> {
    const projectId = options.getWorkspace().projectId;
    keywordDraft.value = target.fileId;
    fileKind.value = '';
    await controller.search(target.fileId, 'PROJECT', '');
    const originalTarget = options.getOriginalFileTarget();
    if (
      !options.isActive()
      || options.getWorkspace().projectId !== projectId
      || controller.query.keyword !== target.fileId
      || originalTarget?.fileId !== target.fileId
      || originalTarget?.revisionId !== target.revisionId
    ) return;
    const file = controller.page.files.find((row) =>
      row.access.projectId === String(projectId)
      && row.access.resourceType === 'FILE'
      && row.access.lifecycleState === 'ACTIVE'
      && row.access.identity.fileId === target.fileId
      && row.access.allowedActions.includes('VIEW')
    );
    if (!file) {
      browserError.value = '未找到原文件，或你已没有查看权限。';
    } else if (file.access.identity.revisionId !== target.revisionId) {
      browserError.value = '原文件版本已变化，请返回模型清单刷新后定位。';
    } else {
      revealAndSelectFile(file);
    }
  }

  async function initialize(): Promise<void> {
    try {
      const workspace = options.getWorkspace();
      const transferDirId = options.getTransferDirectoryId();
      const originalTarget = options.getOriginalFileTarget();
      const returnState = takeFileModelPreviewReturnState(window.sessionStorage, workspace.projectId);
      if (originalTarget && !transferDirId) {
        const projectId = workspace.projectId;
        await controller.initialize();
        if (options.isActive() && projectId === options.getWorkspace().projectId && options.getOriginalFileTarget()) {
          await locateOriginalFile(originalTarget);
        }
      } else if (returnState && !transferDirId) {
        keywordDraft.value = returnState.query.keyword;
        fileKind.value = returnState.query.fileKind;
        await controller.restore(returnState);
        await nextTick();
        window.scrollTo({ top: returnState.scrollY, behavior: 'auto' });
      } else {
        await controller.initialize();
        if (transferDirId && options.isActive()) {
          await controller.locateDirectory(transferDirId);
        }
      }
      if (options.isActive()) {
        startFileChangePolling(options.getWorkspace());
      }
    } catch (error) {
      handleBrowserError(error);
    }
  }

  async function replaceWorkspace(workspace: ActiveCollaborationWorkspace): Promise<void> {
    searchRevealGeneration += 1;
    searchRevealFileId = null;
    stopFileChangePolling();
    try {
      await controller.replaceWorkspace(workspace);
      const originalTarget = options.getOriginalFileTarget();
      if (
        options.isActive()
        && options.getWorkspace().projectId === workspace.projectId
        && originalTarget
        && !options.getTransferDirectoryId()
      ) {
        await locateOriginalFile(originalTarget);
      }
      if (options.isActive() && options.getWorkspace().projectId === workspace.projectId) {
        startFileChangePolling(workspace);
      }
    } catch (error) {
      handleBrowserError(error);
    }
  }

  function runSearch(): void {
    options.onClearBatchSelection();
    run(() => controller.search(keywordDraft.value, 'PROJECT', fileKind.value));
  }

  function changePage(page: number): void {
    options.onClearBatchSelection();
    run(() => controller.setPage(page));
  }

  function openTreeDirectory(directory: FileDirectoryNode): void {
    directoryDrawerOpen.value = false;
    options.onBeforeDirectoryChange();
    run(() => controller.openTreeDirectory(directory));
  }

  function openPageDirectory(directory: FileBrowserDirectory): void {
    options.onBeforeDirectoryChange();
    run(() => controller.openDirectory(directory));
  }

  function openRoot(): void {
    directoryDrawerOpen.value = false;
    options.onBeforeDirectoryChange();
    run(() => controller.openRoot());
  }

  function locateTransferDirectory(directoryId: string): void {
    keywordDraft.value = '';
    fileKind.value = '';
    run(() => controller.locateDirectory(directoryId));
  }

  function revealAndSelectFile(file: FileBrowserFile): void {
    const fileId = file.access.identity.fileId;
    if (file.searchMatch && file.searchBreadcrumbs && fileId) {
      if (searchRevealFileId === fileId) return;
      const projectId = options.getWorkspace().projectId;
      const generation = ++searchRevealGeneration;
      searchRevealFileId = fileId;
      options.onCloseDetail();
      browserError.value = null;
      void controller.revealSearchResult(file)
        .then(() => {
          if (
            !options.isActive()
            || generation !== searchRevealGeneration
            || projectId !== options.getWorkspace().projectId
          ) return;
          keywordDraft.value = '';
          fileKind.value = '';
          options.onRevealFileDetail(file);
        })
        .catch((error) => {
          if (
            !options.isActive()
            || generation !== searchRevealGeneration
            || projectId !== options.getWorkspace().projectId
          ) return;
          handleBrowserError(error);
        })
        .finally(() => {
          if (generation === searchRevealGeneration) {
            searchRevealFileId = null;
          }
        });
      return;
    }
    searchRevealGeneration += 1;
    searchRevealFileId = null;
    options.onRevealFileDetail(file);
  }

  function dispose(): void {
    searchRevealGeneration += 1;
    searchRevealFileId = null;
    controller.invalidate();
    stopFileChangePolling();
  }

  return {
    controller,
    keywordDraft,
    fileKind,
    browserError,
    directoryDrawerOpen,
    canCreateDirectory,
    currentDirectoryName,
    canUpload,
    transferUploadDirectory,
    captureUploadTarget,
    run,
    handleBrowserError,
    initialize,
    replaceWorkspace,
    handleVisibilityChange,
    runSearch,
    changePage,
    openTreeDirectory,
    openPageDirectory,
    openRoot,
    locateTransferDirectory,
    revealAndSelectFile,
    dispose
  };
}

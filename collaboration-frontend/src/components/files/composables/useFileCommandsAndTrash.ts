import { computed, ref, type ComputedRef } from 'vue';
import type {
  FileAction,
  UnifiedFileBatchCommandResult,
  UnifiedFileFileTask,
  UnifiedFileResourceAccess,
  UnifiedFileTrashEntry
} from '@zhuoyu/platform-contracts';

import { friendlyCollaborationError } from '@/api/collaboration';
import type { UnifiedFileCommandPort } from '@/api/unified-file-command-port';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { FileBrowserDirectory, FileBrowserFile, FileBrowserPage } from '@/types/file-manager';
import { fileBrowserActions } from '../file-browser-resource';
import type { FileDirectoryNode } from '../file-browser-state';
import {
  FileSelectionController,
  selectableActions,
  type FileBatchAction,
  type FileSelectableResource
} from '../file-selection-state';

export type CommandAction = 'CREATE_DIR' | 'RENAME' | 'MOVE' | 'COPY' | 'TRASH';

export function useFileCommandsAndTrash(options: {
  getWorkspace: () => ActiveCollaborationWorkspace;
  commandPort: UnifiedFileCommandPort;
  isActive: () => boolean;
  getPage: () => FileBrowserPage;
  getCurrentDirectoryName: () => string;
  canCreateDirectory: ComputedRef<boolean>;
  accessForDirectory: (directoryId: string | null) => FileBrowserPage['currentDirectoryAccess'] | null;
  onRefreshBrowser: () => Promise<void>;
  onResetDetail: () => void;
  onLongTaskCreated: (task: UnifiedFileFileTask, openQueue: boolean) => void;
}) {
  const selectionController = new FileSelectionController(options.getWorkspace().projectId);

  const commandAction = ref<CommandAction | null>(null);
  const commandResource = ref<FileBrowserDirectory | FileBrowserFile | null>(null);
  const commandTargetDirectoryId = ref<string | null>(null);
  const commandTargetDirectoryName = ref('项目文件');
  const commandBusy = ref(false);
  const commandError = ref<string | null>(null);

  const selectionMode = ref(false);
  const selectedKeys = ref<string[]>([]);
  const selectedResources = ref<FileSelectableResource[]>([]);
  const selectionActions = ref<FileBatchAction[]>([]);
  const batchAction = ref<FileBatchAction | null>(null);
  const batchTargetDirectoryId = ref<string | null>(null);
  const batchTargetDirectoryName = ref('项目文件');
  const batchBusy = ref(false);
  const batchError = ref<string | null>(null);
  const batchResult = ref<UnifiedFileBatchCommandResult | null>(null);

  const trashOpen = ref(false);
  const trashItems = ref<UnifiedFileTrashEntry[]>([]);
  const trashCursor = ref<string | null>(null);
  const trashHasMore = ref(false);
  const trashLoading = ref(false);
  const trashBusyKey = ref<string | null>(null);
  const trashError = ref<string | null>(null);

  let commandGeneration = 0;

  const currentPageResources = computed<FileSelectableResource[]>(() => [
    ...options.getPage().directories,
    ...options.getPage().files
  ]);
  const canSelect = computed(() =>
    currentPageResources.value.some((resource) => selectableActions(resource).length > 0)
  );

  function isCommandCurrent(generation: number, projectId: number): boolean {
    return options.isActive()
      && generation === commandGeneration
      && projectId === options.getWorkspace().projectId;
  }

  function syncBatchSelection(): void {
    selectedKeys.value = selectionController.selectedKeys;
    selectedResources.value = selectionController.selected;
    selectionActions.value = selectionController.actionIntersection;
  }

  function toggleSelectionMode(): void {
    selectionMode.value = !selectionMode.value;
    if (!selectionMode.value) clearBatchSelection();
  }

  function toggleResourceSelection(resource: FileSelectableResource, extendRange: boolean): void {
    if (!selectionMode.value) selectionMode.value = true;
    selectionController.toggle(resource, currentPageResources.value, extendRange);
    syncBatchSelection();
  }

  function selectCurrentPage(): void {
    selectionController.selectPage(currentPageResources.value);
    syncBatchSelection();
  }

  function clearBatchSelection(): void {
    selectionController.clear();
    syncBatchSelection();
  }

  function openCreateDirectory(): void {
    if (!options.canCreateDirectory.value) return;
    commandAction.value = 'CREATE_DIR';
    commandResource.value = null;
    commandTargetDirectoryId.value = options.getPage().location.directoryId;
    commandTargetDirectoryName.value = options.getCurrentDirectoryName();
    commandError.value = null;
  }

  function openCommand(resource: FileBrowserDirectory | FileBrowserFile, action: FileAction): void {
    if (action !== 'RENAME' && action !== 'MOVE' && action !== 'COPY' && action !== 'TRASH') return;
    if (!resource.access.allowedActions.includes(action)) return;
    if (
      resource.access.resourceType === 'FILE'
      && !fileBrowserActions(resource as FileBrowserFile).includes(action)
    ) return;
    commandAction.value = action;
    commandResource.value = resource;
    commandTargetDirectoryId.value = options.getPage().location.directoryId;
    commandTargetDirectoryName.value = options.getCurrentDirectoryName();
    commandError.value = null;
  }

  function selectCommandTarget(directory: FileDirectoryNode | null): void {
    commandTargetDirectoryId.value = directory?.directoryId ?? null;
    commandTargetDirectoryName.value = directory?.name ?? '项目文件';
  }

  function closeCommand(): void {
    if (commandBusy.value) return;
    resetCommandState();
  }

  function resetCommandState(): void {
    commandBusy.value = false;
    commandAction.value = null;
    commandResource.value = null;
    commandTargetDirectoryId.value = null;
    commandTargetDirectoryName.value = '项目文件';
    commandError.value = null;
  }

  function requireDirectoryAccess(directoryId: string | null) {
    const access = options.accessForDirectory(directoryId);
    if (
      !access
      || access.projectId !== String(options.getWorkspace().projectId)
      || access.resourceType !== 'DIRECTORY'
      || access.lifecycleState !== 'ACTIVE'
      || !Number.isSafeInteger(access.rowVersion)
      || !access.allowedActions.length
      || (directoryId !== null && access.identity.directoryId !== directoryId)
    ) {
      throw new Error('目标目录尚未加载或已无权访问');
    }
    return access;
  }

  function requireDirectoryId(access: { identity: { directoryId: string | null } }): string {
    const directoryId = access.identity.directoryId;
    if (!directoryId) throw new Error('目标目录身份无效，请刷新后重试');
    return directoryId;
  }

  function requireRowVersion(value: number | null): number {
    if (!Number.isSafeInteger(value)) throw new Error('目录版本已失效，请刷新后重试');
    return value!;
  }

  function requireResourceId(resource: FileSelectableResource): string {
    const resourceId = resource.access.resourceType === 'FILE'
      ? resource.access.identity.fileId
      : resource.access.identity.directoryId;
    if (!resourceId) throw new Error('选中资源身份无效，请刷新后重试');
    return resourceId;
  }

  async function executeCommand(payload: { name: string; targetDirectoryId: string | null }): Promise<void> {
    const action = commandAction.value;
    if (!action || commandBusy.value) return;
    const generation = ++commandGeneration;
    const workspace = options.getWorkspace();
    const projectId = workspace.projectId;
    commandBusy.value = true;
    commandError.value = null;
    try {
      if (action === 'CREATE_DIR') {
        const parent = requireDirectoryAccess(options.getPage().location.directoryId);
        await options.commandPort.createDirectory(workspace, {
          parentDirectoryId: requireDirectoryId(parent),
          name: payload.name,
          expectedParentRowVersion: requireRowVersion(parent.rowVersion)
        }, createCommandKey('create-directory'));
      } else {
        const resource = commandResource.value;
        if (!resource) return;
        const rowVersion = requireRowVersion(resource.access.rowVersion);
        const directoryId = resource.access.identity.directoryId;
        const fileId = resource.access.identity.fileId;
        if (action === 'RENAME') {
          if (resource.access.resourceType === 'DIRECTORY' && directoryId) {
            await options.commandPort.renameDirectory(workspace, directoryId, {
              name: payload.name,
              expectedRowVersion: rowVersion
            });
          } else if (fileId) {
            await options.commandPort.renameFile(workspace, fileId, {
              name: payload.name,
              expectedRowVersion: rowVersion
            });
          }
        } else if (action === 'MOVE') {
          const target = requireDirectoryAccess(payload.targetDirectoryId);
          const request = {
            targetDirectoryId: requireDirectoryId(target),
            expectedRowVersion: rowVersion,
            expectedTargetRowVersion: requireRowVersion(target.rowVersion)
          };
          if (resource.access.resourceType === 'DIRECTORY' && directoryId) {
            await options.commandPort.moveDirectory(workspace, directoryId, request);
          } else if (fileId) {
            await options.commandPort.moveFile(workspace, fileId, request);
          }
        } else if (action === 'COPY') {
          const target = requireDirectoryAccess(payload.targetDirectoryId);
          const request = {
            targetDirectoryId: requireDirectoryId(target),
            targetName: payload.name || null,
            expectedSourceRowVersion: rowVersion,
            expectedTargetRowVersion: requireRowVersion(target.rowVersion)
          };
          if (resource.access.resourceType === 'DIRECTORY' && directoryId) {
            const task = await options.commandPort.copyDirectory(
              workspace, directoryId, request, createCommandKey('copy-directory')
            );
            options.onLongTaskCreated(task, false);
          } else if (fileId) {
            await options.commandPort.copyFile(
              workspace, fileId, request, createCommandKey('copy-file')
            );
          }
        } else if (action === 'TRASH') {
          const request = { reason: null, expectedRowVersion: rowVersion };
          if (resource.access.resourceType === 'DIRECTORY' && directoryId) {
            await options.commandPort.trashDirectory(workspace, directoryId, request);
          } else if (fileId) {
            await options.commandPort.trashFile(workspace, fileId, request);
          }
        }
      }
      if (!isCommandCurrent(generation, projectId)) return;
      commandBusy.value = false;
      closeCommand();
      clearBatchSelection();
      options.onResetDetail();
      await options.onRefreshBrowser();
    } catch (error) {
      if (!isCommandCurrent(generation, projectId)) return;
      commandError.value = friendlyCollaborationError(error);
    } finally {
      if (isCommandCurrent(generation, projectId)) commandBusy.value = false;
    }
  }

  async function moveFilesDirect(payload: {
    files: FileBrowserFile[];
    targetDirectoryId: string | null;
    targetDirectoryName?: string;
    targetAccess?: UnifiedFileResourceAccess;
  }): Promise<{ movedCount: number; firstFileName: string } | null> {
    if (commandBusy.value || batchBusy.value || payload.files.length === 0) return null;
    const generation = ++commandGeneration;
    const workspace = options.getWorkspace();
    const projectId = workspace.projectId;
    const target = payload.targetAccess ?? requireDirectoryAccess(payload.targetDirectoryId);
    const targetDirectoryId = requireDirectoryId(target);
    const targetRowVersion = requireRowVersion(target.rowVersion);
    commandBusy.value = true;
    try {
      let movedCount = 0;
      let firstFileName = '';
      for (const file of payload.files) {
        const fileId = file.access.identity.fileId;
        if (!fileId) continue;
        const rowVersion = requireRowVersion(file.access.rowVersion);
        await options.commandPort.moveFile(workspace, fileId, {
          targetDirectoryId,
          expectedRowVersion: rowVersion,
          expectedTargetRowVersion: targetRowVersion
        });
        if (!firstFileName) firstFileName = file.name;
        movedCount += 1;
      }
      if (!isCommandCurrent(generation, projectId) || movedCount === 0) return null;
      commandBusy.value = false;
      clearBatchSelection();
      options.onResetDetail();
      await options.onRefreshBrowser();
      return { movedCount, firstFileName };
    } finally {
      if (isCommandCurrent(generation, projectId)) commandBusy.value = false;
    }
  }

  function openBatchCommand(action: FileBatchAction): void {
    if (batchBusy.value || selectedResources.value.length === 0 || !selectionActions.value.includes(action)) return;
    batchAction.value = action;
    batchTargetDirectoryId.value = options.getPage().location.directoryId;
    batchTargetDirectoryName.value = options.getCurrentDirectoryName();
    batchError.value = null;
  }

  function selectBatchTarget(directory: FileDirectoryNode | null): void {
    batchTargetDirectoryId.value = directory?.directoryId ?? null;
    batchTargetDirectoryName.value = directory?.name ?? '项目文件';
  }

  function closeBatchCommand(force = false): void {
    if (batchBusy.value && !force) return;
    batchAction.value = null;
    batchTargetDirectoryId.value = null;
    batchTargetDirectoryName.value = '项目文件';
    batchError.value = null;
    if (force) batchBusy.value = false;
  }

  async function executeBatchCommand(): Promise<void> {
    const action = batchAction.value;
    const resources = selectedResources.value;
    if (!action || batchBusy.value || !resources.length || !selectionActions.value.includes(action)) return;
    const workspace = options.getWorkspace();
    const projectId = workspace.projectId;
    batchBusy.value = true;
    batchError.value = null;
    try {
      if (action === 'ZIP') {
        const task = await options.commandPort.prepareZip(workspace, {
          selections: resources.map((resource) => ({
            resourceType: resource.access.resourceType,
            resourceId: requireResourceId(resource),
            revisionId: resource.access.resourceType === 'FILE'
              ? resource.access.identity.revisionId
              : null,
            expectedRowVersion: requireRowVersion(resource.access.rowVersion)
          }))
        }, createCommandKey('zip'));
        if (projectId !== options.getWorkspace().projectId) return;
        options.onLongTaskCreated(task, true);
      } else {
        const needsTarget = action === 'MOVE' || action === 'COPY';
        const target = needsTarget ? requireDirectoryAccess(batchTargetDirectoryId.value) : null;
        const result = await options.commandPort.batch(workspace, {
          action,
          targetDirectoryId: target ? requireDirectoryId(target) : null,
          expectedTargetRowVersion: target ? requireRowVersion(target.rowVersion) : null,
          items: resources.map((resource) => ({
            resourceType: resource.access.resourceType,
            resourceId: requireResourceId(resource),
            targetName: null,
            expectedRowVersion: requireRowVersion(resource.access.rowVersion)
          }))
        }, createCommandKey(`batch-${action.toLowerCase()}`));
        if (projectId !== options.getWorkspace().projectId) return;
        batchResult.value = result;
        try {
          options.onLongTaskCreated(await options.commandPort.readTask(workspace, result.taskId), false);
        } catch {
          // Per-item batchResult is already authoritative.
        }
      }
      if (projectId !== options.getWorkspace().projectId) return;
      closeBatchCommand(true);
      clearBatchSelection();
      selectionMode.value = false;
      await options.onRefreshBrowser();
    } catch (error) {
      if (projectId === options.getWorkspace().projectId) {
        batchError.value = friendlyCollaborationError(error);
      }
    } finally {
      if (projectId === options.getWorkspace().projectId) batchBusy.value = false;
    }
  }

  function openTrash(): void {
    trashOpen.value = true;
    void loadTrash(true);
  }

  async function loadTrash(reset: boolean): Promise<void> {
    if (trashLoading.value) return;
    const workspace = options.getWorkspace();
    const projectId = workspace.projectId;
    const generation = commandGeneration;
    trashLoading.value = true;
    trashError.value = null;
    try {
      const page = await options.commandPort.readTrash(workspace, reset ? null : trashCursor.value, 50);
      if (!options.isActive() || generation !== commandGeneration || projectId !== options.getWorkspace().projectId) return;
      trashItems.value = reset ? page.items : [...trashItems.value, ...page.items];
      trashCursor.value = page.nextCursor;
      trashHasMore.value = page.hasMore;
    } catch (error) {
      if (generation === commandGeneration) trashError.value = friendlyCollaborationError(error);
    } finally {
      if (generation === commandGeneration) trashLoading.value = false;
    }
  }

  async function restoreTrashEntry(item: UnifiedFileTrashEntry): Promise<void> {
    if (trashBusyKey.value) return;
    const workspace = options.getWorkspace();
    const projectId = workspace.projectId;
    const generation = commandGeneration;
    trashBusyKey.value = item.trashEntryId;
    trashError.value = null;
    try {
      await options.commandPort.restore(workspace, item.trashEntryId, {
        expectedRowVersion: item.rowVersion
      });
      if (!isCommandCurrent(generation, projectId)) return;
      await Promise.all([loadTrash(true), options.onRefreshBrowser()]);
    } catch (error) {
      if (isCommandCurrent(generation, projectId)) trashError.value = friendlyCollaborationError(error);
    } finally {
      if (isCommandCurrent(generation, projectId)) trashBusyKey.value = null;
    }
  }

  function resetTrashState(): void {
    trashOpen.value = false;
    trashItems.value = [];
    trashCursor.value = null;
    trashHasMore.value = false;
    trashLoading.value = false;
    trashBusyKey.value = null;
    trashError.value = null;
  }

  function resetForProjectSwitch(projectId: number): void {
    commandGeneration += 1;
    resetCommandState();
    resetTrashState();
    selectionController.replaceProject(projectId);
    syncBatchSelection();
    selectionMode.value = false;
    closeBatchCommand(true);
  }

  function dispose(): void {
    commandGeneration += 1;
    selectionController.clear();
    resetCommandState();
    resetTrashState();
  }

  return {
    commandAction,
    commandResource,
    commandTargetDirectoryId,
    commandTargetDirectoryName,
    commandBusy,
    commandError,
    selectionMode,
    selectedKeys,
    selectionActions,
    batchAction,
    batchTargetDirectoryId,
    batchTargetDirectoryName,
    batchBusy,
    batchError,
    batchResult,
    canSelect,
    trashOpen,
    trashItems,
    trashHasMore,
    trashLoading,
    trashBusyKey,
    trashError,
    toggleSelectionMode,
    toggleResourceSelection,
    selectCurrentPage,
    clearBatchSelection,
    openCreateDirectory,
    openCommand,
    selectCommandTarget,
    closeCommand,
    executeCommand,
    moveFilesDirect,
    openBatchCommand,
    selectBatchTarget,
    closeBatchCommand,
    executeBatchCommand,
    openTrash,
    loadTrash,
    restoreTrashEntry,
    resetForProjectSwitch,
    dispose
  };
}

function createCommandKey(scope: string): string {
  return typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `${scope}-${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

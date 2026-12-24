import { computed, ref, shallowReactive, type ComputedRef, type Ref } from 'vue';
import type {
  UnifiedFileFileVersion,
  UnifiedFileFileVersionPage
} from '@zhuoyu/platform-contracts';

import { friendlyCollaborationError } from '@/api/collaboration';
import {
  currentNasFileDownloadPath,
  currentNasFilePreviewPath,
  issueCollaborationFileDownloadDecision,
  issueUnifiedFileAccessTicket,
  issueUnifiedFileRevisionAccessTicket,
  issueUnifiedFileThumbnailTicket,
  readUnifiedFileDetail,
  retryUnifiedFileOfficePreview
} from '@/api/unified-file-browser-read-port';
import type { UnifiedFileCommandPort } from '@/api/unified-file-command-port';
import { ApiError } from '@/lib/api';
import { isWorkspaceSessionInvalid } from '@/lib/session';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { FileBrowserFile } from '@/types/file-manager';
import { FileActionRequestGate } from '../file-action-request-gate';
import {
  fileBrowserActions,
  fileBrowserAvailability,
  fileBrowserCanPreview,
  fileBrowserReadOnlyNasActions
} from '../file-browser-resource';
import { FileDetailRequestGate, type FileDetailRequest } from '../file-detail-request-gate';
import { isControlledPreviewSupported } from '../file-list';
import { dispatchFileReadAction } from '../file-read-action-dispatch';
import { isReadableFileVersion } from '../file-version-status';
import { waitForOfficePreview } from '../office-preview-wait';
import type { ProjectTransfers } from '../project-transfer-scope';
import {
  browserDownloadDecision,
  handoffFileDownload,
  ProjectDownloadQueue
} from '../transfer-download';
import { UnifiedFileVersionUploadController } from '../upload/file-version-upload-controller';
import type { TemporaryModelUploadGrant } from '../upload/file-upload-controller';

export function useFileDetailAndPreview(options: {
  getWorkspace: () => ActiveCollaborationWorkspace;
  commandPort: UnifiedFileCommandPort;
  scopedTransfers: ComputedRef<ProjectTransfers | null>;
  isActive: () => boolean;
  browserError: Ref<string | null>;
  onSessionInvalid: (message: string) => void;
  onRefreshBrowser: () => Promise<void>;
  getModelUploadGrant?: () => TemporaryModelUploadGrant | null;
}) {
  const selectedFile = ref<FileBrowserFile | null>(null);
  const detailDrawerOpen = ref(false);
  const thumbnailSrc = ref<string | null>(null);
  const thumbnailLoading = ref(false);
  const versionPage = ref<UnifiedFileFileVersionPage | null>(null);
  const versionLoading = ref(false);
  const versionBusy = ref(false);
  const versionError = ref<string | null>(null);
  const versionPreviewRevision = ref<string | null>(null);
  const versionPreviewStatus = ref<string | null>(null);
  const actionKey = ref<string | null>(null);
  const filePreviewStatus = ref<string | null>(null);
  const downloadStatusMessage = ref<string | null>(null);
  const failedOfficePreview = ref<{ projectId: number; fileId: string; revisionId: string } | null>(null);

  const versionUploadController = shallowReactive(
    new UnifiedFileVersionUploadController(options.commandPort)
  );
  const actionRequestGate = new FileActionRequestGate();
  const detailRequestGate = new FileDetailRequestGate();
  let versionGeneration = 0;

  const fallbackDownloads = shallowReactive(new ProjectDownloadQueue({
    issue: async (target, key) => browserDownloadDecision(await issueCollaborationFileDownloadDecision(
      options.getWorkspace(),
      target.fileId,
      target.requestRevisionId ?? null,
      key
    )),
    handoff: handoffFileDownload,
    isCurrent: () => options.isActive(),
    errorText: (error) => {
      handleFileActionError(error);
      return friendlyCollaborationError(error);
    }
  }));

  const downloads = computed(() => options.scopedTransfers.value?.downloads ?? fallbackDownloads);
  const selectedKey = computed(() => {
    const fileId = selectedFile.value?.access.identity.fileId;
    return fileId ? `file:${fileId}` : null;
  });

  function handleFileActionError(error: unknown): void {
    if (!options.isActive()) return;
    const message = friendlyCollaborationError(error);
    if (isWorkspaceSessionInvalid(error)) {
      options.onSessionInvalid(message);
      return;
    }
    options.browserError.value = message;
  }

  function clearThumbnail(): void {
    thumbnailSrc.value = null;
    thumbnailLoading.value = false;
  }

  function resetVersionState(): void {
    failedOfficePreview.value = null;
    versionGeneration += 1;
    versionPage.value = null;
    versionLoading.value = false;
    versionBusy.value = false;
    versionPreviewRevision.value = null;
    versionError.value = null;
    versionPreviewStatus.value = null;
  }

  function isVersionCurrent(generation: number, projectId: number, fileId: string): boolean {
    return options.isActive()
      && generation === versionGeneration
      && projectId === options.getWorkspace().projectId
      && fileId === selectedFile.value?.access.identity.fileId;
  }

  function openFileDetail(file: FileBrowserFile): void {
    const workspace = options.getWorkspace();
    const requestedProjectId = workspace.projectId;
    clearThumbnail();
    selectedFile.value = file;
    detailDrawerOpen.value = window.matchMedia('(max-width: 960px)').matches;
    const fileId = file.access.identity.fileId;
    if (!fileId) return;
    void loadVersions(fileId);
    const detailRequest = detailRequestGate.begin(requestedProjectId, fileId);
    void readUnifiedFileDetail(workspace, fileId)
      .then((detail) => {
        if (
          !options.isActive()
          || !detailRequestGate.isCurrent(
            detailRequest,
            options.getWorkspace().projectId,
            selectedFile.value?.access.identity.fileId
          )
        ) return;
        selectedFile.value = detail;
        void loadThumbnail(detail, detailRequest);
      })
      .catch((error) => {
        if (
          !options.isActive()
          || !detailRequestGate.isCurrent(
            detailRequest,
            options.getWorkspace().projectId,
            selectedFile.value?.access.identity.fileId
          )
        ) return;
        handleFileActionError(error);
      });
  }

  function closeDetail(): void {
    detailRequestGate.invalidate();
    clearThumbnail();
    versionUploadController.reset();
    resetVersionState();
    selectedFile.value = null;
    detailDrawerOpen.value = false;
  }

  async function loadThumbnail(file: FileBrowserFile, detailRequest: FileDetailRequest): Promise<void> {
    const fileId = file.access.identity.fileId;
    const thumbnail = file.thumbnail;
    if (!fileId || !thumbnail) return;
    thumbnailLoading.value = true;
    try {
      const ticket = await issueUnifiedFileThumbnailTicket(
        options.getWorkspace(),
        fileId,
        thumbnail.revisionId,
        thumbnail.contentType
      );
      if (
        !options.isActive()
        || !detailRequestGate.isCurrent(
          detailRequest,
          options.getWorkspace().projectId,
          selectedFile.value?.access.identity.fileId
        )
        || selectedFile.value?.thumbnail?.revisionId !== ticket.revisionId
      ) return;
      thumbnailSrc.value = ticket.contentPath;
    } catch (error) {
      if (
        isWorkspaceSessionInvalid(error)
        && detailRequestGate.isCurrent(
          detailRequest,
          options.getWorkspace().projectId,
          selectedFile.value?.access.identity.fileId
        )
      ) {
        options.onSessionInvalid(friendlyCollaborationError(error));
      }
    } finally {
      if (detailRequestGate.isCurrent(
        detailRequest,
        options.getWorkspace().projectId,
        selectedFile.value?.access.identity.fileId
      )) {
        thumbnailLoading.value = false;
      }
    }
  }

  async function loadVersions(fileId: string): Promise<void> {
    const generation = ++versionGeneration;
    const workspace = options.getWorkspace();
    const projectId = workspace.projectId;
    versionPage.value = null;
    versionLoading.value = true;
    versionError.value = null;
    try {
      const page = await options.commandPort.readVersions(workspace, fileId);
      if (!isVersionCurrent(generation, projectId, fileId)) return;
      versionPage.value = page;
    } catch (error) {
      if (!isVersionCurrent(generation, projectId, fileId)) return;
      const message = friendlyCollaborationError(error);
      if (isWorkspaceSessionInvalid(error)) {
        options.onSessionInvalid(message);
        return;
      }
      versionError.value = message;
    } finally {
      if (isVersionCurrent(generation, projectId, fileId)) {
        versionLoading.value = false;
      }
    }
  }

  async function previewFile(file: FileBrowserFile): Promise<void> {
    const workspace = options.getWorkspace();
    if (fileBrowserAvailability(file) === 'NAS_READ_ONLY') {
      const fileId = file.access.identity.fileId;
      if (!fileId || actionKey.value || !fileBrowserReadOnlyNasActions(file).includes('PREVIEW')) return;
      const nasPreviewUrl = currentNasFilePreviewPath(workspace, fileId);
      openSafeUrl(nasPreviewUrl);
      return;
    }
    if (!fileBrowserCanPreview(file)) return;
    failedOfficePreview.value = null;
    const fileId = file.access.identity.fileId;
    if (!fileId || actionKey.value) return;
    const projectId = workspace.projectId;
    const revisionId = file.access.identity.revisionId;
    const requestedActionKey = `preview:${fileId}`;
    const popup = openBlankPopup();
    showPreviewLoading(popup);
    actionKey.value = requestedActionKey;
    const actionRequest = actionRequestGate.begin(projectId, requestedActionKey);
    options.browserError.value = null;
    try {
      const previewResult = await dispatchFileReadAction('PREVIEW', {
        preview: () => waitForOfficePreview(
          () => revisionId
            ? issueUnifiedFileRevisionAccessTicket(workspace, fileId, revisionId, 'PREVIEW')
            : issueUnifiedFileAccessTicket(workspace, fileId, 'PREVIEW'),
          {
            canRetry: Boolean(revisionId),
            isCurrent: () => options.isActive()
              && options.getWorkspace() === workspace
              && !popup?.closed
              && actionRequestGate.isCurrent(actionRequest, options.getWorkspace().projectId, actionKey.value),
            onPending: () => {
              filePreviewStatus.value = '正在生成预览，完成后将自动打开。';
              showPreviewPending(popup);
            }
          }
        ),
        download: async () => { throw new Error('预览动作不得调用下载决策'); }
      });
      const ticket = previewResult.value;
      if (
        !ticket
        || !options.isActive()
        || options.getWorkspace() !== workspace
        || !actionRequestGate.isCurrent(actionRequest, options.getWorkspace().projectId, actionKey.value)
      ) {
        popup?.close();
        return;
      }
      if (popup) popup.location.href = ticket.contentPath;
      else window.location.assign(ticket.contentPath);
    } catch (error) {
      popup?.close();
      if (
        options.isActive()
        && actionRequestGate.isCurrent(actionRequest, options.getWorkspace().projectId, actionKey.value)
      ) {
        if (error instanceof ApiError && error.code === 'OFFICE_PREVIEW_FAILED' && revisionId) {
          failedOfficePreview.value = { projectId, fileId, revisionId };
        }
        handleFileActionError(error);
      }
    } finally {
      if (actionRequestGate.isCurrent(actionRequest, options.getWorkspace().projectId, actionKey.value)) {
        actionKey.value = null;
        filePreviewStatus.value = null;
      }
    }
  }

  async function downloadFile(file: FileBrowserFile): Promise<void> {
    const fileId = file.access.identity.fileId;
    if (!fileId) return;
    if (fileBrowserAvailability(file) === 'NAS_READ_ONLY') {
      if (!fileBrowserReadOnlyNasActions(file).includes('DOWNLOAD')) return;
      handoffFileDownload(currentNasFileDownloadPath(options.getWorkspace(), fileId));
      if (options.isActive()) downloadStatusMessage.value = '已交给浏览器，请在浏览器下载列表查看。';
      return;
    }
    if (!fileBrowserActions(file).includes('DOWNLOAD')) return;
    const handedOff = await downloads.value.request({
      fileId,
      name: file.name,
      revisionId: file.access.identity.revisionId
    });
    if (!options.isActive()) return;
    if (handedOff) {
      downloadStatusMessage.value = '已交给浏览器，请在浏览器下载列表查看。';
    } else {
      const targetId = JSON.stringify([fileId, file.access.identity.revisionId ?? null]);
      const failedRow = downloads.value.rows.find((row) =>
        row.status === 'FAILED' && (row.id === targetId || row.name === file.name)
      );
      if (failedRow) {
        downloadStatusMessage.value = null;
        options.browserError.value = failedRow.detail || '未能准备下载，请重试。';
      }
    }
  }

  function isDownloadPreparing(file: FileBrowserFile, revisionId?: string): boolean {
    const fileId = file.access.identity.fileId;
    return Boolean(
      fileId && downloads.value.isPreparing({
        fileId,
        revisionId: revisionId ?? file.access.identity.revisionId
      })
    );
  }

  async function previewVersion(version: UnifiedFileFileVersion): Promise<void> {
    const file = selectedFile.value;
    const fileId = file?.access.identity.fileId;
    if (
      !fileId
      || !file
      || versionPreviewRevision.value
      || !isReadableFileVersion(version.status)
      || !fileBrowserActions(file).includes('PREVIEW')
      || !isControlledPreviewSupported(version.contentType, version.originalName)
    ) return;
    const generation = versionGeneration;
    const workspace = options.getWorkspace();
    const projectId = workspace.projectId;
    const popup = openBlankPopup();
    showPreviewLoading(popup);
    versionPreviewRevision.value = version.revisionId;
    versionError.value = null;
    failedOfficePreview.value = null;
    try {
      const ticket = await waitForOfficePreview(
        () => issueUnifiedFileRevisionAccessTicket(workspace, fileId, version.revisionId, 'PREVIEW'),
        {
          isCurrent: () => options.getWorkspace() === workspace
            && !popup?.closed
            && isVersionCurrent(generation, projectId, fileId),
          onPending: () => {
            versionPreviewStatus.value = '正在生成该版本的预览，完成后将自动打开。';
            showPreviewPending(popup);
          }
        }
      );
      if (!ticket || !isVersionCurrent(generation, projectId, fileId) || options.getWorkspace() !== workspace) {
        popup?.close();
        return;
      }
      if (popup) popup.location.href = ticket.contentPath;
      else window.location.assign(ticket.contentPath);
    } catch (error) {
      popup?.close();
      if (isVersionCurrent(generation, projectId, fileId)) {
        if (error instanceof ApiError && error.code === 'OFFICE_PREVIEW_FAILED') {
          failedOfficePreview.value = { projectId, fileId, revisionId: version.revisionId };
        }
        versionError.value = friendlyCollaborationError(error);
      }
    } finally {
      if (isVersionCurrent(generation, projectId, fileId)) {
        versionPreviewRevision.value = null;
        versionPreviewStatus.value = null;
      }
    }
  }

  async function downloadVersion(version: UnifiedFileFileVersion): Promise<void> {
    const file = selectedFile.value;
    const fileId = file?.access.identity.fileId;
    if (!fileId || !file || !isReadableFileVersion(version.status) || !fileBrowserActions(file).includes('DOWNLOAD')) {
      return;
    }
    const handedOff = await downloads.value.request({
      fileId,
      name: version.originalName,
      revisionId: version.revisionId,
      requestRevisionId: version.revisionId
    });
    if (!options.isActive()) return;
    if (handedOff) {
      downloadStatusMessage.value = '已交给浏览器，请在浏览器下载列表查看。';
    } else {
      const targetId = JSON.stringify([fileId, version.revisionId ?? null]);
      const failedRow = downloads.value.rows.find((row) =>
        row.status === 'FAILED' && (row.id === targetId || row.name === version.originalName)
      );
      if (failedRow) {
        downloadStatusMessage.value = null;
        versionError.value = failedRow.detail || '未能准备下载，请重试。';
      }
    }
  }

  async function retryOfficePreview(): Promise<void> {
    const target = failedOfficePreview.value;
    const workspace = options.getWorkspace();
    if (!target || actionKey.value || versionBusy.value || target.projectId !== workspace.projectId) return;
    const popup = openBlankPopup();
    showPreviewPending(popup);
    const requestedKey = `office-retry:${target.fileId}:${target.revisionId}`;
    actionKey.value = requestedKey;
    const request = actionRequestGate.begin(target.projectId, requestedKey);
    const current = () => options.isActive()
      && options.getWorkspace() === workspace
      && failedOfficePreview.value === target
      && !popup?.closed
      && actionRequestGate.isCurrent(request, options.getWorkspace().projectId, actionKey.value);
    try {
      await retryUnifiedFileOfficePreview(workspace, target.fileId, target.revisionId);
      if (!current()) { popup?.close(); return; }
      options.browserError.value = null;
      versionError.value = null;
      const ticket = await waitForOfficePreview(
        () => issueUnifiedFileRevisionAccessTicket(workspace, target.fileId, target.revisionId, 'PREVIEW'),
        { isCurrent: current, onPending: () => { filePreviewStatus.value = '正在重新生成预览，完成后将自动打开。'; } }
      );
      if (!ticket || !current()) { popup?.close(); return; }
      failedOfficePreview.value = null;
      if (popup) popup.location.href = ticket.contentPath;
      else window.location.assign(ticket.contentPath);
    } catch (error) {
      popup?.close();
      if (
        options.isActive()
        && options.getWorkspace() === workspace
        && actionRequestGate.isCurrent(request, options.getWorkspace().projectId, actionKey.value)
      ) {
        if (!(error instanceof ApiError) || error.code !== 'OFFICE_PREVIEW_FAILED') {
          failedOfficePreview.value = null;
        }
        handleFileActionError(error);
      }
    } finally {
      if (actionRequestGate.isCurrent(request, options.getWorkspace().projectId, actionKey.value)) {
        actionKey.value = null;
        filePreviewStatus.value = null;
      }
    }
  }

  async function switchVersion(version: UnifiedFileFileVersion): Promise<void> {
    const fileId = selectedFile.value?.access.identity.fileId;
    const fileRowVersion = versionPage.value?.fileRowVersion;
    if (
      !fileId
      || version.current
      || !isReadableFileVersion(version.status)
      || versionBusy.value
      || !Number.isSafeInteger(fileRowVersion)
    ) return;
    const generation = versionGeneration;
    const workspace = options.getWorkspace();
    const projectId = workspace.projectId;
    versionBusy.value = true;
    versionError.value = null;
    try {
      await options.commandPort.switchCurrentVersion(workspace, fileId, version.revisionId, {
        expectedFileRowVersion: fileRowVersion!
      });
      if (!isVersionCurrent(generation, projectId, fileId)) return;
      await refreshSelectedFile(fileId);
    } catch (error) {
      if (isVersionCurrent(generation, projectId, fileId)) {
        versionError.value = friendlyCollaborationError(error);
      }
    } finally {
      if (isVersionCurrent(generation, projectId, fileId)) versionBusy.value = false;
    }
  }

  async function uploadVersion(file: File): Promise<void> {
    const target = selectedFile.value;
    const fileId = target?.access.identity.fileId;
    const fileRowVersion = versionPage.value?.fileRowVersion;
    if (!target || !fileId || versionUploadController.running || !Number.isSafeInteger(fileRowVersion)) return;
    versionError.value = null;
    const extensionMismatch = modelExtensionMismatch(target, file);
    if (extensionMismatch) {
      versionError.value = extensionMismatch;
      return;
    }
    if (options.scopedTransfers.value?.uploads.isExecuting) {
      versionError.value = '有文件正在上传，请等待当前上传结束后再追加版本。';
      return;
    }
    try {
      await versionUploadController.start(
        options.getWorkspace(),
        fileId,
        fileRowVersion!,
        file,
        target.access.identity.directoryId ?? undefined,
        options.getModelUploadGrant?.() ?? null
      );
      await refreshSelectedFile(fileId);
      if (options.isActive()) {
        const isIfc = /\.ifc$/i.test(target.name.trim());
        downloadStatusMessage.value = isIfc
          ? `已将「${target.name}」更新为新版本。如需更新轻量化预览，可右键点击「模型轻量化」。`
          : `已将「${target.name}」更新为新版本。`;
      }
    } catch (error) {
      versionError.value = friendlyCollaborationError(error);
    }
  }

  async function uploadVersionForFile(targetFile: FileBrowserFile, replacement: File): Promise<void> {
    const fileId = targetFile.access.identity.fileId;
    if (!fileId || versionUploadController.running) return;
    options.browserError.value = null;
    downloadStatusMessage.value = null;
    const extensionMismatch = modelExtensionMismatch(targetFile, replacement);
    if (extensionMismatch) {
      options.browserError.value = extensionMismatch;
      return;
    }
    if (options.scopedTransfers.value?.uploads.isExecuting) {
      options.browserError.value = '有文件正在上传，请等待当前上传结束后再更新文件版本。';
      return;
    }
    openFileDetail(targetFile);
    versionError.value = null;
    try {
      const workspace = options.getWorkspace();
      const loaded = versionPage.value?.fileId === fileId
        ? versionPage.value
        : await options.commandPort.readVersions(workspace, fileId);
      if (!options.isActive() || workspace.projectId !== options.getWorkspace().projectId) return;
      versionPage.value = loaded;
      const expectedRowVersion = loaded.fileRowVersion;
      if (!Number.isSafeInteger(expectedRowVersion)) {
        throw new Error('无法确认当前文件版本号，请刷新列表后重试。');
      }
      await versionUploadController.start(
        workspace,
        fileId,
        expectedRowVersion!,
        replacement,
        targetFile.access.identity.directoryId ?? undefined,
        options.getModelUploadGrant?.() ?? null
      );
      await refreshSelectedFile(fileId);
      if (options.isActive()) {
        const isIfc = /\.ifc$/i.test(targetFile.name.trim());
        downloadStatusMessage.value = isIfc
          ? `已将「${targetFile.name}」更新为新版本。如需更新轻量化预览，可右键点击「模型轻量化」。`
          : `已将「${targetFile.name}」更新为新版本。`;
      }
    } catch (error) {
      const message = friendlyCollaborationError(error);
      if (options.isActive()) {
        versionError.value = message;
        options.browserError.value = message;
      }
    }
  }

  async function refreshSelectedFile(fileId: string): Promise<void> {
    const workspace = options.getWorkspace();
    const projectId = workspace.projectId;
    const detail = await readUnifiedFileDetail(workspace, fileId);
    if (
      !options.isActive()
      || projectId !== options.getWorkspace().projectId
      || selectedFile.value?.access.identity.fileId !== fileId
    ) return;
    selectedFile.value = detail;
    await Promise.all([options.onRefreshBrowser(), loadVersions(fileId)]);
  }

  function resetForWorkspace(): void {
    actionRequestGate.invalidate();
    fallbackDownloads.reset();
    actionKey.value = null;
    filePreviewStatus.value = null;
    failedOfficePreview.value = null;
    resetVersionState();
  }

  function resetForProjectSwitch(): void {
    resetForWorkspace();
    versionUploadController.reset();
    downloadStatusMessage.value = null;
    closeDetail();
  }

  function dispose(): void {
    fallbackDownloads.reset();
    actionRequestGate.invalidate();
    detailRequestGate.invalidate();
    versionUploadController.reset();
    resetVersionState();
  }

  return {
    selectedFile,
    detailDrawerOpen,
    selectedKey,
    thumbnailSrc,
    thumbnailLoading,
    versionPage,
    versionLoading,
    versionBusy,
    versionError,
    versionPreviewRevision,
    versionPreviewStatus,
    versionUploadController,
    actionKey,
    filePreviewStatus,
    downloadStatusMessage,
    failedOfficePreview,
    openFileDetail,
    closeDetail,
    clearThumbnail,
    previewFile,
    downloadFile,
    isDownloadPreparing,
    previewVersion,
    downloadVersion,
    retryOfficePreview,
    switchVersion,
    uploadVersion,
    uploadVersionForFile,
    resetForWorkspace,
    resetForProjectSwitch,
    dispose
  };
}

function modelExtensionMismatch(target: FileBrowserFile, replacement: File): string | null {
  const isModel = target.fileKind === 'MODEL'
    || /\.(?:ifc|obj|rvt|nwd|nwc|glb|gltf|fbx|stl)$/i.test(target.name.trim());
  if (!isModel) return null;
  const targetExt = target.name.trim().split('.').pop()?.toLowerCase() ?? '';
  const nextExt = replacement.name.trim().split('.').pop()?.toLowerCase() ?? '';
  if (targetExt !== nextExt) {
    return `模型版本更新必须保持相同格式（当前为 .${targetExt}，所选为 .${nextExt || '未知'}）。`;
  }
  return null;
}

function openBlankPopup(): Window | null {
  const popup = window.open('about:blank', '_blank');
  if (popup) {
    try { popup.opener = null; } catch { /* same-origin protected */ }
  }
  return popup;
}

function openSafeUrl(url: string): void {
  const popup = openBlankPopup();
  if (popup) popup.location.href = url;
  else window.location.assign(url);
}

function showPreviewLoading(popup: Window | null): void {
  if (!popup || popup.closed) return;
  try {
    popup.opener = null;
    popup.document.title = '正在加载预览';
    const notice = popup.document.createElement('p');
    notice.setAttribute('role', 'status');
    notice.style.cssText = 'font-family:system-ui,-apple-system,sans-serif;color:#475569;padding:32px;margin:0;';
    notice.textContent = '正在加载文件预览，请稍候…';
    popup.document.body.replaceChildren(notice);
  } catch {
    // Popup document may be inaccessible; caller still navigates when ready.
  }
}

function showPreviewPending(popup: Window | null): void {
  if (!popup || popup.closed) return;
  try {
    popup.opener = null;
    popup.document.title = '正在生成预览';
    const notice = popup.document.createElement('p');
    notice.setAttribute('role', 'status');
    notice.textContent = '正在生成预览，完成后将自动打开。关闭此页可停止等待。';
    popup.document.body.replaceChildren(notice);
  } catch {
    // Popup document may be inaccessible; inline status text still announces progress.
  }
}

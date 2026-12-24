import { computed, ref, shallowReactive, type Ref } from 'vue';
import { friendlyCollaborationError } from '@/api/collaboration';
import {
  createTemporaryPublication,
  issueTemporaryPublicationReviewHandoff,
  listTemporaryPublications,
  type TemporaryPublicationItem
} from '@/api/temporary-publications';
import { createTemporaryWorkspaceApi } from '@/api/temporary-workspaces';
import {
  appendViewerHandoffToken,
  resolveSafePublicViewerUrl
} from '@/components/models/temporary-publications-panel';
import { isWorkspaceSessionInvalid } from '@/lib/session';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { FileBrowserFile } from '@/types/file-manager';
import { TemporaryModelUploadPolicy } from '../upload/temporary-model-upload-policy';

export type TemporaryLightweightTarget = {
  projectId: number;
  fileId: string;
  fileName: string;
  expectedSourceRevisionId: string;
  versionLabel: string;
};

export function useTemporaryLightweight(options: {
  getWorkspace: () => ActiveCollaborationWorkspace;
  canViewModel: () => boolean;
  isActive: () => boolean;
  runWorkspaceOperation?: <T>(operation: () => Promise<T>) => Promise<T>;
  browserError: Ref<string | null>;
  statusMessage: Ref<string | null>;
  onSessionInvalid: (message: string) => void;
}) {
  const policy = shallowReactive(new TemporaryModelUploadPolicy(createTemporaryWorkspaceApi()));
  const target = ref<TemporaryLightweightTarget | null>(null);
  const submitting = ref(false);
  const errorMessage = ref<string | null>(null);
  const publications = ref<TemporaryPublicationItem[]>([]);

  let lightweightGeneration = 0;
  let publicationsGeneration = 0;
  let publicationsAbort: AbortController | null = null;

  const isTemporaryWorkspace = computed(() => policy.grantFor(options.getWorkspace()) !== null);
  const enabled = computed(() => options.canViewModel() && isTemporaryWorkspace.value);

  function grantFor(workspace: ActiveCollaborationWorkspace) {
    return policy.grantFor(workspace);
  }

  async function refreshPublications(workspace: ActiveCollaborationWorkspace): Promise<void> {
    if (!options.isActive() || options.getWorkspace() !== workspace) return;
    const generation = ++publicationsGeneration;
    publicationsAbort?.abort();
    const controller = new AbortController();
    publicationsAbort = controller;
    try {
      const list = await listTemporaryPublications(workspace.projectId, controller.signal);
      if (
        !options.isActive()
        || controller.signal.aborted
        || generation !== publicationsGeneration
        || options.getWorkspace() !== workspace
      ) return;
      publications.value = [...list.activeItems, ...list.inProgressItems, ...list.expiredItems];
    } catch {
      // Non-fatal: basic file browsing keeps working if publication list fails.
    }
  }

  async function resetAndLoadForWorkspace(workspace: ActiveCollaborationWorkspace): Promise<void> {
    ++lightweightGeneration;
    target.value = null;
    submitting.value = false;
    errorMessage.value = null;
    ++publicationsGeneration;
    publicationsAbort?.abort();
    publicationsAbort = null;
    publications.value = [];
    policy.reset();

    const error = await policy.load(workspace);
    if (!options.isActive() || options.getWorkspace() !== workspace) return;
    if (error?.code === 'AUTH_REQUIRED') {
      options.onSessionInvalid(error.message);
      return;
    }
    if (policy.grantFor(workspace)) {
      void refreshPublications(workspace);
    }
  }

  function openDialog(file: FileBrowserFile): void {
    const { fileId, revisionId } = file.access.identity;
    if (!enabled.value || !fileId || file.access.projectId !== String(options.getWorkspace().projectId)) {
      return;
    }
    if (!revisionId?.trim()) {
      options.browserError.value = '暂时无法确认文件版本，请刷新文件列表后重新发起轻量化。';
      return;
    }
    errorMessage.value = null;
    target.value = {
      projectId: options.getWorkspace().projectId,
      fileId,
      fileName: file.name,
      expectedSourceRevisionId: revisionId,
      versionLabel: Number.isSafeInteger(file.currentRevisionNumber) ? `v${file.currentRevisionNumber}` : 'v1'
    };
  }

  function closeDialog(): void {
    if (submitting.value) return;
    target.value = null;
    errorMessage.value = null;
  }

  async function submit(payload: { expiryDays: number; generateQr: boolean }): Promise<void> {
    const currentTarget = target.value;
    if (!currentTarget || submitting.value) return;
    const workspace = options.getWorkspace();
    const generation = ++lightweightGeneration;
    submitting.value = true;
    errorMessage.value = null;
    try {
      const runOp = options.runWorkspaceOperation ?? (<T>(operation: () => Promise<T>) => operation());
      await runOp(() => createTemporaryPublication(currentTarget.projectId, {
        fileId: currentTarget.fileId,
        expectedSourceRevisionId: currentTarget.expectedSourceRevisionId,
        expiryDays: payload.expiryDays,
        generateQr: payload.generateQr
      }));
      if (
        !options.isActive()
        || generation !== lightweightGeneration
        || options.getWorkspace() !== workspace
        || options.getWorkspace().projectId !== currentTarget.projectId
      ) return;
      target.value = null;
      errorMessage.value = null;
      options.browserError.value = null;
      options.statusMessage.value = `已将「${currentTarget.fileName}」加入轻量化队列（链接有效期 ${payload.expiryDays} 天），可在顶栏「队列」查看进度。`;
      if (typeof window !== 'undefined') {
        window.dispatchEvent(new CustomEvent('collab:ifc-queue-changed', {
          detail: { projectId: currentTarget.projectId }
        }));
        window.dispatchEvent(new CustomEvent('collab:open-activity-queue', {
          detail: { projectId: currentTarget.projectId }
        }));
      }
    } catch (error) {
      if (
        !options.isActive()
        || generation !== lightweightGeneration
        || options.getWorkspace() !== workspace
        || options.getWorkspace().projectId !== currentTarget.projectId
      ) return;
      const message = friendlyCollaborationError(error);
      if (isWorkspaceSessionInvalid(error)) {
        target.value = null;
        options.onSessionInvalid(message);
        return;
      }
      errorMessage.value = message;
    } finally {
      if (generation === lightweightGeneration) submitting.value = false;
    }
  }

  function openPublishedPreviewIfAvailable(file: FileBrowserFile): boolean {
    if (!isTemporaryWorkspace.value) return false;
    const { fileId, revisionId } = file.access.identity;
    if (!fileId || file.access.projectId !== String(options.getWorkspace().projectId)) return true;
    if (!revisionId?.trim()) {
      options.browserError.value = '暂时无法确认文件版本，请刷新文件列表后重试。';
      return true;
    }
    const published = publications.value.find(
      (item) => item.active && item.fileId === fileId && item.revisionId === revisionId && item.viewerUrl
    );
    if (published) {
      const resolved = resolveSafePublicViewerUrl(published.viewerUrl);
      if (resolved.ok) {
        options.browserError.value = null;
        const projectId = options.getWorkspace().projectId;
        const tab = window.open('about:blank', '_blank');
        void issueTemporaryPublicationReviewHandoff(projectId)
          .then((handoff) => appendViewerHandoffToken(resolved.url, handoff.handoffToken))
          .catch(() => resolved.url)
          .then((targetUrl) => {
            if (tab && !tab.closed) {
              try {
                tab.opener = null;
              } catch {
                // Ignore readonly opener in restricted contexts.
              }
              tab.location.replace(targetUrl);
            } else {
              window.open(targetUrl, '_blank', 'noopener,noreferrer');
            }
          });
        options.statusMessage.value = `已在新标签页打开「${file.name}」轻量化模型预览。`;
        return true;
      }
    }
    if (enabled.value) {
      openDialog(file);
      return true;
    }
    return false;
  }

  function onQueueChanged(event: Event): void {
    const detail = (event as CustomEvent<{ projectId?: number }>).detail;
    if (!isTemporaryWorkspace.value) return;
    if (!detail?.projectId || detail.projectId === options.getWorkspace().projectId) {
      void refreshPublications(options.getWorkspace());
    }
  }

  function dispose(): void {
    ++publicationsGeneration;
    publicationsAbort?.abort();
    publicationsAbort = null;
    policy.dispose();
  }

  return {
    enabled,
    target,
    submitting,
    errorMessage,
    grantFor,
    resetAndLoadForWorkspace,
    openDialog,
    closeDialog,
    submit,
    openPublishedPreviewIfAvailable,
    onQueueChanged,
    dispose
  };
}

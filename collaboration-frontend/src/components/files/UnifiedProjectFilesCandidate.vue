<template>
  <FileManagerWorkspace
    :page="controller.page"
    :query="controller.query"
    :keyword-draft="keywordDraft"
    :tree="controller.tree"
    :selected-file="selectedFile"
    :selected-key="selectedKey"
    :action-key="actionKey"
    :expanded-directory-ids="controller.expandedDirectoryIds"
    :loading-directory-ids="controller.loadingDirectoryIds"
    :can-back="controller.canBack"
    :can-forward="controller.canForward"
    :loading="controller.loading"
    :error-message="browserError"
    :directory-drawer-open="directoryDrawerOpen"
    :detail-drawer-open="detailDrawerOpen"
    @update:keyword-draft="keywordDraft = $event"
    @update:search-scope="searchScope = $event"
    @update:file-kind="fileKind = $event"
    @update:page-size="run(() => controller.setPageSize($event))"
    @search="runSearch"
    @refresh="run(() => controller.loadPage())"
    @open-directory-drawer="directoryDrawerOpen = true"
    @close-directory-drawer="directoryDrawerOpen = false"
    @close-detail="closeDetail"
    @back="run(() => controller.back())"
    @forward="run(() => controller.forward())"
    @navigate-breadcrumb="run(() => controller.navigateBreadcrumb($event))"
    @expand-directory="run(() => controller.toggleDirectory($event.directoryId))"
    @open-tree-directory="openTreeDirectory"
    @open-page-directory="openPageDirectory"
    @open-root="openRoot"
    @select-file="selectFile"
    @preview="previewFile"
    @download="downloadFile"
    @page="run(() => controller.setPage($event))"
  />
</template>

<script setup lang="ts">
import {
  computed,
  onBeforeUnmount,
  onMounted,
  ref,
  shallowReactive,
  watch
} from 'vue';

import {
  createUnifiedFileBrowserReadPort,
  issueUnifiedFileAccessTicket,
  readUnifiedFileDetail
} from '@/api/unified-file-browser-read-port';
import { friendlyCollaborationError } from '@/api/collaboration';
import { FileBrowserController } from './file-browser-controller';
import FileManagerWorkspace from './FileManagerWorkspace.vue';
import type {
  FileDirectoryNode,
  FileSearchScope
} from './file-browser-state';
import type {
  FileBrowserDirectory,
  FileBrowserFile
} from '@/types/file-manager';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import { isWorkspaceSessionInvalid } from '@/lib/session';

const props = defineProps<{
  workspace: ActiveCollaborationWorkspace;
}>();

const emit = defineEmits<{
  sessionInvalid: [message: string];
}>();

const controller = shallowReactive(
  new FileBrowserController(
    props.workspace,
    createUnifiedFileBrowserReadPort()
  )
);
const keywordDraft = ref('');
const searchScope = ref<FileSearchScope>('CURRENT');
const fileKind = ref('');
const browserError = ref<string | null>(null);
const actionKey = ref<string | null>(null);
const selectedFile = ref<FileBrowserFile | null>(null);
const directoryDrawerOpen = ref(false);
const detailDrawerOpen = ref(false);
let active = true;

const selectedKey = computed(() => {
  const fileId = selectedFile.value?.access.identity.fileId;
  return fileId ? `file:${fileId}` : null;
});

watch(
  () => [props.workspace.projectId, props.workspace.token] as const,
  ([projectId, token], previous) => {
    if (!previous || (projectId === previous[0] && token === previous[1])) {
      return;
    }
    resetSelection();
    void run(() => controller.replaceWorkspace(props.workspace));
  }
);

onMounted(() => {
  void run(() => controller.initialize());
});

onBeforeUnmount(() => {
  active = false;
  controller.invalidate();
});

function run(operation: () => Promise<void>): void {
  browserError.value = null;
  void operation().catch((error) => {
    if (!active) return;
    const message = friendlyCollaborationError(error);
    if (isWorkspaceSessionInvalid(error)) {
      emit('sessionInvalid', message);
      return;
    }
    browserError.value = message;
  });
}

function runSearch(): void {
  run(() => controller.search(
    keywordDraft.value,
    searchScope.value,
    fileKind.value
  ));
}

function openTreeDirectory(directory: FileDirectoryNode): void {
  directoryDrawerOpen.value = false;
  resetSelection();
  run(() => controller.openTreeDirectory(directory));
}

function openPageDirectory(directory: FileBrowserDirectory): void {
  resetSelection();
  run(() => controller.openDirectory(directory));
}

function openRoot(): void {
  directoryDrawerOpen.value = false;
  resetSelection();
  run(() => controller.openRoot());
}

function selectFile(file: FileBrowserFile): void {
  selectedFile.value = file;
  detailDrawerOpen.value = window.matchMedia('(max-width: 1390px)').matches;
  const fileId = file.access.identity.fileId;
  if (!fileId) return;
  void readUnifiedFileDetail(props.workspace, fileId)
    .then((detail) => {
      if (!active || selectedFile.value?.access.identity.fileId !== fileId) {
        return;
      }
      selectedFile.value = detail;
    })
    .catch((error) => {
      if (!active) return;
      const message = friendlyCollaborationError(error);
      if (isWorkspaceSessionInvalid(error)) {
        emit('sessionInvalid', message);
        return;
      }
      browserError.value = message;
    });
}

function previewFile(file: FileBrowserFile): void {
  const previewWindow = window.open('about:blank', '_blank');
  if (previewWindow) {
    previewWindow.opener = null;
  }
  void runFileAction(file, 'PREVIEW')
    .then((contentPath) => {
      if (previewWindow && !previewWindow.closed) {
        previewWindow.location.replace(contentPath);
        return;
      }
      window.open(contentPath, '_blank', 'noopener,noreferrer');
    })
    .catch(() => {
      previewWindow?.close();
    });
}

function downloadFile(file: FileBrowserFile): void {
  void runFileAction(file, 'DOWNLOAD')
    .then((contentPath) => {
      const downloadAnchor = document.createElement('a');
      downloadAnchor.href = contentPath;
      downloadAnchor.rel = 'noopener';
      downloadAnchor.download = '';
      downloadAnchor.click();
    })
    .catch(() => undefined);
}

async function runFileAction(
  file: FileBrowserFile,
  action: 'PREVIEW' | 'DOWNLOAD'
): Promise<string> {
  const fileId = file.access.identity.fileId;
  if (!fileId || actionKey.value) {
    throw new Error('file action unavailable');
  }
  browserError.value = null;
  actionKey.value = `${action.toLowerCase()}:${fileId}`;
  try {
    const ticket = await issueUnifiedFileAccessTicket(
      props.workspace,
      fileId,
      action
    );
    return ticket.contentPath;
  } catch (error) {
    if (active) {
      const message = friendlyCollaborationError(error);
      if (isWorkspaceSessionInvalid(error)) {
        emit('sessionInvalid', message);
      } else {
        browserError.value = message;
      }
    }
    throw error;
  } finally {
    actionKey.value = null;
  }
}

function closeDetail(): void {
  selectedFile.value = null;
  detailDrawerOpen.value = false;
}

function resetSelection(): void {
  closeDetail();
}
</script>

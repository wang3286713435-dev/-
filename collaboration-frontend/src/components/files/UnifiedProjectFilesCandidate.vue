<template>
  <FileManagerWorkspace
    :page="readOnlyPage"
    :query="controller.query"
    :keyword-draft="keywordDraft"
    :tree="controller.tree"
    :selected-file="readOnlySelectedFile"
    :selected-key="selectedKey"
    :action-key="null"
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
  FileBrowserFile,
  FileBrowserPage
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
const selectedFile = ref<FileBrowserFile | null>(null);
const directoryDrawerOpen = ref(false);
const detailDrawerOpen = ref(false);
let active = true;

const selectedKey = computed(() => {
  const fileId = selectedFile.value?.access.identity.fileId;
  return fileId ? `file:${fileId}` : null;
});
const readOnlyPage = computed<FileBrowserPage>(() => ({
  ...controller.page,
  files: controller.page.files.map(stripGateAContentActions)
}));
const readOnlySelectedFile = computed(() => selectedFile.value
  ? stripGateAContentActions(selectedFile.value)
  : null);

watch(
  () => props.workspace.projectId,
  (projectId, previousProjectId) => {
    if (previousProjectId === undefined || projectId === previousProjectId) return;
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
  const requestedProjectId = props.workspace.projectId;
  selectedFile.value = stripGateAContentActions(file);
  detailDrawerOpen.value = window.matchMedia('(max-width: 1390px)').matches;
  const fileId = file.access.identity.fileId;
  if (!fileId) return;
  void readUnifiedFileDetail(props.workspace, fileId)
    .then((detail) => {
      if (
        !active
        || props.workspace.projectId !== requestedProjectId
        || selectedFile.value?.access.identity.fileId !== fileId
      ) {
        return;
      }
      selectedFile.value = stripGateAContentActions(detail);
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

function stripGateAContentActions(file: FileBrowserFile): FileBrowserFile {
  return {
    ...file,
    access: {
      ...file.access,
      allowedActions: file.access.allowedActions.filter(
        (action) => action === 'VIEW'
      )
    }
  };
}

function closeDetail(): void {
  selectedFile.value = null;
  detailDrawerOpen.value = false;
}

function resetSelection(): void {
  closeDetail();
}
</script>

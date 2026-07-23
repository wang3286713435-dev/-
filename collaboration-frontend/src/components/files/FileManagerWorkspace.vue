<template>
  <section
    class="file-manager-workspace"
    :aria-busy="loading"
    aria-label="项目文件管理器"
  >
    <div
      class="file-manager-layout"
      :inert="drawerOpen ? true : undefined"
    >
      <FileDirectoryNavigator
        class="file-manager-directory-pane"
        :tree="tree"
        :active-directory-id="query.directoryId"
        :expanded-directory-ids="expandedDirectoryIds"
        :loading-directory-ids="loadingDirectoryIds"
        @expand="emit('expandDirectory', $event)"
        @open="emit('openTreeDirectory', $event)"
        @open-root="emit('openRoot')"
      />

      <section class="file-manager-content" aria-label="当前文件和目录">
        <FileBreadcrumbs
          :breadcrumbs="page.location.breadcrumbs"
          :can-back="canBack"
          :can-forward="canForward"
          @back="emit('back')"
          @forward="emit('forward')"
          @navigate="emit('navigateBreadcrumb', $event)"
        />

        <FileBrowserToolbar
          :keyword="keywordDraft"
          :search-scope="query.searchScope"
          :file-kind="query.fileKind"
          :file-kinds="page.fileKinds"
          :page-size="query.pageSize"
          :total="page.total"
          :loading="loading"
          @update:keyword="emit('update:keywordDraft', $event)"
          @update:search-scope="emit('update:searchScope', $event)"
          @update:file-kind="emit('update:fileKind', $event)"
          @update:page-size="emit('update:pageSize', $event)"
          @search="emit('search')"
          @refresh="emit('refresh')"
          @open-directories="emit('openDirectoryDrawer')"
        />

        <p v-if="errorMessage" class="file-manager-feedback" role="alert">
          {{ errorMessage }}
        </p>

        <div class="file-manager-results">
          <div v-if="loading && page.total === 0" class="file-manager-loading" role="status">
            <span v-for="index in 6" :key="index" />
            <p class="sr-only">正在读取文件目录…</p>
          </div>

          <div
            v-else-if="page.directories.length === 0 && page.files.length === 0"
            class="file-manager-empty"
            role="status"
          >
            <strong>{{ query.keyword ? '没有匹配的文件' : '当前目录为空' }}</strong>
            <p>
              {{ query.keyword
                ? '请调整搜索关键词、范围或文件类型。'
                : '这个目录暂时没有可浏览的文件或子目录。' }}
            </p>
          </div>

          <FileBrowserList
            v-else
            :directories="page.directories"
            :files="page.files"
            :selected-key="selectedKey"
            :action-key="actionKey"
            @open-directory="emit('openPageDirectory', $event)"
            @select-file="emit('selectFile', $event)"
            @preview="emit('preview', $event)"
            @download="emit('download', $event)"
          />
        </div>

        <FilePagination
          :page="page.page"
          :page-size="page.pageSize"
          :total="page.total"
          :loading="loading"
          @page="emit('page', $event)"
        />
      </section>

      <FileDetailPanel
        class="file-manager-detail-pane"
        :file="selectedFile"
        :action-key="actionKey"
        @close="emit('closeDetail')"
        @preview="emit('preview', $event)"
        @download="emit('download', $event)"
      />
    </div>

    <FileManagerDrawer
      v-if="directoryDrawerOpen"
      title="文件目录"
      panel-class="directory-drawer"
      @close="emit('closeDirectoryDrawer')"
    >
      <FileDirectoryNavigator
        :tree="tree"
        :active-directory-id="query.directoryId"
        :expanded-directory-ids="expandedDirectoryIds"
        :loading-directory-ids="loadingDirectoryIds"
        @expand="emit('expandDirectory', $event)"
        @open="emit('openTreeDirectory', $event)"
        @open-root="emit('openRoot')"
      />
    </FileManagerDrawer>

    <FileManagerDrawer
      v-else-if="detailDrawerOpen && selectedFile"
      title="文件详情"
      panel-class="detail-drawer"
      @close="emit('closeDetail')"
    >
      <FileDetailPanel
        :file="selectedFile"
        :action-key="actionKey"
        @close="emit('closeDetail')"
        @preview="emit('preview', $event)"
        @download="emit('download', $event)"
      />
    </FileManagerDrawer>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue';

import FileBreadcrumbs from './FileBreadcrumbs.vue';
import FileBrowserList from './FileBrowserList.vue';
import FileBrowserToolbar from './FileBrowserToolbar.vue';
import FileDetailPanel from './FileDetailPanel.vue';
import FileDirectoryNavigator from './FileDirectoryNavigator.vue';
import FileManagerDrawer from './FileManagerDrawer.vue';
import FilePagination from './FilePagination.vue';
import type {
  FileBrowserBreadcrumb,
  FileBrowserQuery,
  FileDirectoryNode,
  FileDirectoryTree,
  FileSearchScope
} from './file-browser-state';
import type {
  FileBrowserDirectory,
  FileBrowserFile,
  FileBrowserPage
} from '@/types/file-manager';

const props = defineProps<{
  page: FileBrowserPage;
  query: FileBrowserQuery;
  keywordDraft: string;
  tree: FileDirectoryTree;
  selectedFile: FileBrowserFile | null;
  selectedKey: string | null;
  actionKey: string | null;
  expandedDirectoryIds: string[];
  loadingDirectoryIds: string[];
  canBack: boolean;
  canForward: boolean;
  loading: boolean;
  errorMessage: string | null;
  directoryDrawerOpen: boolean;
  detailDrawerOpen: boolean;
}>();

const drawerOpen = computed(() =>
  props.directoryDrawerOpen
  || (props.detailDrawerOpen && Boolean(props.selectedFile))
);

const emit = defineEmits<{
  'update:keywordDraft': [value: string];
  'update:searchScope': [value: FileSearchScope];
  'update:fileKind': [value: string];
  'update:pageSize': [value: 25 | 50 | 100];
  search: [];
  refresh: [];
  openDirectoryDrawer: [];
  closeDirectoryDrawer: [];
  closeDetail: [];
  back: [];
  forward: [];
  navigateBreadcrumb: [breadcrumb: FileBrowserBreadcrumb];
  expandDirectory: [directory: FileDirectoryNode];
  openTreeDirectory: [directory: FileDirectoryNode];
  openPageDirectory: [directory: FileBrowserDirectory];
  openRoot: [];
  selectFile: [file: FileBrowserFile];
  preview: [file: FileBrowserFile];
  download: [file: FileBrowserFile];
  page: [page: number];
}>();
</script>

<style scoped>
.file-manager-workspace {
  background: #eef2f7;
  min-width: 0;
  overflow-x: hidden;
}

.file-manager-layout {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  display: grid;
  grid-template-columns: 240px minmax(0, 1fr) 280px;
  min-height: clamp(620px, calc(100vh - 210px), 920px);
  overflow: hidden;
}

.file-manager-content {
  display: flex;
  flex-direction: column;
  min-height: 0;
  min-width: 0;
}

.file-manager-results {
  flex: 1;
  min-height: 0;
  overflow: auto;
}

.file-manager-feedback {
  background: #fff7ed;
  border-bottom: 1px solid #fed7aa;
  color: #9a3412;
  margin: 0;
  padding: 10px 14px;
}

.file-manager-empty {
  align-content: center;
  color: var(--zy-muted);
  display: grid;
  justify-items: center;
  min-height: 300px;
  padding: 28px;
  text-align: center;
}

.file-manager-empty strong {
  color: var(--zy-navy);
  font-size: 16px;
}

.file-manager-empty p {
  line-height: 1.65;
  margin: 8px 0 0;
}

.file-manager-loading {
  display: grid;
  gap: 10px;
  padding: 18px 14px;
}

.file-manager-loading span {
  animation: file-manager-pulse 1.4s ease-in-out infinite;
  background: #e7ebf1;
  border-radius: 8px;
  height: 54px;
}

@keyframes file-manager-pulse {
  50% {
    opacity: 0.48;
  }
}

@media (prefers-reduced-motion: reduce) {
  .file-manager-loading span {
    animation: none;
  }
}

@media (max-width: 1390px) {
  .file-manager-layout {
    grid-template-columns: minmax(0, 1fr);
  }

  .file-manager-directory-pane,
  .file-manager-detail-pane {
    display: none;
  }
}

@media (max-width: 760px) {
  .file-manager-layout {
    border-left: 0;
    border-right: 0;
    min-height: calc(100dvh - 150px);
  }
}
</style>

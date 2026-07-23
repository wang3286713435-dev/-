<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="bimReady"
  >
    <section
      class="workspace-view project-files-view"
      :aria-busy="pageState === 'loading' || filesState === 'loading'"
    >
      <header class="page-heading">
        <div>
          <p class="eyebrow">当前项目</p>
          <h1>项目文件</h1>
          <p>查找、预览或下载你有权访问的项目文件。</p>
        </div>
        <div class="page-heading__actions">
          <button
            v-if="filesState === 'ready'"
            class="secondary-button"
            type="button"
            :disabled="Boolean(actionKey)"
            @click="loadProjectFiles"
          >
            刷新文件
          </button>
        </div>
      </header>

      <div
        v-if="pageState === 'loading' || filesState === 'loading'"
        class="files-skeleton"
        role="status"
        aria-live="polite"
      >
        <span v-for="index in 4" :key="index" />
        <p class="sr-only">正在读取项目文件…</p>
      </div>

      <div v-else-if="pageState === 'expired'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目会话已失效</h2>
        <p>{{ errorMessage }}</p>
        <RouterLink class="primary-button" to="/projects">返回项目大厅</RouterLink>
      </div>

      <div v-else-if="pageState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目加载失败</h2>
        <p>{{ errorMessage }}</p>
        <button class="primary-button" type="button" @click="loadWorkspace">重新加载</button>
      </div>

      <div v-else-if="filesState === 'forbidden'" class="inline-state inline-state--bordered" role="status">
        <h2>项目文件不可访问</h2>
        <p>当前角色没有查看项目文件的权限。</p>
        <RouterLink class="primary-button" :to="{ name: 'project-overview', params: { projectId } }">
          返回项目概览
        </RouterLink>
      </div>

      <div v-else-if="filesState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目文件加载失败</h2>
        <p>{{ filesError }}</p>
        <button class="primary-button" type="button" @click="loadProjectFiles">重新加载</button>
      </div>

      <template v-else-if="filesState === 'ready'">
        <UnifiedProjectFilesCandidate
          v-if="unifiedFileManagerEnabled && workspaceSession"
          :workspace="workspaceSession"
          @session-invalid="expireCurrentWorkspace(workspaceSession, $event)"
        />

        <template v-else>
        <p v-if="actionError" class="file-action-feedback file-action-feedback--error" role="alert">
          {{ actionError }}
        </p>
        <p
          v-else-if="actionMessage"
          class="file-action-feedback file-action-feedback--success"
          role="status"
          aria-live="polite"
        >
          {{ actionMessage }}
        </p>

        <FileFilters
          v-model:keyword="keyword"
          v-model:file-kind="selectedFileKind"
          :file-kinds="fileKinds"
          :result-count="filteredFiles.length"
          :total-count="files.length"
        />

        <div v-if="files.length === 0" class="files-empty-state" role="status">
          <h2>暂无项目文件</h2>
          <p>当前项目还没有可访问的文件。</p>
        </div>

        <div v-else-if="filteredFiles.length === 0" class="files-empty-state" role="status">
          <h2>没有匹配的文件</h2>
          <p>请调整文件名或文件类型筛选。</p>
          <button class="secondary-button" type="button" @click="clearFilters">清除筛选</button>
        </div>

        <FileList
          v-else
          :files="filteredFiles"
          :can-preview="canPreviewFiles"
          :can-download="canDownloadFiles"
          :action-key="actionKey"
          @preview="openPreview"
          @download="startDownload"
        />
        </template>
      </template>
    </section>
  </WorkspaceShell>

  <main v-else class="auth-page auth-page--compact">
    <section class="auth-panel inline-state" role="alert">
      <h1>项目地址无效</h1>
      <p>请返回项目大厅，重新选择一个已授权项目。</p>
      <RouterLink class="primary-button" to="/projects">返回项目大厅</RouterLink>
    </section>
  </main>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';

import { friendlyCollaborationError } from '@/api/collaboration';
import {
  createFileDownloadTicket,
  createFilePreviewTicket,
  listProjectFiles
} from '@/api/files';
import FileFilters from '@/components/files/FileFilters.vue';
import FileList from '@/components/files/FileList.vue';
import UnifiedProjectFilesCandidate from '@/components/files/UnifiedProjectFilesCandidate.vue';
import {
  collaborationAssetContentUrl,
  filterProjectFiles
} from '@/components/files/file-list';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { ApiError } from '@/lib/api';
import { hasProjectPermission } from '@/lib/project-roles';
import {
  activeProjectSessionWasReplaced,
  clearActiveProjectSession,
  isWorkspaceSessionInvalid
} from '@/lib/session';
import type { CollaborationFileSummary } from '@/types/assets';
import type { CollaborationProjectSession } from '@/types/collaboration';

type FilesPageState = 'idle' | 'loading' | 'ready' | 'forbidden' | 'error';
type FileAction = 'preview' | 'download';

const {
  projectId,
  validProjectId,
  pageState,
  workspaceSession,
  context,
  errorMessage,
  loadWorkspace
} = useProjectWorkspace();

const filesState = ref<FilesPageState>('idle');
const files = ref<CollaborationFileSummary[]>([]);
const filesError = ref('');
const actionError = ref('');
const actionMessage = ref('');
const actionKey = ref<string | null>(null);
const keyword = ref('');
const selectedFileKind = ref('');
let loadRequestId = 0;
let actionRequestId = 0;
const unifiedFileManagerEnabled = import.meta.env
  .VITE_COLLAB_UNIFIED_FILE_MANAGER === 'true';

const bimReady = computed(() => Boolean(
  context.value?.readyModels?.length || context.value?.defaultViewerJobId
));
const canViewFiles = computed(() =>
  hasProjectPermission(context.value?.permissions, 'FILE', 'VIEW')
);
const canPreviewFiles = computed(() =>
  hasProjectPermission(context.value?.permissions, 'FILE', 'PREVIEW')
);
const canDownloadFiles = computed(() =>
  hasProjectPermission(context.value?.permissions, 'FILE', 'DOWNLOAD')
);
const fileKinds = computed(() => Array.from(new Set(
  files.value.map((file) => file.fileKind.trim()).filter(Boolean)
)).sort((left, right) => left.localeCompare(right, 'zh-CN')));
const filteredFiles = computed(() => filterProjectFiles(files.value, {
  keyword: keyword.value,
  fileKind: selectedFileKind.value
}));

watch(
  () => [pageState.value, workspaceSession.value?.token, context.value?.projectId] as const,
  () => {
    if (pageState.value === 'ready') {
      if (unifiedFileManagerEnabled) {
        files.value = [];
        filesState.value = canViewFiles.value ? 'ready' : 'forbidden';
        return;
      }
      void loadProjectFiles();
      return;
    }
    files.value = [];
    filesState.value = 'idle';
  },
  { immediate: true }
);

onBeforeUnmount(() => {
  loadRequestId += 1;
  actionRequestId += 1;
});

async function loadProjectFiles(): Promise<void> {
  const session = workspaceSession.value;
  const requestedProjectId = projectId.value;
  const requestId = ++loadRequestId;
  filesError.value = '';
  actionError.value = '';
  actionMessage.value = '';
  if (!session || session.projectId !== requestedProjectId || !context.value) return;

  if (!canViewFiles.value) {
    files.value = [];
    filesState.value = 'forbidden';
    return;
  }

  filesState.value = 'loading';
  try {
    const nextFiles = await listProjectFiles(session);
    if (!isCurrentLoad(requestId, requestedProjectId)) return;
    if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
      await loadWorkspace();
      return;
    }
    files.value = nextFiles;
    filesState.value = 'ready';
  } catch (error) {
    if (!isCurrentLoad(requestId, requestedProjectId)) return;
    if (handleWorkspaceFailure(error, session)) return;
    filesError.value = friendlyCollaborationError(error);
    filesState.value = 'error';
  }
}

function isCurrentLoad(requestId: number, requestedProjectId: number): boolean {
  return requestId === loadRequestId && projectId.value === requestedProjectId;
}

function openPreview(file: CollaborationFileSummary): void {
  void requestFileAccess(file, 'preview');
}

function startDownload(file: CollaborationFileSummary): void {
  void requestFileAccess(file, 'download');
}

async function requestFileAccess(
  file: CollaborationFileSummary,
  action: FileAction
): Promise<void> {
  const session = workspaceSession.value;
  const requestedProjectId = projectId.value;
  if (!session || session.projectId !== requestedProjectId || actionKey.value) return;
  if (action === 'preview' && !canPreviewFiles.value) return;
  if (action === 'download' && !canDownloadFiles.value) return;

  const requestId = ++actionRequestId;
  actionKey.value = `${action}:${file.fileId}`;
  actionError.value = '';
  actionMessage.value = '';
  try {
    const ticket = action === 'preview'
      ? await createFilePreviewTicket(session, file.fileId)
      : await createFileDownloadTicket(session, file.fileId);
    if (requestId !== actionRequestId || projectId.value !== requestedProjectId) return;
    if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
      await loadWorkspace();
      return;
    }
    if (!ticket.handle) {
      throw new ApiError('COLLAB_RESPONSE_INVALID', '文件访问凭证无效');
    }

    const contentUrl = collaborationAssetContentUrl(ticket.handle);
    if (action === 'preview') {
      window.location.assign(contentUrl);
      return;
    }

    const downloadAnchor = document.createElement('a');
    downloadAnchor.href = contentUrl;
    downloadAnchor.hidden = true;
    downloadAnchor.rel = 'noopener';
    document.body.append(downloadAnchor);
    downloadAnchor.click();
    downloadAnchor.remove();
    actionMessage.value = `已开始下载「${file.originalName}」。`;
  } catch (error) {
    if (requestId !== actionRequestId || projectId.value !== requestedProjectId) return;
    if (handleWorkspaceFailure(error, session)) return;
    actionError.value = friendlyCollaborationError(error);
  } finally {
    if (requestId === actionRequestId) actionKey.value = null;
  }
}

function handleWorkspaceFailure(
  error: unknown,
  session: CollaborationProjectSession
): boolean {
  if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
    void loadWorkspace();
    return true;
  }
  if (!isWorkspaceSessionInvalid(error)) return false;
  expireCurrentWorkspace(session, friendlyCollaborationError(error));
  return true;
}

function expireCurrentWorkspace(
  session: CollaborationProjectSession,
  message: string
): void {
  if (activeProjectSessionWasReplaced(window.sessionStorage, session)) {
    void loadWorkspace();
    return;
  }
  clearActiveProjectSession(window.sessionStorage);
  workspaceSession.value = null;
  context.value = null;
  files.value = [];
  filesState.value = 'idle';
  errorMessage.value = message;
  pageState.value = 'expired';
}

function clearFilters(): void {
  keyword.value = '';
  selectedFileKind.value = '';
}
</script>

<style scoped>
.project-files-view {
  min-width: 0;
}

.files-skeleton {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  display: grid;
  gap: 1px;
  overflow: hidden;
}

.files-skeleton span {
  animation: files-pulse 1.2s ease-in-out infinite;
  background: #e8eef6;
  height: 70px;
}

.file-action-feedback {
  border-radius: 8px;
  font-size: 13px;
  line-height: 1.55;
  margin: 0 0 14px;
  padding: 10px 12px;
}

.file-action-feedback--error {
  background: #fff1f0;
  color: var(--zy-danger);
}

.file-action-feedback--success {
  background: #edf8f2;
  color: var(--zy-success);
}

.files-empty-state {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  padding: 36px 24px;
  text-align: center;
}

.files-empty-state h2 {
  font-size: 18px;
  margin: 0;
}

.files-empty-state p {
  color: var(--zy-muted);
  margin: 8px auto 18px;
}

@keyframes files-pulse {
  50% { opacity: 0.52; }
}

@media (max-width: 640px) {
  .files-skeleton,
  .files-empty-state {
    border-radius: 10px;
  }

  .files-empty-state {
    padding: 28px 16px;
  }

  .files-empty-state .secondary-button {
    width: 100%;
  }
}

@media (prefers-reduced-motion: reduce) {
  .files-skeleton span {
    animation: none;
  }
}
</style>

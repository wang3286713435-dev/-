<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="false"
    layout-mode="file-workspace"
  >
    <section
      class="workspace-view project-files-view"
      :aria-busy="pageState === 'loading'"
    >
      <header class="page-heading">
        <div>
          <p class="eyebrow">当前项目</p>
          <h1>项目文件</h1>
          <p>按项目目录浏览、搜索、预览和下载你有权访问的文件。</p>
        </div>
      </header>

      <div v-if="pageState === 'ready' && fileModelStatus" class="workspace-connection-status" role="status">
        <span>{{ fileModelStatus }}</span>
        <a v-if="fileModelPreviewHref" :href="fileModelPreviewHref" target="_blank" rel="noopener noreferrer">在新标签页打开模型预览</a>
      </div>

      <div v-if="renewing || renewalError" class="workspace-connection-status" role="status" aria-live="polite">
        <span>{{ renewing ? '正在核验项目访问状态，请勿重复上传。' : renewalError }}</span>
        <button v-if="!renewing" class="secondary-button" type="button" @click="renewWorkspace">重新检查项目连接</button>
      </div>

      <div
        v-if="pageState === 'loading'"
        class="files-skeleton"
        role="status"
        aria-live="polite"
      >
        <span v-for="index in 4" :key="index" />
        <p class="sr-only">正在读取项目文件…</p>
      </div>

      <div v-else-if="pageState === 'expired'" class="inline-state inline-state--bordered" role="alert">
        <h2>{{ requiresLogin ? '登录状态已失效' : '项目会话已失效' }}</h2>
        <p>{{ errorMessage }}</p>
        <div class="state-actions">
          <RouterLink
            :class="requiresLogin ? 'primary-button' : 'secondary-button'"
            :to="loginLocation"
          >重新登录</RouterLink>
          <RouterLink
            :class="requiresLogin ? 'secondary-button' : 'primary-button'"
            to="/projects"
          >返回项目大厅</RouterLink>
        </div>
      </div>

      <div v-else-if="pageState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目加载失败</h2>
        <p>{{ errorMessage }}</p>
        <button class="primary-button" type="button" @click="loadWorkspace">重新加载</button>
      </div>

      <div
        v-else-if="pageState === 'ready' && !canViewFiles"
        class="inline-state inline-state--bordered"
        role="status"
      >
        <h2>项目文件不可访问</h2>
        <p>当前角色没有查看项目文件的权限。</p>
        <RouterLink class="primary-button" :to="{ name: 'project-overview', params: { projectId } }">
          返回项目概览
        </RouterLink>
      </div>

      <UnifiedProjectFilesCandidate
        v-else-if="pageState === 'ready' && workspaceSession"
        :workspace="workspaceSession"
        :can-view-model="hasProjectPermission(context?.permissions, 'BIM', 'VIEW')"
        :can-append-versions="canAppendVersions"
        :run-workspace-operation="withWorkspaceOperation"
        :resume-upload-session-id="resumeUploadSessionId"
        :original-file-target="originalFileTarget"
        :transfer-directory-id="transferDirectoryId"
        @session-invalid="expireCurrentWorkspace($event)"
        @open-model-preview="openModelPreview"
      />

      <div v-else class="inline-state inline-state--bordered" role="alert">
        <h2>项目文件加载失败</h2>
        <p>没有取得有效的项目工作区，请重新加载。</p>
        <button class="primary-button" type="button" @click="loadWorkspace">重新加载</button>
      </div>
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
import { computed, onScopeDispose, ref, watch } from 'vue';
import { friendlyCollaborationError } from '@/api/collaboration';
import { openFileModelPreview, readFileModelPreviewStatus } from '@/api/file-model-preview';
import { ApiError } from '@/lib/api';
import { getCollaborationAuthEpoch } from '@/lib/collaboration-auth-epoch';
import { isWorkspaceSessionInvalid } from '@/lib/session';
import { activateFileBrowserIfc } from './project-files-ifc-action';
import { useRoute, useRouter } from 'vue-router';

import UnifiedProjectFilesCandidate from '@/components/files/UnifiedProjectFilesCandidate.vue';
import { useProjectTransfers } from '@/components/files/project-transfer-scope';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { hasProjectPermission } from '@/lib/project-roles';
import { parseUploadRecoverySessionId } from '@/lib/upload-recovery-navigation';

const {
  projectId,
  validProjectId,
  pageState,
  workspaceSession,
  context,
  errorMessage,
  requiresLogin,
  loginLocation,
  loadWorkspace,
  renewWorkspace,
  renewing,
  renewalError,
  withWorkspaceOperation
} = useProjectTransfers()?.authority ?? useProjectWorkspace();
const router = useRouter();
const route = useRoute();
const resumeUploadSessionId = computed(() => parseUploadRecoverySessionId(route.query.resumeUpload));
const transferDirectoryId = computed(() => typeof route.query.transferDirectory === 'string' ? route.query.transferDirectory : null);

const originalFileTarget = computed(() => {
  const { locateFile, sourceRevision } = route.query;
  if (typeof locateFile !== 'string' || !locateFile.trim() || locateFile.length > 200
    || typeof sourceRevision !== 'string' || !sourceRevision.trim() || sourceRevision.length > 200) return null;
  return { fileId: locateFile, revisionId: sourceRevision };
});

const canViewFiles = computed(() =>
  hasProjectPermission(context.value?.permissions, 'FILE', 'VIEW')
);
const canAppendVersions = computed(() => context.value?.projectId === projectId.value
  && workspaceSession.value?.projectId === projectId.value
  && hasProjectPermission(context.value?.permissions, 'FILE', 'UPLOAD_VERSION'));

async function expireCurrentWorkspace(message: string): Promise<void> {
  // Workspace expiry is not proof that the employee login has expired.
  // The composable revalidates authority and alone decides terminal cleanup.
  const recovered = await renewWorkspace();
  if (!recovered && pageState.value === 'expired' && !errorMessage.value) {
    errorMessage.value = message;
  }
}

const fileModelStatus = ref('');
const fileModelPreviewHref = ref('');
const pendingFileModels = new Map<string, symbol>();
let fileActionScope = 0;
let fileActionAnnouncement = 0;

function clearFileModelStatus(): void {
  fileActionScope += 1;
  pendingFileModels.clear();
  fileModelStatus.value = '';
  fileModelPreviewHref.value = '';
}

watch([projectId, pageState], clearFileModelStatus, { flush: 'sync' });
onScopeDispose(clearFileModelStatus);

async function openModelPreview(fileId: string, expectedSourceRevisionId: string, isReady = false): Promise<void> {
  if (!fileId || !expectedSourceRevisionId) return;
  const scopedProject = projectId.value;
  const scope = fileActionScope;
  const authEpoch = getCollaborationAuthEpoch();
  const currentWorkspace = () => {
    const workspace = workspaceSession.value;
    if (scope !== fileActionScope || authEpoch !== getCollaborationAuthEpoch()
      || pageState.value !== 'ready' || projectId.value !== scopedProject || workspace?.projectId !== scopedProject
      || context.value?.projectId !== scopedProject || !canViewFiles.value
      || !hasProjectPermission(context.value?.permissions, 'BIM', 'VIEW')) return null;
    return workspace;
  };
  const key = JSON.stringify([scope, authEpoch, scopedProject, fileId, expectedSourceRevisionId]);
  if (!currentWorkspace() || (!isReady && pendingFileModels.has(key))) return;
  const action = Symbol();
  pendingFileModels.set(key, action);
  const announcement = ++fileActionAnnouncement;
  fileModelPreviewHref.value = '';
  fileModelStatus.value = '正在核对 IFC 模型状态…';

  const stillCurrent = () => pendingFileModels.get(key) === action && Boolean(currentWorkspace());
  const currentForRequest = () => {
    const workspace = pendingFileModels.get(key) === action ? currentWorkspace() : null;
    if (!workspace || !(Date.parse(workspace.expiresAt) > Date.now())) {
      throw new ApiError('COLLAB_SESSION_STALE', '项目访问状态已变化，请重新选择模型。');
    }
    return workspace;
  };
  // Refuse any delayed network step (including CSRF recovery) once the page
  // no longer owns the same project and account context.
  const fetchInScope: typeof fetch = (...args) => {
    currentForRequest();
    return globalThis.fetch(...args);
  };
  try {
    // Keep the trusted double-click for a projected READY revision; the new tab checks its own authority.
    const outcome = isReady
      ? (() => { currentForRequest(); return { kind: 'ready' as const }; })()
      : await withWorkspaceOperation(() => {
        currentForRequest();
        return activateFileBrowserIfc({
          projectId: String(scopedProject), fileId, revisionId: expectedSourceRevisionId
        }, {
          isCurrent: stillCurrent,
          readStatus: () => readFileModelPreviewStatus(currentForRequest(), fileId, fetchInScope, { expectedSourceRevisionId }),
          submit: () => openFileModelPreview(currentForRequest(), fileId, fetchInScope, { expectedSourceRevisionId })
        });
      });
    if (!stillCurrent() || outcome.kind === 'stale') return;
    if ((outcome.kind === 'queued' || outcome.kind === 'running') && outcome.submitted) {
      window.dispatchEvent(new CustomEvent('collab:ifc-queue-changed', { detail: { projectId: scopedProject } }));
    }
    if (outcome.kind === 'ready') {
      const href = router.resolve({
        name: 'project-file-model-preview',
        params: { projectId: scopedProject, fileId },
        query: { expectedSourceRevisionId, readyOnly: '1' }
      }).href;
      // `noopener` can return null even when opening succeeds; retain the link either way.
      if (announcement === fileActionAnnouncement) {
        fileModelPreviewHref.value = href;
        fileModelStatus.value = '模型已就绪。若新标签未打开，请使用预览链接。';
      }
      window.open(href, '_blank', 'noopener,noreferrer');
      return;
    }
    if (announcement !== fileActionAnnouncement) return;
    if (outcome.kind === 'queued') {
      fileModelStatus.value = outcome.submitted ? 'IFC 已加入轻量化队列。' : '该版本已在轻量化队列中。';
    } else if (outcome.kind === 'running') {
      fileModelStatus.value = '该版本正在轻量化。';
    } else {
      fileModelStatus.value = {
        unavailable: '轻量化服务暂不可用，请稍后再试。',
        paused: '当前项目的轻量化队列暂停或未启用。',
        unsupported: '该模型不支持轻量化。',
        failed: '该版本轻量化失败，没有自动重试。',
        'not-ready': '原文件尚不可用于轻量化，请刷新后再试。',
        forbidden: '该版本暂未获得轻量化操作授权，请核对文件版本与项目权限。',
        changed: '文件版本已变化，请刷新目录后重新选择。'
      }[outcome.kind];
    }
  } catch (error) {
    if (!stillCurrent() || announcement !== fileActionAnnouncement) return;
    const message = friendlyCollaborationError(error);
    fileModelStatus.value = message;
    if (isWorkspaceSessionInvalid(error)) void expireCurrentWorkspace(message);
  } finally {
    if (pendingFileModels.get(key) === action) pendingFileModels.delete(key);
  }
}
</script>

<style scoped>
.project-files-view {
  min-width: 0;
}

.workspace-connection-status {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  padding: 10px 16px;
  color: var(--zy-muted);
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

@keyframes files-pulse {
  50% { opacity: 0.52; }
}

@media (max-width: 640px) {
  .files-skeleton {
    border-radius: 10px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .files-skeleton span {
    animation: none;
  }
}
</style>

<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { useRoute } from 'vue-router';

import {
  createCollaborationViewerSession,
  type EmployeeViewerContext
} from '@/api/bimViewerV105';
import PublicUnifiedBimViewer from '@/components/viewer/PublicUnifiedBimViewer.vue';
import SharedBimViewer from '@/components/viewer/SharedBimViewer.vue';
import {
  consumePublicPreviewToken,
  parseEmployeeViewerFragment,
  parseOpaqueRouteId,
  type EmployeeViewerBootstrap
} from '@/lib/bim-viewer-v105';
import { readProjectSession } from '@/lib/session';

type EmployeeDisplayContext = EmployeeViewerContext & {
  modelName?: string;
  versionLabel?: string;
  shareUrl?: string;
};

const route = useRoute();
const mode = ref<'public' | 'employee' | null>(null);
const publicToken = ref('');
const employee = ref<EmployeeDisplayContext | null>(null);
const errorMessage = ref('');

onMounted(() => void bootstrap());

async function bootstrap(): Promise<void> {
  const path = route.path;
  try {
    if (path === '/public/model-preview') {
      const token = consumePublicPreviewToken(window.location, window.history);
      if (!token) throw new Error('公开预览链接无效或已被浏览器清除');
      publicToken.value = token;
      mode.value = 'public';
      return;
    }
    if (path === '/viewer/mobile') {
      const bootstrap = parseEmployeeViewerFragment(window.location.hash);
      window.history.replaceState(null, '', `${window.location.pathname}${window.location.search}`);
      if (!bootstrap) throw new Error('小程序模型查看入口已失效，请返回模型详情重新打开');
      employee.value = employeeContext('mobile', bootstrap);
      mode.value = 'employee';
      return;
    }
    await bootstrapCollaboration();
  } catch (error) {
    errorMessage.value = error instanceof Error && error.message
      ? error.message
      : '模型查看入口暂时无法打开';
  }
}

async function bootstrapCollaboration(): Promise<void> {
  const projectId = positiveId(route.params.projectId);
  const modelId = parseOpaqueRouteId(route.params.modelId);
  const revisionId = parseOpaqueRouteId(route.params.revisionId);
  const projectNumber = Number(projectId);
  const workspace = readProjectSession(window.sessionStorage, projectNumber);
  if (!workspace) throw new Error('项目会话已失效，请从当前项目的模型详情重新进入');
  const session = await createCollaborationViewerSession(
    projectId, modelId, revisionId
  );
  employee.value = {
    surface: 'collaboration',
    projectId,
    sessionHandle: session.sessionHandle,
    ...optionalDisplayContext()
  };
  mode.value = 'employee';
}

function employeeContext(
  surface: 'mobile',
  bootstrap: EmployeeViewerBootstrap
): EmployeeDisplayContext {
  return {
    surface,
    projectId: bootstrap.projectId,
    sessionHandle: bootstrap.sessionHandle,
    ...(bootstrap.modelName ? { modelName: bootstrap.modelName } : {}),
    ...(bootstrap.versionLabel ? { versionLabel: bootstrap.versionLabel } : {}),
    ...(bootstrap.shareUrl ? { shareUrl: bootstrap.shareUrl } : {})
  };
}

function optionalDisplayContext(): Pick<EmployeeDisplayContext, 'modelName' | 'versionLabel' | 'shareUrl'> {
  const modelName = shortText(route.query.modelName);
  const versionLabel = shortText(route.query.versionLabel);
  const shareUrl = safeHttpsUrl(route.query.shareUrl);
  return {
    ...(modelName ? { modelName } : {}),
    ...(versionLabel ? { versionLabel } : {}),
    ...(shareUrl ? { shareUrl } : {})
  };
}

function positiveId(value: unknown): string {
  const normalized = Array.isArray(value) ? value[0] : value;
  if (typeof normalized !== 'string' || !/^[1-9]\d{0,18}$/.test(normalized)) {
    throw new Error('模型查看地址无效');
  }
  return normalized;
}

function shortText(value: unknown): string | undefined {
  const normalized = Array.isArray(value) ? value[0] : value;
  return typeof normalized === 'string' && normalized.trim().length <= 160
    ? normalized.trim() || undefined
    : undefined;
}

function safeHttpsUrl(value: unknown): string | undefined {
  const normalized = shortText(value);
  if (!normalized) return undefined;
  try {
    const url = new URL(normalized);
    return url.protocol === 'https:' && !url.username && !url.password ? url.toString() : undefined;
  } catch {
    return undefined;
  }
}

function goBack(): void {
  window.history.back();
}
</script>

<template>
  <PublicUnifiedBimViewer
    v-if="mode === 'public'"
    :public-token="publicToken"
  />
  <SharedBimViewer
    v-else-if="mode === 'employee' && employee"
    mode="employee"
    :employee="employee"
  />
  <main v-else class="viewer-entry-state" role="alert">
    <span v-if="!errorMessage" class="viewer-entry-spinner" aria-hidden="true" />
    <strong>{{ errorMessage || '正在建立安全模型会话' }}</strong>
    <p>{{ errorMessage ? '请返回模型详情重新打开。' : '入口材料兑换后会立即从地址栏清除。' }}</p>
    <button v-if="errorMessage" type="button" @click="goBack">返回上一页</button>
  </main>
</template>

<style scoped>
.viewer-entry-state { align-items: center; background: #edf3fa; color: #152033; display: flex; flex-direction: column; gap: 10px; height: 100dvh; justify-content: center; padding: 28px; text-align: center; }
.viewer-entry-state p { color: #65768c; margin: 0; }
.viewer-entry-state button { background: #0b72e7; border: 0; border-radius: 10px; color: white; margin-top: 8px; min-height: 42px; padding: 0 18px; }
.viewer-entry-spinner { animation: spin .8s linear infinite; border: 3px solid #bed5f2; border-radius: 50%; border-top-color: #0b72e7; height: 30px; width: 30px; }
@keyframes spin { to { transform: rotate(360deg); } }
</style>

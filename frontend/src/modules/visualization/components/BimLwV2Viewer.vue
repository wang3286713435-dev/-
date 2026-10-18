<template>
  <section class="bim-v2-viewer" role="region" tabindex="0" aria-label="BIM V2 轻量化模型预览">
    <header>
      <div>
        <span>V2 READY MODEL</span>
        <strong>{{ model.modelName }}</strong>
        <small>{{ model.revisionLabel }} · {{ formatCount(model.componentCount) }} 个构件</small>
      </div>
      <el-tag v-if="state === 'ready'" :type="viewerLoadReady ? 'success' : 'info'" effect="plain">
        {{ viewerLoadReady ? '模型已就绪' : 'Viewer 加载中' }}
      </el-tag>
    </header>

    <div v-if="state !== 'ready'" class="bim-v2-viewer__state" :role="state === 'error' ? 'alert' : 'status'">
      <el-icon v-if="state === 'loading'" class="is-loading"><Loading /></el-icon>
      <strong>{{ state === 'error' ? '模型暂时无法打开' : '正在建立轻量化会话' }}</strong>
      <p>{{ message }}</p>
      <el-button v-if="state === 'error'" @click="load">重试</el-button>
    </div>

    <iframe
      v-else
      class="bim-v2-viewer__frame"
      :src="viewerUrl"
      ref="viewerFrame"
      title="BIM V2 轻量化模型 Viewer"
      allow="fullscreen"
      referrerpolicy="no-referrer"
      sandbox="allow-scripts allow-same-origin"
      @load="deliverViewerBootstrap"
    />
  </section>
</template>

<script setup lang="ts">
import { Loading } from '@element-plus/icons-vue';
import type { ReadyModelSummary } from '@zhuoyu/platform-contracts';
import {
  connectViewerFrame,
  type ViewerBootstrap,
  type ViewerFrameProgressConnection,
  type ViewerProgressEvent
} from '@zhuoyu/bim-viewer-runtime/bootstrap-channel';
import { onBeforeUnmount, ref, watch } from 'vue';

import {
  buildDataHubBimLwViewerUrl,
  createDataHubBimLwViewerLaunch,
  exchangeDataHubBimLwViewerLaunch,
  fetchDataHubBimLwViewerCatalog
} from '@/modules/visualization/api/bimLwV2Viewer';

const props = defineProps<{
  projectId: string;
  model: ReadyModelSummary;
}>();

const state = ref<'loading' | 'ready' | 'error'>('loading');
const message = ref('正在确认固定版本和 8+1 轻量化产物。');
const viewerUrl = ref('');
const viewerFrame = ref<HTMLIFrameElement | null>(null);
const viewerLoadReady = ref(false);
const viewerOrigin = new URL(
  import.meta.env.VITE_BIM_VIEWER_ORIGIN || 'https://viewer.zhuoyusmart.top'
).origin;
let viewerBootstrap: ViewerBootstrap | null = null;
let viewerProgressConnection: ViewerFrameProgressConnection | null = null;
let loadGeneration = 0;

watch(
  () => [props.projectId, props.model.modelId, props.model.revisionId] as const,
  () => void load(),
  { immediate: true }
);

onBeforeUnmount(() => {
  loadGeneration += 1;
  viewerProgressConnection?.close();
  viewerProgressConnection = null;
  viewerBootstrap = null;
});

async function load(): Promise<void> {
  const generation = ++loadGeneration;
  viewerProgressConnection?.close();
  viewerProgressConnection = null;
  viewerLoadReady.value = false;
  state.value = 'loading';
  message.value = '正在确认固定版本和 8+1 轻量化产物。';
  try {
    const launch = await createDataHubBimLwViewerLaunch(
      props.projectId, props.model.modelId, props.model.revisionId
    );
    const session = await exchangeDataHubBimLwViewerLaunch(
      props.projectId, launch.launchCode
    );
    const catalog = await fetchDataHubBimLwViewerCatalog(
      props.projectId, session.sessionHandle
    );
    if (generation !== loadGeneration) return;
    const fragment = catalog.artifacts.find((item) => item.artifactCode === 'FRAGMENTS_MODEL');
    const componentIndex = catalog.artifacts.find((item) => item.artifactCode === 'COMPONENT_INDEX');
    const relations = catalog.artifacts.find((item) => item.artifactCode === 'RELATIONS');
    viewerUrl.value = buildDataHubBimLwViewerUrl(
      props.projectId,
      props.model.modelId,
      props.model.revisionId,
      session.sessionHandle,
      catalog.artifacts
    );
    if (!fragment || !componentIndex || !relations) throw new Error('轻量化产物不完整');
    viewerBootstrap = {
      surface: 'datahub',
      projectId: props.projectId,
      modelId: props.model.modelId,
      revisionId: props.model.revisionId,
      session: session.sessionHandle,
      fragment: fragment.artifactHandle,
      componentIndex: componentIndex.artifactHandle,
      relations: relations.artifactHandle
    };
    state.value = 'ready';
  } catch (error) {
    if (generation !== loadGeneration) return;
    message.value = error instanceof Error ? error.message : 'Viewer 会话建立失败';
    state.value = 'error';
  }
}

async function deliverViewerBootstrap(): Promise<void> {
  const payload = viewerBootstrap;
  const targetWindow = viewerFrame.value?.contentWindow;
  if (!payload || !targetWindow || state.value !== 'ready') return;
  const generation = loadGeneration;
  try {
    const connection = await connectViewerFrame({
      targetWindow,
      targetOrigin: viewerOrigin,
      payload,
      onProgress: (progress) => handleViewerProgress(progress, generation)
    });
    if (generation !== loadGeneration) {
      connection?.close();
      return;
    }
    viewerProgressConnection?.close();
    viewerProgressConnection = connection ?? null;
    viewerBootstrap = null;
  } catch (error) {
    viewerBootstrap = null;
    message.value = error instanceof Error ? error.message : 'Viewer 会话交接失败';
    state.value = 'error';
  }
}

function handleViewerProgress(
  progress: ViewerProgressEvent,
  generation: number
): void {
  if (generation !== loadGeneration) return;
  viewerLoadReady.value = progress.phase === 'READY';
}

function formatCount(value: number): string {
  return new Intl.NumberFormat('zh-CN').format(value);
}
</script>

<style scoped>
.bim-v2-viewer {
  background: #e8eef5;
  border: 1px solid var(--bim-line);
  border-radius: 8px;
  min-height: 560px;
  overflow: hidden;
}

.bim-v2-viewer:focus-visible { outline: 3px solid rgba(37, 99, 235, 0.35); outline-offset: 2px; }
.bim-v2-viewer > header { align-items: center; background: var(--bim-panel); display: flex; gap: 16px; justify-content: space-between; padding: 14px 18px; }
.bim-v2-viewer > header > div { display: grid; gap: 3px; min-width: 0; }
.bim-v2-viewer > header span { color: var(--bim-accent); font-size: 12px; font-weight: 700; }
.bim-v2-viewer > header strong { color: var(--bim-text); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.bim-v2-viewer > header small { color: var(--bim-muted); }
.bim-v2-viewer__state { align-items: center; color: var(--bim-text); display: flex; flex-direction: column; gap: 12px; justify-content: center; min-height: 500px; padding: 24px; text-align: center; }
.bim-v2-viewer__state p { color: var(--bim-muted); margin: 0; }
.bim-v2-viewer__frame { border: 0; display: block; height: min(76vh, 820px); min-height: 500px; width: 100%; }

@media (max-width: 640px) {
  .bim-v2-viewer { min-height: 460px; }
  .bim-v2-viewer > header { align-items: flex-start; }
  .bim-v2-viewer__frame { height: 65vh; min-height: 410px; }
}
</style>

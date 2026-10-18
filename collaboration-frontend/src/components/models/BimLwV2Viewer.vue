<template>
  <section
    class="bim-v2-viewer"
    :class="{ 'bim-v2-viewer--fullscreen': presentation === 'FULLSCREEN' }"
    role="region"
    tabindex="0"
    aria-label="BIM 轻量化模型预览"
  >
    <header v-if="presentation !== 'FULLSCREEN'">
      <div>
        <p class="eyebrow">轻量化模型</p>
        <h2>{{ title || revision?.versionLabel || '模型预览' }}</h2>
      </div>
      <span v-if="state === 'ready'" class="viewer-ready"><i />{{ viewerLoadReady ? '模型已就绪' : 'Viewer 加载中' }}</span>
    </header>

    <div v-if="state !== 'ready'" class="bim-v2-viewer__state" :role="state === 'error' ? 'alert' : 'status'">
      <div v-if="state === 'loading'" class="spinner spinner--blue" aria-hidden="true" />
      <strong>{{ state === 'error' ? '模型暂时无法打开' : '正在建立轻量化会话' }}</strong>
      <p>{{ message }}</p>
      <button v-if="state === 'error'" class="secondary-button" type="button" @click="load">重试</button>
    </div>

    <iframe
      v-else
      class="bim-v2-viewer__frame"
      :src="viewerUrl"
      ref="viewerFrame"
      title="BIM 轻量化模型 Viewer"
      allow="fullscreen"
      referrerpolicy="no-referrer"
      sandbox="allow-scripts allow-same-origin"
      @load="deliverViewerBootstrap"
    />
  </section>
</template>

<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue';
import {
  connectViewerFrame,
  type ViewerBootstrap,
  type ViewerFrameProgressConnection,
  type ViewerProgressEvent
} from '@zhuoyu/bim-viewer-runtime/bootstrap-channel';
import type { ViewerLaunch } from '@zhuoyu/platform-contracts';

import {
  createBimLwV2ViewerLaunch,
  exchangeBimLwV2ViewerLaunch,
  getBimLwV2ViewerCatalog
} from '@/api/models';
import { friendlyCollaborationError } from '@/api/collaboration';
import { exchangeViewerLaunchWithSingleRecovery } from './viewer-launch-recovery';
import type { CollaborationModelRevision } from '@/types/assets';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const props = withDefaults(defineProps<{
  workspace: ActiveCollaborationWorkspace;
  modelId?: number;
  revision?: CollaborationModelRevision;
  initialLaunch?: ViewerLaunch;
  reissueLaunch?: () => Promise<ViewerLaunch>;
  title?: string;
  presentation?: 'CARD' | 'FULLSCREEN';
}>(), {
  modelId: undefined,
  revision: undefined,
  initialLaunch: undefined,
  reissueLaunch: undefined,
  title: '',
  presentation: 'CARD'
});

const state = ref<'idle' | 'loading' | 'ready' | 'error'>('idle');
const message = ref('正在确认模型版本和轻量化产物。');
const viewerUrl = ref('');
const viewerFrame = ref<HTMLIFrameElement | null>(null);
const viewerLoadReady = ref(false);
const viewerOrigin = new URL(
  import.meta.env.VITE_BIM_VIEWER_ORIGIN || 'https://viewer.zhuoyusmart.top'
).origin;
let viewerBootstrap: ViewerBootstrap | null = null;
let viewerProgressConnection: ViewerFrameProgressConnection | null = null;
let consumedInitialLaunchCode: string | null = null;
let loadId = 0;

watch(
  () => [
    props.workspace.projectId,
    props.modelId,
    props.revision?.revisionId,
    props.initialLaunch?.launchCode
  ] as const,
  () => void load(),
  { immediate: true }
);

onBeforeUnmount(() => {
  loadId += 1;
  viewerProgressConnection?.close();
  viewerProgressConnection = null;
  viewerBootstrap = null;
});

async function load(): Promise<void> {
  const currentLoad = ++loadId;
  viewerProgressConnection?.close();
  viewerProgressConnection = null;
  viewerLoadReady.value = false;
  state.value = 'loading';
  message.value = '正在确认模型版本和轻量化产物。';
  try {
    const initialLaunch = props.initialLaunch?.launchCode !== consumedInitialLaunchCode
      ? props.initialLaunch ?? null
      : null;
    if (initialLaunch) consumedInitialLaunchCode = initialLaunch.launchCode;
    const { launch, value: session } = await exchangeViewerLaunchWithSingleRecovery({
      initialLaunch,
      issueLaunch: props.reissueLaunch ?? createLegacyViewerLaunch,
      exchange: (candidate) => exchangeBimLwV2ViewerLaunch(
        props.workspace,
        candidate.launchCode
      )
    });
    const catalog = await getBimLwV2ViewerCatalog(
      props.workspace, session.sessionHandle
    );
    if (currentLoad !== loadId) return;
    const fragment = catalog.artifacts.find(
      (artifact) => artifact.artifactCode === 'FRAGMENTS_MODEL'
    );
    const componentIndex = catalog.artifacts.find(
      (artifact) => artifact.artifactCode === 'COMPONENT_INDEX'
    );
    const relations = catalog.artifacts.find(
      (artifact) => artifact.artifactCode === 'RELATIONS'
    );
    if (!fragment || !componentIndex || !relations) {
      throw new Error('轻量化产物不完整');
    }
    viewerBootstrap = {
      surface: 'collaboration',
      projectId: String(props.workspace.projectId),
      modelId: launch.modelId,
      revisionId: launch.revisionId,
      session: session.sessionHandle,
      fragment: fragment.artifactHandle,
      componentIndex: componentIndex.artifactHandle,
      relations: relations.artifactHandle
    };
    viewerUrl.value = `${viewerOrigin}/bim-viewer.html`;
    state.value = 'ready';
  } catch (error) {
    if (currentLoad !== loadId) return;
    message.value = friendlyCollaborationError(error);
    state.value = 'error';
  }
}

function createLegacyViewerLaunch() {
  if (!props.modelId || !props.revision) {
    throw new Error('模型预览身份不完整');
  }
  return createBimLwV2ViewerLaunch(
    props.workspace,
    props.modelId,
    props.revision.revisionId
  );
}

async function deliverViewerBootstrap(): Promise<void> {
  const payload = viewerBootstrap;
  const targetWindow = viewerFrame.value?.contentWindow;
  if (!payload || !targetWindow || state.value !== 'ready') return;
  const currentLoad = loadId;
  try {
    const connection = await connectViewerFrame({
      targetWindow,
      targetOrigin: viewerOrigin,
      payload,
      onProgress: (progress) => handleViewerProgress(progress, currentLoad)
    });
    if (currentLoad !== loadId) {
      connection?.close();
      return;
    }
    viewerProgressConnection?.close();
    viewerProgressConnection = connection ?? null;
    viewerBootstrap = null;
  } catch (error) {
    viewerBootstrap = null;
    message.value = friendlyCollaborationError(error);
    state.value = 'error';
  }
}

function handleViewerProgress(
  progress: ViewerProgressEvent,
  currentLoad: number
): void {
  if (currentLoad !== loadId) return;
  viewerLoadReady.value = progress.phase === 'READY';
}
</script>

<style scoped>
.bim-v2-viewer {
  background: #e8eef5;
  border: 1px solid var(--zy-line);
  border-radius: 8px;
  margin-bottom: 18px;
  min-height: 520px;
  overflow: hidden;
}

.bim-v2-viewer:focus-visible { outline: 3px solid rgba(37, 99, 235, 0.35); outline-offset: 2px; }
.bim-v2-viewer > header { align-items: center; background: var(--zy-surface); display: flex; justify-content: space-between; padding: 16px 18px; }
.bim-v2-viewer h2 { font-size: 18px; margin: 0; }
.bim-v2-viewer__state { align-items: center; display: flex; flex-direction: column; gap: 12px; justify-content: center; min-height: 440px; padding: 24px; text-align: center; }
.bim-v2-viewer__state p { color: var(--zy-muted); margin: 0; }
.bim-v2-viewer__frame { border: 0; display: block; height: min(70vh, 760px); min-height: 480px; width: 100%; }
.bim-v2-viewer--fullscreen {
  border: 0;
  border-radius: 0;
  height: 100%;
  margin: 0;
  min-height: 0;
}
.bim-v2-viewer--fullscreen .bim-v2-viewer__state,
.bim-v2-viewer--fullscreen .bim-v2-viewer__frame {
  height: 100%;
  min-height: 0;
}
.viewer-ready { align-items: center; color: #16794a; display: inline-flex; font-size: 13px; gap: 7px; }
.viewer-ready i { background: #22a264; border-radius: 50%; height: 8px; width: 8px; }

@media (max-width: 640px) {
  .bim-v2-viewer { min-height: 430px; }
  .bim-v2-viewer__frame { height: 62vh; min-height: 390px; }
}
</style>

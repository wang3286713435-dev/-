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
      :key="frameGeneration"
      class="bim-v2-viewer__frame"
      :src="viewerUrl"
      ref="viewerFrame"
      title="BIM 轻量化模型 Viewer"
      allow="fullscreen"
      referrerpolicy="no-referrer"
      sandbox="allow-scripts allow-same-origin"
      @load="deliverViewerBootstrap"
    />
    <span
      v-if="presentation === 'FULLSCREEN' && state === 'ready' && !receiverStarted"
      class="bim-v2-viewer__opening"
      role="status"
    >正在打开模型预览…</span>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue';
import type { ViewerFrameProgressConnection, ViewerProgressEvent } from '@zhuoyu/bim-viewer-runtime/bootstrap-channel';
import type { ViewerLaunch } from '@zhuoyu/platform-contracts';

import {
  createBimLwV2ViewerLaunch,
  exchangeBimLwV2ViewerLaunch,
  getBimLwV2ViewerCatalog
} from '@/api/models';
import { friendlyCollaborationError } from '@/api/collaboration';
import { projectSingleViewerBootstrap, validateProjectSingleViewerSession } from '@/api/project-single-viewer-bootstrap';
import type { ProjectSingleViewerCapability } from '@/api/project-single-viewer-bootstrap';
import { matchesResolvedBimId } from '@/api/bim-lw-viewer-reference';
import { isLocalIntranetOrigin } from '@/api/office-upload';
import { readReleasedEmployeeViewer } from '@/lib/employee-viewer-release';
import { attestedViewerEndpoint, useProjectOverlayReceiver } from './project-overlay-receiver';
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
const viewerFrame = shallowRef<HTMLIFrameElement | null>(null);
const viewerLoadReady = ref(false);
const receiverStarted = ref(false);
const frameGeneration = ref(0);
const testReceiver = useProjectOverlayReceiver();
const useLocalLanViewer = computed(() =>
  typeof window !== 'undefined'
  && isLocalIntranetOrigin(window.location.origin)
  && !testReceiver?.value
);
const pairedReceiver = computed(() => typeof window !== 'undefined' && window.location.origin === 'https://collab.zhuoyusmart.top'
  ? readReleasedEmployeeViewer(props.workspace.projectId) : testReceiver?.value ?? null);
type Endpoint = NonNullable<ReturnType<typeof attestedViewerEndpoint>>;
type PendingViewer = { payload: ProjectSingleViewerCapability; endpoint: Endpoint | null; expiresAt: number; abort: AbortController };
let viewerBootstrap: PendingViewer | null = null;
let viewerProgressConnection: ViewerFrameProgressConnection | null = null;
let localLanPort: MessagePort | null = null;
let viewerHandoffAbort: AbortController | null = null;
let consumedInitialLaunchCode: string | null = null;
let loadId = 0;

watch(
  () => [
    props.workspace,
    props.workspace.projectId,
    props.modelId,
    props.revision?.revisionId,
    props.initialLaunch?.launchCode,
    pairedReceiver.value,
  ] as const,
  () => void load(),
  { immediate: true }
);

onBeforeUnmount(() => {
  loadId += 1;
  resetHandoff();
});

function resetHandoff() {
  viewerBootstrap = null;
  viewerHandoffAbort?.abort();
  viewerHandoffAbort = null;
  viewerProgressConnection?.close();
  viewerProgressConnection = null;
  if (localLanPort) {
    localLanPort.onmessage = null;
    localLanPort.close();
    localLanPort = null;
  }
}

function pairStillCurrent(endpoint: Endpoint) {
  const current = attestedViewerEndpoint(pairedReceiver.value);
  return current?.receiver === endpoint.receiver && current.connect === endpoint.connect
    && current.frameUrl === endpoint.frameUrl;
}

async function load(): Promise<void> {
  const currentLoad = ++loadId;
  frameGeneration.value = currentLoad;
  resetHandoff();
  viewerLoadReady.value = false;
  receiverStarted.value = false;
  state.value = 'loading';
  message.value = '正在确认模型版本和轻量化产物。';
  try {
    const lanMode = useLocalLanViewer.value;
    const endpoint = lanMode ? null : attestedViewerEndpoint(pairedReceiver.value);
    if (!lanMode && !endpoint) throw new Error('新版 Viewer 尚未接入或连接已失效，请联系项目管理员。');
    const { workspace, modelId, revision, reissueLaunch } = props;
    const fileLaunch = props.initialLaunch;
    const filePin = fileLaunch ? { ...fileLaunch, allowedActions: [...fileLaunch.allowedActions] } : undefined;
    let pin: Parameters<typeof validateProjectSingleViewerSession>[1] | undefined = filePin;
    const abort = new AbortController();
    viewerHandoffAbort = abort;
    const { signal } = abort;
    const fetcher: typeof fetch = (input, init) => globalThis.fetch(input,
      { ...init, redirect: 'error', referrerPolicy: 'no-referrer', signal });
    const requireCurrent = () => {
      if (signal.aborted || currentLoad !== loadId || (endpoint && !pairStillCurrent(endpoint))) {
        throw new Error('模型预览会话已失效，请重新打开。');
      }
    };
    const initialLaunch = filePin?.launchCode !== consumedInitialLaunchCode
      ? filePin ?? null
      : null;
    if (initialLaunch) consumedInitialLaunchCode = initialLaunch.launchCode;
    const { launch, value: session } = await exchangeViewerLaunchWithSingleRecovery({
      initialLaunch,
      issueLaunch: () => {
        requireCurrent();
        if (fileLaunch) {
          if (!reissueLaunch) throw new Error('模型预览身份不完整');
          return reissueLaunch();
        }
        if (!modelId || !revision) throw new Error('模型预览身份不完整');
        return createBimLwV2ViewerLaunch(workspace, modelId, revision.revisionId, fetcher);
      },
      exchange: async (candidate) => {
        requireCurrent();
        if (candidate.projectId !== String(workspace.projectId) || !candidate.launchCode
          || !/^[a-f0-9]{64}$/.test(candidate.artifactSetDigest)
          || (pin && (pin.modelId !== candidate.modelId || pin.revisionId !== candidate.revisionId
            || pin.artifactSetDigest !== candidate.artifactSetDigest))
          || (!filePin && (!await matchesResolvedBimId(candidate.modelId, String(modelId), 'model')
            || !await matchesResolvedBimId(candidate.revisionId, String(revision?.revisionId), 'revision')))) {
          throw new Error('模型版本已变化，请重新打开。');
        }
        requireCurrent();
        pin ??= { ...candidate, allowedActions: [...candidate.allowedActions] };
        return exchangeBimLwV2ViewerLaunch(workspace, candidate.launchCode, fetcher);
      }
    });
    requireCurrent();
    const validated = await validateProjectSingleViewerSession(String(workspace.projectId), launch, session, { pin, signal });
    requireCurrent();
    const catalogFetcher: typeof fetch = (input, init) => fetcher(input, { ...init, credentials: 'omit' });
    const catalog = await getBimLwV2ViewerCatalog(
      workspace, validated.sessionHandle, catalogFetcher
    );
    requireCurrent();
    viewerBootstrap = { payload: projectSingleViewerBootstrap(validated, catalog, signal), endpoint, expiresAt: validated.expiresAt, abort };
    viewerUrl.value = endpoint ? endpoint.frameUrl : '/public-bim-viewer.html';
    state.value = 'ready';
  } catch (error) {
    if (currentLoad !== loadId) return;
    message.value = friendlyCollaborationError(error);
    state.value = 'error';
  }
}

async function deliverViewerBootstrap(event: Event): Promise<void> {
  const pending = viewerBootstrap;
  const frame = viewerFrame.value;
  const targetWindow = frame?.contentWindow;
  if (!pending || !targetWindow || event.currentTarget !== frame || state.value !== 'ready') return;
  const currentLoad = loadId;
  // Claim the session before awaiting: the frame may fire another load event.
  viewerBootstrap = null;
  if (pending.expiresAt <= Date.now() || (pending.endpoint && !pairStillCurrent(pending.endpoint))) {
    message.value = '模型预览会话已失效，请重新打开。';
    state.value = 'error';
    return;
  }
  if (!pending.endpoint) {
    const channel = new MessageChannel();
    localLanPort = channel.port1;
    channel.port1.onmessage = (msgEvent: MessageEvent) => {
      if (currentLoad !== loadId) return;
      const data = msgEvent.data as { type?: unknown; message?: unknown } | null;
      if (data?.type === 'zhuoyu:public-viewer:ready') {
        receiverStarted.value = true;
        viewerLoadReady.value = true;
      } else if (data?.type === 'zhuoyu:public-viewer:error') {
        message.value = typeof data.message === 'string' && data.message.trim()
          ? data.message
          : '模型预览连接失败，请重试。';
        state.value = 'error';
      }
    };
    channel.port1.start();
    const origin = window.location.origin;
    targetWindow.postMessage({ type: 'zhuoyu:public-viewer:connect' }, origin, [channel.port2]);
    channel.port1.postMessage({
      employeePayload: pending.payload,
      title: props.title || props.revision?.versionLabel || '模型预览'
    });
    return;
  }
  const boundEndpoint = pending.endpoint;
  try {
    const onProgress = (progress: ViewerProgressEvent) => handleViewerProgress(progress, currentLoad);
    const { abort } = pending;
    const connection = await boundEndpoint.connect({ targetWindow, targetOrigin: boundEndpoint.origin,
      payload: pending.payload, signal: abort.signal, onProgress });
    if (currentLoad !== loadId || !pairStillCurrent(boundEndpoint)) {
      connection?.close();
      return;
    }
    viewerProgressConnection?.close();
    viewerProgressConnection = connection ?? null;
  } catch {
    if (currentLoad !== loadId) return;
    message.value = '模型预览连接失败，请重试。';
    state.value = 'error';
  }
}

function handleViewerProgress(
  progress: ViewerProgressEvent,
  currentLoad: number
): void {
  if (currentLoad !== loadId) return;
  // Even FAILED is rendered by the connected Viewer, with an in-frame retry.
  receiverStarted.value = true;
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
  position: relative;
}
.bim-v2-viewer__opening { position: absolute; top: 12px; left: 12px; pointer-events: none; padding: 6px 10px; background: var(--zy-surface); color: var(--zy-ink); border-radius: 4px; font-size: 14px; }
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

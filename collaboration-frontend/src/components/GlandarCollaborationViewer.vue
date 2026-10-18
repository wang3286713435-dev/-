<template>
  <section
    ref="shellRef"
    class="viewer-shell"
    :class="`is-${status}`"
    role="region"
    tabindex="0"
    :aria-label="viewerAccessibleName"
    :aria-busy="status === 'loading'"
  >
    <div :id="containerId" ref="containerRef" class="viewer-canvas" />

    <div v-if="status !== 'ready'" class="viewer-overlay" aria-live="polite">
      <div v-if="status === 'loading'" class="spinner" aria-hidden="true" />
      <strong>{{ status === 'loading' ? '正在加载 BIM 模型' : '模型加载失败' }}</strong>
      <p>{{ status === 'loading' ? '模型较大时可能需要稍候。' : errorMessage }}</p>
    </div>

    <div class="viewer-tools">
      <span v-if="status === 'ready'" class="viewer-ready"><i />模型已就绪</span>
      <button type="button" :disabled="status !== 'ready'" @click="toggleFullscreen">
        {{ fullscreen ? '退出全屏' : '全屏查看' }}
      </button>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';

import type { ViewerSessionBootstrap } from '@/api/collaboration';
import { validateViewerBootstrapUrls } from '@/lib/viewer-bootstrap';

type GlendaleApi = {
  Model?: {
    add?: (options: Record<string, unknown>) => void | Promise<void>;
  };
};

declare global {
  interface Window {
    GlendaleEngine?: (options: Record<string, unknown>) => Promise<GlendaleApi>;
    __zhuoyuCollabWorkerBridgeInstalled?: boolean;
    __zhuoyuCollabNativeWorker?: typeof Worker;
    __zhuoyuCollabEngineBase?: string;
  }
}

const props = defineProps<{
  bootstrap: ViewerSessionBootstrap;
  revisionId?: number;
}>();

const emit = defineEmits<{
  failed: [message: string];
}>();

const containerId = `collab-glandar-${crypto.randomUUID()}`;
const shellRef = ref<HTMLElement | null>(null);
const containerRef = ref<HTMLElement | null>(null);
const status = ref<'loading' | 'ready' | 'error'>('loading');
const errorMessage = ref('');
const fullscreen = ref(false);
let viewerApi: GlendaleApi | null = null;
let disposed = false;
const viewerIdentity = props.revisionId ?? props.bootstrap.jobId;
const viewerAccessibleName = computed(() => props.bootstrap.fileName
  ? `三维模型查看：${props.bootstrap.fileName}`
  : '三维模型查看');

onMounted(() => {
  document.addEventListener('fullscreenchange', syncFullscreen);
  void loadViewer();
});

onBeforeUnmount(() => {
  disposed = true;
  document.removeEventListener('fullscreenchange', syncFullscreen);
  viewerApi = null;
  if (containerRef.value) containerRef.value.innerHTML = '';
});

async function loadViewer() {
  status.value = 'loading';
  errorMessage.value = '';
  try {
    const urls = validateViewerBootstrapUrls(props.bootstrap, window.location.href);
    await loadEngineScript(urls.engineStaticBase);
    if (disposed) return;
    installWorkerBridge(urls.engineStaticBase);
    if (!containerRef.value || !window.GlendaleEngine) {
      throw new Error('三维引擎未正确初始化');
    }
    containerRef.value.innerHTML = '';
    const createdViewer = await window.GlendaleEngine({
      containerID: containerId,
      environmentType: 'Color',
      environmentTypeName: '',
      backgroundBlurriness: 0,
      backgroundColor: 0xeaf3ff,
      selectedColor: 0x0b5bd3,
      frameRate: false,
      logarithmicDepthBuffer: true,
      showSide: 2,
      sitePath: `${urls.engineStaticBase}/`,
      serverIp: '',
      serverPort: 0,
      useHttps: window.location.protocol === 'https:',
      modelList: [],
      renderFactor: 1,
      renderMode: 1,
      mappingMode: 3,
      secretKey: props.bootstrap.viewerTicket || ''
    });
    if (disposed) return;
    viewerApi = createdViewer;
    await viewerApi.Model?.add?.({
      url: urls.modelAccessAddress,
      tag: `collab-revision-${viewerIdentity}`,
      flyTo: true,
      flyto: true
    });
    if (disposed) return;
    status.value = 'ready';
  } catch (error) {
    if (disposed) return;
    errorMessage.value = error instanceof Error ? error.message : '无法加载三维模型';
    status.value = 'error';
    emit('failed', errorMessage.value);
  }
}

async function loadEngineScript(engineStaticBase: string): Promise<void> {
  if (window.GlendaleEngine) return;
  const source = new URL(`${engineStaticBase}/glendale.v1.umd.js`, window.location.href).href;
  let existing = document.querySelector<HTMLScriptElement>('script[data-collab-glandar-engine]');
  if (existing) {
    if (existing.src !== source) throw new Error('引擎资源地址已变更，请刷新页面');
    if (existing.dataset.engineState === 'error') {
      existing.remove();
      existing = null;
    }
  }
  if (existing) {
    await waitForScript(existing);
    return;
  }

  const script = document.createElement('script');
  script.dataset.collabGlandarEngine = 'true';
  script.src = source;
  script.async = true;
  document.head.appendChild(script);
  await waitForScript(script);
  if (!window.GlendaleEngine) throw new Error('三维引擎脚本无法使用');
}

function waitForScript(script: HTMLScriptElement): Promise<void> {
  return new Promise((resolve, reject) => {
    if (window.GlendaleEngine) {
      resolve();
      return;
    }
    if (script.dataset.engineState === 'loaded') {
      reject(new Error('三维引擎脚本无法使用'));
      return;
    }
    script.addEventListener('load', () => {
      script.dataset.engineState = 'loaded';
      resolve();
    }, { once: true });
    script.addEventListener('error', () => {
      script.dataset.engineState = 'error';
      reject(new Error('三维引擎资源加载失败'));
    }, { once: true });
  });
}

function installWorkerBridge(engineStaticBase: string) {
  window.__zhuoyuCollabEngineBase = engineStaticBase;
  if (window.__zhuoyuCollabWorkerBridgeInstalled || typeof window.Worker !== 'function') return;
  const NativeWorker = window.Worker;
  const BridgedWorker = function WorkerBridge(
    this: Worker,
    scriptURL: string | URL,
    options?: WorkerOptions
  ) {
    const text = String(scriptURL);
    const workerName = ['gleBatchTextureWorker.js', 'gleEdgesWorker.js', 'PickWorker.js', 'RaycastWorker.js']
      .find((name) => text.includes(name));
    if (!workerName) return new NativeWorker(scriptURL, options);
    const folder = text.includes('/third/worker/') ? 'third/worker' : 'worker';
    return new NativeWorker(`${window.__zhuoyuCollabEngineBase}/${folder}/${workerName}`, options);
  } as unknown as typeof Worker;
  BridgedWorker.prototype = NativeWorker.prototype;
  window.__zhuoyuCollabNativeWorker = NativeWorker;
  window.Worker = BridgedWorker;
  window.__zhuoyuCollabWorkerBridgeInstalled = true;
}

async function toggleFullscreen() {
  if (!shellRef.value) return;
  if (document.fullscreenElement) {
    await document.exitFullscreen();
  } else {
    await shellRef.value.requestFullscreen();
  }
}

function syncFullscreen() {
  fullscreen.value = document.fullscreenElement === shellRef.value;
}
</script>

<style scoped>
.viewer-shell:focus-visible {
  outline: 3px solid rgba(11, 91, 211, 0.45);
  outline-offset: 3px;
}
</style>

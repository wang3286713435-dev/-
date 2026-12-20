<script setup lang="ts">
import { onBeforeUnmount, ref, shallowRef, watch } from 'vue';
import { employeeViewerReleaseInput } from '@/lib/employee-viewer-release-input';

const CONNECT_TYPE = 'zhuoyu:public-viewer:connect';
const READY_TYPE = 'zhuoyu:public-viewer:ready';
const ERROR_TYPE = 'zhuoyu:public-viewer:error';

const props = defineProps<{
  publicToken: string;
}>();

const buildId = employeeViewerReleaseInput.buildId;
const frameRef = shallowRef<HTMLIFrameElement | null>(null);
const frameGeneration = ref(0);
const status = ref<'loading' | 'ready' | 'error'>('loading');
const errorMessage = ref('');
let activePort: MessagePort | null = null;

function closePort(): void {
  if (activePort) {
    activePort.onmessage = null;
    activePort.close();
    activePort = null;
  }
}

function sendTokenToFrame(): void {
  closePort();
  const target = frameRef.value?.contentWindow;
  if (!target || !props.publicToken) return;
  const channel = new MessageChannel();
  activePort = channel.port1;
  channel.port1.onmessage = (event: MessageEvent) => {
    const data = event.data as { type?: unknown; message?: unknown } | null;
    if (!data) return;
    if (data.type === READY_TYPE) {
      status.value = 'ready';
      errorMessage.value = '';
    } else if (data.type === ERROR_TYPE) {
      status.value = 'error';
      errorMessage.value = typeof data.message === 'string' && data.message.trim()
        ? data.message
        : '公开预览暂时无法打开，请稍后重试。';
    }
  };
  channel.port1.start();
  const origin = window.location.origin;
  target.postMessage({ type: CONNECT_TYPE }, origin, [channel.port2]);
  channel.port1.postMessage({ publicToken: props.publicToken });
}

function retry(): void {
  status.value = 'loading';
  errorMessage.value = '';
  frameGeneration.value += 1;
}

watch(
  () => props.publicToken,
  () => {
    status.value = 'loading';
    errorMessage.value = '';
    frameGeneration.value += 1;
  }
);

onBeforeUnmount(() => {
  closePort();
});
</script>

<template>
  <main class="public-unified-viewer" :data-viewer-build="buildId">
    <iframe
      :key="frameGeneration"
      ref="frameRef"
      class="public-unified-viewer__frame"
      src="/public-bim-viewer.html"
      title="卓羽 BIM 轻量化公开预览"
      allow="fullscreen"
      referrerpolicy="no-referrer"
      @load="sendTokenToFrame"
    />
    <div v-if="status === 'error'" class="public-unified-viewer__error" role="alert">
      <strong>模型暂时无法打开</strong>
      <p>{{ errorMessage }}</p>
      <button type="button" @click="retry">重试打开</button>
    </div>
  </main>
</template>

<style scoped>
.public-unified-viewer {
  height: 100dvh;
  overflow: hidden;
  position: relative;
  width: 100%;
}

.public-unified-viewer__frame {
  border: 0;
  display: block;
  height: 100%;
  width: 100%;
}

.public-unified-viewer__error {
  align-items: center;
  background: rgba(237, 243, 250, 0.94);
  color: #152033;
  display: flex;
  flex-direction: column;
  gap: 10px;
  inset: 0;
  justify-content: center;
  padding: 28px;
  position: absolute;
  text-align: center;
}

.public-unified-viewer__error p {
  color: #64748b;
  margin: 0;
}

.public-unified-viewer__error button {
  background: #0b72e7;
  border: 0;
  border-radius: 10px;
  color: #ffffff;
  cursor: pointer;
  min-height: 40px;
  padding: 0 18px;
}
</style>

<template>
  <main class="public-model-share">
    <header class="public-model-share__header">
      <div class="public-model-share__brand">
        <span aria-hidden="true" />
        <strong>卓羽智能</strong>
      </div>
      <div v-if="session" class="public-model-share__identity">
        <strong>{{ session.modelName }}</strong>
        <span>{{ session.versionLabel || '当前分享版本' }} · {{ expiryText }}</span>
      </div>
    </header>

    <section v-if="loading" class="public-model-share__state" aria-busy="true">
      <el-icon class="is-loading" aria-hidden="true"><Loading /></el-icon>
      <strong>正在打开模型</strong>
    </section>

    <section v-else-if="errorMessage" class="public-model-share__state" role="alert">
      <el-icon aria-hidden="true"><WarningFilled /></el-icon>
      <strong>{{ errorMessage }}</strong>
      <el-button type="primary" @click="loadShare">重新加载</el-button>
    </section>

    <section v-else-if="session" class="public-model-share__viewer">
      <GlandarViewerCanvas
        v-if="session.viewerType === 'GLANDAR'"
        :project-id="0"
        job-id="public-share"
        public-mode
        :public-ticket="glandarTicket"
        :file-name="session.modelName"
        :show-info="false"
        theme="light"
      />
      <NativeGltfViewerCanvas
        v-else
        :access-url="session.assetUrl"
        :file-name="session.modelName"
        :provider="nativeProvider"
        public-mode
      />
    </section>
  </main>
</template>

<script setup lang="ts">
import { Loading, WarningFilled } from '@element-plus/icons-vue';
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { useRoute } from 'vue-router';

import GlandarViewerCanvas from '@/modules/visualization/components/GlandarViewerCanvas.vue';
import NativeGltfViewerCanvas from '@/modules/visualization/components/NativeGltfViewerCanvas.vue';
import {
  exchangePublicModelShare,
  refreshPublicModelShareSession,
  type LightweightViewerTicketResponse,
  type PublicModelViewerSession
} from '@/modules/visualization/api/visualization';

const route = useRoute();
const loading = ref(true);
const errorMessage = ref('');
const session = ref<PublicModelViewerSession | null>(null);
let refreshTimer = 0;

const publicId = computed(() => String(route.params.publicId || '').trim());
const storageKey = computed(() => `zhuoyu:model-share:${publicId.value}`);
const nativeProvider = computed<'NATIVE_GLTF' | 'BLENDER'>(() =>
  session.value?.provider === 'BLENDER' ? 'BLENDER' : 'NATIVE_GLTF');
const expiryText = computed(() => {
  if (!session.value?.shareExpiresAt) return '';
  return `有效至 ${new Date(session.value.shareExpiresAt).toLocaleString('zh-CN', {
    month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit'
  })}`;
});
const glandarTicket = computed<LightweightViewerTicketResponse | null>(() => {
  const value = session.value;
  if (!value || value.viewerType !== 'GLANDAR') return null;
  return {
    projectId: 0,
    jobId: 'public-share',
    engineMode: 'GLANDAR_LEGACY',
    viewerAvailable: true,
    ticketIssued: true,
    viewerTicket: value.sessionId,
    expiresAt: value.sessionExpiresAt,
    launchUrl: value.assetUrl,
    lightweightName: value.modelName,
    modelAccessAddress: value.assetUrl,
    engineStaticBase: value.engineStaticBase,
    statusLabel: '可预览',
    blockedReason: null,
    supportedOperations: ['ROTATE', 'ZOOM', 'PICK', 'EXPLODE'],
    forbiddenOperations: ['DOWNLOAD', 'EDIT'],
    featurePickingAvailable: value.canPick,
    modelExplosionAvailable: value.canExplode,
    componentPropertyAvailable: false
  };
});

onMounted(() => {
  document.title = '模型预览 · 卓羽智能';
  void loadShare();
});

onBeforeUnmount(() => {
  if (refreshTimer) window.clearTimeout(refreshTimer);
});

async function loadShare() {
  loading.value = true;
  errorMessage.value = '';
  try {
    const secret = decodeURIComponent(window.location.hash.replace(/^#/, ''));
    if (secret) {
      session.value = await exchangePublicModelShare(publicId.value, secret);
      window.history.replaceState(window.history.state, document.title, window.location.pathname);
    } else {
      const cached = readCachedSession();
      if (!cached) throw new Error('分享链接缺少访问凭据');
      session.value = await refreshPublicModelShareSession(cached.sessionId);
    }
    sessionStorage.setItem(storageKey.value, JSON.stringify(session.value));
    scheduleRefresh();
  } catch {
    session.value = null;
    sessionStorage.removeItem(storageKey.value);
    errorMessage.value = '分享链接不可用或已失效';
  } finally {
    loading.value = false;
  }
}

function readCachedSession() {
  try {
    const value = sessionStorage.getItem(storageKey.value);
    return value ? JSON.parse(value) as PublicModelViewerSession : null;
  } catch {
    return null;
  }
}

function scheduleRefresh() {
  if (refreshTimer) window.clearTimeout(refreshTimer);
  refreshTimer = window.setTimeout(async () => {
    if (!session.value) return;
    try {
      session.value = await refreshPublicModelShareSession(session.value.sessionId);
      sessionStorage.setItem(storageKey.value, JSON.stringify(session.value));
      scheduleRefresh();
    } catch {
      session.value = null;
      errorMessage.value = '分享链接不可用或已失效';
    }
  }, 8 * 60 * 1000);
}
</script>

<style scoped>
.public-model-share {
  background: #eef3f8;
  display: grid;
  grid-template-rows: 58px minmax(0, 1fr);
  height: 100dvh;
  max-width: 100%;
  min-width: 0;
  overflow: hidden;
  width: 100%;
}

.public-model-share__header {
  align-items: center;
  background: #ffffff;
  border-bottom: 1px solid #dce4ed;
  display: flex;
  gap: 24px;
  justify-content: space-between;
  min-width: 0;
  padding: 0 20px;
}

.public-model-share__brand {
  align-items: center;
  display: flex;
  flex: 0 0 auto;
  gap: 10px;
}

.public-model-share__brand > span {
  background: #2463eb;
  border-radius: 3px 9px 3px 9px;
  display: block;
  height: 22px;
  transform: skewX(-18deg);
  width: 30px;
}

.public-model-share__brand strong,
.public-model-share__identity strong {
  color: #18243a;
  letter-spacing: 0;
}

.public-model-share__identity {
  align-items: flex-end;
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.public-model-share__identity strong,
.public-model-share__identity span {
  max-width: min(680px, 62vw);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.public-model-share__identity span {
  color: #637087;
  font-size: 12px;
}

.public-model-share__viewer {
  min-height: 0;
  min-width: 0;
  overflow: hidden;
}

.public-model-share__viewer :deep(.glandar-viewer),
.public-model-share__viewer :deep(.native-viewer) {
  border: 0;
  border-radius: 0;
  height: 100%;
  min-height: 100%;
}

.public-model-share__state {
  align-items: center;
  color: #30415d;
  display: flex;
  flex-direction: column;
  gap: 14px;
  justify-content: center;
  min-height: 0;
}

.public-model-share__state .el-icon {
  color: #2463eb;
  font-size: 30px;
}

@media (max-width: 600px) {
  .public-model-share {
    grid-template-rows: 52px minmax(0, 1fr);
  }

  .public-model-share__header {
    gap: 12px;
    padding: 0 12px;
  }

  .public-model-share__brand strong {
    display: none;
  }

  .public-model-share__identity strong,
  .public-model-share__identity span {
    max-width: calc(100vw - 72px);
  }
}
</style>

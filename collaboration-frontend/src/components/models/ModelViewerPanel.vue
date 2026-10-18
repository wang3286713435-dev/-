<template>
  <section class="model-viewer-panel" aria-labelledby="model-viewer-title">
    <header>
      <div>
        <p class="eyebrow">三维查看</p>
        <h2 id="model-viewer-title">{{ revision.versionLabel }}</h2>
      </div>
      <span>{{ revision.originalName }}</span>
    </header>

    <div v-if="revision.status !== 'READY'" class="viewer-unavailable" role="status">
      <strong>{{ revision.status === 'FAILED' ? '该版本处理失败' : '该版本正在处理' }}</strong>
      <p>当前可用版本不受影响，可在版本记录中重新选择。</p>
    </div>

    <div v-else-if="loading" class="viewer-unavailable" role="status">
      <span class="spinner spinner--blue" aria-hidden="true" />
      <strong>正在打开模型</strong>
    </div>

    <div v-else-if="errorMessage" class="viewer-unavailable viewer-unavailable--error" role="alert">
      <strong>模型暂时无法打开</strong>
      <p>{{ errorMessage }}</p>
    </div>

    <GlandarCollaborationViewer
      v-else-if="ticket"
      :bootstrap="bootstrap"
      :revision-id="revision.revisionId"
      @failed="$emit('failed', revision.revisionId, $event)"
    />

    <div v-else class="viewer-unavailable">
      <strong>选择可查看版本</strong>
      <p>点击“查看此版本”加载三维模型。</p>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue';

import GlandarCollaborationViewer from '@/components/GlandarCollaborationViewer.vue';
import type {
  CollaborationModelRevision,
  CollaborationViewerAccessTicket
} from '@/types/assets';
import type { ViewerSessionBootstrap } from '@/types/collaboration';

const props = defineProps<{
  revision: CollaborationModelRevision;
  ticket: CollaborationViewerAccessTicket | null;
  loading: boolean;
  errorMessage: string;
}>();

defineEmits<{
  failed: [revisionId: number, message: string];
}>();

const bootstrap = computed<ViewerSessionBootstrap>(() => {
  const handle = encodeURIComponent(props.ticket?.handle || 'invalid');
  return {
    handle: props.ticket?.handle || '',
    jobId: props.ticket?.viewerTaskId || 0,
    fileName: props.revision.originalName,
    modelAccessAddress: `/api/collaboration/viewer-assets/${handle}/model/root.glt`,
    engineStaticBase: `/api/collaboration/viewer-assets/${handle}/static/ThreeJsEngine`,
    expiresAt: props.ticket?.expiresAt || ''
  };
});
</script>

<style scoped>
.model-viewer-panel {
  background: #0b1727;
  border: 1px solid #203550;
  border-radius: 14px;
  color: #f5f8fc;
  min-width: 0;
  overflow: hidden;
}

.model-viewer-panel > header {
  align-items: center;
  display: flex;
  gap: 16px;
  justify-content: space-between;
  padding: 18px 20px;
}

.model-viewer-panel h2 { font-size: 20px; margin: 2px 0 0; }
.model-viewer-panel > header > span {
  color: #aebed0;
  font-size: 13px;
  max-width: 48%;
  overflow-wrap: anywhere;
  text-align: right;
}

.viewer-unavailable {
  align-content: center;
  background: #10243b;
  display: grid;
  gap: 10px;
  justify-items: center;
  min-height: 420px;
  padding: 32px;
  text-align: center;
}

.viewer-unavailable strong { font-size: 20px; }
.viewer-unavailable p { color: #b9c7d6; margin: 0; max-width: 480px; }
.viewer-unavailable--error strong { color: #ffb0b0; }

@media (max-width: 640px) {
  .model-viewer-panel { border-radius: 10px; }
  .model-viewer-panel > header { align-items: flex-start; display: grid; padding: 16px; }
  .model-viewer-panel > header > span { max-width: none; text-align: left; }
  .viewer-unavailable { min-height: 300px; padding: 24px 16px; }
}
</style>

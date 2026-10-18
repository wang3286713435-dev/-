<template>
  <section class="native-preview-page">
    <header class="native-preview-page__head">
      <div>
        <span>QUICK_3D · {{ provider }}</span>
        <h1>{{ fileName || viewerTitle }}</h1>
        <p>{{ ready ? readyLabel : '准备预览' }}</p>
      </div>
      <div class="native-preview-page__actions">
        <el-tag :type="ready ? 'success' : 'warning'" effect="plain">
          {{ ready ? readyLabel : '准备预览' }}
        </el-tag>
        <el-button class="native-preview-page__back" @click="goBack">返回文件管理</el-button>
      </div>
    </header>

    <el-alert
      v-if="contextError"
      type="error"
      show-icon
      :closable="false"
      :title="contextError"
    />

    <NativeGltfViewerCanvas
      v-else-if="contextReady"
      :access-url="accessUrl"
      :file-name="fileName"
      :provider="provider"
      @ready-change="ready = $event"
    />
    <el-skeleton v-else :rows="8" animated />
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';

import NativeGltfViewerCanvas from '@/modules/visualization/components/NativeGltfViewerCanvas.vue';
import { useAuthStore } from '@/stores/auth';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const ready = ref(false);
const contextReady = ref(false);
const contextError = ref('');

const projectId = computed(() => Number(route.query.projectId));
const fileName = computed(() => String(route.query.fileName || ''));
const provider = computed<'NATIVE_GLTF' | 'BLENDER'>(() => route.query.provider === 'BLENDER'
  ? 'BLENDER'
  : 'NATIVE_GLTF');
const viewerTitle = computed(() => provider.value === 'BLENDER' ? '快速模型预览' : '原生三维模型预览');
const readyLabel = computed(() => provider.value === 'BLENDER' ? '快速预览 / 低精度' : '原生三维预览可用');
const ticket = computed(() => String(route.query.ticket || ''));
const accessUrl = computed(() => ticket.value
  ? `/api/visualization-adapter/artifact-access/${encodeURIComponent(ticket.value)}`
  : '');

watch(projectId, () => {
  void ensureProjectContext();
}, { immediate: true });

function goBack() {
  if (!Number.isFinite(projectId.value) || projectId.value <= 0) {
    router.push({ name: 'data-steward-catalog' });
    return;
  }
  router.push({
    name: 'data-steward-asset-detail',
    params: { projectId: projectId.value },
    query: { tab: 'files' }
  });
}

async function ensureProjectContext() {
  contextReady.value = false;
  contextError.value = '';
  if (!Number.isFinite(projectId.value) || projectId.value <= 0 || !ticket.value) {
    contextError.value = '预览上下文不完整，请返回文件管理重新打开。';
    return;
  }
  try {
    if (authStore.currentProjectId !== projectId.value) {
      await authStore.changeProject(projectId.value);
    }
    contextReady.value = true;
  } catch {
    contextError.value = '当前账号无法访问该项目，请确认项目授权后重试。';
  }
}
</script>

<style scoped>
.native-preview-page {
  display: grid;
  gap: var(--zy-sp-4);
  min-width: 0;
}

.native-preview-page__head {
  align-items: flex-start;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: var(--zy-radius-base);
  display: flex;
  gap: 16px;
  justify-content: space-between;
  padding: 16px;
}

.native-preview-page__head span {
  color: var(--zy-blue-600);
  font-size: var(--zy-fs-xs);
  font-weight: var(--zy-fw-semi);
}

.native-preview-page__head h1 {
  color: var(--zy-ink);
  font-size: var(--zy-fs-2xl);
  margin: 4px 0;
  overflow-wrap: anywhere;
}

.native-preview-page__head p {
  color: var(--zy-muted);
  font-size: var(--zy-fs-sm);
  margin: 0;
}

.native-preview-page__actions {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: flex-end;
}

@media (max-width: 767px) {
  .native-preview-page {
    background: #e8eef7;
    gap: 0;
    grid-template-rows: auto minmax(0, 1fr);
    inset: 0;
    overflow: hidden;
    position: fixed;
    z-index: 100;
  }

  .native-preview-page__head {
    align-items: center;
    border: 0;
    border-bottom: 1px solid var(--zy-line);
    border-radius: 0;
    min-width: 0;
    padding: calc(8px + env(safe-area-inset-top)) 12px 8px;
  }

  .native-preview-page__head > div:first-child {
    min-width: 0;
  }

  .native-preview-page__head span,
  .native-preview-page__head p,
  .native-preview-page__actions .el-tag {
    display: none;
  }

  .native-preview-page__head h1 {
    font-size: 16px;
    margin: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .native-preview-page__actions {
    flex: 0 0 auto;
  }

  .native-preview-page__back {
    min-height: 44px;
  }
}
</style>

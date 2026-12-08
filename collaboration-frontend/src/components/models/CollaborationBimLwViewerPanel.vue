<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import type { ModelTimeline, ModelVersion, PreviewShare } from '@zhuoyu/platform-contracts';

import {
  createCollaborationPreviewShare,
  extendCollaborationPreviewShare,
  readCollaborationModelTimeline,
  revokeCollaborationPreviewShare
} from '@/api/bimViewerV105';

const props = defineProps<{
  projectId: number;
  modelId: number;
}>();

const timeline = ref<ModelTimeline | null>(null);
const selectedRevisionId = ref('');
const expiryDays = ref(7);
const busy = ref(false);
const errorMessage = ref('');
const feedback = ref('');

const selected = computed(() => timeline.value?.versions.find(
  (version) => version.revisionId === selectedRevisionId.value
) ?? null);
const canOpen = computed(() => selected.value?.readiness === 'GEOMETRY_READY'
  || selected.value?.readiness === 'INTERACTIVE_READY');
const canShare = computed(() => timeline.value?.sourceFormat.toUpperCase() === 'IFC'
  && selected.value?.readiness === 'INTERACTIVE_READY');

onMounted(() => void loadTimeline());

async function loadTimeline(): Promise<void> {
  busy.value = true;
  errorMessage.value = '';
  try {
    timeline.value = await readCollaborationModelTimeline(
      String(props.projectId), String(props.modelId)
    );
    selectedRevisionId.value = timeline.value.versions.find(
      (version) => version.currentReadyVersion
    )?.revisionId ?? timeline.value.versions[0]?.revisionId ?? '';
  } catch (error) {
    errorMessage.value = message(error, '轻量化版本时间线暂时无法读取');
  } finally {
    busy.value = false;
  }
}

async function createShare(version: ModelVersion): Promise<void> {
  await mutate(async () => {
    const share = await createCollaborationPreviewShare(
      String(props.projectId), String(props.modelId), version.revisionId,
      { expiresAt: expiryDate(expiryDays.value) }
    );
    replaceShare(version.revisionId, share);
    feedback.value = '当前固定版本的公开预览链接已创建。';
  });
}

async function extendShare(version: ModelVersion): Promise<void> {
  if (!version.share) return;
  await mutate(async () => {
    const share = await extendCollaborationPreviewShare(
      String(props.projectId), version.share!.shareId,
      { expiresAt: expiryDate(expiryDays.value) }
    );
    replaceShare(version.revisionId, share);
    feedback.value = '链接有效期已更新。';
  });
}

async function revokeShare(version: ModelVersion): Promise<void> {
  if (!version.share || !window.confirm('撤销后，已经发出的公开预览链接会立即失效。')) return;
  await mutate(async () => {
    await revokeCollaborationPreviewShare(
      String(props.projectId), version.share!.shareId
    );
    replaceShare(version.revisionId, null);
    feedback.value = '公开预览链接已撤销。';
  });
}

async function copyShare(share: PreviewShare): Promise<void> {
  try {
    await navigator.clipboard.writeText(`${timeline.value?.modelName ?? '轻量化模型'} ${share.versionLabel}\n${share.publicUrl}`);
    feedback.value = '公开预览链接已复制。';
  } catch {
    feedback.value = '浏览器未允许自动复制，请长按链接复制。';
  }
}

async function mutate(action: () => Promise<void>): Promise<void> {
  busy.value = true;
  errorMessage.value = '';
  feedback.value = '';
  try {
    await action();
  } catch (error) {
    errorMessage.value = message(error, '操作未完成，请稍后重试');
  } finally {
    busy.value = false;
  }
}

function replaceShare(revisionId: string, share: PreviewShare | null): void {
  if (!timeline.value) return;
  timeline.value = {
    ...timeline.value,
    versions: timeline.value.versions.map((version) =>
      version.revisionId === revisionId ? { ...version, share } : version
    )
  };
}

function expiryDate(days: number): string {
  return new Date(Date.now() + days * 86_400_000).toISOString();
}

function message(error: unknown, fallback: string): string {
  return error instanceof Error && error.message ? error.message : fallback;
}
</script>

<template>
  <section class="bim-lw-panel" :aria-busy="busy">
    <header>
      <div>
        <p class="eyebrow">共享轻量化 Viewer</p>
        <h2>{{ timeline?.modelName || '模型版本与公开预览' }}</h2>
        <p>项目内可打开所有几何就绪版本；公开分享首批仅支持交互就绪 IFC。</p>
      </div>
      <button v-if="errorMessage" class="secondary-button" type="button" @click="loadTimeline">重新读取</button>
    </header>

    <p v-if="errorMessage" class="panel-message panel-message--error" role="alert">{{ errorMessage }}</p>
    <p v-else-if="feedback" class="panel-message" role="status">{{ feedback }}</p>
    <p v-if="busy && !timeline" class="panel-state">正在读取完整模型版本时间线…</p>

    <template v-else-if="timeline && selected">
      <div class="version-picker" role="list" aria-label="模型版本">
        <button
          v-for="version in timeline.versions"
          :key="version.revisionId"
          type="button"
          :class="{ active: selected.revisionId === version.revisionId }"
          @click="selectedRevisionId = version.revisionId"
        >
          <strong>{{ version.versionLabel }}</strong>
          <span>{{ version.readiness === 'NOT_READY' ? '处理中' : '可查看' }}</span>
        </button>
      </div>

      <div class="viewer-action-row">
        <RouterLink
          v-if="canOpen"
          class="primary-button"
          target="_blank"
          rel="noopener noreferrer"
          :to="{
            name: 'project-model-shared-viewer',
            params: { projectId, modelId, revisionId: selected.revisionId }
          }"
        >在新标签页打开 {{ selected.versionLabel }} 模型</RouterLink>
        <span v-else>这个版本还没有可显示的轻量化几何。</span>
      </div>

      <div class="share-management">
        <div>
          <strong>公开预览</strong>
          <span>固定到 {{ selected.versionLabel }}，不会自动跳到其他版本。</span>
        </div>
        <label>
          有效期
          <select v-model.number="expiryDays" :disabled="busy">
            <option :value="1">1 天</option>
            <option :value="3">3 天</option>
            <option :value="7">7 天</option>
            <option :value="30">30 天</option>
          </select>
        </label>
        <template v-if="canShare && selected.share">
          <a :href="selected.share.publicUrl" target="_blank" rel="noopener">{{ selected.share.publicUrl }}</a>
          <div class="share-management__actions">
            <button type="button" class="secondary-button" :disabled="busy" @click="copyShare(selected.share)">复制链接</button>
            <button type="button" class="secondary-button" :disabled="busy" @click="extendShare(selected)">延期</button>
            <button type="button" class="danger-button" :disabled="busy" @click="revokeShare(selected)">撤销</button>
          </div>
        </template>
        <button
          v-else-if="canShare"
          type="button"
          class="secondary-button"
          :disabled="busy"
          @click="createShare(selected)"
        >创建 {{ selected.versionLabel }} 公开预览链接</button>
        <p v-else>仅 INTERACTIVE_READY 的 IFC 版本可创建无需账号的公开预览链接。</p>
      </div>
    </template>
  </section>
</template>

<style scoped>
.bim-lw-panel { background: rgb(255 255 255 / 76%); border: 1px solid #dbe5f0; border-radius: 18px; margin-top: 24px; padding: clamp(18px, 3vw, 28px); }
.bim-lw-panel > header { align-items: start; display: flex; gap: 16px; justify-content: space-between; }
.bim-lw-panel h2 { margin: 4px 0 6px; }
.bim-lw-panel header p:last-child { color: #66778c; margin: 0; }
.version-picker { display: flex; gap: 8px; margin-top: 18px; overflow-x: auto; padding-bottom: 4px; }
.version-picker button { background: #f7faff; border: 1px solid #cad9e9; border-radius: 12px; color: #172033; display: grid; flex: 0 0 auto; gap: 3px; min-height: 60px; min-width: 86px; padding: 9px 13px; text-align: left; }
.version-picker button.active { background: #e8f2ff; border-color: #0b72e7; color: #075ecc; }
.version-picker span { font-size: 12px; }
.viewer-action-row { align-items: center; display: flex; margin-top: 16px; min-height: 44px; }
.share-management { background: #f5f9fd; border-radius: 14px; display: grid; gap: 12px; margin-top: 14px; padding: 16px; }
.share-management > div:first-child { display: grid; }
.share-management > div:first-child span, .share-management p { color: #66778c; margin: 0; }
.share-management label { align-items: center; display: flex; gap: 10px; }
.share-management select { background: white; border: 1px solid #c8d7e7; border-radius: 9px; min-height: 38px; padding: 0 10px; }
.share-management a { color: #075ecc; overflow-wrap: anywhere; }
.share-management__actions { display: flex; flex-wrap: wrap; gap: 8px; }
.danger-button { background: #fff1f2; border: 1px solid #fecdd3; border-radius: 9px; color: #b4232d; min-height: 40px; padding: 0 14px; }
.panel-message { background: #ecfdf3; border-radius: 10px; color: #166534; margin: 14px 0 0; padding: 10px 12px; }
.panel-message--error { background: #fff1f2; color: #b4232d; }
.panel-state { color: #66778c; padding: 20px 0; text-align: center; }
@media (max-width: 640px) { .bim-lw-panel > header { display: grid; } .viewer-action-row .primary-button { width: 100%; } }
</style>

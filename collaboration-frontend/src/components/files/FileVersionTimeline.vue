<template>
  <section class="file-version-timeline" aria-labelledby="file-version-title">
    <header>
      <div>
        <h3 id="file-version-title">文件版本</h3>
        <p>历史版本保持只读；切换当前版本不会删除任何内容。</p>
      </div>
      <label v-if="canUpload" class="version-upload-button" :class="{ 'is-disabled': busy }">
        <span>{{ uploadState === 'UPLOADING' ? `上传 ${uploadProgress}%` : '上传新版本' }}</span>
        <input type="file" :disabled="busy" @change="selectUpload" />
      </label>
    </header>

    <p v-if="loading" class="version-feedback" role="status">正在读取版本记录…</p>
    <p v-if="errorMessage" class="version-feedback is-error" role="alert">
      {{ errorMessage }}
    </p>
    <ol v-if="!loading && page?.items.length" class="version-list">
      <li v-for="version in page.items" :key="version.revisionId">
        <span class="version-dot" :class="{ 'is-current': version.current }" />
        <div class="version-main">
          <div class="version-heading">
            <strong>{{ version.versionLabel || `V${version.revisionNumber}` }}</strong>
            <span v-if="version.current">当前版本</span>
            <small>{{ statusLabel(version.status) }}</small>
          </div>
          <p>{{ version.originalName }} · {{ formatFileSize(version.sizeBytes) }}</p>
          <time>{{ formatDate(version.uploadedAt) }}</time>
        </div>
        <div class="version-actions">
          <button v-if="canPreview" type="button" :disabled="!!previewRevision || !isReadableFileVersion(version.status) || !isControlledPreviewSupported(version.contentType, version.originalName)" @click="emit('previewVersion', version)">
            {{ previewRevision === version.revisionId ? '打开中…' : '预览' }}
          </button>
          <button v-if="canDownload !== false" type="button" :disabled="downloadPreparing?.(version.revisionId) || !isReadableFileVersion(version.status)" @click="emit('downloadVersion', version)">
            {{ downloadPreparing?.(version.revisionId) ? '准备中…' : '下载' }}
          </button>
          <button
            v-if="!version.current && canSwitch"
            type="button"
            :disabled="busy || !isReadableFileVersion(version.status)"
            @click="emit('switchVersion', version)"
          >设为当前</button>
        </div>
      </li>
    </ol>
    <p v-else-if="!loading && !errorMessage" class="version-feedback">暂时没有可显示的版本记录。</p>
  </section>
</template>

<script setup lang="ts">
import type {
  UnifiedFileFileVersion,
  UnifiedFileFileVersionPage
} from '@zhuoyu/platform-contracts';

import { formatFileSize, isControlledPreviewSupported } from './file-list';
import { isReadableFileVersion } from './file-version-status';

defineProps<{
  page: UnifiedFileFileVersionPage | null;
  loading: boolean;
  busy: boolean;
  canPreview: boolean;
  canDownload?: boolean;
  downloadPreparing?: (revisionId: string) => boolean;
  previewRevision?: string | null;
  canUpload: boolean;
  canSwitch: boolean;
  uploadState: string;
  uploadProgress: number;
  errorMessage: string | null;
}>();

const emit = defineEmits<{
  uploadVersion: [file: File];
  previewVersion: [version: UnifiedFileFileVersion];
  downloadVersion: [version: UnifiedFileFileVersion];
  switchVersion: [version: UnifiedFileFileVersion];
}>();

function selectUpload(event: Event): void {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = '';
  if (file) emit('uploadVersion', file);
}

function statusLabel(status: string): string {
  return ({
    READY: '可用',
    AVAILABLE: '可用',
    PROCESSING: '安全检查中',
    REJECTED: '未通过检查',
    FAILED: '处理失败'
  } as Record<string, string>)[status] ?? status;
}

function formatDate(value: string | null): string {
  if (!value) return '时间待补';
  const date = new Date(value);
  return Number.isNaN(date.getTime())
    ? '时间待补'
    : new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium', timeStyle: 'short' }).format(date);
}
</script>

<style scoped>
.file-version-timeline { border-top: 1px solid var(--zy-line); padding-top: 16px; }
.file-version-timeline > header { align-items: center; display: flex; gap: 12px; justify-content: space-between; }
.file-version-timeline h3 { font-size: 14px; margin: 0; }
.file-version-timeline header p { color: var(--zy-muted); font-size: 11px; margin: 4px 0 0; }
.version-upload-button { align-items: center; background: var(--zy-blue-soft); border: 1px solid #bfd5ff; border-radius: 8px; color: var(--zy-blue-dark); cursor: pointer; display: inline-flex; flex: 0 0 auto; font-size: 12px; font-weight: 700; justify-content: center; min-height: 44px; padding: 0 12px; }
.version-upload-button.is-disabled { cursor: not-allowed; opacity: .55; }
.version-upload-button input { height: 1px; opacity: 0; position: absolute; width: 1px; }
.version-list { list-style: none; margin: 14px 0 0; padding: 0; }
.version-list li { align-items: start; border-top: 1px solid var(--zy-line); display: grid; gap: 9px; grid-template-columns: 10px minmax(0, 1fr); padding: 13px 0; }
.version-dot { background: #cbd5e1; border-radius: 50%; height: 8px; margin-top: 7px; width: 8px; }
.version-dot.is-current { background: var(--zy-blue); box-shadow: 0 0 0 3px var(--zy-blue-soft); }
.version-main { min-width: 0; }
.version-heading { align-items: center; display: flex; flex-wrap: wrap; gap: 6px; }
.version-heading span { background: var(--zy-blue-soft); border-radius: 999px; color: var(--zy-blue-dark); font-size: 10px; padding: 3px 7px; }
.version-heading small, .version-main p, .version-main time { color: var(--zy-muted); font-size: 11px; }
.version-main p { margin: 5px 0 2px; overflow-wrap: anywhere; }
.version-actions { display: flex; flex-wrap: wrap; gap: 6px; grid-column: 2; }
.version-actions button { background: white; border: 1px solid var(--zy-line-strong); border-radius: 7px; color: var(--zy-ink); cursor: pointer; min-height: 44px; padding: 0 10px; }
.version-actions button:disabled { cursor: not-allowed; opacity: .45; }
.version-feedback { color: var(--zy-muted); font-size: 12px; margin: 14px 0 0; }
.version-feedback.is-error { color: #b42318; }
</style>

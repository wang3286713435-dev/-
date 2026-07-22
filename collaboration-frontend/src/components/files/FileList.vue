<template>
  <section class="project-file-list" aria-labelledby="project-file-list-heading">
    <h2 id="project-file-list-heading" class="sr-only">当前项目文件</h2>
    <div class="project-file-list__head" aria-hidden="true">
      <span>文件名</span>
      <span>类型</span>
      <span>大小</span>
      <span>版本状态</span>
      <span>操作</span>
    </div>

    <ul class="project-file-list__items">
      <li v-for="file in files" :key="file.fileId" class="project-file-card">
        <div class="project-file-card__identity">
          <strong>{{ file.originalName }}</strong>
          <small>{{ file.mimeType || '类型待识别' }}</small>
        </div>

        <div class="project-file-card__fact">
          <span class="project-file-card__label">类型</span>
          <span class="file-kind-badge">{{ fileKindLabel(file.fileKind) }}</span>
        </div>

        <div class="project-file-card__fact">
          <span class="project-file-card__label">大小</span>
          <span class="tabular-nums">{{ formatFileSize(file.sizeBytes) }}</span>
        </div>

        <div class="project-file-card__fact">
          <span class="project-file-card__label">版本状态</span>
          <span>{{ file.currentRevisionId ? '当前版本可用' : '存量文件' }}</span>
        </div>

        <div class="project-file-card__actions">
          <button
            v-if="canPreview && isInlinePreviewSupported(file.mimeType)"
            class="file-action-button"
            type="button"
            :disabled="Boolean(actionKey)"
            :aria-label="`预览 ${file.originalName}`"
            @click="requestPreview(file)"
          >
            {{ actionKey === `preview:${file.fileId}` ? '打开中…' : '预览' }}
          </button>
          <span
            v-else-if="canPreview && !isInlinePreviewSupported(file.mimeType)"
            class="file-preview-unavailable"
          >
            仅支持下载
          </span>
          <button
            v-if="canDownload"
            class="file-action-button"
            type="button"
            :disabled="Boolean(actionKey)"
            :aria-label="`下载 ${file.originalName}`"
            @click="requestDownload(file)"
          >
            {{ actionKey === `download:${file.fileId}` ? '准备中…' : '下载' }}
          </button>
        </div>
      </li>
    </ul>
  </section>
</template>

<script setup lang="ts">
import {
  formatFileSize,
  isInlinePreviewSupported
} from './file-list';
import type { CollaborationFileSummary } from '@/types/assets';

defineProps<{
  files: CollaborationFileSummary[];
  canPreview: boolean;
  canDownload: boolean;
  actionKey: string | null;
}>();

const emit = defineEmits<{
  preview: [file: CollaborationFileSummary];
  download: [file: CollaborationFileSummary];
}>();

function requestPreview(file: CollaborationFileSummary): void {
  emit('preview', file);
}

function requestDownload(file: CollaborationFileSummary): void {
  emit('download', file);
}

function fileKindLabel(kind: string): string {
  const labels: Record<string, string> = {
    ARCHIVE: '压缩包',
    DOCUMENT: '文档',
    DRAWING: '图纸',
    IMAGE: '图片',
    MODEL: '模型',
    OTHER: '其他'
  };
  return labels[kind.toUpperCase()] ?? kind;
}
</script>

<style scoped>
.project-file-list {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  overflow: hidden;
}

.project-file-list__head,
.project-file-card {
  align-items: center;
  display: grid;
  gap: 16px;
  grid-template-columns: minmax(220px, 1.5fr) minmax(86px, 0.48fr) minmax(82px, 0.42fr) minmax(116px, 0.55fr) minmax(142px, auto);
}

.project-file-list__head {
  background: #f1f5fa;
  color: var(--zy-muted);
  font-size: 12px;
  font-weight: 650;
  padding: 11px 18px;
}

.project-file-list__items {
  list-style: none;
  margin: 0;
  padding: 0;
}

.project-file-card {
  min-width: 0;
  padding: 16px 18px;
}

.project-file-card + .project-file-card {
  border-top: 1px solid var(--zy-line);
}

.project-file-card__identity {
  display: grid;
  min-width: 0;
}

.project-file-card__identity strong {
  color: var(--zy-ink);
  line-height: 1.45;
  overflow-wrap: anywhere;
}

.project-file-card__identity small {
  color: var(--zy-muted);
  font-size: 12px;
  line-height: 1.45;
  margin-top: 3px;
  overflow-wrap: anywhere;
}

.project-file-card__fact {
  color: var(--zy-muted);
  font-size: 13px;
  min-width: 0;
}

.project-file-card__label {
  display: none;
}

.file-kind-badge {
  background: var(--zy-blue-soft);
  border-radius: 6px;
  color: var(--zy-blue-dark);
  display: inline-flex;
  font-size: 12px;
  line-height: 1.35;
  padding: 5px 8px;
}

.project-file-card__actions {
  align-items: center;
  display: flex;
  gap: 8px;
  justify-content: flex-end;
  min-width: 0;
}

.file-action-button {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-blue-dark);
  cursor: pointer;
  font-size: 13px;
  font-weight: 650;
  min-height: 44px;
  padding: 8px 12px;
}

.file-action-button:hover:not(:disabled) {
  background: var(--zy-blue-soft);
}

.file-preview-unavailable {
  color: var(--zy-muted);
  font-size: 12px;
  line-height: 1.4;
  text-align: right;
}

@media (max-width: 760px) {
  .project-file-list {
    background: transparent;
    border: 0;
    border-radius: 0;
    overflow: visible;
  }

  .project-file-list__head {
    display: none;
  }

  .project-file-list__items {
    display: grid;
    gap: 12px;
  }

  .project-file-card {
    background: var(--zy-surface);
    border: 1px solid var(--zy-line);
    border-radius: 10px;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    padding: 16px;
  }

  .project-file-card + .project-file-card {
    border-top: 1px solid var(--zy-line);
  }

  .project-file-card__identity,
  .project-file-card__actions {
    grid-column: 1 / -1;
  }

  .project-file-card__fact {
    display: grid;
    gap: 5px;
  }

  .project-file-card__label {
    color: var(--zy-muted);
    display: block;
    font-size: 11px;
    font-weight: 650;
  }

  .project-file-card__actions {
    border-top: 1px solid var(--zy-line);
    justify-content: stretch;
    padding-top: 12px;
  }

  .file-action-button {
    flex: 1;
  }

  .file-preview-unavailable {
    align-items: center;
    display: flex;
    flex: 1;
    text-align: left;
  }
}

@media (max-width: 640px) {
  .project-file-card {
    grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  }

  .project-file-card__fact:nth-of-type(4) {
    grid-column: 1 / -1;
  }
}

@media (max-width: 390px) {
  .project-file-card__actions {
    align-items: stretch;
    flex-wrap: wrap;
  }
}
</style>

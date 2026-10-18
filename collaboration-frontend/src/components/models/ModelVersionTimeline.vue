<template>
  <section class="version-panel" aria-labelledby="model-version-title">
    <header class="version-panel__heading">
      <div>
        <p class="eyebrow">版本记录</p>
        <h2 id="model-version-title">模型版本</h2>
      </div>
      <span>{{ revisions.length }} 个版本</span>
    </header>

    <ol v-if="revisions.length" class="version-list">
      <li v-for="revision in revisions" :key="revision.revisionId">
        <button
          type="button"
          class="version-card"
          :class="{ 'is-selected': revision.revisionId === selectedRevisionId }"
          :aria-current="revision.revisionId === selectedRevisionId ? 'true' : undefined"
          @click="$emit('select', revision)"
        >
          <span class="version-card__body">
            <span class="version-card__topline">
              <strong>{{ revision.versionLabel }}</strong>
              <span class="status-chip" :class="`status-chip--${revision.status.toLowerCase()}`">
                {{ statusLabel(revision.status) }}
              </span>
            </span>
            <span class="version-card__file">{{ revision.originalName }}</span>
            <span class="version-card__meta">
              <span>{{ uploaderLabel(revision) }}</span>
              <time :datetime="revision.uploadedAt">{{ formatTime(revision.uploadedAt) }}</time>
              <span>{{ formatBytes(revision.sizeBytes) }}</span>
            </span>
            <span v-if="revision.remark" class="version-card__remark">{{ revision.remark }}</span>
            <span v-if="revision.status === 'FAILED'" class="version-card__failure">
              {{ revision.failureMessage || '模型处理失败' }}
            </span>
          </span>
        </button>
      </li>
    </ol>

    <div v-else class="version-empty" role="status">
      <h3>暂无版本记录</h3>
      <p>上传首个模型文件后，这里会保留完整版本轨迹。</p>
    </div>
  </section>
</template>

<script setup lang="ts">
import type { CollaborationModelRevision, ModelRevisionStatus } from '@/types/assets';

defineProps<{
  revisions: CollaborationModelRevision[];
  selectedRevisionId: number | null;
}>();

defineEmits<{
  select: [revision: CollaborationModelRevision];
}>();

function statusLabel(status: ModelRevisionStatus): string {
  return {
    PROCESSING: '处理中',
    READY: '可查看',
    FAILED: '处理失败'
  }[status];
}

function uploaderLabel(revision: CollaborationModelRevision): string {
  const displayName = revision.uploadedByName?.trim();
  if (displayName) return displayName;
  return revision.uploadedBy == null ? '历史导入' : '项目成员';
}

function formatTime(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '时间未记录';
  return new Intl.DateTimeFormat('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false
  }).format(date);
}

function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '未知大小';
  if (bytes < 1024) return `${bytes} B`;
  const units = ['KB', 'MB', 'GB'];
  let value = bytes / 1024;
  let unit = units[0];
  for (let index = 1; index < units.length && value >= 1024; index += 1) {
    value /= 1024;
    unit = units[index];
  }
  return `${value >= 10 ? value.toFixed(0) : value.toFixed(1)} ${unit}`;
}
</script>

<style scoped>
.version-panel {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 14px;
  padding: 22px;
}

.version-panel__heading,
.version-card__topline,
.version-card__meta {
  align-items: center;
  display: flex;
  justify-content: space-between;
}

.version-panel__heading h2 {
  font-size: 20px;
  margin: 2px 0 0;
}

.version-panel__heading > span {
  color: var(--zy-muted);
  font-size: 13px;
}

.version-list {
  display: grid;
  gap: 10px;
  list-style: none;
  margin: 20px 0 0;
  padding: 0;
}

.version-card {
  background: transparent;
  border: 1px solid transparent;
  border-radius: 10px;
  color: inherit;
  cursor: pointer;
  display: block;
  min-height: 44px;
  padding: 0;
  text-align: left;
  width: 100%;
}

.version-card:hover,
.version-card.is-selected {
  background: #f5f8fc;
  border-color: #cfdceb;
}

.version-card:focus-visible {
  outline: 3px solid rgba(11, 91, 211, 0.24);
  outline-offset: 2px;
}

.version-card__body {
  display: grid;
  gap: 7px;
  min-width: 0;
  padding: 14px;
}

.version-card__file,
.version-card__remark,
.version-card__failure {
  overflow-wrap: anywhere;
}

.version-card__file {
  color: var(--zy-ink);
  font-size: 14px;
}

.version-card__meta {
  color: var(--zy-muted);
  flex-wrap: wrap;
  font-size: 12px;
  gap: 6px 12px;
  justify-content: flex-start;
}

.version-card__remark {
  color: var(--zy-muted);
  font-size: 13px;
}

.version-card__failure {
  color: #a53131;
  font-size: 13px;
}

.status-chip {
  border-radius: 999px;
  font-size: 12px;
  padding: 4px 8px;
}

.status-chip--ready { background: #e8f7ef; color: #17633b; }
.status-chip--processing { background: #fff4d8; color: #7a5511; }
.status-chip--failed { background: #fdecec; color: #8e2929; }

.version-empty {
  color: var(--zy-muted);
  padding: 36px 8px 16px;
  text-align: center;
}

.version-empty h3 { color: var(--zy-ink); margin: 0 0 8px; }
.version-empty p { margin: 0; }

@media (max-width: 640px) {
  .version-panel {
    border-radius: 10px;
    padding: 18px 14px;
  }

  .version-card__body { padding: 13px 12px; }
  .version-card__topline { align-items: flex-start; gap: 8px; }
}
</style>

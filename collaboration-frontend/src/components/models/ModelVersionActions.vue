<template>
  <section class="version-actions" aria-labelledby="version-actions-title">
    <header>
      <div>
        <p class="eyebrow">当前选中</p>
        <h2 id="version-actions-title">{{ revision.versionLabel }}</h2>
      </div>
      <span>{{ statusLabel }}</span>
    </header>

    <p v-if="revision.remark" class="version-actions__remark">{{ revision.remark }}</p>
    <p v-if="revision.status === 'PROCESSING'" class="version-actions__notice" role="status">
      正在生成三维浏览版本，完成后即可查看。
    </p>
    <p v-if="revision.status === 'FAILED'" class="version-actions__error" role="alert">
      {{ revision.failureMessage || '模型处理失败，可重试处理。' }}
    </p>

    <div class="version-actions__buttons">
      <button
        v-if="revision.status === 'READY'"
        type="button"
        class="primary-button"
        :disabled="busy"
        @click="emit('view')"
      >
        查看此版本
      </button>
      <button
        v-if="canDownload"
        type="button"
        class="secondary-button"
        :disabled="busy"
        @click="emit('download')"
      >
        下载原文件
      </button>
      <button
        v-if="revision.status === 'FAILED' && canRetry"
        type="button"
        class="secondary-button"
        :disabled="busy"
        @click="emit('retry')"
      >
        重试处理
      </button>
    </div>

    <form class="version-note" @submit.prevent="submitNote">
      <label for="model-version-note">补充说明</label>
      <textarea
        id="model-version-note"
        v-model="note"
        maxlength="1000"
        rows="3"
        :disabled="busy"
        placeholder="记录后续说明，不修改原上传备注"
      />
      <div>
        <span
          v-if="feedback"
          :class="{ 'version-note__feedback--error': feedbackTone === 'error' }"
          :role="feedbackTone === 'error' ? 'alert' : 'status'"
        >
          {{ feedback }}
        </span>
        <button type="submit" class="secondary-button" :disabled="busy || !note.trim()">
          添加说明
        </button>
      </div>
    </form>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';

import type { CollaborationModelRevision } from '@/types/assets';

const props = defineProps<{
  revision: CollaborationModelRevision;
  canDownload: boolean;
  canRetry: boolean;
  busy: boolean;
  feedback?: string;
  feedbackTone: 'success' | 'error';
  noteSaveVersion: number;
}>();

const emit = defineEmits<{
  view: [];
  download: [];
  retry: [];
  'add-note': [content: string];
}>();

const note = ref('');
const statusLabel = computed(() => ({
  READY: '可查看',
  PROCESSING: '处理中',
  FAILED: '处理失败'
}[props.revision.status]));

watch(() => props.revision.revisionId, () => {
  note.value = '';
});

watch(() => props.noteSaveVersion, () => {
  note.value = '';
});

function submitNote(): void {
  const content = note.value.trim();
  if (!content || props.busy) return;
  emit('add-note', content);
}
</script>

<style scoped>
.version-actions {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 14px;
  display: grid;
  gap: 16px;
  padding: 22px;
}

.version-actions > header,
.version-actions__buttons,
.version-note > div {
  align-items: center;
  display: flex;
  gap: 10px;
  justify-content: space-between;
}

.version-actions h2 { font-size: 20px; margin: 2px 0 0; }
.version-actions > header > span { color: var(--zy-muted); font-size: 13px; }
.version-actions__remark,
.version-actions__notice,
.version-actions__error { margin: 0; overflow-wrap: anywhere; }
.version-actions__notice { color: #6c4d12; }
.version-actions__error { color: #982f2f; }
.version-actions__buttons { justify-content: flex-start; flex-wrap: wrap; }

.version-actions button,
.version-note textarea {
  min-height: 44px;
}

.version-note {
  border-top: 1px solid var(--zy-line);
  display: grid;
  gap: 8px;
  padding-top: 16px;
}

.version-note label { font-size: 14px; font-weight: 700; }
.version-note textarea {
  border: 1px solid #bdcad8;
  border-radius: 8px;
  color: var(--zy-ink);
  font: inherit;
  padding: 10px 12px;
  resize: vertical;
  width: 100%;
}
.version-note span { color: var(--zy-muted); font-size: 13px; }
.version-note .version-note__feedback--error { color: var(--zy-danger); }

@media (max-width: 640px) {
  .version-actions { border-radius: 10px; padding: 18px 14px; }
  .version-actions__buttons { display: grid; }
  .version-actions__buttons button,
  .version-note button { width: 100%; }
  .version-note > div { align-items: stretch; display: grid; }
}
</style>

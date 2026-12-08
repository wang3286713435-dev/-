<template>
  <section class="file-upload-recovery" :aria-labelledby="titleId" :aria-busy="formBusy">
    <header>
      <h2 :id="titleId">继续未完成上传</h2>
      <p :id="helperId">已上传的分片会保留。请重新选择原文件，系统核对后只补传缺失分片。</p>
    </header>
    <p v-if="errorMessage" :id="errorId" role="alert" class="file-upload-recovery__error">{{ errorMessage }}</p>
    <form novalidate @submit.prevent="submitRecovery">
      <fieldset :disabled="formBusy">
        <legend class="sr-only">重新选择原上传文件</legend>
        <p v-if="selectionView.blockedReason === 'UNVERIFIABLE_SOURCE'" :id="blockedId" role="status">
          原上传缺少原始校验信息，暂不能精确续传。已接收的分片会继续保留。
        </p>
        <p v-else-if="selectionView.blockedReason === 'INVALID_SCOPE'" :id="blockedId" role="status">
          原上传信息不完整，暂不能精确续传。请关闭面板后重新检查原上传记录，已接收的分片会继续保留。
        </p>
        <ul v-if="selectionView.blockedReason !== 'INVALID_SCOPE'" class="file-upload-recovery__entries">
          <li v-for="entry in entries" :key="entryKey(entry)">
            <p :id="entryDescriptionId(entry.entryOrdinal)" class="file-upload-recovery__entry-description">
              <strong>{{ entry.relativePath || entry.originalName }}</strong>
              <span>{{ formatSize(entry.sizeBytes) }}，已接收 {{ entry.receivedParts }}/{{ entry.partCount }} 个分片</span>
            </p>
            <label :for="inputId(entry.entryOrdinal)">选择原文件：{{ entry.originalName }}</label>
            <input
              :id="inputId(entry.entryOrdinal)"
              type="file"
              :disabled="!entry.verifiable"
              :aria-describedby="[helperId, entryDescriptionId(entry.entryOrdinal), !entry.verifiable ? blockedId : '', errorMessage ? errorId : ''].filter(Boolean).join(' ')"
              :aria-invalid="errorMessage ? 'true' : undefined"
              @change="pickOriginalFile(entry.entryOrdinal, $event)"
            />
            <p v-if="selectedNames.get(entry.entryOrdinal)" class="file-upload-recovery__selected">
              已选择：{{ selectedNames.get(entry.entryOrdinal) }}，尚待校验。
            </p>
          </li>
        </ul>
        <p v-if="!selectionView.blockedReason && selectionView.missingFileCount > 0" role="status">
          还需选择 {{ selectionView.missingFileCount }} 个原文件，再验证并继续上传。
        </p>
        <p v-if="formBusy" role="status">{{ statusMessage || '正在核对原文件，请稍候。' }}</p>
        <p class="file-upload-recovery__retention">暂不恢复不会取消原上传，已接收的分片会继续保留。</p>
        <div class="file-upload-recovery__actions">
          <button type="button" class="secondary-button" @click="closeRecovery">暂不恢复</button>
          <button type="submit" class="primary-button" :disabled="formBusy || !selectionView.canContinue">
            {{ formBusy ? '正在验证…' : '验证并继续上传' }}
          </button>
        </div>
      </fieldset>
    </form>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, useId, watch } from 'vue';
import { createUploadRecoverySelectionModel, type RecoveryEntryView, type RecoveryFileSelection } from './file-upload-recovery-view';

const props = defineProps<{
  sessionId: string;
  entries: RecoveryEntryView[];
  busy: boolean;
  errorMessage: string | null;
  statusMessage?: string;
}>();
const emit = defineEmits<{ continue: [selections: RecoveryFileSelection[]]; close: [] }>();

const panelId = useId();
const titleId = `${panelId}-title`;
const helperId = `${panelId}-helper`;
const blockedId = `${panelId}-blocked`;
const errorId = `${panelId}-error`;
const inputId = (ordinal: number) => `${panelId}-entry-${ordinal}-file`;
const entryDescriptionId = (ordinal: number) => `${panelId}-entry-${ordinal}-description`;
const model = createUploadRecoverySelectionModel(props.sessionId, props.entries);
const selectionRevision = ref(0);
const submitPending = ref(false);
const formBusy = computed(() => props.busy || submitPending.value);
watch(() => [props.sessionId, props.entries] as const, ([sessionId, entries]) => {
  model.replace(sessionId, entries);
  selectionRevision.value += 1;
}, { immediate: true, deep: true });
const selectionView = computed(() => {
  selectionRevision.value;
  return model.snapshot(formBusy.value);
});
const selectedNames = computed(() => new Map(selectionView.value.selections.map(value => [value.entryOrdinal, value.file.name])));

function entryKey(entry: RecoveryEntryView): string {
  return JSON.stringify([props.sessionId, entry.entryOrdinal, entry.originalName, entry.relativePath, entry.sizeBytes, entry.partCount, entry.verifiable]);
}

function pickOriginalFile(entryOrdinal: number, event: Event): void {
  if (formBusy.value) return;
  const file = (event.target as HTMLInputElement).files?.[0] ?? null;
  if (model.select(entryOrdinal, file)) selectionRevision.value += 1;
}

function submitRecovery(): void {
  if (formBusy.value) return;
  const selection = model.snapshot();
  if (!selection.canContinue) return;
  submitPending.value = true;
  emit('continue', selection.selections);
  void nextTick(() => { submitPending.value = false; });
}

function closeRecovery(): void {
  if (!formBusy.value) emit('close');
}

function formatSize(size: number): string {
  if (size < 1024) return `${size} B`;
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`;
  return `${(size / (1024 * 1024)).toFixed(2)} MB`;
}
</script>

<style scoped>
.file-upload-recovery {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  color: var(--zy-ink);
  min-width: 0;
  padding: 20px;
}

.file-upload-recovery h2 {
  font-size: 18px;
  line-height: 1.45;
  margin: 0 0 8px;
}

.file-upload-recovery p {
  font-size: 14px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}

.file-upload-recovery header p,
.file-upload-recovery__entry-description span,
.file-upload-recovery__selected,
.file-upload-recovery__retention {
  color: var(--zy-muted);
}

.file-upload-recovery fieldset {
  border: 0;
  margin: 16px 0 0;
  min-width: 0;
  padding: 0;
}

.file-upload-recovery__entries {
  list-style: none;
  margin: 0;
  padding: 0;
}

.file-upload-recovery__entries li {
  border-top: 1px solid var(--zy-line);
  display: grid;
  gap: 8px;
  min-width: 0;
  padding: 16px 0;
}

.file-upload-recovery__entry-description {
  display: grid;
  gap: 4px;
  margin: 0;
}

.file-upload-recovery label {
  font-size: 14px;
  font-weight: 650;
  overflow-wrap: anywhere;
}

.file-upload-recovery input[type="file"] {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-ink);
  min-height: 44px;
  min-width: 0;
  padding: 6px;
  width: 100%;
}

.file-upload-recovery input[type="file"]::file-selector-button {
  background: var(--zy-canvas);
  border: 1px solid var(--zy-line-strong);
  border-radius: 4px;
  color: var(--zy-ink);
  font: inherit;
  margin-inline-end: 8px;
  min-height: 30px;
  padding: 2px 8px;
}

.file-upload-recovery__selected {
  margin: 0;
}

.file-upload-recovery__error {
  color: var(--zy-danger);
}

.file-upload-recovery__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  justify-content: flex-end;
  margin-top: 16px;
}

.file-upload-recovery button {
  min-height: 44px;
}

@media (max-width: 640px) {
  .file-upload-recovery {
    padding: 16px;
  }

  .file-upload-recovery__actions button {
    flex: 1 1 180px;
  }
}
</style>

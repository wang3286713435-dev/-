<template>
  <div class="file-upload-backdrop" role="presentation" @mousedown.self="emit('close')">
    <section ref="dialogPanel" class="file-upload-dialog" role="dialog" aria-modal="true" aria-labelledby="file-upload-title" @keydown="onDialogKeydown">
      <header>
        <div>
          <span>上传到 {{ projectName ? `${projectName} / ` : '' }}{{ targetName }}</span>
          <h2 id="file-upload-title">上传文件</h2>
        </div>
        <button ref="closeButton" type="button" aria-label="关闭上传窗口" @click="emit('close')">
          <FileManagerIcon name="x" />
        </button>
      </header>

      <div class="file-upload-body">
        <div v-if="supportedModelFormats.length > 0" class="file-upload-model-hint" role="status">
          <p>本临时项目支持 {{ supportedModelFormats.join('、') }} 模型上传；IFC 模型走公司内网快速通道保存到 MinIO，暂不支持外网上传。</p>
          <p>上传完成不代表已轻量化；保存完成后可在「文件管理」中右键 IFC 模型，点击「模型轻量化」选择期限与 QR 码后自动发布。</p>
          <p v-if="supportedModelFormats.includes('OBJ')">OBJ 仅存档，暂不进行轻量化转换。</p>
        </div>
        <p v-else-if="modelUploadLoading" class="file-upload-model-hint" role="status">
          正在核验模型上传能力，普通文件可直接上传。
        </p>
        <template v-if="tasks.length === 0">
          <div
            class="file-upload-picker"
            :class="{ 'is-dragging': dropActive, 'has-selection': selectedFiles.length > 0 }"
            aria-label="文件上传区域"
            @dragenter.prevent="onDraftDragover"
            @dragover.prevent="onDraftDragover"
            @dragleave.prevent="dropActive = false"
            @drop.prevent="dropFiles"
          >
            <FileManagerIcon v-if="!selectedFiles.length" name="upload" />
            <strong v-if="!selectedFiles.length">选择文件或整个文件夹</strong>
            <p v-if="!selectedFiles.length">也可以将文件直接拖到这里。</p>
            <div>
              <label class="secondary-button">
                选择文件
                <input type="file" multiple :disabled="submissionPending || running || confirmDisabled" @change="pickFiles" />
              </label>
              <label class="secondary-button">
                选择文件夹
                <input type="file" multiple webkitdirectory :disabled="submissionPending || running || confirmDisabled" @change="pickFiles" />
              </label>
            </div>
          </div>
          <section v-if="selectedFiles.length" class="file-upload-selection" aria-labelledby="file-upload-selection-title">
            <div class="file-upload-selection-heading">
              <h3 id="file-upload-selection-title">待上传文件</h3>
              <p class="tabular-nums" aria-live="polite">{{ selectedFiles.length }} 个文件 · {{ formatFileSize(selectedSize) }}</p>
            </div>
            <ul aria-label="确认上传的文件">
              <li v-for="(file, index) in selectedFiles" :key="index">
                <div class="file-upload-selection-name">
                  <strong>{{ file.name }}</strong>
                  <small v-if="relativeDirectory(file)">{{ relativeDirectory(file) }}</small>
                  <small class="tabular-nums">{{ formatFileSize(file.size) }}</small>
                </div>
                <button
                  type="button"
                  class="file-upload-remove"
                  :disabled="submissionPending || running"
                  :aria-label="`移除 ${file.webkitRelativePath || file.name}`"
                  @click="removeSelected(index)"
                >移除</button>
              </li>
            </ul>
          </section>
        </template>

        <ul v-else class="file-upload-tasks" aria-label="上传队列">
          <li v-for="task in tasks" :key="task.key">
            <div>
              <strong>{{ task.relativePath || task.name }}</strong>
              <span>{{ taskStateLabel(task.state) }}</span>
            </div>
            <progress v-if="task.state === 'UPLOADING' || task.state === 'PAUSED'" :aria-label="`${task.name} 上传进度`" :value="task.progress" max="100">{{ task.progress }}%</progress>
            <span v-if="task.state === 'UPLOADING' || task.state === 'PAUSED'" class="tabular-nums">{{ task.progress }}%</span>
            <p v-if="task.errorMessage" role="alert">{{ task.errorMessage }}</p>
            <div v-if="task.state === 'WAITING_FOR_CONFLICT'" class="file-upload-conflict">
              <button type="button" @click="emit('resolveConflict', task.entryOrdinal!, 'OVERWRITE')">
                作为新版本覆盖
              </button>
              <button type="button" @click="emit('resolveConflict', task.entryOrdinal!, 'SKIP')">
                跳过
              </button>
            </div>
          </li>
        </ul>

        <p v-if="errorMessage" class="file-upload-error" role="alert">{{ errorMessage }}</p>
        <p v-else-if="confirmDisabled && tasks.length === 0" class="file-upload-error" role="status">当前目录暂不可上传，请返回可写目录后重试。</p>
      </div>

      <footer>
        <button v-if="running" type="button" class="secondary-button" @click="emit('pause')">暂停</button>
        <button v-else-if="paused" type="button" class="secondary-button" @click="emit('resume')">继续</button>
        <button v-if="tasks.length > 0" type="button" class="secondary-button" @click="emit('cancel')">取消上传</button>
        <button
          v-if="retryable"
          type="button"
          class="secondary-button"
          :disabled="running"
          @click="emit('retry')"
        >
          {{ confirmationNeeded ? '核对原上传' : '重试失败项' }}
        </button>
        <button
          v-if="tasks.length === 0"
          type="button"
          class="primary-button"
          :disabled="!selectedFiles.length || submissionPending || running || confirmDisabled"
          @click="confirmSelection"
        >
          {{ submissionPending || running ? '正在加入队列…' : '确认上传' }}
        </button>
        <button v-else-if="complete" type="button" class="primary-button" @click="emit('close')">关闭</button>
      </footer>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue';

import FileManagerIcon from './FileManagerIcon.vue';
import { formatFileSize } from './file-list';
import type {
  FileUploadTask,
  FileUploadTaskState
} from './upload/file-upload-controller';
import type { UnifiedFileConflictAction } from '@/api/unified-file-command-port';

const props = defineProps<{
  targetName: string;
  tasks: FileUploadTask[];
  running: boolean;
  paused: boolean;
  errorMessage: string | null;
  initialFiles?: readonly File[];
  projectName?: string;
  confirmDisabled?: boolean;
  /** Increment if the host rejects enqueueing this draft, even for the same error. */
  confirmResetKey?: number;
  modelUploadFormats?: readonly string[];
  modelUploadLoading?: boolean;
}>();

const emit = defineEmits<{
  close: [];
  start: [files: File[]];
  pause: [];
  resume: [];
  cancel: [];
  retry: [];
  resolveConflict: [entryOrdinal: number, action: UnifiedFileConflictAction];
}>();

const selectedFiles = shallowRef<File[]>(Array.from(props.initialFiles ?? []));
const selectedSize = computed(() => selectedFiles.value.reduce((bytes, file) => bytes + file.size, 0));
const submissionPending = ref(false);
const dropActive = ref(false);
const dialogPanel = ref<HTMLElement | null>(null);
const closeButton = ref<HTMLButtonElement | null>(null);
let opener: HTMLElement | null = null;

watch(() => props.initialFiles, (files) => {
  submissionPending.value = false;
  selectedFiles.value = Array.from(files ?? []);
});
watch(() => props.errorMessage, (error) => {
  if (error && !props.tasks.length) submissionPending.value = false;
});
watch(() => props.confirmResetKey, () => { submissionPending.value = false; });
onMounted(() => {
  opener = document.activeElement instanceof HTMLElement ? document.activeElement : null;
  closeButton.value?.focus({ preventScroll: true });
});
onBeforeUnmount(() => {
  const target = opener;
  queueMicrotask(() => {
    if (target?.isConnected) target.focus({ preventScroll: true });
  });
});
const supportedModelFormats = computed(() =>
  [...new Set((props.modelUploadFormats ?? []).filter((format) => ['IFC', 'OBJ'].includes(format)))]
);
const complete = computed(() =>
  props.tasks.length > 0
  && props.tasks.every((task) =>
    ['AVAILABLE', 'SKIPPED', 'FAILED', 'CANCELLED'].includes(task.state)
  )
);
const retryable = computed(() =>
  !props.running && props.tasks.some((task) =>
    task.retryable !== false && (task.state === 'FAILED' || task.state === 'AWAITING_CONFIRMATION'))
);
const confirmationNeeded = computed(() => props.tasks.some((task) => task.state === 'AWAITING_CONFIRMATION'));

function pickFiles(event: Event): void {
  const input = event.target as HTMLInputElement;
  const files = Array.from(input.files ?? []);
  input.value = '';
  replaceSelection(files);
}

function dropFiles(event: DragEvent): void {
  dropActive.value = false;
  const files = Array.from(event.dataTransfer?.files ?? []);
  if (!files.length) return;
  event.stopPropagation();
  replaceSelection(files);
}

function onDraftDragover(event: DragEvent): void {
  if (!event.dataTransfer?.types.includes('Files')) return;
  event.stopPropagation();
  dropActive.value = !submissionPending.value && !props.running && !props.confirmDisabled;
  event.dataTransfer.dropEffect = dropActive.value ? 'copy' : 'none';
}

function replaceSelection(files: File[]): void {
  if (!files.length || submissionPending.value || props.running || props.confirmDisabled) return;
  selectedFiles.value = files;
}

function relativeDirectory(file: File): string {
  const path = file.webkitRelativePath ?? '';
  return path.slice(0, Math.max(path.lastIndexOf('/'), 0));
}

function removeSelected(index: number): void {
  if (submissionPending.value || props.running) return;
  selectedFiles.value = selectedFiles.value.filter((_, fileIndex) => fileIndex !== index);
}

function confirmSelection(): void {
  if (submissionPending.value || props.running || props.confirmDisabled || !selectedFiles.value.length) return;
  submissionPending.value = true;
  emit('start', [...selectedFiles.value]);
}

function onDialogKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') {
    event.preventDefault();
    event.stopPropagation();
    emit('close');
    return;
  }
  if (event.key !== 'Tab') return;
  const focusable = Array.from(dialogPanel.value?.querySelectorAll<HTMLElement>('button:not(:disabled), input:not(:disabled)') ?? []);
  const first = focusable[0];
  const last = focusable.at(-1);
  if (event.shiftKey && document.activeElement === first) {
    event.preventDefault();
    last?.focus();
  } else if (!event.shiftKey && document.activeElement === last) {
    event.preventDefault();
    first?.focus();
  }
}

function taskStateLabel(state: FileUploadTaskState): string {
  return ({
    QUEUED: '等待中',
    HASHING: '计算校验和',
    UPLOADING: '上传中',
    AWAITING_CONFIRMATION: '等待核对原上传',
    VERIFYING: '校验中',
    SCANNING: '安全扫描中',
    COMMITTING: '登记文件中',
    WAITING_FOR_CONFLICT: '等待同名处理',
    AVAILABLE: '已完成',
    SKIPPED: '已跳过',
    FAILED: '失败',
    PAUSED: '已暂停',
    CANCELLED: '已取消'
  }[state]);
}
</script>

<style scoped>
.file-upload-backdrop { align-items: center; background: rgba(15,23,42,.42); display: flex; inset: 0; justify-content: center; padding: 20px; position: fixed; z-index: 85; }
.file-upload-dialog { background: var(--zy-surface); border-radius: 14px; box-shadow: 0 24px 80px rgba(15,23,42,.28); display: flex; flex-direction: column; max-height: min(calc(100vh - 40px), calc(100dvh - 40px)); overflow: hidden; width: min(700px, 100%); }
.file-upload-dialog > header, .file-upload-dialog > footer { align-items: center; display: flex; gap: 10px; justify-content: space-between; padding: 14px 18px; }
.file-upload-dialog > header { border-bottom: 1px solid var(--zy-line); }
.file-upload-dialog > footer { border-top: 1px solid var(--zy-line); justify-content: flex-end; }
.file-upload-dialog h2 { font-size: 18px; margin: 2px 0 0; }
.file-upload-dialog header div { min-width: 0; overflow-wrap: anywhere; }
.file-upload-dialog header span { color: var(--zy-muted); font-size: 11px; }
.file-upload-dialog header button { background: transparent; border: 0; min-height: 44px; width: 44px; }
.file-upload-body { min-height: 0; overflow: auto; padding: 18px; }
.file-upload-model-hint { background: var(--zy-blue-soft); border: 1px solid var(--zy-line); border-radius: 8px; color: var(--zy-muted); margin: 0 0 12px; padding: 12px; }
.file-upload-model-hint p { margin: 0; }
.file-upload-model-hint p + p { margin-top: 6px; }
.file-upload-picker { align-content: center; border: 1px dashed #a9b8cc; border-radius: 12px; display: grid; gap: 10px; justify-items: center; min-height: 280px; padding: 28px; text-align: center; }
.file-upload-picker.is-dragging { background: var(--zy-blue-soft); border-color: var(--zy-blue); }
.file-upload-picker.has-selection { border-color: var(--zy-line); justify-items: start; min-height: auto; padding: 10px; }
.file-upload-picker > svg { color: var(--zy-blue-dark); font-size: 34px; }
.file-upload-picker p { color: var(--zy-muted); margin: 0; }
.file-upload-picker div { display: flex; flex-wrap: wrap; gap: 10px; justify-content: center; }
.file-upload-picker input { clip-path: inset(50%); height: 1px; overflow: hidden; position: absolute; white-space: nowrap; width: 1px; }
.file-upload-picker label:focus-within { outline: 2px solid var(--zy-blue); outline-offset: 3px; }
.file-upload-picker label:has(input:disabled) { cursor: not-allowed; opacity: .55; }
.file-upload-selection { margin-top: 16px; }
.file-upload-selection-heading { align-items: baseline; display: flex; flex-wrap: wrap; gap: 6px 12px; justify-content: space-between; }
.file-upload-selection-heading h3 { font-size: 13px; margin: 0; }
.file-upload-selection-heading p { color: var(--zy-muted); font-size: 13px; margin: 0; }
.file-upload-selection ul { border-top: 1px solid var(--zy-line); list-style: none; margin: 8px 0 0; padding: 0; }
.file-upload-selection li { align-items: center; border-bottom: 1px solid var(--zy-line); display: grid; gap: 10px; grid-template-columns: minmax(0, 1fr) auto; padding: 6px 0; }
.file-upload-selection-name { display: grid; gap: 2px; min-width: 0; overflow-wrap: anywhere; }
.file-upload-selection-name strong { font-size: 13px; }
.file-upload-selection-name small { color: var(--zy-muted); }
.file-upload-remove { background: transparent; border: 1px solid transparent; border-radius: 8px; color: var(--zy-muted); cursor: pointer; min-height: 44px; min-width: 44px; padding: 0 7px; }
.file-upload-remove:hover { background: var(--zy-blue-soft); color: var(--zy-blue-dark); }
.file-upload-remove:focus-visible { outline: 2px solid var(--zy-blue); outline-offset: 2px; }
.file-upload-tasks { display: grid; gap: 10px; list-style: none; margin: 0; padding: 0; }
.file-upload-tasks li { border: 1px solid var(--zy-line); border-radius: 10px; display: grid; gap: 8px; grid-template-columns: minmax(0,1fr) 120px 44px; padding: 12px; }
.file-upload-tasks li > div:first-child { display: grid; min-width: 0; }
.file-upload-tasks strong { overflow-wrap: anywhere; }
.file-upload-tasks span { color: var(--zy-muted); font-size: 11px; }
.file-upload-tasks progress { align-self: center; width: 100%; }
.file-upload-tasks p, .file-upload-conflict { grid-column: 1 / -1; }
.file-upload-conflict { display: flex; gap: 8px; }
.file-upload-conflict button { min-height: 44px; }
.file-upload-error { color: #b42318; }
.primary-button, .secondary-button { align-items: center; border-radius: 8px; cursor: pointer; display: inline-flex; font-weight: 700; justify-content: center; min-height: 44px; padding: 0 16px; }
.primary-button { background: var(--zy-blue); border: 1px solid var(--zy-blue); color: var(--zy-surface); }
.secondary-button { background: var(--zy-surface); border: 1px solid var(--zy-line-strong); color: var(--zy-ink); }
.primary-button:disabled { cursor: not-allowed; opacity: .55; }
@media (max-width: 600px) { .file-upload-tasks li { grid-template-columns: minmax(0,1fr) 54px; } .file-upload-tasks progress { grid-column: 1 / 2; } }
</style>

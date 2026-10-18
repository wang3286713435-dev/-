<template>
  <div class="file-upload-backdrop" role="presentation" @mousedown.self="emit('close')">
    <section class="file-upload-dialog" role="dialog" aria-modal="true" aria-labelledby="file-upload-title">
      <header>
        <div>
          <span>上传到 {{ targetName }}</span>
          <h2 id="file-upload-title">上传文件</h2>
        </div>
        <button type="button" aria-label="关闭上传窗口" @click="emit('close')">
          <FileManagerIcon name="x" />
        </button>
      </header>

      <div class="file-upload-body">
        <div
          v-if="tasks.length === 0"
          class="file-upload-picker"
          :class="{ 'is-dragging': dropActive }"
          aria-label="文件上传区域"
          @dragenter.prevent="dropActive = true"
          @dragover.prevent="dropActive = true"
          @dragleave.prevent="dropActive = false"
          @drop.prevent="dropFiles"
        >
          <FileManagerIcon name="upload" />
          <strong>选择文件或整个文件夹</strong>
          <p>文件会按原目录结构上传；每个分片都进行校验，可暂停后继续。</p>
          <div>
            <label class="primary-button">
              选择文件
              <input type="file" multiple @change="pickFiles" />
            </label>
            <label class="secondary-button">
              选择文件夹
              <input type="file" multiple webkitdirectory @change="pickFiles" />
            </label>
          </div>
          <span v-if="selectedFiles.length > 0">已选择 {{ selectedFiles.length }} 个文件</span>
          <span v-else>也可以将文件直接拖到这里</span>
        </div>

        <ul v-else class="file-upload-tasks" aria-label="上传队列">
          <li v-for="task in tasks" :key="task.key">
            <div>
              <strong>{{ task.relativePath || task.name }}</strong>
              <span>{{ taskStateLabel(task.state) }}</span>
            </div>
            <progress :value="task.progress" max="100">{{ task.progress }}%</progress>
            <span class="tabular-nums">{{ task.progress }}%</span>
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
          重试失败项
        </button>
        <button
          v-if="tasks.length === 0"
          type="button"
          class="primary-button"
          :disabled="selectedFiles.length === 0"
          @click="emit('start', selectedFiles)"
        >
          开始上传
        </button>
        <button v-else-if="complete" type="button" class="primary-button" @click="emit('close')">完成</button>
      </footer>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';

import FileManagerIcon from './FileManagerIcon.vue';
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

const selectedFiles = ref<File[]>([]);
const dropActive = ref(false);
const complete = computed(() =>
  props.tasks.length > 0
  && props.tasks.every((task) =>
    ['AVAILABLE', 'SKIPPED', 'FAILED', 'CANCELLED'].includes(task.state)
  )
);
const retryable = computed(() =>
  !props.running && props.tasks.some((task) => task.state === 'FAILED')
);

function pickFiles(event: Event): void {
  selectedFiles.value = Array.from((event.target as HTMLInputElement).files ?? []);
}

function dropFiles(event: DragEvent): void {
  dropActive.value = false;
  selectedFiles.value = Array.from(event.dataTransfer?.files ?? []);
}

function taskStateLabel(state: FileUploadTaskState): string {
  return ({
    QUEUED: '等待中',
    HASHING: '计算校验和',
    UPLOADING: '上传中',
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
.file-upload-dialog { background: white; border-radius: 14px; box-shadow: 0 24px 80px rgba(15,23,42,.28); display: flex; flex-direction: column; max-height: calc(100vh - 40px); overflow: hidden; width: min(700px, 100%); }
.file-upload-dialog > header, .file-upload-dialog > footer { align-items: center; display: flex; gap: 10px; justify-content: space-between; padding: 14px 18px; }
.file-upload-dialog > header { border-bottom: 1px solid var(--zy-line); }
.file-upload-dialog > footer { border-top: 1px solid var(--zy-line); justify-content: flex-end; }
.file-upload-dialog h2 { font-size: 18px; margin: 2px 0 0; }
.file-upload-dialog header span { color: var(--zy-muted); font-size: 11px; }
.file-upload-dialog header button { background: transparent; border: 0; min-height: 44px; width: 44px; }
.file-upload-body { min-height: 0; overflow: auto; padding: 18px; }
.file-upload-picker { align-content: center; border: 1px dashed #a9b8cc; border-radius: 12px; display: grid; gap: 10px; justify-items: center; min-height: 280px; padding: 28px; text-align: center; }
.file-upload-picker.is-dragging { background: var(--zy-blue-soft); border-color: var(--zy-blue); }
.file-upload-picker > svg { color: var(--zy-blue-dark); font-size: 34px; }
.file-upload-picker p { color: var(--zy-muted); margin: 0; }
.file-upload-picker div { display: flex; flex-wrap: wrap; gap: 10px; justify-content: center; }
.file-upload-picker input { display: none; }
.file-upload-tasks { display: grid; gap: 10px; list-style: none; margin: 0; padding: 0; }
.file-upload-tasks li { border: 1px solid var(--zy-line); border-radius: 10px; display: grid; gap: 8px; grid-template-columns: minmax(0,1fr) 120px 44px; padding: 12px; }
.file-upload-tasks li > div:first-child { display: grid; min-width: 0; }
.file-upload-tasks strong { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.file-upload-tasks span { color: var(--zy-muted); font-size: 11px; }
.file-upload-tasks progress { align-self: center; width: 100%; }
.file-upload-tasks p, .file-upload-conflict { grid-column: 1 / -1; }
.file-upload-conflict { display: flex; gap: 8px; }
.file-upload-conflict button { min-height: 44px; }
.file-upload-error { color: #b42318; }
.primary-button, .secondary-button { align-items: center; border-radius: 8px; cursor: pointer; display: inline-flex; font-weight: 700; justify-content: center; min-height: 44px; padding: 0 16px; }
.primary-button { background: var(--zy-blue); border: 1px solid var(--zy-blue); color: white; }
.secondary-button { background: white; border: 1px solid var(--zy-line-strong); color: var(--zy-ink); }
.primary-button:disabled { cursor: not-allowed; opacity: .55; }
@media (max-width: 600px) { .file-upload-tasks li { grid-template-columns: minmax(0,1fr) 54px; } .file-upload-tasks progress { grid-column: 1 / 2; } }
</style>

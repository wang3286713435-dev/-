<template>
  <div class="file-task-layer" @keydown.esc="emit('close')">
    <button class="file-task-backdrop" type="button" aria-label="关闭任务中心" @click="emit('close')" />
    <section class="file-task-drawer" role="dialog" aria-modal="true" aria-labelledby="file-task-title">
      <header>
        <div><span>文件管理</span><h2 id="file-task-title">后台任务</h2></div>
        <button type="button" aria-label="关闭任务中心" @click="emit('close')">×</button>
      </header>
      <div class="file-task-content">
        <p v-if="errorMessage" class="task-error" role="alert">{{ errorMessage }}</p>
        <p v-if="tasks.length === 0" class="task-empty">还没有目录复制、批量处理或 ZIP 任务。</p>
        <article v-for="task in tasks" :key="task.taskId" class="task-card">
          <div class="task-heading">
            <div><strong>{{ taskLabel(task.taskType) }}</strong><span>{{ stateLabel(task.state) }}</span></div>
            <small>{{ task.completedItems }}/{{ task.totalItems }} 项</small>
          </div>
          <progress :value="task.completedItems" :max="Math.max(task.totalItems, 1)" />
          <p class="task-bytes">{{ formatFileSize(task.completedBytes) }} / {{ formatFileSize(task.totalBytes) }}</p>
          <ul v-if="task.failures.length" class="task-failures">
            <li v-for="failure in task.failures" :key="`${failure.itemOrdinal}:${failure.resourceId}`">
              {{ failure.message }} <small>{{ failure.errorCode }}</small>
            </li>
          </ul>
          <div class="task-actions">
            <button v-if="task.cancellable" type="button" :disabled="busyTaskId === task.taskId" @click="emit('cancel', task)">取消任务</button>
            <button v-if="task.taskType === 'ZIP' && task.state === 'SUCCEEDED'" class="is-primary" type="button" :disabled="busyTaskId === task.taskId" @click="emit('download', task)">下载 ZIP</button>
            <button v-if="!terminal(task.state)" type="button" :disabled="busyTaskId === task.taskId" @click="emit('refresh', task)">刷新</button>
          </div>
        </article>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import type { UnifiedFileFileTask } from '@zhuoyu/platform-contracts';
import { formatFileSize } from './file-list';

defineProps<{
  tasks: UnifiedFileFileTask[];
  busyTaskId: string | null;
  errorMessage: string | null;
}>();
const emit = defineEmits<{
  close: [];
  cancel: [task: UnifiedFileFileTask];
  refresh: [task: UnifiedFileFileTask];
  download: [task: UnifiedFileFileTask];
}>();
function taskLabel(type: string): string { return ({ DIRECTORY_COPY: '复制文件夹', BATCH: '批量文件操作', ZIP: 'ZIP 打包' } as Record<string, string>)[type] ?? type; }
function stateLabel(state: string): string { return ({ PENDING: '等待处理', RUNNING: '处理中', SUCCEEDED: '已完成', FAILED: '存在失败', CANCELLED: '已取消', EXPIRED: '已过期' } as Record<string, string>)[state] ?? state; }
function terminal(state: string): boolean { return ['SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED'].includes(state); }
</script>

<style scoped>
.file-task-layer { inset: 0; position: fixed; z-index: 95; }
.file-task-backdrop { background: rgba(15, 23, 42, .42); border: 0; inset: 0; position: absolute; width: 100%; }
.file-task-drawer { background: white; bottom: 0; box-shadow: -12px 0 36px rgba(15,23,42,.2); display: flex; flex-direction: column; max-width: 92vw; position: absolute; right: 0; top: 0; width: 430px; }
.file-task-drawer > header { align-items: center; border-bottom: 1px solid var(--zy-line); display: flex; justify-content: space-between; min-height: 64px; padding: 8px 12px 8px 18px; }
.file-task-drawer header div { display: grid; gap: 2px; }
.file-task-drawer header span { color: var(--zy-muted); font-size: 11px; }
.file-task-drawer h2 { font-size: 16px; margin: 0; }
.file-task-drawer header button { background: transparent; border: 0; cursor: pointer; font-size: 22px; min-height: 44px; width: 44px; }
.file-task-content { min-height: 0; overflow: auto; padding: 14px; }
.task-card { border: 1px solid var(--zy-line); border-radius: 10px; margin-bottom: 10px; padding: 13px; }
.task-heading, .task-heading div { align-items: center; display: flex; gap: 8px; justify-content: space-between; }
.task-heading span { background: var(--zy-blue-soft); border-radius: 999px; color: var(--zy-blue-dark); font-size: 10px; padding: 3px 7px; }
.task-heading small, .task-bytes { color: var(--zy-muted); font-size: 11px; }
.task-card progress { accent-color: var(--zy-blue); height: 8px; margin-top: 12px; width: 100%; }
.task-failures { color: #b42318; font-size: 12px; margin: 10px 0; padding-left: 18px; }
.task-failures small { color: var(--zy-muted); }
.task-actions { display: flex; flex-wrap: wrap; gap: 7px; }
.task-actions button { background: white; border: 1px solid var(--zy-line-strong); border-radius: 8px; cursor: pointer; min-height: 44px; padding: 0 12px; }
.task-actions button.is-primary { background: var(--zy-blue); border-color: var(--zy-blue); color: white; }
.task-error { color: #b42318; }.task-empty { color: var(--zy-muted); text-align: center; }
</style>

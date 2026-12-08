<template>
  <div ref="root" class="file-activity" @keydown.esc="onEscape">
    <button v-if="showNotices" ref="noticeButton" type="button" class="activity-trigger" :aria-expanded="open === 'notices'"
      :aria-controls="open === 'notices' ? panelId : undefined" @click="toggle('notices')">
      <FileManagerIcon name="bell" />通知
      <span v-if="unread !== null && unread > 0" class="activity-count" :aria-label="`${unread} 条未读`">{{ badge(unread) }}</span>
      <span v-if="hasNewIfcOutcome" class="activity-outcome" role="img" aria-label="有新的轻量化结果" title="有新的轻量化结果" />
    </button>
    <button v-if="showQueue" ref="queueButton" type="button" class="activity-trigger" :aria-expanded="open === 'queue'"
      :aria-controls="open === 'queue' ? panelId : undefined" @click="toggle('queue')">
      <FileManagerIcon name="layers" />{{ showNotices ? '队列' : queueTitle }}
      <span v-if="queueCount" class="activity-count" :aria-label="`${queueCount} 个待处理`">{{ badge(queueCount) }}</span>
    </button>

    <section v-if="open" :id="panelId" class="activity-panel" :aria-label="open === 'notices' ? '项目通知' : queueTitle">
      <header class="activity-panel__head">
        <h3>{{ open === 'notices' ? '项目通知' : queueTitle }}</h3>
        <button type="button" class="activity-close" :aria-label="open === 'notices' ? '关闭通知' : '关闭队列'" @click="close(true)">
          <FileManagerIcon name="x" />
        </button>
      </header>
      <div v-if="open === 'queue'" class="activity-panel__body"><slot name="queue" /></div>
      <template v-else>
        <div class="activity-panel__body" :aria-busy="loading">
          <template v-if="readFileNotices">
            <label class="activity-filter">
              <input v-model="unreadOnly" type="checkbox" @change="refresh">
              {{ $slots['supplemental-notices'] ? '文件通知仅看未读' : '仅看未读' }}
            </label>
            <p v-if="readError" class="activity-empty" role="status">通知暂时未能加载。<button type="button" class="activity-link" @click="refresh">重试</button></p>
            <p v-else-if="loading && !items.length" class="activity-empty" role="status">正在读取通知…</p>
            <p v-else-if="!items.length && !$slots['supplemental-notices']" class="activity-empty">{{ unreadOnly ? '没有未读通知' : '暂无项目通知' }}</p>
            <ul v-else-if="items.length" class="notice-list" aria-label="文件通知记录">
              <li v-for="item in items" :key="item.id" :class="{ 'is-unread': !item.readAt }">
                <div class="notice-heading"><strong>{{ item.title }}</strong><time :datetime="item.createdAt">{{ formatTime(item.createdAt) }}</time></div>
                <p>{{ item.message }}</p>
                <button v-if="!item.readAt" type="button" class="activity-link" :disabled="pendingRead !== null" @click="markRead(item)">
                  {{ pendingRead === item.id ? '正在保存…' : '标为已读' }}
                </button>
                <span v-else class="notice-read">已读</span>
              </li>
            </ul>
            <p v-if="writeError" class="activity-empty" role="status">已读状态未能保存，请重试。</p>
          </template>
          <slot name="supplemental-notices" />
        </div>
      </template>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, useId, watch } from 'vue';
import { createFileNotificationsApi, type FileNotification } from '@/api/file-notifications';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import FileManagerIcon from './FileManagerIcon.vue';

const props = withDefaults(defineProps<{
  workspace: ActiveCollaborationWorkspace;
  queueCount: number;
  completedSignal?: number;
  showNotices?: boolean;
  showQueue?: boolean;
  readFileNotices?: boolean;
  hasNewIfcOutcome?: boolean;
  queueTitle?: string;
}>(), {
  completedSignal: 0,
  showNotices: true,
  showQueue: true,
  readFileNotices: true,
  hasNewIfcOutcome: false,
  queueTitle: '上传队列'
});
const emit = defineEmits<{ 'notices-opened': [] }>();
type Panel = 'notices' | 'queue';
const api = createFileNotificationsApi();
const panelId = 'file-activity-' + useId();
const root = ref<HTMLElement | null>(null);
const noticeButton = ref<HTMLButtonElement | null>(null);
const queueButton = ref<HTMLButtonElement | null>(null);
const open = ref<Panel | null>(null);
const items = ref<FileNotification[]>([]);
const unread = ref<number | null>(null);
const unreadOnly = ref(false);
const loading = ref(false);
const readError = ref(false);
const writeError = ref(false);
const pendingRead = ref<string | null>(null);
const formatter = new Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false });
const formatTime = (value: string) => formatter.format(new Date(value));
const badge = (count: number) => count > 99 ? '99+' : String(count);

let mounted = false;
let reading: AbortController | undefined;
let writing: AbortController | undefined;
let refreshTimer: ReturnType<typeof setTimeout> | undefined;

async function refresh() {
  if (!props.showNotices || !props.readFileNotices || !mounted || document.visibilityState === 'hidden') return;
  clearTimeout(refreshTimer);
  reading?.abort();
  const request = new AbortController();
  reading = request;
  const projectId = props.workspace.projectId;
  const showList = open.value === 'notices';
  loading.value = showList;
  readError.value = false;
  try {
    if (showList) {
      const result = await api.list(projectId, unreadOnly.value, request.signal);
      if (request.signal.aborted) return;
      items.value = result.items;
      unread.value = result.unreadCount;
    } else {
      const count = await api.count(projectId, request.signal);
      if (!request.signal.aborted) unread.value = count;
    }
  } catch {
    if (request.signal.aborted) return;
    unread.value = null;
    items.value = [];
    readError.value = true;
  } finally {
    if (reading === request) {
      reading = undefined;
      loading.value = false;
    }
  }
}

async function markRead(item: FileNotification) {
  if (!props.showNotices || !props.readFileNotices || pendingRead.value !== null || item.readAt) return;
  const request = new AbortController();
  writing = request;
  pendingRead.value = item.id;
  writeError.value = false;
  try {
    await api.markRead(props.workspace.projectId, item.id, request.signal);
    if (!request.signal.aborted) await refresh();
  } catch {
    if (!request.signal.aborted) {
      writeError.value = true;
      await refresh();
    }
  } finally {
    if (writing === request) {
      writing = undefined;
      pendingRead.value = null;
    }
  }
}

function toggle(panel: Panel) {
  if (panel === 'notices' ? !props.showNotices : !props.showQueue) return;
  if (open.value === panel) { close(false); return; }
  open.value = panel;
  writeError.value = false;
  if (panel === 'notices') {
    emit('notices-opened');
    void refresh();
  }
}

function close(restoreFocus: boolean) {
  const trigger = open.value === 'notices' ? noticeButton : queueButton;
  open.value = null;
  if (restoreFocus) trigger.value?.focus();
}
function onEscape(event: KeyboardEvent) {
  if (!open.value) return;
  event.stopPropagation();
  close(true);
}
function closeOutside(event: Event) {
  if (open.value && event.target instanceof Node && !root.value?.contains(event.target)) close(false);
}
function scheduleRefresh() {
  if (!props.showNotices || !props.readFileNotices || !mounted || document.visibilityState === 'hidden') return;
  clearTimeout(refreshTimer);
  refreshTimer = setTimeout(() => { void refresh(); }, 180);
}
function onVisibilityChange() {
  if (document.visibilityState !== 'hidden') { scheduleRefresh(); return; }
  close(false);
  clearRequests();
  items.value = [];
  unread.value = null;
  loading.value = false;
}
function clearRequests() {
  clearTimeout(refreshTimer);
  reading?.abort();
  writing?.abort();
  reading = undefined;
  writing = undefined;
  pendingRead.value = null;
}
watch(() => [props.workspace, props.showNotices, props.showQueue, props.readFileNotices] as const, () => {
  clearRequests();
  open.value = null;
  unreadOnly.value = false;
  loading.value = false;
  readError.value = false;
  writeError.value = false;
  unread.value = null;
  items.value = [];
  void refresh();
}, { flush: 'sync' });
watch(() => props.completedSignal, scheduleRefresh);
onMounted(() => {
  mounted = true;
  document.addEventListener('pointerdown', closeOutside, true);
  document.addEventListener('focusin', closeOutside);
  document.addEventListener('visibilitychange', onVisibilityChange);
  window.addEventListener('focus', scheduleRefresh);
  void refresh();
});
onBeforeUnmount(() => {
  mounted = false;
  clearRequests();
  document.removeEventListener('pointerdown', closeOutside, true);
  document.removeEventListener('focusin', closeOutside);
  document.removeEventListener('visibilitychange', onVisibilityChange);
  window.removeEventListener('focus', scheduleRefresh);
});
</script>

<style scoped>
.file-activity { position: relative; display: inline-flex; align-items: center; gap: 6px; color: var(--zy-ink); }
.activity-trigger, .activity-close, .activity-link { font: inherit; cursor: pointer; }
.activity-trigger { display: inline-flex; align-items: center; justify-content: center; gap: 6px; min-height: 36px; border: 1px solid var(--zy-line); border-radius: 8px; background: var(--zy-surface); padding: 6px 10px; color: var(--zy-ink); font-size: .875rem; font-weight: 600; white-space: nowrap; }
.activity-trigger[aria-expanded="true"], .activity-trigger:hover { color: var(--zy-blue); background: var(--zy-blue-soft, #edf4ff); }
.activity-trigger :deep(svg), .activity-close :deep(svg) { inline-size: 16px; block-size: 16px; }
.activity-count { border-radius: 12px; min-width: 1.25rem; padding: 1px 5px; color: #1644a7; background: #e3edff; font-size: .72rem; font-variant-numeric: tabular-nums; }
.activity-outcome { inline-size: .42rem; block-size: .42rem; flex: 0 0 auto; border-radius: 50%; background: var(--zy-blue); }
.activity-panel { position: absolute; z-index: 24; inset-block-start: calc(100% + 7px); inset-inline-end: 0; width: min(24rem, calc(100vw - 32px)); max-height: min(65vh, 30rem); display: flex; flex-direction: column; overflow: hidden; border: 1px solid var(--zy-line); border-radius: 10px; background: var(--zy-surface, white); box-shadow: 0 8px 30px #172f5126; }
.activity-panel__head { display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 8px 12px; border-bottom: 1px solid var(--zy-line); }
.activity-panel__head h3 { margin: 0; font-size: .94rem; }
.activity-close { display: inline-grid; place-items: center; width: 32px; height: 32px; padding: 0; border: 0; background: transparent; color: var(--zy-muted); border-radius: 6px; }
.activity-close:hover { background: var(--zy-blue-soft, #edf4ff); }
.activity-panel__body { min-height: 0; overflow-y: auto; overscroll-behavior: contain; }
.activity-filter { display: flex; align-items: center; gap: 6px; margin: 8px 14px 2px; color: var(--zy-muted); font-size: .8125rem; cursor: pointer; }
.activity-filter input { margin: 0; accent-color: var(--zy-blue); }
.activity-empty { margin: 0; padding: 15px; font-size: .875rem; color: var(--zy-muted); }
.notice-list { list-style: none; margin: 0; padding: 0; }
.notice-list li { position: relative; padding: 10px 14px 10px 22px; border-bottom: 1px solid var(--zy-line); overflow-wrap: anywhere; }
.notice-list li:last-child { border-bottom: 0; }
.notice-list .is-unread::before { content: ''; position: absolute; top: 17px; left: 10px; width: 5px; height: 5px; border-radius: 50%; background: var(--zy-blue); }
.notice-heading { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 4px 10px; align-items: baseline; }
.notice-heading strong { font-size: .875rem; }
.notice-heading time, .notice-read { font-size: .75rem; color: var(--zy-muted); }
.notice-list p { margin: 4px 0; font-size: .8125rem; color: var(--zy-muted); }
.activity-link { padding: 2px 0; border: 0; color: var(--zy-blue); background: none; font-size: .8125rem; }
.activity-link:disabled { cursor: wait; }
.file-activity :is(button, input):focus-visible { outline: 2px solid var(--zy-blue); outline-offset: 2px; }
@media (max-width: 600px) {
  .file-activity { position: static; }
  .activity-panel { left: 0; right: 0; width: auto; }
  .activity-trigger { min-height: 44px; padding-inline: 7px; }
}
</style>

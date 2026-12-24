<template>
  <div ref="toolbar" class="transfer-center" :class="{ 'transfer-center--embedded': embedded }" role="group" aria-label="文件传输">
    <button
      v-for="control in visibleControls"
      :key="control.kind"
      class="transfer-center__toggle"
      :data-transfer-kind="control.kind"
      type="button"
      :aria-label="controlLabel(control.kind)"
      :aria-expanded="openKind === control.kind"
      :aria-controls="panelId"
      :title="controlLabel(control.kind)"
      @pointerenter="peek(control.kind, $event)"
      @pointerleave="queueDismissal"
      @click="togglePanel(control.kind)"
    >
      <FileManagerIcon v-if="control.kind === 'upload'" name="upload" />
      <svg v-else class="transfer-center__icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false">
        <path v-if="control.kind === 'download'" d="M12 3v13m-5-5 5 5 5-5M5 21h14" />
        <path v-else d="M18 8a6 6 0 0 0-12 0c0 7-3 8-3 9h18c0-1-3-2-3-9M10 21a2 2 0 0 0 4 0" />
      </svg>
      <svg
        v-if="(control.kind === 'upload' && ring.kind !== 'idle') || (control.kind === 'download' && preparingDownloads > 0)"
        class="transfer-center__ring"
        :class="{ 'transfer-center__ring--pending': control.kind !== 'upload' || ring.kind === 'pending' }"
        viewBox="0 0 44 44"
        aria-hidden="true"
        focusable="false"
      >
        <circle class="transfer-center__ring-track" cx="22" cy="22" r="17.5" />
        <circle class="transfer-center__ring-value" pathLength="100" cx="22" cy="22" r="17.5" :stroke-dasharray="control.kind === 'upload' && ring.kind === 'progress' ? `${ring.value} 100` : '30 100'" />
      </svg>
      <span v-if="control.kind === 'upload' && pendingUploads > 0" class="transfer-center__count" aria-hidden="true">{{ pendingUploads > 99 ? '99+' : pendingUploads }}</span>
      <span v-if="control.kind === 'notices' && unreadCount > 0" class="transfer-center__unread" aria-hidden="true" />
    </button>
    <span v-if="!embedded" class="sr-only" role="status">{{ unreadCount > 0 ? `${unreadCount} 条未读通知` : '' }}</span>

    <Teleport to="body" :disabled="embedded">
      <section
        v-show="openKind !== null"
        :id="panelId"
        ref="panel"
        class="transfer-center__panel"
        :class="{ 'transfer-center__panel--embedded': embedded }"
        :style="embedded ? undefined : panelStyle"
        role="region"
        :aria-labelledby="embedded ? undefined : headingId"
        :aria-label="embedded ? visibleControls.find(({ kind }) => kind === openKind)?.title : undefined"
        tabindex="-1"
        @pointerenter="cancelDismissal"
        @pointerleave="queueDismissal"
      >
        <header v-if="!embedded" class="transfer-center__panel-header">
          <h2 :id="headingId">{{ controls.find(({ kind }) => kind === openKind)?.title || '文件传输' }}</h2>
          <button type="button" class="transfer-center__close" aria-label="关闭文件传输面板" @click="closePanel(true)">
            <FileManagerIcon name="x" />
          </button>
        </header>

        <template v-if="openKind === 'upload'">
          <p v-if="!uploads.length" class="transfer-center__empty">暂无上传。拖入文件或选择文件即可添加。</p>
          <ul v-else class="transfer-center__items" aria-label="上传文件">
            <li v-for="item in uploads" :key="item.id" class="transfer-center__item">
              <strong>{{ item.name }}</strong>
              <small v-if="item.relativePath && item.relativePath !== item.name">{{ item.relativePath }}</small>
              <div class="transfer-center__item-meta">
                <span :class="{ 'has-error': item.status === 'FAILED' }">{{ uploadStateLabel(item.status) }}</span>
                <span v-if="item.sizeBytes !== undefined" class="tabular-nums">{{ formatFileSize(item.sizeBytes) }}</span>
                <span v-if="uploadPercent(item) !== null" class="tabular-nums">{{ uploadPercent(item) }}%</span>
              </div>
              <progress v-if="uploadPercent(item) !== null" :aria-label="`${item.name} 上传进度`" :value="uploadPercent(item)!" max="100" />
              <small v-if="item.detail" :class="{ 'has-error': item.status === 'FAILED' }">{{ item.detail }}</small>
              <div v-if="item.canRetry || item.canCancel || item.canDismiss || item.conflictFileId || item.fileId || item.canResolveConflict || item.status === 'TARGET_REQUIRES_CONFIRMATION'" class="transfer-center__actions">
                <button
                  v-if="item.conflictFileId"
                  type="button"
                  class="transfer-center__action--highlight"
                  @click="emit('highlightConflict', { fileId: item.conflictFileId, directoryId: item.targetDirectoryId, fileName: item.conflictFileName || item.name })"
                >高亮重名文件</button>
                <button v-if="item.canRetry" type="button" @click="emit('retryUpload', item.id)">{{ item.status === 'AWAITING_CONFIRMATION' ? '核对原上传' : '重试' }}</button>
                <button v-if="item.canCancel" type="button" @click="emit('cancelUpload', item.id)">取消上传</button>
                <button v-if="item.canDismiss" type="button" @click="emit('dismissUpload', item.id)">取消</button>
                <button v-if="item.status === 'AVAILABLE' && item.fileId" type="button" @click="locate('locateUpload', item.fileId)">定位文件</button>
                <template v-if="item.status === 'WAITING_FOR_CONFLICT' && item.canResolveConflict">
                  <button v-if="!item.skipOnly" type="button" @click="emit('resolveConflict', item.id, 'OVERWRITE')">作为新版本覆盖</button>
                  <button type="button" @click="emit('resolveConflict', item.id, 'SKIP')">跳过</button>
                </template>
                <template v-if="item.status === 'TARGET_REQUIRES_CONFIRMATION'">
                  <button v-if="item.canReconfirm" type="button" @click="emit('reconfirmUpload', item.id)">确认目录并继续</button>
                  <button v-else-if="item.targetDirectoryId" type="button" @click="locate('locateDirectory', item.targetDirectoryId)">返回原目录</button>
                  <button type="button" @click="emit('discardUpload', item.id)">移出该批次</button>
                </template>
              </div>
            </li>
          </ul>
        </template>

        <template v-else-if="openKind === 'download'">
          <p v-if="!downloads.length" class="transfer-center__empty">暂无下载记录。</p>
          <template v-else>
            <p class="transfer-center__hint">交给浏览器后，在浏览器的下载列表查看传输进度。</p>
            <ul class="transfer-center__items" aria-label="下载文件">
              <li v-for="item in downloads" :key="item.id" class="transfer-center__item">
                <strong>{{ item.name }}</strong>
                <div class="transfer-center__item-meta" :class="{ 'has-error': item.status === 'FAILED' }">{{ downloadStateLabel(item.status) }}</div>
                <small v-if="item.detail">{{ item.detail }}</small>
              </li>
            </ul>
          </template>
        </template>

        <template v-else-if="openKind === 'notices'">
          <p v-if="!notices.length" class="transfer-center__empty">暂无通知。</p>
          <ul v-else class="transfer-center__items" aria-label="传输通知">
            <li v-for="item in notices" :key="item.id" class="transfer-center__item">
              <strong>{{ item.title }} <span v-if="item.unread" class="transfer-center__unread-label">未读</span></strong>
              <small>{{ item.summary }}</small>
              <div v-if="item.targetDirectoryId" class="transfer-center__actions">
                <button type="button" @click="locate('locateDirectory', item.targetDirectoryId)">打开目标目录</button>
              </div>
            </li>
          </ul>
        </template>
      </section>
    </Teleport>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, useId, type CSSProperties } from 'vue';

import FileManagerIcon from '../FileManagerIcon.vue';
import { formatFileSize } from '../file-list';
import { describeUploadRing, downloadStateLabel, isUploadPending, uploadPercent, uploadStateLabel } from './transfer-center-presentation';
import type { TransferDownloadRow, TransferNotice, TransferUploadRow } from './transfer-center-types';

const props = withDefaults(defineProps<{
  uploads?: readonly TransferUploadRow[];
  downloads?: readonly TransferDownloadRow[];
  notices?: readonly TransferNotice[];
  embedded?: boolean;
}>(), { uploads: () => [], downloads: () => [], notices: () => [], embedded: false });

const emit = defineEmits<{
  readNotices: [];
  retryUpload: [id: string];
  cancelUpload: [id: string];
  dismissUpload: [id: string];
  highlightConflict: [payload: { fileId: string; directoryId?: string; fileName: string }];
  reconfirmUpload: [id: string];
  discardUpload: [id: string];
  locateUpload: [fileId: string];
  locateDirectory: [directoryId: string];
  resolveConflict: [id: string, action: 'OVERWRITE' | 'SKIP'];
}>();

const controls = [
  { kind: 'upload', title: '上传队列' },
  { kind: 'download', title: '下载队列' },
  { kind: 'notices', title: '传输通知' }
] as const;
type PanelKind = typeof controls[number]['kind'];
const visibleControls = computed(() => props.embedded ? controls.filter(({ kind }) => kind !== 'notices') : controls);
const panelId = `file-transfers-${useId()}`;
const headingId = `${panelId}-heading`;
const toolbar = ref<HTMLElement | null>(null);
const panel = ref<HTMLElement | null>(null);
const openKind = ref<PanelKind | null>(props.embedded ? 'upload' : null);
const pinned = ref(false);
const panelStyle = ref<CSSProperties>({});
const ring = computed(() => describeUploadRing(props.uploads));
const pendingUploads = computed(() => props.uploads.filter(isUploadPending).length);
const preparingDownloads = computed(() => props.downloads.filter(({ status }) => status === 'PREPARING').length);
const unreadCount = computed(() => props.notices.filter(({ unread }) => unread).length);
let dismissTimer: ReturnType<typeof setTimeout> | undefined;

function controlLabel(kind: PanelKind): string {
  if (kind === 'upload') return `${ring.value.label}${pendingUploads.value ? `，${pendingUploads.value} 个待处理` : ''}`;
  if (kind === 'download') return preparingDownloads.value ? `下载队列，${preparingDownloads.value} 个正在准备` : '下载队列';
  return unreadCount.value ? `传输通知，${unreadCount.value} 条未读` : '传输通知';
}

function trigger(kind: PanelKind): HTMLButtonElement | null | undefined {
  return toolbar.value?.querySelector<HTMLButtonElement>(`[data-transfer-kind="${kind}"]`);
}

function reposition(event?: Event): void {
  if (!openKind.value || (event?.type === 'scroll' && event.target instanceof Node && panel.value?.contains(event.target))) return;
  const rect = toolbar.value?.getBoundingClientRect();
  if (!rect) return;
  const viewportWidth = document.documentElement.clientWidth;
  const viewportHeight = document.documentElement.clientHeight;
  const width = Math.min(416, viewportWidth - 24);
  const left = Math.max(12, Math.min(rect.right - width, viewportWidth - width - 12));
  const below = viewportHeight - rect.bottom - 20;
  const above = rect.top - 20;
  panelStyle.value = below >= 180 || below >= above
    ? { left: `${left}px`, width: `${width}px`, top: `${rect.bottom + 8}px`, maxHeight: `${Math.min(440, Math.max(88, below))}px` }
    : { left: `${left}px`, width: `${width}px`, bottom: `${viewportHeight - rect.top + 8}px`, maxHeight: `${Math.min(440, Math.max(88, above))}px` };
}

function peek(kind: PanelKind, event: PointerEvent): void {
  if (props.embedded || event.pointerType !== 'mouse' || pinned.value) return;
  cancelDismissal();
  openKind.value = kind;
  reposition();
}

function togglePanel(kind: PanelKind): void {
  if (props.embedded) {
    openKind.value = kind;
    return;
  }
  if (openKind.value === kind && pinned.value) {
    closePanel(true);
    return;
  }
  cancelDismissal();
  openKind.value = kind;
  pinned.value = true;
  if (kind === 'notices') emit('readNotices');
  reposition();
  void nextTick(() => panel.value?.focus({ preventScroll: true }));
}

function cancelDismissal(): void {
  clearTimeout(dismissTimer);
  dismissTimer = undefined;
}

function queueDismissal(): void {
  if (props.embedded || pinned.value || openKind.value === null) return;
  cancelDismissal();
  dismissTimer = setTimeout(() => closePanel(false), 140);
}

function closePanel(restoreFocus: boolean): void {
  const previous = openKind.value;
  cancelDismissal();
  openKind.value = null;
  pinned.value = false;
  if (restoreFocus && previous) trigger(previous)?.focus({ preventScroll: true });
}

function locate(event: 'locateUpload' | 'locateDirectory', id: string): void {
  if (event === 'locateUpload') emit('locateUpload', id);
  else emit('locateDirectory', id);
  if (!props.embedded) closePanel(false);
}

function withinControls(target: EventTarget | null): boolean {
  return target instanceof Node && Boolean(toolbar.value?.contains(target) || panel.value?.contains(target));
}

function closeOnOutside(event: PointerEvent): void {
  if (openKind.value && !withinControls(event.target)) closePanel(false);
}

function closeOnEscape(event: KeyboardEvent): void {
  if (!openKind.value || event.defaultPrevented || event.key !== 'Escape') return;
  const restoreFocus = withinControls(document.activeElement);
  closePanel(restoreFocus);
  if (restoreFocus) event.preventDefault();
}

onMounted(() => {
  if (props.embedded) return;
  document.addEventListener('pointerdown', closeOnOutside);
  document.addEventListener('keydown', closeOnEscape);
  window.addEventListener('resize', reposition);
  window.addEventListener('scroll', reposition, { capture: true, passive: true });
});
onBeforeUnmount(() => {
  cancelDismissal();
  if (props.embedded) return;
  document.removeEventListener('pointerdown', closeOnOutside);
  document.removeEventListener('keydown', closeOnEscape);
  window.removeEventListener('resize', reposition);
  window.removeEventListener('scroll', reposition, true);
});
</script>

<style scoped>
.transfer-center { display: inline-flex; flex: none; gap: 6px; margin-inline-start: auto; }
.transfer-center--embedded { display: block; margin: 0; padding-block-start: 6px; }
.transfer-center--embedded .transfer-center__toggle { margin-inline: 6px 0; }
.transfer-center__toggle, .transfer-center__close {
  align-items: center;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-muted);
  cursor: pointer;
  display: inline-flex;
  height: 44px;
  justify-content: center;
  padding: 0;
  position: relative;
  width: 44px;
}
.transfer-center__toggle:hover, .transfer-center__toggle[aria-expanded='true'], .transfer-center__close:hover {
  background: var(--zy-blue-soft);
  border-color: var(--zy-line-strong);
  color: var(--zy-blue-dark);
}
.transfer-center__toggle:focus-visible, .transfer-center__close:focus-visible, .transfer-center__actions button:focus-visible {
  outline: 2px solid var(--zy-blue);
  outline-offset: 2px;
}
.transfer-center__icon { height: 1.25em; width: 1.25em; }
.transfer-center__ring { fill: none; height: 44px; inset: -1px; pointer-events: none; position: absolute; stroke-width: 2.5; transform: rotate(-90deg); width: 44px; }
.transfer-center__ring-track { stroke: var(--zy-line); }
.transfer-center__ring-value { stroke: var(--zy-blue); stroke-linecap: round; }
.transfer-center__ring--pending .transfer-center__ring-value { animation: transfer-center-wait 1.4s linear infinite; transform-origin: center; }
@keyframes transfer-center-wait { to { transform: rotate(360deg); } }
.transfer-center__count, .transfer-center__unread { position: absolute; right: 2px; top: 2px; }
.transfer-center__count {
  background: var(--zy-blue);
  border-radius: 10px;
  color: var(--zy-surface);
  font-size: 10px;
  font-weight: 700;
  line-height: 15px;
  min-width: 15px;
  padding-inline: 2px;
  text-align: center;
}
.transfer-center__unread { background: var(--zy-danger); border: 1px solid var(--zy-surface); border-radius: 50%; height: 9px; right: 5px; top: 5px; width: 9px; }
.transfer-center__panel {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 12px;
  box-shadow: 0 8px 22px oklch(27% 0.042 254 / 0.16);
  color: var(--zy-ink);
  display: flex;
  flex-direction: column;
  overflow: auto;
  overscroll-behavior: contain;
  position: fixed;
  z-index: 80;
}
.transfer-center__panel:focus { outline: 1px solid var(--zy-blue); outline-offset: 1px; }
.transfer-center__panel--embedded { border: 0; border-radius: 0; box-shadow: none; overflow: visible; position: static; z-index: auto; }
.transfer-center__panel-header {
  align-items: center;
  border-bottom: 1px solid var(--zy-line);
  display: flex;
  flex: none;
  justify-content: space-between;
  padding: 6px 8px 6px 16px;
}
.transfer-center__panel-header h2 { font-size: 15px; margin: 0; }
.transfer-center__close { background: transparent; border-color: transparent; }
.transfer-center__empty, .transfer-center__hint { color: var(--zy-muted); font-size: 13px; margin: 12px 16px; }
.transfer-center__items { list-style: none; margin: 0; padding: 0; }
.transfer-center__item { display: grid; gap: 4px; overflow-wrap: anywhere; padding: 10px 16px; }
.transfer-center__item strong { font-size: 13px; }
.transfer-center__item + .transfer-center__item { border-top: 1px solid var(--zy-line); }
.transfer-center__item small, .transfer-center__item-meta { color: var(--zy-muted); font-size: 12px; }
.transfer-center__item-meta, .transfer-center__actions { display: flex; flex-wrap: wrap; gap: 6px 10px; }
.transfer-center__item progress { accent-color: var(--zy-blue); height: 8px; width: 100%; }
.transfer-center__item .has-error { color: var(--zy-danger); }
.transfer-center__unread-label { color: var(--zy-danger); font-size: 11px; margin-inline-start: 6px; }
.transfer-center__actions button {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 8px;
  color: var(--zy-blue-dark);
  cursor: pointer;
  font-size: 12px;
  min-height: 44px;
  padding: 0 9px;
}
.transfer-center__actions button:hover { background: var(--zy-blue-soft); }
.transfer-center__actions button.transfer-center__action--highlight { border-color: #d97706; background: #fffbeb; color: #b45309; }
.transfer-center__actions button.transfer-center__action--highlight:hover { background: #fef3c7; }
@media (prefers-reduced-motion: reduce) { .transfer-center__ring--pending .transfer-center__ring-value { animation: none; } }
</style>

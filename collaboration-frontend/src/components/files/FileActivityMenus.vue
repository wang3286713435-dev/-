<template>
  <div ref="root" class="file-activity" @keydown.esc="onEscape">
    <button
      v-if="showQueue"
      ref="queueButton"
      type="button"
      class="activity-trigger"
      :aria-expanded="open"
      :aria-controls="open ? panelId : undefined"
      @click="toggle"
    >
      <FileManagerIcon name="layers" />
      <span>{{ queueTitle }}</span>
      <span
        v-if="queueCount > 0"
        class="activity-count"
        :aria-label="`${queueCount} 个进行中`"
      >{{ badge(queueCount) }}</span>
      <span
        v-else-if="hasNewOutcome"
        class="activity-outcome"
        role="img"
        aria-label="有新的任务结果"
        title="有新的任务结果"
      />
    </button>

    <section
      v-if="open"
      :id="panelId"
      ref="panelRef"
      class="activity-panel"
      :aria-label="queueTitle"
    >
      <header class="activity-panel__head">
        <h3>{{ queueTitle }}</h3>
        <button
          type="button"
          class="activity-close"
          aria-label="关闭队列"
          @click="close(true)"
        >
          <FileManagerIcon name="x" />
        </button>
      </header>
      <div class="activity-panel__body">
        <slot name="queue" />
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, useId, watch } from 'vue';
import { animatePopoverEnter } from '@/lib/apple-motion';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import FileManagerIcon from './FileManagerIcon.vue';

const props = withDefaults(defineProps<{
  workspace: ActiveCollaborationWorkspace;
  queueCount: number;
  showQueue?: boolean;
  hasNewOutcome?: boolean;
  queueTitle?: string;
}>(), {
  showQueue: true,
  hasNewOutcome: false,
  queueTitle: '队列'
});

const emit = defineEmits<{
  opened: [];
}>();

const panelId = `file-activity-${useId()}`;
const root = ref<HTMLElement | null>(null);
const queueButton = ref<HTMLButtonElement | null>(null);
const panelRef = ref<HTMLElement | null>(null);
const open = ref(false);
let stopPanelMotion: (() => void) | null = null;
const badge = (count: number) => (count > 99 ? '99+' : String(count));

function openPanel(): void {
  if (!props.showQueue) return;
  open.value = true;
  emit('opened');
}

function toggle(): void {
  if (!props.showQueue) return;
  if (open.value) {
    close(false);
    return;
  }
  openPanel();
}

function close(restoreFocus: boolean): void {
  open.value = false;
  if (restoreFocus) queueButton.value?.focus();
}

function onEscape(event: KeyboardEvent): void {
  if (!open.value) return;
  event.stopPropagation();
  close(true);
}

function closeOutside(event: Event): void {
  if (open.value && event.target instanceof Node && !root.value?.contains(event.target)) {
    close(false);
  }
}

function onOpenQueueEvent(event: Event): void {
  const detail = (event as CustomEvent<{ projectId?: number }>).detail;
  if (detail?.projectId && detail.projectId !== props.workspace.projectId) return;
  openPanel();
}

function onVisibilityChange(): void {
  if (document.visibilityState === 'hidden') close(false);
}

watch(open, async (isOpen) => {
  stopPanelMotion?.();
  stopPanelMotion = null;
  if (!isOpen) return;
  await nextTick();
  stopPanelMotion = animatePopoverEnter(panelRef.value, { y: -8, scale: 0.96, duration: 0.26 });
});

watch(() => [props.workspace.projectId, props.showQueue] as const, () => {
  open.value = false;
});

onMounted(() => {
  document.addEventListener('pointerdown', closeOutside);
  document.addEventListener('visibilitychange', onVisibilityChange);
  window.addEventListener('collab:open-activity-queue', onOpenQueueEvent);
});

onBeforeUnmount(() => {
  stopPanelMotion?.();
  stopPanelMotion = null;
  document.removeEventListener('pointerdown', closeOutside);
  document.removeEventListener('visibilitychange', onVisibilityChange);
  window.removeEventListener('collab:open-activity-queue', onOpenQueueEvent);
});
</script>

<style scoped>
.file-activity { position: relative; display: flex; gap: .5rem; align-items: center; }
.activity-trigger {
  position: relative; display: inline-flex; align-items: center; gap: .375rem; min-height: 2.5rem;
  padding: .35rem .8rem; border: 1px solid var(--zy-line-strong, rgba(15, 23, 42, 0.14)); border-radius: 10px;
  backdrop-filter: saturate(180%) blur(12px); -webkit-backdrop-filter: saturate(180%) blur(12px);
  background: rgba(255, 255, 255, 0.82); color: var(--zy-ink, #1d1d1f); cursor: pointer;
  box-shadow: var(--zy-shadow-xs, 0 1px 2px rgba(15, 23, 42, 0.04));
  font: inherit; font-size: .875rem; font-weight: 600;
  transition: background 180ms var(--zy-ease-apple, ease), border-color 180ms var(--zy-ease-apple, ease);
}
.activity-trigger:hover { background: #ffffff; border-color: rgba(0, 113, 227, 0.45); }
.activity-trigger:focus-visible, .activity-close:focus-visible { outline: 2px solid var(--zy-blue, #0071e3); outline-offset: 2px; }
.activity-count {
  min-width: 1.25rem; padding: 0 .35rem; border-radius: 999px;
  background: var(--zy-blue, #0071e3); color: #fff; font-size: .75rem; line-height: 1.25rem; text-align: center;
}
.activity-outcome {
  width: .5rem; height: .5rem; border-radius: 999px;
  background: var(--zy-blue, #0071e3); box-shadow: 0 0 0 2px #fff;
}
.activity-panel {
  position: absolute; top: calc(100% + .5rem); right: 0; z-index: 40;
  width: min(26rem, calc(100vw - 1.5rem)); max-height: min(32rem, 72vh);
  display: flex; flex-direction: column; overflow: hidden;
  border: 1px solid rgba(15, 23, 42, 0.1); border-radius: 16px;
  backdrop-filter: saturate(180%) blur(24px); -webkit-backdrop-filter: saturate(180%) blur(24px);
  background: rgba(255, 255, 255, 0.86); box-shadow: 0 22px 48px rgb(15 23 42 / 16%), 0 2px 6px rgb(15 23 42 / 5%);
  transform-origin: top right;
}
.activity-panel__head {
  display: flex; align-items: center; justify-content: space-between;
  padding: .625rem .875rem; border-bottom: 1px solid var(--zy-line, #e2e8f0);
}
.activity-panel__head h3 { margin: 0; font-size: .9375rem; }
.activity-close {
  display: inline-flex; align-items: center; justify-content: center; width: 2.25rem; height: 2.25rem;
  border: 0; border-radius: .5rem; background: transparent; color: var(--zy-muted, #64748b); cursor: pointer;
}
.activity-close:hover { background: var(--zy-surface-subtle, #f1f5f9); color: var(--zy-ink, #0f172a); }
.activity-panel__body { overflow: auto; }
</style>

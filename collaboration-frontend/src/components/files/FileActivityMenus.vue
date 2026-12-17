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
import { onBeforeUnmount, onMounted, ref, useId, watch } from 'vue';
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
const open = ref(false);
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

watch(() => [props.workspace.projectId, props.showQueue] as const, () => {
  open.value = false;
});

onMounted(() => {
  document.addEventListener('pointerdown', closeOutside);
  document.addEventListener('visibilitychange', onVisibilityChange);
  window.addEventListener('collab:open-activity-queue', onOpenQueueEvent);
});

onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', closeOutside);
  document.removeEventListener('visibilitychange', onVisibilityChange);
  window.removeEventListener('collab:open-activity-queue', onOpenQueueEvent);
});
</script>

<style scoped>
.file-activity { position: relative; display: flex; gap: .5rem; align-items: center; }
.activity-trigger {
  position: relative; display: inline-flex; align-items: center; gap: .375rem; min-height: 2.5rem;
  padding: .35rem .75rem; border: 1px solid var(--zy-line-strong, #cbd5e1); border-radius: .5rem;
  background: var(--zy-surface, #fff); color: var(--zy-ink, #0f172a); cursor: pointer;
  font: inherit; font-size: .875rem; font-weight: 600;
}
.activity-trigger:hover { background: var(--zy-blue-soft, #eff6ff); border-color: var(--zy-blue, #2563eb); }
.activity-trigger:focus-visible, .activity-close:focus-visible { outline: 2px solid var(--zy-blue, #2563eb); outline-offset: 2px; }
.activity-count {
  min-width: 1.25rem; padding: 0 .35rem; border-radius: 999px;
  background: var(--zy-blue, #2563eb); color: #fff; font-size: .75rem; line-height: 1.25rem; text-align: center;
}
.activity-outcome {
  width: .5rem; height: .5rem; border-radius: 999px;
  background: var(--zy-blue, #2563eb); box-shadow: 0 0 0 2px var(--zy-surface, #fff);
}
.activity-panel {
  position: absolute; top: calc(100% + .5rem); right: 0; z-index: 40;
  width: min(26rem, calc(100vw - 1.5rem)); max-height: min(32rem, 72vh);
  display: flex; flex-direction: column; overflow: hidden;
  border: 1px solid var(--zy-line-strong, #cbd5e1); border-radius: .75rem;
  background: var(--zy-surface, #fff); box-shadow: 0 12px 32px rgb(15 23 42 / 14%);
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

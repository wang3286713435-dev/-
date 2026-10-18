<template>
  <div class="file-manager-drawer-layer" @keydown="onKeydown">
    <button
      class="file-manager-drawer-backdrop"
      type="button"
      tabindex="-1"
      :aria-label="`关闭${title}`"
      @click="emit('close')"
    />
    <section
      ref="panel"
      :class="['file-manager-drawer', panelClass]"
      role="dialog"
      aria-modal="true"
      :aria-labelledby="titleId"
    >
      <header class="file-manager-drawer-header">
        <h2 :id="titleId">{{ title }}</h2>
        <button
          ref="closeButton"
          type="button"
          aria-label="关闭"
          @click="emit('close')"
        >
          <FileManagerIcon name="x" />
        </button>
      </header>
      <div class="file-manager-drawer-content">
        <slot />
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import {
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  useId
} from 'vue';

import FileManagerIcon from './FileManagerIcon.vue';

defineProps<{
  title: string;
  panelClass: 'directory-drawer' | 'detail-drawer' | 'trash-drawer';
}>();

const emit = defineEmits<{
  close: [];
}>();

const panel = ref<HTMLElement | null>(null);
const closeButton = ref<HTMLButtonElement | null>(null);
const titleId = `file-manager-drawer-${useId()}`;
let opener: HTMLElement | null = null;

onMounted(() => {
  opener = document.activeElement instanceof HTMLElement
    ? document.activeElement
    : null;
  void nextTick(() => closeButton.value?.focus());
});

onBeforeUnmount(() => {
  const target = opener;
  queueMicrotask(() => target?.focus());
});

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') {
    event.preventDefault();
    emit('close');
    return;
  }
  if (event.key !== 'Tab') return;

  const focusable = focusableElements();
  if (focusable.length === 0) {
    event.preventDefault();
    closeButton.value?.focus();
    return;
  }
  const first = focusable[0]!;
  const last = focusable.at(-1)!;
  if (event.shiftKey && document.activeElement === first) {
    event.preventDefault();
    last.focus();
  } else if (!event.shiftKey && document.activeElement === last) {
    event.preventDefault();
    first.focus();
  }
}

function focusableElements(): HTMLElement[] {
  if (!panel.value) return [];
  return Array.from(panel.value.querySelectorAll<HTMLElement>(
    'a[href], button:not(:disabled), input:not(:disabled), '
      + 'select:not(:disabled), textarea:not(:disabled), '
      + '[tabindex]:not([tabindex="-1"])'
  )).filter((element) => !element.hidden);
}
</script>

<style scoped>
.file-manager-drawer-layer {
  inset: 0;
  position: fixed;
  z-index: 90;
}

.file-manager-drawer-backdrop {
  background: rgba(15, 23, 42, 0.42);
  border: 0;
  inset: 0;
  position: absolute;
  width: 100%;
}

.file-manager-drawer {
  background: var(--zy-surface);
  bottom: 0;
  box-shadow: 8px 0 28px rgba(15, 23, 42, 0.18);
  display: flex;
  flex-direction: column;
  max-width: calc(100vw - 48px);
  position: absolute;
  top: 0;
  width: 340px;
}

.directory-drawer {
  left: 0;
}

.detail-drawer,
.trash-drawer {
  right: 0;
}

.file-manager-drawer-header {
  align-items: center;
  border-bottom: 1px solid var(--zy-line);
  display: flex;
  flex: 0 0 auto;
  justify-content: space-between;
  min-height: 64px;
  padding: 8px 10px 8px 16px;
}

.file-manager-drawer-header h2 {
  color: var(--zy-navy);
  font-size: 15px;
  margin: 0;
}

.file-manager-drawer-header button {
  align-items: center;
  background: transparent;
  border: 0;
  border-radius: 8px;
  color: var(--zy-muted);
  cursor: pointer;
  display: inline-flex;
  justify-content: center;
  min-height: 44px;
  width: 44px;
}

.file-manager-drawer-header button:hover {
  background: var(--zy-blue-soft);
  color: var(--zy-blue-dark);
}

.file-manager-drawer-content {
  flex: 1;
  min-height: 0;
}

.file-manager-drawer-content > :deep(*) {
  height: 100%;
}

@media (max-width: 760px) {
  .file-manager-drawer {
    max-width: none;
    width: min(90vw, 360px);
  }
}
</style>

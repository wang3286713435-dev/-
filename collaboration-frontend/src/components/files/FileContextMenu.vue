<template>
  <div
    ref="menuRef"
    class="file-context-menu"
    role="menu"
    aria-label="文件操作"
    :style="menuStyle"
    @click.stop
    @pointerdown.stop
    @contextmenu.prevent
    @keydown="handleKeydown"
  >
    <button
      v-for="item in items"
      :key="item.id"
      type="button"
      role="menuitem"
      :class="{ 'is-danger': item.danger }"
      @click="emit('select', item)"
    >
      {{ item.label }}
    </button>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, ref, type CSSProperties } from 'vue';
import type { FileAction } from '@zhuoyu/platform-contracts';

export type FileContextMenuItem =
  | { id: 'open'; kind: 'OPEN'; label: string; danger?: false }
  | { id: 'preview'; kind: 'PREVIEW'; label: string; danger?: false }
  | { id: 'download'; kind: 'DOWNLOAD'; label: string; danger?: false }
  | { id: 'details'; kind: 'DETAILS'; label: string; danger?: false }
  | { id: 'temporary-lightweight'; kind: 'TEMPORARY_LIGHTWEIGHT'; label: string; danger?: false }
  | { id: string; kind: 'MANAGE'; action: FileAction; label: string; danger?: boolean };

const props = defineProps<{
  items: readonly FileContextMenuItem[];
  x: number;
  y: number;
  autoFocus?: boolean;
}>();

const emit = defineEmits<{
  select: [item: FileContextMenuItem];
  close: [restoreFocus: boolean];
}>();

const menuRef = ref<HTMLElement | null>(null);
const menuStyle = computed<CSSProperties>(() => ({
  left: `${props.x}px`,
  top: `${props.y}px`
}));

onMounted(() => {
  if (props.autoFocus) {
    void nextTick(() => menuButtons()[0]?.focus());
  }
});

function menuButtons(): HTMLButtonElement[] {
  return Array.from(
    menuRef.value?.querySelectorAll<HTMLButtonElement>('[role="menuitem"]') ?? []
  );
}

function handleKeydown(event: KeyboardEvent): void {
  const buttons = menuButtons();
  const currentIndex = buttons.indexOf(document.activeElement as HTMLButtonElement);
  if (event.key === 'Escape') {
    event.preventDefault();
    emit('close', true);
    return;
  }
  if (event.key === 'Tab') {
    emit('close', false);
    return;
  }
  if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key) || buttons.length === 0) return;
  event.preventDefault();
  const targetIndex = event.key === 'Home'
    ? 0
    : event.key === 'End'
      ? buttons.length - 1
      : event.key === 'ArrowDown'
        ? (currentIndex + 1 + buttons.length) % buttons.length
        : (currentIndex - 1 + buttons.length) % buttons.length;
  buttons[targetIndex]?.focus();
}
</script>

<style scoped>
.file-context-menu {
  background: var(--zy-surface, #fff);
  border: 1px solid var(--zy-line-strong, #cbd5e1);
  border-radius: 10px;
  box-shadow: 0 12px 32px rgba(15, 23, 42, 0.16);
  display: grid;
  min-width: 172px;
  padding: 5px;
  position: fixed;
  z-index: 80;
}

.file-context-menu button {
  background: transparent;
  border: 0;
  border-radius: 7px;
  color: var(--zy-ink, #0f172a);
  cursor: pointer;
  font: inherit;
  font-size: 13px;
  font-weight: 550;
  min-height: 38px;
  padding: 0 12px;
  text-align: left;
}

.file-context-menu button:hover,
.file-context-menu button:focus-visible {
  background: var(--zy-blue-soft, #eff6ff);
  color: var(--zy-blue-dark, #1d4ed8);
  outline: none;
}

.file-context-menu button.is-danger {
  color: var(--zy-danger, #dc2626);
}

.file-context-menu button.is-danger:hover,
.file-context-menu button.is-danger:focus-visible {
  background: #fef2f2;
  color: #b91c1c;
}
</style>

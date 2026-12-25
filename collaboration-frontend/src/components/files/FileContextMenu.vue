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
import { computed, nextTick, onBeforeUnmount, onMounted, ref, type CSSProperties } from 'vue';
import type { FileAction } from '@zhuoyu/platform-contracts';
import { animatePopoverEnter } from '@/lib/apple-motion';

export type FileContextMenuItem =
  | { id: 'open'; kind: 'OPEN'; label: string; danger?: false }
  | { id: 'preview'; kind: 'PREVIEW'; label: string; danger?: false }
  | { id: 'download'; kind: 'DOWNLOAD'; label: string; danger?: false }
  | { id: 'details'; kind: 'DETAILS'; label: string; danger?: false }
  | { id: 'update-version'; kind: 'UPDATE_VERSION'; label: string; danger?: false }
  | { id: 'set-discipline'; kind: 'SET_DISCIPLINE'; label: string; danger?: false }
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
let stopEnterMotion: (() => void) | null = null;
const menuStyle = computed<CSSProperties>(() => ({
  left: `${props.x}px`,
  top: `${props.y}px`
}));

onMounted(() => {
  stopEnterMotion = animatePopoverEnter(menuRef.value, { y: -4, scale: 0.96, duration: 0.2 });
  if (props.autoFocus) {
    void nextTick(() => menuButtons()[0]?.focus());
  }
});

onBeforeUnmount(() => {
  stopEnterMotion?.();
  stopEnterMotion = null;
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
  backdrop-filter: saturate(180%) blur(24px);
  -webkit-backdrop-filter: saturate(180%) blur(24px);
  background: rgba(255, 255, 255, 0.82);
  border: 1px solid rgba(15, 23, 42, 0.1);
  border-radius: 12px;
  box-shadow: 0 18px 40px rgba(15, 23, 42, 0.16), 0 2px 6px rgba(15, 23, 42, 0.06);
  display: grid;
  min-width: 176px;
  padding: 6px;
  position: fixed;
  transform-origin: top left;
  z-index: 80;
}

.file-context-menu button {
  background: transparent;
  border: 0;
  border-radius: 7px;
  color: var(--zy-ink, #1d1d1f);
  cursor: pointer;
  font: inherit;
  font-size: 13px;
  font-weight: 540;
  min-height: 36px;
  padding: 0 12px;
  text-align: left;
  transition: background 120ms ease, color 120ms ease;
}

.file-context-menu button:hover,
.file-context-menu button:focus-visible {
  background: var(--zy-blue, #0071e3);
  color: #ffffff;
  outline: none;
}

.file-context-menu button.is-danger {
  color: var(--zy-danger, #d92d20);
}

.file-context-menu button.is-danger:hover,
.file-context-menu button.is-danger:focus-visible {
  background: #ff3b30;
  color: #ffffff;
}
</style>

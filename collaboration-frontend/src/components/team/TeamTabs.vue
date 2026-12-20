<template>
  <div class="team-tabs" role="tablist" aria-label="项目通讯录栏目">
    <div class="team-tabs__track">
      <span ref="tabPillRef" class="team-tabs__pill" aria-hidden="true" />
      <button
        v-for="(tab, index) in tabs"
        :id="`team-tab-${tab.id}`"
        :key="tab.id"
        :ref="(el) => setTabButtonRef(el, index)"
        class="team-tabs__tab"
        :class="{ 'team-tabs__tab--active': tab.id === modelValue }"
        type="button"
        role="tab"
        :aria-selected="tab.id === modelValue"
        :aria-controls="`team-panel-${tab.id}`"
        :tabindex="tab.id === modelValue ? 0 : -1"
        @click="activate(tab.id)"
        @keydown="handleKeydown"
      >
        {{ tab.label }}
      </button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch, type ComponentPublicInstance } from 'vue';
import { animateSegmentedPill } from '@/lib/apple-motion';

export type TeamTabId = 'members' | 'units' | 'roles';

const props = defineProps<{
  modelValue: TeamTabId;
}>();

const emit = defineEmits<{
  'update:modelValue': [value: TeamTabId];
}>();

const tabs: ReadonlyArray<{ id: TeamTabId; label: string }> = [
  { id: 'members', label: '成员' },
  { id: 'units', label: '项目单位' },
  { id: 'roles', label: '角色' }
];

const tabPillRef = ref<HTMLElement | null>(null);
const tabButtonRefs = ref<(HTMLButtonElement | null)[]>([]);
let stopPill: (() => void) | null = null;

function setTabButtonRef(el: Element | ComponentPublicInstance | null, index: number): void {
  tabButtonRefs.value[index] = el instanceof HTMLButtonElement ? el : null;
}

function updatePill(immediate = false): void {
  const index = tabs.findIndex((tab) => tab.id === props.modelValue);
  const activeButton = index >= 0 ? tabButtonRefs.value[index] ?? null : null;
  stopPill?.();
  stopPill = animateSegmentedPill(tabPillRef.value, activeButton, immediate);
}

function handleResize(): void {
  updatePill(true);
}

onMounted(() => {
  void nextTick(() => updatePill(true));
  window.addEventListener('resize', handleResize);
});

watch(() => props.modelValue, () => {
  void nextTick(() => updatePill(false));
});

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize);
  stopPill?.();
  stopPill = null;
});

function activate(tabId: TeamTabId): void {
  emit('update:modelValue', tabId);
}

function handleKeydown(event: KeyboardEvent): void {
  const supportedKeys = ['ArrowLeft', 'ArrowRight', 'Home', 'End'];
  if (!supportedKeys.includes(event.key)) return;

  const currentButton = event.currentTarget as HTMLButtonElement;
  const tabList = currentButton.closest('[role="tablist"]');
  const buttons = Array.from(tabList?.querySelectorAll<HTMLButtonElement>('[role="tab"]') ?? []);
  const currentIndex = buttons.indexOf(currentButton);
  if (currentIndex < 0 || buttons.length === 0) return;

  let nextIndex = currentIndex;
  if (event.key === 'ArrowRight') nextIndex = (currentIndex + 1) % buttons.length;
  if (event.key === 'ArrowLeft') nextIndex = (currentIndex - 1 + buttons.length) % buttons.length;
  if (event.key === 'Home') nextIndex = 0;
  if (event.key === 'End') nextIndex = buttons.length - 1;

  event.preventDefault();
  const nextButton = buttons[nextIndex];
  const nextTab = tabs[nextIndex];
  nextButton?.focus();
  if (nextTab) activate(nextTab.id);
}
</script>

<style scoped>
.team-tabs {
  border-bottom: 1px solid var(--zy-line);
  display: flex;
  overflow-x: auto;
  padding: 12px 16px;
}

.team-tabs__track {
  background: rgba(15, 23, 42, 0.055);
  border-radius: 12px;
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  position: relative;
}

.team-tabs__pill {
  background: #ffffff;
  border-radius: 9px;
  bottom: 3px;
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.08), 0 1px 2px rgba(15, 23, 42, 0.04);
  left: 0;
  opacity: 0;
  pointer-events: none;
  position: absolute;
  top: 3px;
  z-index: 0;
}

.team-tabs__tab {
  background: transparent;
  border: 0;
  border-radius: 9px;
  color: var(--zy-muted);
  cursor: pointer;
  flex: 0 0 auto;
  font-size: 14px;
  font-weight: 600;
  min-height: 44px;
  padding: 8px 18px;
  position: relative;
  transition: color 180ms var(--zy-ease-apple);
  z-index: 1;
}

.team-tabs__tab:hover {
  color: var(--zy-navy);
}

.team-tabs__tab--active {
  color: var(--zy-navy);
}
</style>

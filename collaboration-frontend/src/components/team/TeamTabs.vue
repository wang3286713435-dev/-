<template>
  <div class="team-tabs" role="tablist" aria-label="团队管理栏目">
    <button
      v-for="tab in visibleTabs"
      :id="`team-tab-${tab.id}`"
      :key="tab.id"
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
</template>

<script setup lang="ts">
import { computed, watch } from 'vue';

type TeamTabId = 'members' | 'units' | 'roles' | 'invitations';

const props = withDefaults(defineProps<{
  modelValue: TeamTabId;
  showInvitations?: boolean;
}>(), {
  showInvitations: true
});

const emit = defineEmits<{
  'update:modelValue': [value: TeamTabId];
}>();

const tabs: ReadonlyArray<{ id: TeamTabId; label: string }> = [
  { id: 'members', label: '成员' },
  { id: 'units', label: '项目单位' },
  { id: 'roles', label: '角色' },
  { id: 'invitations', label: '外部邀请' }
];
const visibleTabs = computed(() => props.showInvitations
  ? tabs
  : tabs.filter((tab) => tab.id !== 'invitations'));

watch(
  () => props.showInvitations,
  (showInvitations) => {
    if (!showInvitations && props.modelValue === 'invitations') {
      activate('members');
    }
  },
  { immediate: true }
);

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
  const nextTab = visibleTabs.value[nextIndex];
  nextButton?.focus();
  if (nextTab) activate(nextTab.id);
}
</script>

<style scoped>
.team-tabs {
  border-bottom: 1px solid var(--zy-line);
  display: flex;
  gap: 4px;
  overflow-x: auto;
}

.team-tabs__tab {
  background: transparent;
  border: 0;
  border-bottom: 2px solid transparent;
  color: var(--zy-muted);
  cursor: pointer;
  flex: 0 0 auto;
  font-size: 14px;
  font-weight: 650;
  min-height: 44px;
  padding: 8px 14px;
}

.team-tabs__tab--active {
  border-bottom-color: var(--zy-blue);
  color: var(--zy-blue);
}
</style>

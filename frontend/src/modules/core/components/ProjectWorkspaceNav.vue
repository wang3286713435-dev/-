<template>
  <nav class="project-workspace-nav" aria-label="项目内导航">
    <div class="project-workspace-nav__summary">
      <el-button
        text
        size="small"
        :icon="Back"
        class="project-workspace-nav__back"
        @click="router.push({ name: 'data-steward-catalog' })"
      >
        项目管理
      </el-button>
      <div class="project-workspace-nav__project">
        <strong :title="projectName">{{ projectName }}</strong>
        <span v-if="projectCode">{{ projectCode }}</span>
      </div>
    </div>

    <div class="project-workspace-nav__tabs" role="list">
      <button
        v-for="item in tabs"
        :key="item.key"
        type="button"
        role="listitem"
        :class="{ 'is-active': item.key === activeTabKey }"
        :disabled="item.key === 'collab' && collaborationLaunching"
        @click="openTab(item)"
      >
        {{ item.label }}
      </button>
    </div>
  </nav>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import type { RouteRecordName } from 'vue-router';
import { useRoute, useRouter } from 'vue-router';
import { Back } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';

import { issueCollaborationLaunchTicket } from '@/modules/core/api/collaboration';
import { useAuthStore } from '@/stores/auth';

type WorkspaceTab = {
  key: string;
  label: string;
  name?: RouteRecordName;
  tab?: string;
  query?: Record<string, string | number>;
};

const props = defineProps<{
  projectId: number;
}>();

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const collaborationLaunching = ref(false);

const tabs: WorkspaceTab[] = [
  { key: 'dashboard', label: '总览与属性', name: 'data-steward-asset-detail', tab: 'dashboard' },
  { key: 'files', label: '文件治理', name: 'data-steward-asset-detail', tab: 'files' },
  { key: 'intake', label: '接入与同步', name: 'data-steward-asset-detail', tab: 'intake' },
  { key: 'settings', label: '成员与设置', name: 'data-steward-asset-detail', tab: 'settings' },
  { key: 'collab', label: '进入项目协同' }
];

const project = computed(() =>
  authStore.currentUser?.projects.find((item) => item.id === props.projectId)
);
const projectName = computed(() => project.value?.name ?? `项目 ${props.projectId}`);
const projectCode = computed(() => project.value?.code ?? '');

const activeTabKey = computed(() => {
  const routeName = String(route.name ?? '');
  if (routeName === 'data-steward-asset-detail') {
    const current = typeof route.query.tab === 'string' ? route.query.tab : 'dashboard';
    if (['files', 'intake', 'settings'].includes(current)) return current;
    if (current === 'ownership') return 'settings';
    return 'dashboard';
  }
  return '';
});

function openTab(item: WorkspaceTab) {
  if (item.key === 'collab') {
    void openCollaboration();
    return;
  }
  if (item.name === 'data-steward-asset-detail') {
    router.push({
      name: item.name,
      params: { projectId: props.projectId },
      query: { tab: item.tab ?? 'dashboard' }
    });
    return;
  }
  if (item.name) {
    router.push({ name: item.name, params: { projectId: props.projectId }, query: item.query });
  }
}

async function openCollaboration() {
  if (collaborationLaunching.value) return;
  collaborationLaunching.value = true;
  try {
    const ticket = await issueCollaborationLaunchTicket(props.projectId);
    window.location.assign(ticket.launchUrl);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '无法进入项目协同');
  } finally {
    collaborationLaunching.value = false;
  }
}
</script>

<style scoped>
.project-workspace-nav {
  display: grid;
  gap: var(--zy-sp-3);
  min-width: 0;
  margin-bottom: var(--zy-sp-4);
  padding: var(--zy-sp-3) var(--zy-sp-4);
  border: var(--zy-border);
  border-radius: var(--zy-radius-base);
  background: var(--zy-surface);
  box-shadow: var(--zy-shadow-xs);
}

.project-workspace-nav__summary {
  display: flex;
  align-items: center;
  gap: var(--zy-sp-3);
  min-width: 0;
}

.project-workspace-nav__back.el-button {
  flex-shrink: 0;
  color: var(--zy-blue-700);
  font-weight: var(--zy-fw-semi);
}

.project-workspace-nav__project {
  display: flex;
  align-items: baseline;
  gap: var(--zy-sp-2);
  min-width: 0;
  flex: 1 1 auto;
}

.project-workspace-nav__project strong {
  color: var(--zy-ink);
  font-size: var(--zy-fs-base);
  font-weight: var(--zy-fw-semi);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.project-workspace-nav__project span {
  color: var(--zy-muted);
  font-family: var(--zy-font-mono);
  font-size: var(--zy-fs-xs);
}

.project-workspace-nav__tabs {
  display: flex;
  align-items: center;
  gap: 4px;
  min-width: 0;
  overflow-x: auto;
  padding: 4px;
  border-radius: var(--zy-radius-base);
  background: var(--zy-surface-soft);
}

.project-workspace-nav__tabs button {
  appearance: none;
  border: 0;
  border-radius: var(--zy-radius-sm);
  background: transparent;
  color: var(--zy-muted);
  cursor: pointer;
  flex: 0 0 auto;
  font-family: inherit;
  font-size: var(--zy-fs-sm);
  font-weight: var(--zy-fw-semi);
  min-height: 32px;
  padding: 0 var(--zy-sp-3);
  transition:
    background-color var(--zy-duration-2) var(--zy-ease),
    color var(--zy-duration-2) var(--zy-ease),
    box-shadow var(--zy-duration-2) var(--zy-ease);
}

.project-workspace-nav__tabs button:hover {
  background: var(--zy-surface);
  color: var(--zy-blue-700);
}

.project-workspace-nav__tabs button.is-active {
  background: var(--zy-surface);
  color: var(--zy-blue-700);
  box-shadow: var(--zy-shadow-xs);
}

.project-workspace-nav__subtabs {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  overflow-x: auto;
  padding: 0 2px;
}

.project-workspace-nav__subtabs button {
  appearance: none;
  border: var(--zy-border);
  border-radius: var(--zy-radius-sm);
  background: var(--zy-surface);
  color: var(--zy-muted);
  cursor: pointer;
  flex: 0 0 auto;
  font-family: inherit;
  font-size: var(--zy-fs-xs);
  font-weight: var(--zy-fw-semi);
  min-height: 28px;
  padding: 0 var(--zy-sp-3);
  transition:
    border-color var(--zy-duration-2) var(--zy-ease),
    color var(--zy-duration-2) var(--zy-ease),
    background-color var(--zy-duration-2) var(--zy-ease);
}

.project-workspace-nav__subtabs button:hover {
  border-color: var(--zy-blue-300);
  color: var(--zy-blue-700);
}

.project-workspace-nav__subtabs button.is-active {
  border-color: var(--zy-blue-300);
  background: var(--zy-blue-50);
  color: var(--zy-blue-700);
}

@media (max-width: 720px) {
  .project-workspace-nav__summary {
    align-items: flex-start;
    flex-direction: column;
    gap: var(--zy-sp-2);
  }
}
</style>

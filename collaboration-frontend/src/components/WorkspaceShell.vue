<template>
  <div class="project-workspace">
    <a class="skip-link" href="#workspace-main">跳到主要内容</a>

    <header class="project-header">
      <RouterLink class="project-brand" to="/projects" aria-label="返回项目大厅">
        <ZhuoyuBrandMark class="brand-mark--small" />
        <span>
          <small>卓羽项目协同</small>
          <strong>{{ projectName || '项目工作区' }}</strong>
        </span>
      </RouterLink>
      <div class="project-header__identity">
        <span v-if="roleName" class="role-badge">{{ roleName }}</span>
        <RouterLink class="text-link" to="/projects">返回项目大厅</RouterLink>
      </div>
    </header>

    <div class="project-workspace__body">
      <aside class="project-sidebar" aria-label="当前项目导航">
        <nav>
          <RouterLink
            v-for="item in navigation"
            :key="item.name"
            :to="{ name: item.name, params: { projectId: props.projectId } }"
          >
            <span aria-hidden="true">{{ item.marker }}</span>
            {{ item.label }}
          </RouterLink>
        </nav>
        <p class="project-lock"><span aria-hidden="true" />已锁定当前项目</p>
      </aside>

      <main id="workspace-main" class="project-main" tabindex="-1">
        <slot />
      </main>
    </div>

    <nav class="project-bottom-nav" aria-label="当前项目移动端导航">
      <RouterLink
        v-for="item in navigation"
        :key="item.name"
        :to="{ name: item.name, params: { projectId: props.projectId } }"
      >
        <span aria-hidden="true">{{ item.marker }}</span>
        {{ item.label }}
      </RouterLink>
    </nav>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue';

import ZhuoyuBrandMark from '@/components/ZhuoyuBrandMark.vue';
import { hasProjectPermission } from '@/lib/project-roles';

const props = defineProps<{
  projectId: number;
  projectName?: string;
  roleName?: string;
  permissions?: string[];
  bimReady?: boolean;
}>();

const allNavigation = [
  { name: 'project-overview', label: '概览', marker: '概' },
  { name: 'project-team', label: '团队', marker: '团', permission: ['TEAM', 'VIEW'] },
  { name: 'project-bim', label: 'BIM', marker: 'BIM', permission: ['BIM', 'VIEW'] }
] as const;

const navigation = computed(() => allNavigation.filter((item) => {
  if (!('permission' in item)) return true;
  if (item.name === 'project-bim' && !props.bimReady) return false;
  if (item.name === 'project-team') {
    return hasProjectPermission(props.permissions, 'TEAM', 'VIEW');
  }
  const [moduleCode, actionCode] = item.permission;
  return props.permissions?.some((permission) =>
    permission.startsWith(`${moduleCode}:${actionCode}:`)
  ) ?? false;
}));
</script>

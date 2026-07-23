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
        <a class="text-link" href="https://datahub.zhuoyusmart.top/data-steward/catalog">返回项目管理平台</a>
      </div>
    </header>

    <div class="project-workspace__body">
      <aside class="project-sidebar" aria-label="当前项目导航">
        <nav>
          <RouterLink
            v-for="item in navigation"
            :key="item.name"
            :to="{ name: item.name, params: { projectId: props.projectId } }"
            :class="{ 'router-link-active': isNavigationActive(item.name) }"
            :aria-current="isNavigationActive(item.name) ? 'page' : undefined"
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
        :class="{ 'router-link-active': isNavigationActive(item.name) }"
        :aria-current="isNavigationActive(item.name) ? 'page' : undefined"
      >
        <span aria-hidden="true">{{ item.marker }}</span>
        {{ item.label }}
      </RouterLink>
    </nav>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import { useRoute } from 'vue-router';

import ZhuoyuBrandMark from '@/components/ZhuoyuBrandMark.vue';
import { hasProjectPermission } from '@/lib/project-roles';

const props = defineProps<{
  projectId: number;
  projectName?: string;
  roleName?: string;
  permissions?: string[];
  bimReady?: boolean;
}>();
const route = useRoute();

const allNavigation = [
  { name: 'project-overview', label: '概览', marker: '概' },
  { name: 'project-files', label: '文件', marker: '文' },
  { name: 'project-models', label: '模型', marker: '模' },
  { name: 'project-team', label: '团队', marker: '团' },
  { name: 'project-business', label: '经营', marker: '经' }
] as const;

const navigation = computed(() => allNavigation.filter((item) => canNavigate(item.name)));

function isNavigationActive(name: typeof allNavigation[number]['name']): boolean {
  return route.name === name
    || (name === 'project-models' && route.name === 'project-model-detail');
}

function canNavigate(name: typeof allNavigation[number]['name']): boolean {
  if (name === 'project-overview') return true;
  if (name === 'project-files') {
    return hasProjectPermission(props.permissions, 'FILE', 'VIEW');
  }
  if (name === 'project-models') {
    return hasProjectPermission(props.permissions, 'BIM', 'VIEW');
  }
  if (name === 'project-team') {
    return hasProjectPermission(props.permissions, 'TEAM', 'VIEW');
  }
  return hasProjectPermission(props.permissions, 'BUSINESS', 'VIEW')
    && hasProjectPermission(props.permissions, 'BUSINESS', 'EDIT');
}
</script>

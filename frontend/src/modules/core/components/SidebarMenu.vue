<template>
  <el-menu
    :default-active="route.path"
    :default-openeds="defaultOpeneds"
    class="sidebar-menu"
    @select="handleSelect"
  >
    <template v-for="item in menus" :key="item.key">
      <el-sub-menu v-if="item.children?.length" :index="`group:${item.key}`">
        <template #title>
          <el-icon><component :is="resolveIcon(item.icon)" /></el-icon>
          <span>{{ item.label }}</span>
        </template>
        <el-menu-item v-for="child in item.children" :key="child.key" :index="child.path">
          <el-icon><component :is="resolveIcon(child.icon)" /></el-icon>
          <span>{{ child.label }}</span>
        </el-menu-item>
      </el-sub-menu>
      <el-menu-item v-else :index="item.path">
        <el-icon><component :is="resolveIcon(item.icon)" /></el-icon>
        <span>{{ item.label }}</span>
      </el-menu-item>
    </template>
  </el-menu>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import {
  Box,
  ChatDotRound,
  Connection,
  DataBoard,
  Document,
  Files,
  FolderOpened,
  House,
  Monitor,
  OfficeBuilding,
  Picture,
  QuestionFilled,
  Search,
  Warning,
  Tickets,
  User
} from '@element-plus/icons-vue';
import { useRoute } from 'vue-router';

import type { MenuItem } from '@/modules/core/api/types';

const props = defineProps<{
  menus: MenuItem[];
}>();

const emit = defineEmits<{
  select: [item: MenuItem];
}>();

const route = useRoute();

const defaultOpeneds = computed(() =>
  props.menus
    .filter((menu) => menu.children?.length && menu.key !== 'my-projects')
    .map((menu) => `group:${menu.key}`)
);

const icons = {
  Box,
  ChatDotRound,
  Connection,
  DataBoard,
  Document,
  Files,
  FolderOpened,
  House,
  Monitor,
  OfficeBuilding,
  Picture,
  QuestionFilled,
  Search,
  Warning,
  Tickets,
  User
};

function resolveIcon(icon: string) {
  return icons[icon as keyof typeof icons] ?? Files;
}

function handleSelect(path: string) {
  const item = props.menus
    .flatMap((menu) => [menu, ...(menu.children ?? [])])
    .find((menu) => menu.path === path);
  if (item) emit('select', item);
}
</script>

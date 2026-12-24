<template>
  <div
    ref="shellRootRef"
    class="project-workspace"
    :class="{
      'project-workspace--file-workspace': props.layoutMode === 'file-workspace'
    }"
  >
    <a ref="skipLinkElement" class="skip-link" href="#workspace-main">跳到主要内容</a>

    <aside ref="sidebarElement" class="project-sidebar" aria-label="当前项目导航">
      <RouterLink class="project-brand" to="/projects" aria-label="返回项目大厅">
        <ZhuoyuBrandMark class="project-brand__logo" />
        <span>
          <small>卓羽项目协同</small>
          <strong>{{ projectName || '项目工作区' }}</strong>
        </span>
      </RouterLink>
      <WorkspaceNavigation
        id-prefix="sidebar"
        :groups="navigationGroups"
        :project-id="props.projectId"
        :active-route="route.name"
        :unread-badge="unreadBadge"
      />
      <div class="project-sidebar__footer">
        <RouterLink class="workspace-utility-link" to="/projects">
          <CollaborationIcon name="arrow-left" />
          返回项目大厅
        </RouterLink>
        <a v-if="dataHubCatalogUrl" class="workspace-utility-link" :href="dataHubCatalogUrl">
          <CollaborationIcon name="boxes" />
          返回项目管理平台
        </a>
        <p class="project-lock"><span aria-hidden="true" />已锁定当前项目</p>
      </div>
    </aside>

    <header ref="topbarElement" class="project-topbar">
      <button
        ref="menuButton"
        class="project-topbar__menu"
        type="button"
        aria-label="打开项目导航"
        aria-controls="project-navigation-drawer"
        :aria-expanded="drawerOpen"
        @click="openDrawer"
      >
        <CollaborationIcon name="menu" />
      </button>
      <RouterLink class="project-brand" to="/projects" aria-label="返回项目大厅">
        <ZhuoyuBrandMark class="project-brand__logo" />
        <span>
          <small>卓羽项目协同</small>
          <strong>{{ projectName || '项目工作区' }}</strong>
        </span>
      </RouterLink>
      <div class="project-topbar__actions">
        <span v-if="roleName" class="role-badge">{{ roleName }}</span>
        <WorkspaceIfcActivity :project-id="props.projectId" :permissions="props.permissions" />
      </div>
    </header>

    <div ref="bodyElement" class="project-workspace__body">
      <main id="workspace-main" ref="mainElement" class="project-main" tabindex="-1">
        <slot />
      </main>
    </div>

    <nav ref="bottomElement" class="project-bottom-nav" aria-label="当前项目移动端导航">
      <template v-for="group in navigationGroups" :key="group.id">
        <RouterLink
          v-for="item in group.items"
          :key="item.name"
          :to="{ name: item.name, params: { projectId: props.projectId } }"
          :class="{ 'router-link-active': isNavigationActive(item.name) }"
          :aria-current="isNavigationActive(item.name) ? 'page' : undefined"
        >
          <span class="project-nav-icon">
            <CollaborationIcon :name="item.icon" />
            <span
              v-if="item.name === 'project-messages' && unreadBadge"
              class="project-nav-badge"
              :aria-label="`${unreadBadge} 条未读消息`"
            >{{ unreadBadge }}</span>
          </span>
          {{ item.label }}
        </RouterLink>
      </template>
    </nav>

    <Transition name="project-drawer">
      <div
        v-if="drawerOpen"
        class="project-drawer-backdrop"
        @mousedown.self="closeDrawer('button')"
      >
        <aside
        id="project-navigation-drawer"
        ref="drawerElement"
        class="project-drawer"
        role="dialog"
        aria-modal="true"
        aria-labelledby="project-drawer-title"
        @keydown="handleDrawerKeydown"
      >
        <header class="project-drawer__header">
          <div class="project-brand">
            <ZhuoyuBrandMark class="project-brand__logo" />
            <span>
              <small>卓羽项目协同</small>
              <strong id="project-drawer-title">{{ projectName || '项目工作区' }}</strong>
            </span>
          </div>
          <button
            ref="drawerCloseButton"
            type="button"
            class="project-drawer__close"
            aria-label="关闭项目导航"
            @click="closeDrawer('button')"
          >关闭</button>
        </header>
        <WorkspaceNavigation
          id-prefix="drawer"
          :groups="navigationGroups"
          :project-id="props.projectId"
          :active-route="route.name"
          :unread-badge="unreadBadge"
          @navigate="closeDrawer('route')"
        />
        <div class="project-drawer__footer">
          <RouterLink class="workspace-utility-link" to="/projects" @click="closeDrawer('route')">
            <CollaborationIcon name="arrow-left" />
            返回项目大厅
          </RouterLink>
          <a v-if="dataHubCatalogUrl" class="workspace-utility-link" :href="dataHubCatalogUrl">
            <CollaborationIcon name="boxes" />
            返回项目管理平台
          </a>
        </div>
        </aside>
      </div>
    </Transition>
  </div>
</template>

<script setup lang="ts">
import {
  computed,
  defineComponent,
  h,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  watch,
  type PropType
} from 'vue';
import { RouterLink, useRoute } from 'vue-router';

import CollaborationIcon from '@/components/CollaborationIcon.vue';
import WorkspaceIfcActivity from '@/components/models/WorkspaceIfcActivity.vue';
import {
  createWorkspaceDrawerController,
  type DrawerCloseReason
} from '@/components/workspace-drawer-controller';
import {
  visibleWorkspaceNavigation,
  type WorkspaceNavigationGroup,
  type WorkspaceNavigationItem
} from '@/components/workspace-navigation';
import ZhuoyuBrandMark from '@/components/ZhuoyuBrandMark.vue';
import { animateRouteCrossLift, bindTactilePress } from '@/lib/apple-motion';
import { isLocalIntranetOrigin } from '@/api/office-upload';
import { buildDataHubCatalogUrl } from '@/lib/datahub-link';
import { projectUnreadStore } from '@/stores/useProjectUnreadStore';
import { projectWorkspaceLifecycleStore } from '@/stores/useProjectWorkspaceLifecycleStore';

const props = withDefaults(defineProps<{
  projectId: number;
  projectName?: string;
  roleName?: string;
  permissions?: string[];
  bimReady?: boolean;
  layoutMode?: 'standard' | 'file-workspace';
}>(), {
  layoutMode: 'standard'
});
const route = useRoute();
const chatEnabled = import.meta.env.VITE_ENABLE_COLLAB_CHAT === 'true';
const teamEnabled = import.meta.env.VITE_ENABLE_COLLAB_TEAM === 'true';
const navigationGroups = computed(() => visibleWorkspaceNavigation(
  props.permissions,
  import.meta.env.VITE_ENABLE_BIM_LW_V2_VIEWER === 'true',
  chatEnabled,
  teamEnabled
));
const dataHubCatalogUrl = (
  import.meta.env.VITE_INTRANET_ONLY === 'true'
  || (typeof window !== 'undefined' && isLocalIntranetOrigin(window.location.origin))
)
  ? undefined
  : buildDataHubCatalogUrl(
    import.meta.env.VITE_DATAHUB_BASE_URL,
    import.meta.env.PROD ? 'production' : 'development'
  );
const unreadBadge = computed(() => projectUnreadStore.reliable.value
  ? projectUnreadStore.badge.value ?? undefined
  : undefined);
const drawerOpen = ref(false);
const menuButton = ref<HTMLButtonElement | null>(null);
const drawerElement = ref<HTMLElement | null>(null);
const drawerCloseButton = ref<HTMLButtonElement | null>(null);
const sidebarElement = ref<HTMLElement | null>(null);
const topbarElement = ref<HTMLElement | null>(null);
const bodyElement = ref<HTMLElement | null>(null);
const bottomElement = ref<HTMLElement | null>(null);
const shellRootRef = ref<HTMLElement | null>(null);
const mainElement = ref<HTMLElement | null>(null);
const skipLinkElement = ref<HTMLElement | null>(null);
let stopRouteMotion: (() => void) | null = null;
let stopTactilePress: (() => void) | null = null;
let wideQuery: MediaQueryList | null = null;
let mobileQuery: MediaQueryList | null = null;

const WorkspaceNavigation = defineComponent({
  name: 'WorkspaceNavigation',
  emits: ['navigate'],
  props: {
    groups: {
      type: Array as PropType<WorkspaceNavigationGroup[]>,
      required: true
    },
    idPrefix: {
      type: String,
      required: true
    },
    projectId: {
      type: Number,
      required: true
    },
    activeRoute: {
      type: [String, Symbol] as PropType<string | symbol | null | undefined>,
      default: undefined
    },
    unreadBadge: {
      type: String,
      default: undefined
    }
  },
  setup(navigationProps, { emit }) {
    return () => h('nav', { class: 'project-navigation', 'aria-label': '当前项目功能' },
      navigationProps.groups.map((group) => h('section', {
        class: 'project-navigation__group',
        'aria-labelledby': `project-navigation-${navigationProps.idPrefix}-${group.id}`
      }, [
        h('h2', {
          id: `project-navigation-${navigationProps.idPrefix}-${group.id}`
        }, group.label),
        ...group.items.map((item: WorkspaceNavigationItem) => h(RouterLink, {
          to: { name: item.name, params: { projectId: navigationProps.projectId } },
          class: { 'router-link-active': navigationProps.activeRoute === item.name },
          'aria-current': navigationProps.activeRoute === item.name ? 'page' : undefined,
          onClick: () => emit('navigate')
        }, {
          default: () => [
            h('span', { class: 'project-nav-icon' }, [
              h(CollaborationIcon, { name: item.icon }),
              item.name === 'project-messages' && navigationProps.unreadBadge
                ? h('span', {
                  class: 'project-nav-badge',
                  'aria-label': `${navigationProps.unreadBadge} 条未读消息`
                }, navigationProps.unreadBadge)
                : null
            ]),
            item.label
          ]
        }))
      ]))
    );
  }
});

const drawerController = createWorkspaceDrawerController({
  setBackgroundInert(inert) {
    for (const element of [
      skipLinkElement.value,
      sidebarElement.value,
      topbarElement.value,
      bodyElement.value,
      bottomElement.value
    ]) {
      if (element) element.inert = inert;
    }
  },
  setScrollLocked(locked) {
    document.documentElement.classList.toggle('workspace-drawer-open', locked);
  },
  focusInitial() {
    void nextTick(() => drawerCloseButton.value?.focus());
  },
  restoreTriggerFocus() {
    void nextTick(() => menuButton.value?.focus());
  },
  trapFocus(backwards) {
    const focusable = Array.from(
      drawerElement.value?.querySelectorAll<HTMLElement>(
        'a[href], button:not([disabled]), [tabindex]:not([tabindex="-1"])'
      ) ?? []
    );
    if (focusable.length === 0) return false;
    const first = focusable[0];
    const last = focusable.at(-1);
    if (backwards && document.activeElement === first) {
      last?.focus();
      return true;
    }
    if (!backwards && document.activeElement === last) {
      first?.focus();
      return true;
    }
    return false;
  }
});

watch(() => route.fullPath, () => {
  drawerController.routeChanged();
  drawerOpen.value = drawerController.isOpen;
});

watch(() => route.name, () => {
  stopRouteMotion?.();
  stopRouteMotion = animateRouteCrossLift(mainElement.value);
});

watch(projectWorkspaceLifecycleStore.active, (active) => {
  if (!active) {
    projectUnreadStore.stop();
    return;
  }
  projectUnreadStore.start({
    projectId: active.projectId,
    sessionKey: active.sessionKey,
    canViewChat: chatEnabled && active.permissions.includes('CHAT:VIEW:PROJECT'),
    workspace: active.workspace
  });
}, { immediate: true });

onMounted(() => {
  wideQuery = window.matchMedia('(max-width: 1180px)');
  wideQuery.addEventListener('change', handleDrawerBreakpoint);
  mobileQuery = window.matchMedia('(max-width: 760px)');
  mobileQuery.addEventListener('change', handleDrawerModeBreakpoint);
  stopTactilePress = bindTactilePress(shellRootRef.value);
});

onBeforeUnmount(() => {
  wideQuery?.removeEventListener('change', handleDrawerBreakpoint);
  mobileQuery?.removeEventListener('change', handleDrawerModeBreakpoint);
  projectUnreadStore.stop();
  drawerController.dispose();
  drawerOpen.value = false;
  stopRouteMotion?.();
  stopTactilePress?.();
  stopRouteMotion = null;
  stopTactilePress = null;
});

function openDrawer(): void {
  drawerController.open();
  drawerOpen.value = drawerController.isOpen;
}

function closeDrawer(reason: DrawerCloseReason): void {
  drawerController.close(reason);
  drawerOpen.value = drawerController.isOpen;
}

function handleDrawerKeydown(event: KeyboardEvent): void {
  drawerController.handleKeydown(event);
  drawerOpen.value = drawerController.isOpen;
}

function handleDrawerBreakpoint(event: MediaQueryListEvent): void {
  if (event.matches) return;
  drawerController.wideBreakpointEntered();
  drawerOpen.value = drawerController.isOpen;
}

function handleDrawerModeBreakpoint(): void {
  drawerController.wideBreakpointEntered();
  drawerOpen.value = drawerController.isOpen;
}

function isNavigationActive(name: WorkspaceNavigationItem['name']): boolean {
  return route.name === name;
}
</script>

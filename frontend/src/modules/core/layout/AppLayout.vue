<template>
  <div
    class="app-layout"
    :class="{
      'is-viewer-route': !showMobileBottomNav,
      'is-project-workspace': desktopSidebarMode === 'OFF_CANVAS',
      'is-project-sidebar-open': desktopProjectSidebarOpen
    }"
  >
    <button
      v-if="desktopSidebarMode === 'OFF_CANVAS'"
      ref="desktopSidebarEdgeRef"
      class="app-layout__sidebar-edge"
      type="button"
      aria-label="展开导航菜单"
      title="展开导航菜单"
      @mouseenter="openDesktopProjectSidebar"
      @focus="openDesktopProjectSidebar"
    ></button>
    <aside
      ref="desktopSidebarRef"
      class="app-layout__sidebar"
      @mouseenter="openDesktopProjectSidebar"
      @mouseleave="closeDesktopProjectSidebar"
      @focusin="openDesktopProjectSidebar"
      @focusout="handleDesktopSidebarFocusOut"
    >
      <div class="app-layout__brand">
        <span class="app-layout__brand-mark" aria-hidden="true"></span>
        <div>
          <strong>卓羽智能</strong>
          <span>ZHUOYU · DATA HUB</span>
        </div>
      </div>
      <SidebarMenu :menus="primaryMenus" @select="handleSidebarMenuSelect" />
      <div class="app-layout__sidebar-foot">
        <SidebarMenu
          :menus="supportMenus"
          class="app-layout__sidebar-support-menu"
          @select="handleSidebarMenuSelect"
        />
        <div class="app-layout__build-info">
          <strong>BUILD · UX4-A</strong>
          <span>项目壳层 / SaaS shell</span>
        </div>
      </div>
    </aside>

    <div class="app-layout__main">
      <header class="app-layout__header">
        <div class="app-layout__header-left">
          <button
            class="app-layout__mobile-menu-button"
            type="button"
            aria-label="打开导航菜单"
            @click="mobileMenuVisible = true"
          >
            <el-icon><MenuIcon /></el-icon>
          </button>
          <button
            v-if="showBreadcrumbBack"
            class="app-layout__breadcrumb-back"
            type="button"
            :aria-label="`返回${breadcrumbBackLabel}`"
            @click="goBreadcrumbBack"
          >
            <el-icon><Back /></el-icon>
          </button>
          <nav class="app-layout__breadcrumbs" aria-label="当前位置">
            <template v-for="(item, index) in breadcrumbItems" :key="`${item.label}-${index}`">
              <span v-if="index > 0">/</span>
              <button v-if="item.to && !item.current" type="button" @click="router.push(item.to)">
                {{ item.label }}
              </button>
              <strong v-else>{{ item.label }}</strong>
            </template>
          </nav>
        </div>
        <div class="app-layout__toolbar">
          <el-select
            v-if="showHeaderProjectSelect"
            :model-value="shellProjectId"
            class="app-layout__project-select"
            filterable
            size="small"
            placeholder="选择项目"
            @change="handleProjectSelect"
          >
            <el-option
              v-for="item in authorizedProjects"
              :key="item.id"
              :label="`${item.code} · ${item.name}`"
              :value="item.id"
            />
          </el-select>
          <div ref="globalSearchShellRef" class="global-search-shell">
            <button class="app-layout__search-entry" type="button" @click="openGlobalSearch">
              <el-icon><Search /></el-icon>
              <span>搜索项目、文件、交付事项</span>
              <kbd>⌘K</kbd>
            </button>
            <section v-if="globalSearchVisible" class="global-search-panel" aria-label="全局搜索">
              <div class="global-search-panel__field">
                <el-icon><Search /></el-icon>
                <input
                  ref="globalSearchInputRef"
                  v-model="globalSearchKeyword"
                  type="search"
                  placeholder="搜索项目、文件、模型、交付事项..."
                  @keydown.enter.prevent="openFirstGlobalSearchResult"
                  @keydown.esc.prevent="closeGlobalSearch"
                />
              </div>
              <div class="global-search-panel__meta">
                <span>{{ globalSearchScopeLabel }}</span>
                <small>按 Enter 打开第一条结果</small>
              </div>

              <div v-if="globalSearchLoading" class="global-search-panel__state">
                正在搜索...
              </div>
              <div v-else-if="globalSearchError" class="global-search-panel__state is-error">
                {{ globalSearchError }}
              </div>
              <div
                v-else-if="globalSearchKeyword.trim() && !globalSearchResult?.totalCount"
                class="global-search-panel__state"
              >
                没有找到相关项目或文件
              </div>
              <div v-else-if="!globalSearchKeyword.trim()" class="global-search-panel__state">
                输入关键词后，会在你有权限的项目、文件、模型和交付事项中搜索。
              </div>
              <div v-else class="global-search-panel__groups">
                <section
                  v-for="group in visibleGlobalSearchGroups"
                  :key="group.type"
                  class="global-search-group"
                >
                  <header>
                    <strong>{{ group.label }}</strong>
                    <span>{{ group.count }}</span>
                  </header>
                  <button
                    v-for="item in group.items"
                    :key="`${item.type}-${item.id}`"
                    class="global-search-result"
                    type="button"
                    @click="openGlobalSearchItem(item)"
                  >
                    <span class="global-search-result__type" :class="`is-${item.type.toLowerCase()}`">
                      {{ globalSearchTypeLabel(item.type) }}
                    </span>
                    <span class="global-search-result__main">
                      <strong>{{ item.title }}</strong>
                      <small>{{ item.projectName }} · {{ item.subtitle }}</small>
                    </span>
                    <span class="global-search-result__status">{{ item.status || '可打开' }}</span>
                  </button>
                </section>
              </div>
            </section>
          </div>
          <el-popover
            v-model:visible="notificationPopoverVisible"
            popper-class="app-notification-popover"
            trigger="click"
            :width="420"
            @show="loadNotificationCenter"
          >
            <template #reference>
              <el-badge :value="headerUnreadCount" :hidden="headerUnreadCount <= 0" :max="99">
                <el-button circle text :icon="Bell" aria-label="通知与消息" />
              </el-badge>
            </template>
            <section class="notification-panel" aria-label="通知与消息中心">
              <header class="notification-panel__header">
                <div>
                  <strong>通知与消息</strong>
                  <span>{{ headerUnreadCount }} 条待查看</span>
                </div>
                <el-button
                  v-if="notificationActiveTab === 'notifications' && notificationUnreadCount > 0"
                  text
                  type="primary"
                  size="small"
                  @click="handleMarkAllNotificationsRead"
                >
                  全部已读
                </el-button>
              </header>
              <div class="notification-panel__tabs" role="tablist" aria-label="通知中心分类">
                <button
                  id="notification-center-tab-notifications"
                  type="button"
                  role="tab"
                  :aria-selected="notificationActiveTab === 'notifications'"
                  aria-controls="notification-center-panel-notifications"
                  :class="{ 'is-active': notificationActiveTab === 'notifications' }"
                  @click="selectNotificationTab('notifications')"
                >
                  通知
                  <span v-if="notificationUnreadCount > 0">{{ notificationUnreadCount }}</span>
                </button>
                <button
                  id="notification-center-tab-messages"
                  type="button"
                  role="tab"
                  :aria-selected="notificationActiveTab === 'messages'"
                  aria-controls="notification-center-panel-messages"
                  :class="{ 'is-active': notificationActiveTab === 'messages' }"
                  @click="selectNotificationTab('messages')"
                >
                  消息
                  <span v-if="messageUnreadCount > 0">{{ messageUnreadCount }}</span>
                </button>
              </div>

              <div
                v-if="notificationActiveTab === 'notifications'"
                id="notification-center-panel-notifications"
                role="tabpanel"
                aria-labelledby="notification-center-tab-notifications"
              >
                <div v-if="notificationLoading" class="notification-panel__empty">正在加载通知...</div>
                <div v-else-if="!notifications.length" class="notification-panel__empty">暂无通知</div>
                <div v-else class="notification-list">
                  <article
                    v-for="item in notifications"
                    :key="item.id"
                    class="notification-item"
                    :class="[`is-${item.severity.toLowerCase()}`, { 'is-read': item.read }]"
                  >
                    <button class="notification-item__body" type="button" @click="openNotification(item)">
                      <span class="notification-item__dot" aria-hidden="true"></span>
                      <span>
                        <strong>{{ item.title }}</strong>
                        <small>{{ item.message }}</small>
                        <em>{{ formatNotificationTime(item.createdAt) }}</em>
                      </span>
                    </button>
                    <button v-if="!item.read" class="notification-item__read" type="button" @click="handleMarkNotificationRead(item.id)">
                      已读
                    </button>
                  </article>
                </div>
              </div>

              <div
                v-else
                id="notification-center-panel-messages"
                role="tabpanel"
                aria-labelledby="notification-center-tab-messages"
              >
                <div class="message-panel__summary">
                  <span>{{ messageUnreadCount }} 条未读</span>
                  <span v-if="messageMentionCount > 0">@我的 {{ messageMentionCount }}</span>
                </div>
                <div v-if="messageLoading" class="notification-panel__empty">正在加载消息...</div>
                <div v-else-if="messageError" class="notification-panel__empty is-error">
                  <span>{{ messageError }}</span>
                  <button type="button" @click="loadMessages()">重试</button>
                </div>
                <div v-else-if="!messages.length" class="notification-panel__empty">暂无项目消息</div>
                <div v-else class="message-list">
                  <button
                    v-for="item in messages"
                    :key="`${item.project.projectId}:${item.conversation.conversationId}`"
                    class="message-item"
                    type="button"
                    :disabled="messageOpeningKey === `${item.project.projectId}:${item.conversation.conversationId}`"
                    @click="openCollaborationMessage(item)"
                  >
                    <span class="message-item__project">{{ item.project.projectName }}</span>
                    <span class="message-item__badges">
                      <em v-if="item.conversation.mentionCount > 0">@{{ item.conversation.mentionCount }}</em>
                      <em v-if="item.conversation.unreadCount > 0">{{ item.conversation.unreadCount }}</em>
                    </span>
                    <strong>{{ messageConversationTitle(item) }}</strong>
                    <small>{{ messagePreview(item) }}</small>
                    <time :datetime="item.conversation.lastMessage?.createdAt || ''">
                      {{ formatNotificationTime(item.conversation.lastMessage?.createdAt || null) }}
                    </time>
                  </button>
                  <button
                    v-if="messageHasMore"
                    class="message-list__more"
                    type="button"
                    :disabled="messageLoadingMore"
                    @click="loadMoreMessages"
                  >
                    {{ messageLoadingMore ? '加载中...' : '加载更多' }}
                  </button>
                </div>
              </div>
              <footer class="notification-panel__footer">
                <button type="button" @click="openCollaborationLobby">进入协同大厅</button>
              </footer>
            </section>
          </el-popover>
          <el-tooltip content="帮助中心占位">
            <el-button circle text :icon="QuestionFilled" aria-label="帮助中心" @click="router.push({ name: 'home' })" />
          </el-tooltip>
          <el-dropdown trigger="click" @command="handleUserCommand">
            <button class="app-layout__user-button" type="button">
              <span>{{ userInitial }}</span>
              <div>
                <strong>{{ authStore.currentUser?.displayName || '当前用户' }}</strong>
                <small>{{ authStore.currentUser?.username }}</small>
              </div>
              <el-icon><ArrowDown /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="profile">个人中心</el-dropdown-item>
                <el-dropdown-item command="logout">退出登录</el-dropdown-item>
                <el-dropdown-item command="logout-all" divided>退出所有终端</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </header>

      <main class="app-layout__content">
        <section
          v-if="authStore.profileBootstrapPending && !authStore.currentUser"
          class="app-layout__bootstrap"
          aria-live="polite"
        >
          <div class="app-layout__bootstrap-heading">
            <span></span>
            <div>
              <i></i>
              <i></i>
            </div>
          </div>
          <el-skeleton :rows="7" animated />
        </section>
        <template v-else>
          <ProjectWorkspaceNav
            v-if="projectWorkspaceNavProjectId && !assetProjectContext"
            :project-id="projectWorkspaceNavProjectId"
          />
          <RouterView />
        </template>
      </main>
    </div>

    <div
      v-if="mobileMenuVisible"
      class="app-layout__mobile-drawer-backdrop"
      @click="mobileMenuVisible = false"
    >
      <aside class="app-layout__mobile-drawer" aria-label="移动端导航菜单" @click.stop>
        <div class="app-layout__brand app-layout__mobile-brand">
          <span class="app-layout__brand-mark" aria-hidden="true"></span>
          <div>
            <strong>卓羽智能</strong>
            <span>ZHUOYU · DATA HUB</span>
          </div>
        </div>
        <div class="app-layout__mobile-context">
          <span>当前位置</span>
          <strong>{{ shellProject?.name || shellCurrentLabel }}</strong>
          <small>{{ shellProject ? shellCurrentLabel : '请选择项目或功能入口' }}</small>
        </div>
        <div class="app-layout__mobile-menu" @click="handleMobileDrawerClick">
          <SidebarMenu :menus="primaryMenus" @select="handleSidebarMenuSelect" />
          <SidebarMenu :menus="supportMenus" @select="handleSidebarMenuSelect" />
        </div>
      </aside>
    </div>

    <nav v-if="showMobileBottomNav" class="app-layout__mobile-bottom-nav" aria-label="移动端主导航">
      <button
        v-for="item in mobileNavItems"
        :key="item.key"
        type="button"
        :class="{ 'is-active': item.active }"
        @click="openMobileNavItem(item)"
      >
        <el-icon><component :is="item.icon" /></el-icon>
        <span>{{ item.label }}</span>
      </button>
    </nav>

    <el-button
      v-if="showHermesEntry"
      class="hermes-global-entry"
      type="primary"
      :icon="ChatDotRound"
      @click="hermesDrawerVisible = true"
    >
      <span>Hermes 助手</span>
      <small>{{ globalHermesHint }}</small>
    </el-button>

    <HermesWorkspaceDrawer v-model="hermesDrawerVisible">
      <DataStewardPanel
        v-if="globalHermesProjectId"
        :project-id="globalHermesProjectId"
        :page-type="globalHermesPageType"
        source-view="ProjectAssetView"
        :current-route="route.fullPath"
        :project-code="globalHermesProject?.code"
        :project-name="globalHermesProject?.name"
        :page-title="globalHermesPageTitle"
      />
      <el-empty v-else description="请先选择项目" :image-size="56" />
    </HermesWorkspaceDrawer>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter, type RouteLocationRaw } from 'vue-router';
import {
  ArrowDown,
  Back,
  Bell,
  ChatDotRound,
  FolderOpened,
  Menu as MenuIcon,
  Monitor,
  OfficeBuilding,
  QuestionFilled,
  Search,
  User
} from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';

import { readSessionGeneration } from '@/app/session';
import DataStewardPanel from '@/modules/data-steward/components/DataStewardPanel.vue';
import HermesWorkspaceDrawer from '@/modules/data-steward/components/HermesWorkspaceDrawer.vue';
import ProjectWorkspaceNav from '@/modules/core/components/ProjectWorkspaceNav.vue';
import SidebarMenu from '@/modules/core/components/SidebarMenu.vue';
import { fetchAssetProjects, type AssetProject } from '@/modules/data-steward/api/dataSteward';
import { useProjectWorkspaceContext } from '@/modules/core/composables/useProjectWorkspaceContext';
import type { MenuItem } from '@/modules/core/api/types';
import { fetchGlobalSearch, type GlobalSearchGroup, type GlobalSearchItem } from '@/modules/core/api/search';
import { validateCollaborationLobbyUrl } from '@/modules/core/utils/collaborationLaunch';
import { issueCollaborationMessageLaunchTicket } from '@/modules/core/api/collaboration';
import {
  fetchCrossProjectMessages,
  fetchCrossProjectMessageUnreadSummary,
  type CrossProjectMessageItem
} from '@/modules/core/api/messages';
import {
  fetchNotifications,
  fetchNotificationUnreadCount,
  markAllNotificationsRead,
  markNotificationRead,
  type NotificationItem
} from '@/modules/core/api/notifications';
import { useAuthStore } from '@/stores/auth';
import { prefetchPrimaryRouteComponents } from '@/router';
import { projectSidebarMode } from './projectSidebarMode';

const authStore = useAuthStore();
const route = useRoute();
const router = useRouter();
const hermesDrawerVisible = ref(false);
const globalSearchVisible = ref(false);
const mobileMenuVisible = ref(false);
const desktopProjectSidebarOpen = ref(false);
const desktopSidebarRef = ref<HTMLElement | null>(null);
const desktopSidebarEdgeRef = ref<HTMLButtonElement | null>(null);
const globalSearchKeyword = ref('');
const globalSearchLoading = ref(false);
const globalSearchError = ref('');
const globalSearchResult = ref<Awaited<ReturnType<typeof fetchGlobalSearch>> | null>(null);
const globalSearchShellRef = ref<HTMLElement | null>(null);
const globalSearchInputRef = ref<HTMLInputElement | null>(null);
const favoriteProjects = ref<AssetProject[]>([]);
const notifications = ref<NotificationItem[]>([]);
const notificationUnreadCount = ref(0);
const notificationLoading = ref(false);
const notificationPopoverVisible = ref(false);
const notificationActiveTab = ref<'notifications' | 'messages'>('notifications');
const messages = ref<CrossProjectMessageItem[]>([]);
const messageUnreadCount = ref(0);
const messageMentionCount = ref(0);
const messageLoading = ref(false);
const messageLoadingMore = ref(false);
const messageError = ref('');
const messageNextCursor = ref<string | null>(null);
const messageHasMore = ref(false);
const messageOpeningKey = ref<string | null>(null);
const headerUnreadCount = computed(() => (
  Math.max(0, notificationUnreadCount.value) + Math.max(0, messageUnreadCount.value)
));
let globalSearchTimer: ReturnType<typeof window.setTimeout> | null = null;
let globalSearchRequestSeq = 0;
let messageRequestSeq = 0;
let notificationTimer: ReturnType<typeof window.setInterval> | null = null;
let routePrefetchTimer: ReturnType<typeof window.setTimeout> | null = null;
const collaborationOrigin = import.meta.env.VITE_COLLABORATION_ORIGIN
  || 'https://collab.zhuoyusmart.top';

type BreadcrumbItem = {
  label: string;
  to?: RouteLocationRaw;
  current?: boolean;
};

const { assetProjectContext, routeProjectId } = useProjectWorkspaceContext();

const hermesEnabledRouteNames = new Set([
  'data-steward-catalog',
  'data-steward-asset-detail',
  'project-master-data-initialization',
  'project-work-agent-governance'
]);

const primaryMenus = computed(() => {
  const admin = (authStore.currentUser?.systemRoleCodes ?? []).includes('SUPER_ADMIN');
  const globalMenus: MenuItem[] = [
    { key: 'project-management', label: '项目管理', path: '/data-steward/catalog', icon: 'OfficeBuilding' }
  ];
  if (admin) globalMenus.push({
    key: 'asset-governance', label: '数据治理', path: '/data-steward/quality', icon: 'DataBoard',
    children: [
      { key: 'asset-quality', label: '问题清单', path: '/data-steward/quality', icon: 'Warning' },
      { key: 'asset-object-storage', label: '对象存储与同步', path: '/data-steward/file-service', icon: 'Box' },
      { key: 'asset-scans', label: '扫描记录', path: '/data-steward/scans', icon: 'Search' },
      { key: 'asset-nonstandard', label: '资料规范', path: '/data-steward/nonstandard-directories', icon: 'FolderOpened' }
    ]
  });
  if (favoriteProjects.value.length) globalMenus.push({
    key: 'my-projects', label: '我的项目', path: '/data-steward/catalog', icon: 'OfficeBuilding',
    children: favoriteProjects.value.slice(0, 8).map(item => ({
      key: `favorite-project-${item.projectId}`, label: item.name,
      path: `/data-steward/assets/${item.projectId}`, icon: 'FolderOpened'
    }))
  });
  if (admin) globalMenus.push({
    key: 'admin-center', label: '管理中心', path: '/admin/employees', icon: 'User',
    children: [
      { key: 'employees', label: '员工与项目成员', path: '/admin/employees', icon: 'User' },
      { key: 'storage-diagnostics', label: '存储诊断', path: '/data-steward/storage-diagnostics', icon: 'Connection' },
      { key: 'single-file-read-repair', label: '文件异常处理', path: '/admin/file-read-repairs', icon: 'Connection' }
    ]
  });
  return globalMenus;
});

const supportMenus = computed<MenuItem[]>(() => [
  {
    key: 'help-center',
    label: '帮助中心',
    path: '/home',
    icon: 'QuestionFilled'
  },
  {
    key: 'hermes-assistant',
    label: 'Hermes 助手',
    path: '/data-steward/agent-preview',
    icon: 'ChatDotRound'
  }
]);

const authorizedProjects = computed(() => authStore.currentUser?.projects ?? []);

watch(
  () => authStore.currentUser?.userId,
  () => {
    void loadFavoriteProjects();
    void loadNotificationUnreadCount();
    void loadMessageUnreadSummary();
  },
  { immediate: true }
);

watch(
  [
    () => authStore.session?.accessToken,
    () => authStore.session?.currentProjectId
  ],
  clearSessionBoundUiState,
  { flush: 'sync' }
);

const routeQueryProjectId = computed(() => {
  const raw = route.query.projectId;
  const value = Array.isArray(raw) ? raw[0] : raw;
  const id = Number(value);
  return Number.isFinite(id) && id > 0 ? id : null;
});

const platformRootRouteNames = new Set([
  'data-steward-assets',
  'bim-collaboration',
  'data-steward-catalog',
  'data-steward-file-service',
  'data-steward-storage-diagnostics',
  'data-steward-quality',
  'data-steward-quality-diagnostics',
  'data-steward-scans',
  'data-steward-agent-preview',
  'admin-employees',
  'user-profile',
  'home',
  'access-pending'
]);

const platformProjectQueryRouteNames = new Set([
  'bim-collaboration',
  'glandar-model-preview',
  'native-model-preview'
]);

const routeName = computed(() => String(route.name ?? ''));
const modelViewerRouteNames = new Set(['glandar-model-preview', 'native-model-preview']);
const showMobileBottomNav = computed(() => !modelViewerRouteNames.has(routeName.value));

const routeQueryFileName = computed(() => {
  const raw = route.query.fileName;
  const value = Array.isArray(raw) ? raw[0] : raw;
  return typeof value === 'string' ? value.trim() : '';
});

const viewerOrigin = computed(() => {
  const raw = route.query.origin;
  const value = Array.isArray(raw) ? raw[0] : raw;
  return typeof value === 'string' ? value : '';
});

const viewerFromReadyModelCatalog = computed(() => (
  routeName.value === 'glandar-model-preview' && viewerOrigin.value === 'ready-model-catalog'
));

const shellProjectId = computed(() => {
  if (routeProjectId.value) return routeProjectId.value;
  if (platformProjectQueryRouteNames.has(routeName.value)) return routeQueryProjectId.value;
  return null;
});

const desktopSidebarMode = computed(() => projectSidebarMode(shellProjectId.value));

watch(
  [() => route.fullPath, () => desktopSidebarMode.value],
  () => {
    desktopProjectSidebarOpen.value = false;
  }
);

function openDesktopProjectSidebar() {
  if (desktopSidebarMode.value === 'OFF_CANVAS') {
    desktopProjectSidebarOpen.value = true;
  }
}

function closeDesktopProjectSidebar() {
  if (desktopSidebarMode.value === 'OFF_CANVAS') {
    desktopProjectSidebarOpen.value = false;
  }
}

function handleDesktopSidebarFocusOut(event: FocusEvent) {
  const nextTarget = event.relatedTarget;
  if (
    nextTarget instanceof Node
    && (desktopSidebarRef.value?.contains(nextTarget)
      || desktopSidebarEdgeRef.value?.contains(nextTarget))
  ) {
    return;
  }
  closeDesktopProjectSidebar();
}

const shellProject = computed(() => {
  const projectId = shellProjectId.value;
  if (!projectId || !authStore.currentUser) return null;
  return authStore.currentUser.projects.find((item) => item.id === projectId)
    ?? (authStore.currentUser.currentProject?.id === projectId ? authStore.currentUser.currentProject : null);
});

const projectWorkspaceNavProjectId = computed(() => {
  const id = routeProjectId.value ?? (routeName.value === 'bim-collaboration' ? routeQueryProjectId.value : null);
  return typeof id === 'number' && Number.isFinite(id) ? id : null;
});

const globalHermesProjectId = computed(() => {
  const id = shellProjectId.value ?? routeProjectId.value;
  return typeof id === 'number' && Number.isFinite(id) ? id : null;
});

const globalHermesProject = computed(() => {
  const projectId = globalHermesProjectId.value;
  if (!projectId || !authStore.currentUser) return null;
  return authStore.currentUser.projects.find((item) => item.id === projectId)
    ?? (authStore.currentUser.currentProject?.id === projectId ? authStore.currentUser.currentProject : null);
});

const showHermesEntry = computed(() => {
  return Boolean(globalHermesProjectId.value && hermesEnabledRouteNames.has(routeName.value));
});

const globalHermesPageType = computed(() => {
  const labels: Record<string, string> = {
    'data-steward-catalog': 'project_management',
    'data-steward-asset-detail': 'project_detail',
    'project-master-data-initialization': 'real_project_onboarding',
    'project-work-agent-governance': 'agent_governance'
  };
  return labels[routeName.value] ?? 'data_steward_workspace';
});

const globalHermesPageTitle = computed(() => {
  const labels: Record<string, string> = {
    'data-steward-catalog': '项目管理',
    'data-steward-asset-detail': '项目工作台',
    'project-master-data-initialization': '真实项目接入向导',
    'project-work-agent-governance': '交付治理助手'
  };
  return labels[routeName.value] ?? '数据管家工作区';
});

const globalHermesHint = computed(() => globalHermesPageTitle.value);

const shellTitle = computed(() => {
  if (routeProjectId.value) {
    return globalHermesProject.value?.name ?? `项目 ${routeProjectId.value}`;
  }
  const labels: Record<string, string> = {
    'data-steward-scans': '扫描任务',
    'data-steward-quality': '数据质量',
    'data-steward-quality-diagnostics': '数据质量诊断',
    'data-steward-catalog': '项目管理',
    'data-steward-file-service': '对象存储',
    'data-steward-storage-diagnostics': '对象存储诊断',
    'admin-file-read-repairs': '单文件读取修复',
    'data-steward-nonstandard-directories': '非标准资料治理',
    'bim-collaboration': 'BIM协同管理',
    'admin-employees': '员工权限管理',
    'user-profile': '个人中心',
    'access-pending': '等待项目授权'
  };
  return labels[String(route.name ?? '')] ?? '卓羽智能';
});

const shellCurrentLabel = computed(() => {
  if (modelViewerRouteNames.has(routeName.value)) {
    return routeQueryFileName.value || '模型预览';
  }
  if (routeName.value === 'data-steward-asset-detail') {
    const tab = typeof route.query.tab === 'string' ? route.query.tab : 'dashboard';
    const labels: Record<string, string> = {
      dashboard: '总览与属性',
      files: '文件治理',
      progress: '项目进度',
      intake: '接入与同步',
      settings: '成员与设置',
      'master-data': '工程主数据',
      ownership: '工程主数据',
      delivery: '交付闭环',
      bim: 'BIM 协同',
      archive: '档案目录',
      scans: '扫描任务',
      mappings: '路径映射'
    };
    return labels[tab] ?? '概览';
  }
  if (routeName.value.startsWith('project-work-')) {
    if (routeName.value === 'project-work-delivery-package') return '档案目录';
    return '交付闭环';
  }
  if (routeName.value.startsWith('project-master-data-')) return '工程主数据';
  if (routeName.value === 'bim-collaboration') return 'BIM 协同';
  return shellTitle.value;
});

const projectDashboardRoute = computed<RouteLocationRaw | null>(() => {
  const projectId = shellProjectId.value ?? routeProjectId.value;
  return projectId
    ? { name: 'data-steward-asset-detail', params: { projectId }, query: { tab: 'dashboard' } }
    : null;
});

const breadcrumbItems = computed<BreadcrumbItem[]>(() => {
  if (viewerFromReadyModelCatalog.value) {
    return [
      { label: 'BIM 协同', to: { name: 'bim-collaboration' } },
      { label: '已轻量化模型' },
      { label: shellCurrentLabel.value, current: true }
    ];
  }
  if (shellProject.value) {
    const projectLabel = shellProject.value.name;
    if (routeName.value === 'glandar-model-preview') {
      return [
        { label: projectLabel, to: projectDashboardRoute.value ?? undefined },
        { label: 'BIM 协同', to: { name: 'bim-collaboration', query: { projectId: shellProject.value.id } } },
        { label: shellCurrentLabel.value, current: true }
      ];
    }
    if (routeName.value === 'native-model-preview') {
      return [
        { label: projectLabel, to: projectDashboardRoute.value ?? undefined },
        {
          label: 'BIM 协同 / 模型预览',
          to: { name: 'data-steward-asset-detail', params: { projectId: shellProject.value.id }, query: { tab: 'files' } }
        },
        { label: shellCurrentLabel.value, current: true }
      ];
    }
    return [
      {
        label: projectLabel,
        to: shellCurrentLabel.value === '总览与属性' ? undefined : projectDashboardRoute.value ?? undefined,
        current: shellCurrentLabel.value === '总览与属性'
      },
      { label: shellCurrentLabel.value, current: true }
    ];
  }
  return [{ label: shellTitle.value, current: true }];
});

const showBreadcrumbBack = computed(() => {
  if (shellProject.value) return true;
  return !platformRootRouteNames.has(routeName.value);
});

const breadcrumbBackLabel = computed(() => {
  if (viewerFromReadyModelCatalog.value) return '已轻量化模型';
  if (routeName.value === 'native-model-preview') return '文件管理';
  if (routeName.value === 'glandar-model-preview') return 'BIM 协同';
  if (!shellProject.value) return '项目管理';
  if (shellCurrentLabel.value === '总览与属性') return '项目管理';
  return '总览与属性';
});

const showHeaderProjectSelect = computed(() =>
  Boolean(authorizedProjects.value.length && !platformRootRouteNames.has(routeName.value))
);

const globalSearchScopeLabel = computed(() => {
  if (shellProject.value) return `搜索全部授权项目 · 当前在 ${shellProject.value.name}`;
  return '搜索全部授权项目';
});

const visibleGlobalSearchGroups = computed<GlobalSearchGroup[]>(() =>
  (globalSearchResult.value?.groups ?? []).filter((group) => group.count > 0)
);

const mobileNavItems = computed(() => {
  const projectId = shellProjectId.value ?? routeProjectId.value;
  return [
    {
      key: 'projects',
      label: '项目',
      icon: OfficeBuilding,
      to: { name: 'data-steward-catalog' },
      active: routeName.value === 'data-steward-catalog' || routeName.value === 'data-steward-assets'
    },
    {
      key: 'files',
      label: '治理',
      icon: FolderOpened,
      to: projectId
        ? { name: 'data-steward-asset-detail', params: { projectId }, query: { tab: 'files' } }
        : { name: 'data-steward-catalog', query: { selectProject: '1' } },
      active: routeName.value === 'data-steward-asset-detail' && route.query.tab === 'files'
    },
    {
      key: 'intake',
      label: '同步',
      icon: Monitor,
      to: projectId
        ? { name: 'data-steward-asset-detail', params: { projectId }, query: { tab: 'intake' } }
        : { name: 'data-steward-catalog', query: { selectProject: '1' } },
      active: routeName.value === 'data-steward-asset-detail' && route.query.tab === 'intake'
    },
    {
      key: 'me',
      label: '我的',
      icon: User,
      to: { name: 'user-profile' },
      active: routeName.value === 'user-profile'
    }
  ];
});

async function handleLogout() {
  await authStore.signOut();
  router.replace({ name: 'login' });
}

async function handleLogoutAll() {
  try {
    await ElMessageBox.confirm(
      '这会让当前账号在 DataHub、协同平台和移动端的所有设备退出，是否继续？',
      '退出所有终端',
      {
        confirmButtonText: '全部退出',
        cancelButtonText: '取消',
        type: 'warning'
      }
    );
  } catch {
    return;
  }
  await authStore.revokeEverySession();
  ElMessage.success('所有终端已退出');
  await router.replace({ name: 'login' });
}

async function handleUserCommand(command: string) {
  if (command === 'profile') {
    router.push({ name: 'user-profile' });
    return;
  }
  if (command === 'logout') {
    await handleLogout();
    return;
  }
  if (command === 'logout-all') {
    await handleLogoutAll();
  }
}

function goBreadcrumbBack() {
  if (routeName.value === 'native-model-preview') {
    const projectId = shellProjectId.value ?? routeProjectId.value;
    router.push(projectId
      ? { name: 'data-steward-asset-detail', params: { projectId }, query: { tab: 'files' } }
      : { name: 'data-steward-catalog' });
    return;
  }
  if (routeName.value === 'glandar-model-preview') {
    if (viewerFromReadyModelCatalog.value) {
      router.push({ name: 'bim-collaboration' });
      return;
    }
    const projectId = shellProjectId.value ?? routeProjectId.value;
    router.push({
      name: 'bim-collaboration',
      query: projectId ? { projectId } : undefined
    });
    return;
  }
  if (!shellProject.value) {
    router.push({ name: 'data-steward-catalog' });
    return;
  }
  if (shellCurrentLabel.value === '总览与属性') {
    router.push({ name: 'data-steward-catalog' });
    return;
  }
  const projectId = shellProjectId.value ?? routeProjectId.value;
  if (projectId) {
    router.push({ name: 'data-steward-asset-detail', params: { projectId }, query: { tab: 'dashboard' } });
    return;
  }
  router.push({ name: 'data-steward-catalog' });
}

function goProjectDashboard(projectId: number) {
  router.push({ name: 'data-steward-asset-detail', params: { projectId }, query: { tab: 'dashboard' } });
}

async function handleProjectSelect(value: number | string) {
  const projectId = Number(value);
  if (!Number.isFinite(projectId) || projectId <= 0) return;
  try {
    if (projectId !== authStore.currentProjectId) {
      await authStore.changeProject(projectId);
    }
    if (routeName.value === 'bim-collaboration') {
      router.push({ name: 'bim-collaboration', query: { projectId } });
      return;
    }
    if (routeProjectId.value && route.name) {
      router.push({ name: route.name, params: { ...route.params, projectId }, query: route.query });
      return;
    }
    goProjectDashboard(projectId);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '项目切换失败');
  }
}

function openGlobalSearch() {
  globalSearchVisible.value = true;
  nextTick(() => globalSearchInputRef.value?.focus());
}

function closeGlobalSearch() {
  globalSearchVisible.value = false;
}

async function runGlobalSearch() {
  const keyword = globalSearchKeyword.value.trim();
  globalSearchError.value = '';
  if (!keyword) {
    globalSearchResult.value = null;
    globalSearchLoading.value = false;
    return;
  }
  const seq = ++globalSearchRequestSeq;
  const requestGeneration = readSessionGeneration();
  globalSearchLoading.value = true;
  try {
    const result = await fetchGlobalSearch({ keyword, limit: 5 });
    if (
      seq === globalSearchRequestSeq
      && requestGeneration === readSessionGeneration()
    ) {
      globalSearchResult.value = result;
    }
  } catch (error) {
    if (
      seq === globalSearchRequestSeq
      && requestGeneration === readSessionGeneration()
    ) {
      globalSearchResult.value = null;
      globalSearchError.value = error instanceof Error ? error.message : '搜索失败，请稍后重试';
    }
  } finally {
    if (
      seq === globalSearchRequestSeq
      && requestGeneration === readSessionGeneration()
    ) {
      globalSearchLoading.value = false;
    }
  }
}

function scheduleGlobalSearch() {
  if (globalSearchTimer) window.clearTimeout(globalSearchTimer);
  globalSearchTimer = window.setTimeout(() => {
    void runGlobalSearch();
  }, 260);
}

function openFirstGlobalSearchResult() {
  const item = visibleGlobalSearchGroups.value.flatMap((group) => group.items)[0];
  if (item) openGlobalSearchItem(item);
}

function openGlobalSearchItem(item: GlobalSearchItem) {
  closeGlobalSearch();
  router.push({
    name: item.routeName,
    params: Object.fromEntries(Object.entries(item.routeParams ?? {}).map(([key, value]) => [key, typeof value === 'boolean' ? String(value) : value])),
    query: Object.fromEntries(Object.entries(item.routeQuery ?? {}).map(([key, value]) => [key, typeof value === 'boolean' ? String(value) : value]))
  });
}

function openMobileNavItem(item: { to: RouteLocationRaw }) {
  mobileMenuVisible.value = false;
  router.push(item.to);
}

function handleSidebarMenuSelect(item: MenuItem) {
  mobileMenuVisible.value = false;
  if (item.key === 'bim-collaboration') {
    try {
      const lobbyUrl = validateCollaborationLobbyUrl(
        collaborationOrigin,
        collaborationOrigin,
        import.meta.env.DEV
      );
      window.location.assign(lobbyUrl.toString());
    } catch (error) {
      ElMessage.error(error instanceof Error ? error.message : '协同平台大厅地址无效');
    }
    return;
  }
  void router.push(item.path);
}

function handleMobileDrawerClick(event: MouseEvent) {
  const target = event.target as HTMLElement | null;
  if (target?.closest('.el-menu-item')) {
    mobileMenuVisible.value = false;
  }
}

function globalSearchTypeLabel(type: GlobalSearchItem['type']) {
  const labels: Record<GlobalSearchItem['type'], string> = {
    PROJECT: '项目',
    FILE: '文件',
    MODEL: '模型',
    DELIVERY: '交付',
    RECTIFICATION: '整改'
  };
  return labels[type] ?? '结果';
}

function handleGlobalSearchShortcut(event: KeyboardEvent) {
  if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
    event.preventDefault();
    openGlobalSearch();
    return;
  }
  if (event.key === 'Escape' && globalSearchVisible.value) {
    closeGlobalSearch();
  }
}

function handleGlobalSearchOutside(event: MouseEvent) {
  if (!globalSearchVisible.value) return;
  const target = event.target as Node | null;
  if (target && globalSearchShellRef.value?.contains(target)) return;
  closeGlobalSearch();
}

async function loadFavoriteProjects() {
  if (!authStore.currentUser) {
    favoriteProjects.value = [];
    return;
  }
  const requestGeneration = readSessionGeneration();
  try {
    const rows = await fetchAssetProjects();
    if (requestGeneration === readSessionGeneration()) {
      favoriteProjects.value = rows.filter((item) => item.favorite);
    }
  } catch {
    if (requestGeneration === readSessionGeneration()) {
      favoriteProjects.value = [];
    }
  }
}

async function loadNotificationUnreadCount() {
  if (!authStore.currentUser) {
    notificationUnreadCount.value = 0;
    return;
  }
  const requestGeneration = readSessionGeneration();
  try {
    const result = await fetchNotificationUnreadCount();
    if (requestGeneration === readSessionGeneration()) {
      notificationUnreadCount.value = result.unreadCount;
    }
  } catch {
    if (requestGeneration === readSessionGeneration()) {
      notificationUnreadCount.value = 0;
    }
  }
}

async function loadMessageUnreadSummary() {
  if (!authStore.currentUser) {
    messageUnreadCount.value = 0;
    messageMentionCount.value = 0;
    return;
  }
  const requestGeneration = readSessionGeneration();
  try {
    const result = await fetchCrossProjectMessageUnreadSummary();
    if (requestGeneration === readSessionGeneration()) {
      messageUnreadCount.value = result.unreadCount;
      messageMentionCount.value = result.mentionCount;
    }
  } catch {
    if (requestGeneration === readSessionGeneration()) {
      messageUnreadCount.value = 0;
      messageMentionCount.value = 0;
    }
  }
}

async function loadNotifications() {
  if (!authStore.currentUser) {
    notifications.value = [];
    notificationUnreadCount.value = 0;
    return;
  }
  const requestGeneration = readSessionGeneration();
  notificationLoading.value = true;
  try {
    const result = await fetchNotifications({ limit: 20 });
    if (requestGeneration === readSessionGeneration()) {
      notifications.value = result.items;
      notificationUnreadCount.value = result.unreadCount;
    }
  } catch (error) {
    if (requestGeneration === readSessionGeneration()) {
      notifications.value = [];
      ElMessage.error(error instanceof Error ? error.message : '通知加载失败');
    }
  } finally {
    if (requestGeneration === readSessionGeneration()) {
      notificationLoading.value = false;
    }
  }
}

async function loadNotificationCenter() {
  const activeLoad = notificationActiveTab.value === 'messages'
    ? loadMessages()
    : loadNotifications();
  await Promise.allSettled([
    activeLoad,
    loadNotificationUnreadCount(),
    loadMessageUnreadSummary()
  ]);
}

function selectNotificationTab(tab: 'notifications' | 'messages') {
  notificationActiveTab.value = tab;
  if (tab === 'messages') {
    void loadMessages();
  } else {
    void loadNotifications();
  }
}

async function loadMessages(append = false) {
  if (!authStore.currentUser) {
    messages.value = [];
    messageNextCursor.value = null;
    messageHasMore.value = false;
    return;
  }
  if (append && (!messageHasMore.value || !messageNextCursor.value)) return;
  const requestGeneration = readSessionGeneration();
  const requestId = ++messageRequestSeq;
  const cursor = append ? messageNextCursor.value : null;
  if (append) messageLoadingMore.value = true;
  else messageLoading.value = true;
  messageError.value = '';
  try {
    const result = await fetchCrossProjectMessages({ cursor, limit: 20 });
    if (
      requestId !== messageRequestSeq
      || requestGeneration !== readSessionGeneration()
    ) return;
    messages.value = append
      ? mergeMessageItems([...messages.value, ...result.items])
      : result.items;
    messageNextCursor.value = result.nextCursor;
    messageHasMore.value = result.hasMore;
  } catch (error) {
    if (
      requestId === messageRequestSeq
      && requestGeneration === readSessionGeneration()
    ) {
      if (!append) messages.value = [];
      messageError.value = error instanceof Error ? error.message : '消息加载失败';
    }
  } finally {
    if (
      requestId === messageRequestSeq
      && requestGeneration === readSessionGeneration()
    ) {
      messageLoading.value = false;
      messageLoadingMore.value = false;
    }
  }
}

async function loadMoreMessages() {
  await loadMessages(true);
}

async function openCollaborationMessage(item: CrossProjectMessageItem) {
  const requestGeneration = readSessionGeneration();
  const openingKey = `${item.project.projectId}:${item.conversation.conversationId}`;
  if (messageOpeningKey.value) return;
  messageOpeningKey.value = openingKey;
  try {
    const ticket = await issueCollaborationMessageLaunchTicket(
      item.project.projectId,
      item.conversation.conversationId
    );
    if (requestGeneration !== readSessionGeneration()) return;
    notificationPopoverVisible.value = false;
    window.location.assign(ticket.launchUrl);
  } catch (error) {
    if (requestGeneration === readSessionGeneration()) {
      ElMessage.error(error instanceof Error ? error.message : '暂时无法打开项目消息');
      await loadMessages();
    }
  } finally {
    if (
      requestGeneration === readSessionGeneration()
      && messageOpeningKey.value === openingKey
    ) messageOpeningKey.value = null;
  }
}

function openCollaborationLobby() {
  const lobbyUrl = validateCollaborationLobbyUrl(
    collaborationOrigin,
    collaborationOrigin,
    import.meta.env.DEV
  );
  notificationPopoverVisible.value = false;
  window.location.assign(lobbyUrl.toString());
}

function messageConversationTitle(item: CrossProjectMessageItem) {
  return item.conversation.type === 'DIRECT'
    ? item.conversation.counterpart?.displayName || item.conversation.title
    : item.conversation.title;
}

function messagePreview(item: CrossProjectMessageItem) {
  const lastMessage = item.conversation.lastMessage;
  if (!lastMessage) return '暂无消息内容';
  return `${lastMessage.sender.displayName}：${lastMessage.text}`;
}

function mergeMessageItems(items: CrossProjectMessageItem[]) {
  return [...new Map(items.map((item) => [
    `${item.project.projectId}:${item.conversation.conversationId}`,
    item
  ])).values()];
}

async function handleMarkNotificationRead(notificationId: number) {
  try {
    await markNotificationRead(notificationId);
    await loadNotifications();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '标记已读失败');
  }
}

async function handleMarkAllNotificationsRead() {
  try {
    await markAllNotificationsRead();
    await loadNotifications();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '标记全部已读失败');
  }
}

async function openNotification(item: NotificationItem) {
  if (!item.read) {
    await handleMarkNotificationRead(item.id);
  }
  if (item.actionUrl) {
    notificationPopoverVisible.value = false;
    router.push(item.actionUrl);
  }
}

function formatNotificationTime(value: string | null) {
  if (!value) return '';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '';
  return date.toLocaleString('zh-CN', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit'
  });
}

function handleProjectFavoritesUpdated() {
  void loadFavoriteProjects();
}

function clearSessionBoundUiState() {
  globalSearchRequestSeq += 1;
  if (globalSearchTimer) {
    window.clearTimeout(globalSearchTimer);
    globalSearchTimer = null;
  }
  globalSearchVisible.value = false;
  globalSearchKeyword.value = '';
  globalSearchLoading.value = false;
  globalSearchError.value = '';
  globalSearchResult.value = null;
  favoriteProjects.value = [];
  notifications.value = [];
  notificationUnreadCount.value = 0;
  notificationLoading.value = false;
  notificationPopoverVisible.value = false;
  notificationActiveTab.value = 'notifications';
  messageRequestSeq += 1;
  messages.value = [];
  messageUnreadCount.value = 0;
  messageMentionCount.value = 0;
  messageLoading.value = false;
  messageLoadingMore.value = false;
  messageError.value = '';
  messageNextCursor.value = null;
  messageHasMore.value = false;
  messageOpeningKey.value = null;
}

watch(globalSearchKeyword, scheduleGlobalSearch);

onMounted(() => {
  window.addEventListener('keydown', handleGlobalSearchShortcut);
  window.addEventListener('mousedown', handleGlobalSearchOutside);
  window.addEventListener('project-favorites-updated', handleProjectFavoritesUpdated);
  notificationTimer = window.setInterval(() => {
    void loadNotificationUnreadCount();
    void loadMessageUnreadSummary();
  }, 60_000);
  routePrefetchTimer = window.setTimeout(() => {
    void prefetchPrimaryRouteComponents();
  }, 300);
});

onBeforeUnmount(() => {
  if (globalSearchTimer) window.clearTimeout(globalSearchTimer);
  if (notificationTimer) window.clearInterval(notificationTimer);
  if (routePrefetchTimer) window.clearTimeout(routePrefetchTimer);
  window.removeEventListener('keydown', handleGlobalSearchShortcut);
  window.removeEventListener('mousedown', handleGlobalSearchOutside);
  window.removeEventListener('project-favorites-updated', handleProjectFavoritesUpdated);
});

const userInitial = computed(() => {
  const name = authStore.currentUser?.displayName || authStore.currentUser?.username || 'U';
  return name.trim().slice(0, 1).toUpperCase();
});

function hasEmployeeManagementPermission() {
  const permissions = authStore.currentUser?.permissions ?? [];
  return permissions.includes('CORE_USER_MANAGE') || permissions.includes('CORE_PROJECT_ROLE_MANAGE');
}
</script>

<style scoped>
.app-layout__bootstrap {
  display: grid;
  gap: 22px;
  min-height: min(620px, calc(100vh - 68px));
  padding: 24px;
  background: #f6f8fb;
}

.app-layout__bootstrap-heading {
  display: flex;
  align-items: center;
  gap: 14px;
}

.app-layout__bootstrap-heading > span {
  width: 48px;
  height: 48px;
  border-radius: 8px;
  background: #e2e8f0;
}

.app-layout__bootstrap-heading > div {
  display: grid;
  gap: 8px;
}

.app-layout__bootstrap-heading i {
  display: block;
  width: 180px;
  height: 12px;
  border-radius: 4px;
  background: #e2e8f0;
}

.app-layout__bootstrap-heading i:last-child {
  width: 118px;
  height: 9px;
}

.global-search-shell {
  position: relative;
}

.global-search-panel {
  background: rgba(255, 255, 255, 0.96);
  border: 1px solid rgba(148, 163, 184, 0.28);
  border-radius: 22px;
  box-shadow: 0 22px 60px rgba(15, 23, 42, 0.16);
  left: 50%;
  overflow: hidden;
  position: absolute;
  top: calc(100% + 12px);
  transform: translateX(-50%);
  width: min(620px, calc(100vw - 380px));
  z-index: 80;
}

.global-search-panel__field {
  align-items: center;
  border-bottom: 1px solid rgba(226, 232, 240, 0.92);
  display: flex;
  gap: 10px;
  padding: 14px 16px;
}

.global-search-panel__field .el-icon {
  color: #2563eb;
  font-size: 18px;
}

.global-search-panel__field input {
  background: transparent;
  border: 0;
  color: #0f172a;
  flex: 1;
  font-size: 15px;
  line-height: 24px;
  min-width: 0;
  outline: none;
}

.global-search-panel__field input::placeholder {
  color: #94a3b8;
}

.global-search-panel__meta {
  align-items: center;
  color: #64748b;
  display: flex;
  font-size: 12px;
  justify-content: space-between;
  padding: 9px 16px 0;
}

.global-search-panel__meta small {
  color: #94a3b8;
}

.global-search-panel__state {
  color: #64748b;
  font-size: 14px;
  padding: 28px 16px 30px;
  text-align: center;
}

.global-search-panel__state.is-error {
  color: #dc2626;
}

.global-search-panel__groups {
  max-height: min(60vh, 560px);
  overflow: auto;
  padding: 10px 10px 12px;
}

.global-search-group + .global-search-group {
  border-top: 1px solid rgba(226, 232, 240, 0.82);
  margin-top: 8px;
  padding-top: 8px;
}

.global-search-group header {
  align-items: center;
  color: #64748b;
  display: flex;
  font-size: 12px;
  justify-content: space-between;
  padding: 6px 8px;
}

.global-search-group header strong {
  color: #334155;
  font-size: 12px;
}

.global-search-group header span {
  background: #eff6ff;
  border-radius: 999px;
  color: #2563eb;
  font-weight: 700;
  min-width: 24px;
  padding: 2px 8px;
  text-align: center;
}

.global-search-result {
  align-items: center;
  background: transparent;
  border: 0;
  border-radius: 14px;
  color: inherit;
  cursor: pointer;
  display: grid;
  gap: 12px;
  grid-template-columns: auto minmax(0, 1fr) auto;
  padding: 10px 8px;
  text-align: left;
  width: 100%;
}

.global-search-result:hover,
.global-search-result:focus-visible {
  background: #f8fafc;
  outline: none;
}

.global-search-result__type {
  align-items: center;
  border-radius: 12px;
  display: inline-flex;
  font-size: 12px;
  font-weight: 700;
  height: 32px;
  justify-content: center;
  width: 44px;
}

.global-search-result__type.is-project {
  background: #dbeafe;
  color: #1d4ed8;
}

.global-search-result__type.is-file {
  background: #ecfdf5;
  color: #047857;
}

.global-search-result__type.is-model {
  background: #eef2ff;
  color: #4f46e5;
}

.global-search-result__type.is-delivery {
  background: #fff7ed;
  color: #c2410c;
}

.global-search-result__type.is-rectification {
  background: #fef2f2;
  color: #b91c1c;
}

.global-search-result__main {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.global-search-result__main strong,
.global-search-result__main small {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.global-search-result__main strong {
  color: #0f172a;
  font-size: 14px;
}

.global-search-result__main small {
  color: #64748b;
  font-size: 12px;
}

.global-search-result__status {
  color: #64748b;
  font-size: 12px;
  max-width: 110px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

:global(.app-notification-popover) {
  border: 1px solid rgba(148, 163, 184, 0.24) !important;
  border-radius: 8px !important;
  box-shadow: 0 22px 60px rgba(15, 23, 42, 0.16) !important;
  max-width: calc(100vw - 24px);
  padding: 0 !important;
}

:global(.notification-panel) {
  display: grid;
  gap: 0;
  max-height: 460px;
  overflow: hidden;
}

:global(.notification-panel__header) {
  align-items: center;
  border-bottom: 1px solid #e2e8f0;
  display: flex;
  justify-content: space-between;
  padding: 14px 16px 12px;
}

:global(.notification-panel__header div) {
  display: grid;
  gap: 2px;
}

:global(.notification-panel__header strong) {
  color: #0f172a;
  font-size: 15px;
}

:global(.notification-panel__header span) {
  color: #64748b;
  font-size: 12px;
}

:global(.notification-panel__tabs) {
  background: #f1f5f9;
  display: grid;
  gap: 4px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  padding: 4px;
}

:global(.notification-panel__tabs button) {
  align-items: center;
  background: transparent;
  border: 0;
  border-radius: 6px;
  color: #64748b;
  cursor: pointer;
  display: inline-flex;
  font: inherit;
  font-size: 13px;
  font-weight: 600;
  gap: 7px;
  justify-content: center;
  min-height: 44px;
}

:global(.notification-panel__tabs button.is-active) {
  background: #fff;
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.12);
  color: #1d4ed8;
}

:global(.notification-panel__tabs button:focus-visible),
:global(.message-item:focus-visible),
:global(.notification-panel__footer button:focus-visible) {
  outline: 2px solid #2563eb;
  outline-offset: -2px;
}

:global(.notification-panel__tabs button span) {
  align-items: center;
  background: #dbeafe;
  border-radius: 999px;
  color: #1d4ed8;
  display: inline-flex;
  font-size: 11px;
  height: 20px;
  justify-content: center;
  min-width: 20px;
  padding: 0 5px;
}

:global(.notification-panel__empty) {
  color: #64748b;
  font-size: 13px;
  padding: 34px 16px;
  text-align: center;
}

:global(.notification-list) {
  max-height: 380px;
  overflow: auto;
  padding: 6px;
}

:global(.notification-item) {
  align-items: flex-start;
  border-radius: 6px;
  display: grid;
  gap: 8px;
  grid-template-columns: minmax(0, 1fr) auto;
  padding: 8px;
}

:global(.notification-item:hover) {
  background: #f8fafc;
}

:global(.notification-item__body) {
  align-items: flex-start;
  background: transparent;
  border: 0;
  color: inherit;
  cursor: pointer;
  display: grid;
  gap: 10px;
  grid-template-columns: auto minmax(0, 1fr);
  padding: 0;
  text-align: left;
}

:global(.notification-item__dot) {
  background: #2563eb;
  border-radius: 999px;
  height: 8px;
  margin-top: 7px;
  width: 8px;
}

:global(.notification-item.is-warning .notification-item__dot) {
  background: #f59e0b;
}

:global(.notification-item.is-critical .notification-item__dot) {
  background: #ef4444;
}

:global(.notification-item.is-read .notification-item__dot) {
  background: #cbd5e1;
}

:global(.notification-item__body span:last-child) {
  display: grid;
  gap: 4px;
  min-width: 0;
}

:global(.notification-item__body strong) {
  color: #0f172a;
  font-size: 13px;
  line-height: 18px;
}

:global(.notification-item__body small) {
  color: #475569;
  font-size: 12px;
  line-height: 18px;
}

:global(.notification-item__body em) {
  color: #94a3b8;
  font-size: 11px;
  font-style: normal;
}

:global(.notification-item__read) {
  background: #eff6ff;
  border: 0;
  border-radius: 999px;
  color: #2563eb;
  cursor: pointer;
  font-size: 12px;
  line-height: 22px;
  padding: 0 9px;
}

:global(.message-panel__summary) {
  align-items: center;
  border-bottom: 1px solid #e2e8f0;
  color: #64748b;
  display: flex;
  font-size: 12px;
  gap: 12px;
  min-height: 34px;
  padding: 6px 12px;
}

:global(.message-panel__summary span:last-child) {
  color: #b45309;
  font-weight: 600;
}

:global(.notification-panel__empty.is-error) {
  display: grid;
  gap: 10px;
  justify-items: center;
}

:global(.notification-panel__empty button),
:global(.message-list__more),
:global(.notification-panel__footer button) {
  background: transparent;
  border: 0;
  color: #2563eb;
  cursor: pointer;
  font: inherit;
  font-size: 12px;
  font-weight: 600;
}

:global(.message-list) {
  max-height: 350px;
  overflow: auto;
  padding: 6px;
}

:global(.message-item) {
  background: transparent;
  border: 0;
  border-bottom: 1px solid #eef2f7;
  color: inherit;
  cursor: pointer;
  display: grid;
  gap: 4px 8px;
  grid-template-columns: minmax(0, 1fr) auto;
  padding: 11px 10px;
  text-align: left;
  width: 100%;
}

:global(.message-item:hover) {
  background: #f8fafc;
}

:global(.message-item:disabled) {
  cursor: wait;
  opacity: 0.62;
}

:global(.message-item__project) {
  color: #2563eb;
  font-size: 11px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

:global(.message-item__badges) {
  display: inline-flex;
  gap: 4px;
}

:global(.message-item__badges em) {
  background: #eff6ff;
  border-radius: 999px;
  color: #1d4ed8;
  font-size: 10px;
  font-style: normal;
  line-height: 18px;
  min-width: 18px;
  padding: 0 5px;
  text-align: center;
}

:global(.message-item__badges em:first-child) {
  background: #fff7ed;
  color: #c2410c;
}

:global(.message-item strong),
:global(.message-item small) {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

:global(.message-item strong) {
  color: #0f172a;
  font-size: 13px;
}

:global(.message-item small) {
  color: #475569;
  font-size: 12px;
}

:global(.message-item time) {
  color: #94a3b8;
  font-size: 11px;
  grid-column: 2;
  grid-row: 3;
}

:global(.message-list__more) {
  min-height: 40px;
  width: 100%;
}

:global(.notification-panel__footer) {
  border-top: 1px solid #e2e8f0;
  min-height: 42px;
  padding: 4px 8px;
}

:global(.notification-panel__footer button) {
  min-height: 34px;
  width: 100%;
}

.app-layout__mobile-menu-button,
.app-layout__mobile-bottom-nav,
.app-layout__mobile-drawer-backdrop {
  display: none;
}

.app-layout__mobile-drawer {
  background: #fff;
  box-shadow: 24px 0 60px rgba(15, 23, 42, 0.22);
  display: grid;
  grid-template-rows: auto auto minmax(0, 1fr);
  height: 100%;
  max-width: 88vw;
  overflow: hidden;
  width: 320px;
}

.app-layout__mobile-brand {
  min-height: 70px;
}

.app-layout__mobile-context {
  border-bottom: 1px solid #e2e8f0;
  display: grid;
  gap: 3px;
  padding: 14px 18px;
}

.app-layout__mobile-context span,
.app-layout__mobile-context small {
  color: #64748b;
  font-size: 12px;
}

.app-layout__mobile-context strong {
  color: #0f172a;
  font-size: 15px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-layout__mobile-menu {
  min-height: 0;
  overflow: auto;
  padding-bottom: 16px;
}

.app-layout__mobile-menu :global(.sidebar-menu) {
  padding: 10px;
}

.app-layout__mobile-bottom-nav {
  background: rgba(255, 255, 255, 0.96);
  border: 1px solid rgba(148, 163, 184, 0.24);
  border-radius: 20px 20px 0 0;
  bottom: 0;
  box-shadow: 0 -16px 40px rgba(15, 23, 42, 0.12);
  grid-template-columns: repeat(4, minmax(0, 1fr));
  left: 0;
  padding: 8px 10px calc(8px + env(safe-area-inset-bottom));
  position: fixed;
  right: 0;
  z-index: 42;
}

.app-layout__mobile-bottom-nav button {
  align-items: center;
  background: transparent;
  border: 0;
  border-radius: 14px;
  color: #64748b;
  cursor: pointer;
  display: grid;
  font-family: inherit;
  font-size: 12px;
  gap: 3px;
  justify-items: center;
  min-height: 52px;
  padding: 5px 4px;
}

.app-layout__mobile-bottom-nav button.is-active {
  background: #eff6ff;
  color: #2563eb;
  font-weight: 700;
}

.app-layout__mobile-bottom-nav .el-icon {
  font-size: 19px;
}

.hermes-global-entry {
  align-items: center;
  bottom: 24px;
  box-shadow: var(--zy-shadow-md);
  display: inline-flex;
  gap: 10px;
  max-width: calc(100vw - 32px);
  position: fixed;
  right: 24px;
  z-index: 40;
  height: 40px;
  padding: 0 16px;
  border-radius: 999px;
  font-weight: var(--zy-fw-semi);
  letter-spacing: 0.02em;
  transition:
    transform var(--zy-duration-2) var(--zy-ease-out),
    box-shadow var(--zy-duration-2) var(--zy-ease-out);
}

.hermes-global-entry:hover {
  transform: translateY(-1px);
  box-shadow: var(--zy-shadow-lg);
}

.hermes-global-entry small {
  border-left: 1px solid rgba(255, 255, 255, 0.32);
  font-size: var(--zy-fs-xs);
  font-weight: var(--zy-fw-medium);
  letter-spacing: 0.04em;
  line-height: 1;
  max-width: 140px;
  overflow: hidden;
  padding-left: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
  opacity: 0.92;
}

@media (max-width: 720px) {
  :global(.app-notification-popover) {
    max-width: calc(100vw - 24px) !important;
    width: calc(100vw - 24px) !important;
  }

  :global(.notification-panel) {
    max-height: min(72dvh, 580px);
  }

  :global(.notification-list),
  :global(.message-list) {
    max-height: calc(min(72dvh, 580px) - 170px);
  }

  .global-search-panel {
    border-radius: 20px 20px 0 0;
    bottom: 0;
    left: 0;
    max-height: 82dvh;
    position: fixed;
    right: 0;
    top: auto;
    transform: none;
    width: 100%;
  }

  .global-search-panel__meta small {
    display: none;
  }

  .hermes-global-entry {
    bottom: calc(80px + env(safe-area-inset-bottom));
    height: 42px;
    right: 12px;
  }

  .hermes-global-entry small {
    display: none;
  }
}

@media (max-width: 1180px) {
  .app-layout.is-viewer-route .app-layout__content {
    padding-bottom: 16px;
  }

  .app-layout__mobile-menu-button {
    align-items: center;
    background: #eff6ff;
    border: 1px solid rgba(37, 99, 235, 0.18);
    border-radius: 999px;
    color: #2563eb;
    cursor: pointer;
    display: inline-flex;
    height: 38px;
    justify-content: center;
    width: 38px;
  }

  .app-layout__mobile-drawer-backdrop {
    background: rgba(15, 23, 42, 0.38);
    display: block;
    inset: 0;
    position: fixed;
    z-index: 70;
  }

  .app-layout__mobile-bottom-nav {
    display: grid;
  }
}
</style>

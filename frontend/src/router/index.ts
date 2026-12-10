import { ref } from 'vue';
import { createRouter, createWebHistory } from 'vue-router';

import { useAuthStore } from '@/stores/auth';
import { canUseReadRepair } from '@/modules/data-steward/utils/fileReadRepairWorkflow';
import { simpleEmployeeIdentity } from '@/modules/core/utils/simpleProjectMembership';

const loadAppLayout = () => import('@/modules/core/layout/AppLayout.vue');
const loadAssetCatalogPage = () => import('@/modules/data-steward/pages/AssetCatalogPage.vue');
const loadDataQualityWorklistPage = () => import('@/modules/data-steward/pages/DataQualityWorklistPage.vue');
const loadObjectStorageOverviewPage = () => import('@/modules/data-steward/pages/ObjectStorageOverviewPage.vue');
const loadQualityDiagnosticsPage = () => import('@/modules/data-steward/pages/AssetQualityOverviewPage.vue');
const loadStorageDiagnosticsPage = () => import('@/modules/data-steward/pages/DataStewardFileServicePage.vue');

export const navigationPending = ref(false);

export async function prefetchPrimaryRouteComponents() {
  await Promise.allSettled([
    loadAssetCatalogPage(),
    loadDataQualityWorklistPage(),
    loadObjectStorageOverviewPage()
  ]);
}

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('@/modules/auth/pages/LoginPage.vue'),
      meta: { guestOnly: true }
    },
    {
      path: '/register',
      name: 'register',
      component: () => import('@/modules/auth/pages/RegisterPage.vue'),
      meta: { guestOnly: true }
    },
    {
      path: '/s/:shareToken',
      name: 'public-file-share',
      component: () => import('@/modules/data-steward/pages/PublicFileSharePage.vue'),
      meta: { publicShare: true }
    },
    {
      path: '/',
      component: loadAppLayout,
      meta: { requiresAuth: true },
      children: [
        {
          path: '',
          redirect: '/data-steward/catalog'
        },
        {
          path: 'access-pending',
          name: 'access-pending',
          component: () => import('@/modules/core/pages/AccessPendingPage.vue'),
          meta: { requiresAuth: true }
        },
        {
          path: 'profile',
          name: 'user-profile',
          component: () => import('@/modules/core/pages/UserProfilePage.vue'),
          meta: { requiresAuth: true }
        },
        {
          path: 'admin/employees',
          name: 'admin-employees',
          component: () => import('@/modules/core/pages/AdminEmployeesPage.vue'),
          meta: { requiresAuth: true, adminOnly: true }
        },
        {
          path: 'admin/file-read-repairs',
          name: 'admin-file-read-repairs',
          component: () => import('@/modules/data-steward/pages/SingleFileReadRepairPage.vue'),
          meta: { requiresAuth: true, superAdminOnly: true }
        },
        {
          path: 'data-steward/assets',
          name: 'data-steward-assets',
          redirect: { name: 'data-steward-catalog' },
          meta: { requiresAuth: true }
        },
        {
          path: 'data-steward/scans',
          name: 'data-steward-scans',
          component: () => import('@/modules/data-steward/pages/AssetScanOperationsPage.vue'),
          meta: { requiresAuth: true }
        },
        {
          path: 'data-steward/quality',
          name: 'data-steward-quality',
          component: loadDataQualityWorklistPage,
          meta: { requiresAuth: true }
        },
        {
          path: 'data-steward/quality-diagnostics',
          name: 'data-steward-quality-diagnostics',
          component: loadQualityDiagnosticsPage,
          meta: { requiresAuth: true, adminOnly: true }
        },
        {
          path: 'data-steward/nonstandard-directories',
          name: 'data-steward-nonstandard-directories',
          component: () => import('@/modules/data-steward/pages/NonstandardDirectoryGovernancePage.vue'),
          meta: { requiresAuth: true }
        },
        {
          path: 'data-steward/catalog',
          name: 'data-steward-catalog',
          component: loadAssetCatalogPage,
          meta: { requiresAuth: true }
        },
        {
          path: 'data-steward/file-service',
          name: 'data-steward-file-service',
          component: loadObjectStorageOverviewPage,
          meta: { requiresAuth: true }
        },
        {
          path: 'data-steward/storage-diagnostics',
          name: 'data-steward-storage-diagnostics',
          component: loadStorageDiagnosticsPage,
          meta: { requiresAuth: true, adminOnly: true }
        },
        {
          path: 'data-steward/assets/:projectId',
          name: 'data-steward-asset-detail',
          component: () => import('@/modules/data-steward/pages/AssetProjectDetailPage.vue'),
          meta: { requiresAuth: true, assetProjectContext: true }
        }
      ]
    },
    {
      path: '/:pathMatch(.*)*',
      redirect: '/data-steward/catalog'
    }
  ]
});

router.beforeEach(async (to) => {
  navigationPending.value = true;
  const authStore = useAuthStore();
  authStore.hydrate();

  if (to.meta.publicShare) {
    return true;
  }

  if (to.meta.requiresAuth && !authStore.isAuthenticated) {
    return { name: 'login' };
  }

  if (
    authStore.isAuthenticated
    && !authStore.currentUser
    && !authStore.profileBootstrapPending
  ) {
    try {
      await authStore.loadCurrentUser();
    } catch {
      authStore.reset();
      return { name: 'login' };
    }
  }

  const noProjectUser = authStore.isAuthenticated
    && authStore.currentUser?.projects.length === 0
    && simpleEmployeeIdentity(authStore.currentUser.systemRoleCodes) !== 'admin';

  if (to.meta.guestOnly && authStore.isAuthenticated) {
    return { name: noProjectUser ? 'access-pending' : 'data-steward-catalog' };
  }

  if (to.meta.requiresAuth && noProjectUser && !['access-pending', 'user-profile'].includes(String(to.name ?? ''))) {
    return { name: 'access-pending' };
  }

  if (to.name === 'access-pending' && authStore.isAuthenticated && !noProjectUser) {
    return { name: 'data-steward-catalog' };
  }

  if (to.meta.adminOnly && !hasEmployeeManagementPermission()) {
    return { name: 'data-steward-catalog' };
  }

  if (to.meta.superAdminOnly && !canUseReadRepair(authStore.currentUser?.systemRoleCodes)) {
    return { name: 'data-steward-catalog' };
  }

  const routeProjectId = Number(to.params.projectId);
  if (
    to.meta.requiresAuth &&
    !to.meta.assetProjectContext &&
    Number.isFinite(routeProjectId) &&
    routeProjectId > 0 &&
    routeProjectId !== authStore.currentProjectId
  ) {
    try {
      await authStore.changeProject(routeProjectId);
    } catch {
      return { name: 'data-steward-catalog' };
    }
  }

  return true;
});

router.afterEach(() => {
  navigationPending.value = false;
});

router.onError(() => {
  navigationPending.value = false;
});

function hasEmployeeManagementPermission() {
  const authStore = useAuthStore();
  if (simpleEmployeeIdentity(authStore.currentUser?.systemRoleCodes ?? []) === 'admin') {
    return true;
  }
  const permissions = authStore.currentUser?.permissions ?? [];
  return permissions.includes('CORE_USER_MANAGE') || permissions.includes('CORE_PROJECT_ROLE_MANAGE');
}

export default router;

import type { Component } from 'vue';
import type { RouteRecordRaw } from 'vue-router';

type RouteView = Component | (() => Promise<{ default: Component }>);

export function buildCollaborationRoutes(components: {
  loginView: RouteView;
  activateView: RouteView;
  projectLobbyView: RouteView;
  launchView: RouteView;
  projectOverviewView: RouteView;
  projectFilesView?: RouteView;
  projectFileTransferView?: RouteView;
  projectTeamView: RouteView;
  projectMessagesView?: RouteView;
  pendingFeatureView?: RouteView;
  weComEntryView: RouteView;
  weComErrorView: RouteView;
  sharedBimViewerView?: RouteView;
  [key: string]: RouteView | undefined;
}, options: {
  weComEnabled?: boolean;
  externalMembersEnabled?: boolean;
  bimLwV2ViewerEnabled?: boolean;
} = {}): RouteRecordRaw[] {
  const filesView = components.projectFilesView
    ?? components.pendingFeatureView ?? components.projectOverviewView;
  const enabledModelRoutes = options.bimLwV2ViewerEnabled
    && components.projectModelsView && components.projectModelDetailView
    && components.projectFileModelPreviewView;
  const filesRoute: RouteRecordRaw = components.projectFileTransferView ? {
    path: '/p/:projectId/files',
    component: components.projectFileTransferView,
    children: [
      { path: '', name: 'project-files', component: filesView },
      ...(enabledModelRoutes ? [{
        path: ':fileId/model-preview', name: 'project-file-model-preview',
        component: components.projectFileModelPreviewView!
      }] : [])
    ]
  } : { path: '/p/:projectId/files', name: 'project-files', component: filesView };
  return [
    { path: '/', redirect: '/login' },
    { path: '/login', name: 'login', component: components.loginView },
    ...(options.externalMembersEnabled ? [
      { path: '/activate', name: 'activate', component: components.activateView }
    ] : []),
    { path: '/projects', name: 'projects', component: components.projectLobbyView },
    { path: '/launch', name: 'launch', component: components.launchView },
    {
      path: '/mobile-launch',
      name: 'mobile-launch',
      component: components.launchView
    },
    {
      path: '/viewer/mobile',
      name: 'shared-mobile-viewer',
      component: components.sharedBimViewerView ?? components.launchView
    },
    {
      path: '/public/model-preview',
      name: 'public-model-preview',
      component: components.sharedBimViewerView ?? components.launchView
    },
    ...(options.weComEnabled ? [
      {
        path: '/wecom-entry',
        name: 'wecom-entry',
        component: components.weComEntryView
      },
      {
        path: '/wecom-error',
        name: 'wecom-error',
        component: components.weComErrorView
      }
    ] : []),
    {
      path: '/p/:projectId/overview',
      name: 'project-overview',
      component: components.projectOverviewView
    },
    {
      path: '/p/:projectId/team',
      name: 'project-team',
      component: components.projectTeamView
    },
    {
      path: '/p/:projectId/messages',
      name: 'project-messages',
      component: components.projectMessagesView
        ?? components.pendingFeatureView
        ?? components.projectOverviewView
    },
    filesRoute,
    {
      path: '/p/:projectId/resources',
      name: 'project-resources',
      component: components.pendingFeatureView ?? components.projectOverviewView
    },
    ...(options.bimLwV2ViewerEnabled
      && components.projectModelsView
      && components.projectModelDetailView
      && components.projectFileModelPreviewView ? [
        ...(!components.projectFileTransferView ? [{
          path: '/p/:projectId/files/:fileId/model-preview',
          name: 'project-file-model-preview',
          component: components.projectFileModelPreviewView
        }] : []),
        {
          path: '/p/:projectId/models',
          name: 'project-models',
          component: components.projectModelsView
        },
        {
          path: '/p/:projectId/models/:modelId',
          name: 'project-model-detail',
          component: components.projectModelDetailView
        },
        ...(components.fixedModelViewerView ? [{
          path: '/p/:projectId/models/:modelId/viewer/:revisionId',
          name: 'project-model-shared-viewer',
          component: components.fixedModelViewerView
        }] : [])
      ] : []),
    {
      path: '/p/:projectId/:pathMatch(.*)*',
      redirect: (target) => ({
        name: 'project-overview',
        params: { projectId: target.params.projectId }
      })
    },
    { path: '/:pathMatch(.*)*', redirect: '/login' }
  ];
}

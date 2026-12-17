import type { Component } from 'vue';
import type { RouteRecordRaw } from 'vue-router';

type RouteView = Component | (() => Promise<{ default: Component }>);

export function buildCollaborationRoutes(components: {
  loginView: RouteView;
  projectLobbyView: RouteView;
  launchView: RouteView;
  projectFilesView: RouteView;
  projectFileTransferView?: RouteView;
  projectFileModelPreviewView?: RouteView;
  projectTeamView: RouteView;
  projectMessagesView: RouteView;
  projectModelsView?: RouteView;
  fixedModelViewerView?: RouteView;
  sharedBimViewerView?: RouteView;
}, options: {
  bimLwV2ViewerEnabled?: boolean;
} = {}): RouteRecordRaw[] {
  const enabledModelRoutes = options.bimLwV2ViewerEnabled
    && components.projectModelsView
    && components.projectFileModelPreviewView;

  const filesRoute: RouteRecordRaw = components.projectFileTransferView ? {
    path: '/p/:projectId/files',
    component: components.projectFileTransferView,
    children: [
      { path: '', name: 'project-files', component: components.projectFilesView },
      ...(enabledModelRoutes ? [{
        path: ':fileId/model-preview',
        name: 'project-file-model-preview',
        component: components.projectFileModelPreviewView!
      }] : [])
    ]
  } : { path: '/p/:projectId/files', name: 'project-files', component: components.projectFilesView };

  return [
    { path: '/', redirect: '/login' },
    { path: '/login', name: 'login', component: components.loginView },
    { path: '/projects', name: 'projects', component: components.projectLobbyView },
    { path: '/launch', name: 'launch', component: components.launchView },
    { path: '/mobile-launch', name: 'mobile-launch', component: components.launchView },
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
    filesRoute,
    {
      path: '/p/:projectId/overview',
      name: 'project-overview',
      redirect: (target) => ({
        name: 'project-files',
        params: { projectId: target.params.projectId }
      })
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
    },
    ...(enabledModelRoutes ? [
      ...(!components.projectFileTransferView ? [{
        path: '/p/:projectId/files/:fileId/model-preview',
        name: 'project-file-model-preview',
        component: components.projectFileModelPreviewView!
      }] : []),
      {
        path: '/p/:projectId/models',
        name: 'project-models',
        component: components.projectModelsView!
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
        name: 'project-files',
        params: { projectId: target.params.projectId }
      })
    },
    { path: '/:pathMatch(.*)*', redirect: '/login' }
  ];
}

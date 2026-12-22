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

  const projectChildren: RouteRecordRaw[] = [
    { path: 'files', name: 'project-files', component: components.projectFilesView },
    ...(enabledModelRoutes ? [{
      path: 'files/:fileId/model-preview',
      name: 'project-file-model-preview',
      component: components.projectFileModelPreviewView!
    }] : []),
    {
      path: 'overview',
      name: 'project-overview',
      redirect: (target) => ({
        name: 'project-files',
        params: { projectId: target.params.projectId }
      })
    },
    {
      path: 'team',
      name: 'project-team',
      component: components.projectTeamView
    },
    {
      path: 'messages',
      name: 'project-messages',
      component: components.projectMessagesView
    },
    ...(enabledModelRoutes ? [
      {
        path: 'models',
        name: 'project-models',
        component: components.projectModelsView!
      },
      ...(components.fixedModelViewerView ? [{
        path: 'models/:modelId/viewer/:revisionId',
        name: 'project-model-shared-viewer',
        component: components.fixedModelViewerView
      }] : [])
    ] : []),
    {
      path: ':pathMatch(.*)*',
      redirect: (target) => ({
        name: 'project-files',
        params: { projectId: target.params.projectId }
      })
    }
  ];

  const projectRoutes: RouteRecordRaw[] = components.projectFileTransferView ? [
    {
      path: '/p/:projectId',
      component: components.projectFileTransferView,
      children: projectChildren
    }
  ] : [
    { path: '/p/:projectId/files', name: 'project-files', component: components.projectFilesView },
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
      {
        path: '/p/:projectId/files/:fileId/model-preview',
        name: 'project-file-model-preview',
        component: components.projectFileModelPreviewView!
      },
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
    }
  ];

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
    ...projectRoutes,
    { path: '/:pathMatch(.*)*', redirect: '/login' }
  ];
}

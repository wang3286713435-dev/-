import type { Component } from 'vue';
import type { RouteRecordRaw } from 'vue-router';

export function buildCollaborationRoutes(components: {
  loginView: Component;
  activateView: Component;
  projectLobbyView: Component;
  launchView: Component;
  projectOverviewView: Component;
  projectFilesView?: Component;
  projectTeamView: Component;
  projectMessagesView?: Component;
  pendingFeatureView?: Component;
  weComEntryView: Component;
  weComErrorView: Component;
  [key: string]: Component | undefined;
}, options: {
  weComEnabled?: boolean;
  externalMembersEnabled?: boolean;
  bimLwV2ViewerEnabled?: boolean;
} = {}): RouteRecordRaw[] {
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
    {
      path: '/p/:projectId/files',
      name: 'project-files',
      component: components.projectFilesView
        ?? components.pendingFeatureView
        ?? components.projectOverviewView
    },
    {
      path: '/p/:projectId/resources',
      name: 'project-resources',
      component: components.pendingFeatureView ?? components.projectOverviewView
    },
    ...(options.bimLwV2ViewerEnabled
      && components.projectModelsView
      && components.projectModelDetailView
      && components.projectFileModelPreviewView ? [
        {
          path: '/p/:projectId/files/:fileId/model-preview',
          name: 'project-file-model-preview',
          component: components.projectFileModelPreviewView
        },
        {
          path: '/p/:projectId/models',
          name: 'project-models',
          component: components.projectModelsView
        },
        {
          path: '/p/:projectId/models/:modelId',
          name: 'project-model-detail',
          component: components.projectModelDetailView
        }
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

import type { Component } from 'vue';
import type { RouteRecordRaw } from 'vue-router';

export function buildCollaborationRoutes(components: {
  loginView: Component;
  activateView: Component;
  projectLobbyView: Component;
  launchView: Component;
  projectOverviewView: Component;
  projectFilesView: Component;
  projectModelsView: Component;
  projectModelDetailView: Component;
  projectBusinessView: Component;
  projectTeamView: Component;
  projectBimView: Component;
  weComEntryView: Component;
  weComErrorView: Component;
}, options: {
  weComEnabled?: boolean;
} = {}): RouteRecordRaw[] {
  return [
    { path: '/', redirect: '/login' },
    { path: '/login', name: 'login', component: components.loginView },
    { path: '/activate', name: 'activate', component: components.activateView },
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
      path: '/p/:projectId/files',
      name: 'project-files',
      component: components.projectFilesView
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
    },
    {
      path: '/p/:projectId/business',
      name: 'project-business',
      component: components.projectBusinessView
    },
    {
      path: '/p/:projectId/team',
      name: 'project-team',
      component: components.projectTeamView
    },
    {
      path: '/p/:projectId/bim',
      name: 'project-bim',
      component: components.projectBimView
    },
    { path: '/:pathMatch(.*)*', redirect: '/login' }
  ];
}

import { createRouter, createWebHistory } from 'vue-router';

import ActivateView from '@/views/ActivateView.vue';
import LaunchView from '@/views/LaunchView.vue';
import LoginView from '@/views/LoginView.vue';
import ProjectBimView from '@/views/ProjectBimView.vue';
import ProjectBusinessView from '@/views/ProjectBusinessView.vue';
import ProjectFilesView from '@/views/ProjectFilesView.vue';
import ProjectLobbyView from '@/views/ProjectLobbyView.vue';
import ProjectModelDetailView from '@/views/ProjectModelDetailView.vue';
import ProjectModelsView from '@/views/ProjectModelsView.vue';
import ProjectOverviewView from '@/views/ProjectOverviewView.vue';
import ProjectTeamView from '@/views/ProjectTeamView.vue';
import WeComEntryView from '@/views/WeComEntryView.vue';
import WeComErrorView from '@/views/WeComErrorView.vue';
import { buildCollaborationRoutes } from './routes';

export const router = createRouter({
  history: createWebHistory(),
  routes: buildCollaborationRoutes({
    loginView: LoginView,
    activateView: ActivateView,
    projectLobbyView: ProjectLobbyView,
    launchView: LaunchView,
    projectOverviewView: ProjectOverviewView,
    projectFilesView: ProjectFilesView,
    projectModelsView: ProjectModelsView,
    projectModelDetailView: ProjectModelDetailView,
    projectBusinessView: ProjectBusinessView,
    projectTeamView: ProjectTeamView,
    projectBimView: ProjectBimView,
    weComEntryView: WeComEntryView,
    weComErrorView: WeComErrorView
  }, {
    weComEnabled: import.meta.env.VITE_ENABLE_WECOM === 'true'
  }),
  scrollBehavior: () => ({ top: 0 })
});

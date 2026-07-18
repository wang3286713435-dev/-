import { createRouter, createWebHistory } from 'vue-router';

import ActivateView from '@/views/ActivateView.vue';
import LaunchView from '@/views/LaunchView.vue';
import LoginView from '@/views/LoginView.vue';
import ProjectBimView from '@/views/ProjectBimView.vue';
import ProjectLobbyView from '@/views/ProjectLobbyView.vue';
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
    projectTeamView: ProjectTeamView,
    projectBimView: ProjectBimView,
    weComEntryView: WeComEntryView,
    weComErrorView: WeComErrorView
  }, {
    weComEnabled: import.meta.env.VITE_ENABLE_WECOM === 'true'
  }),
  scrollBehavior: () => ({ top: 0 })
});

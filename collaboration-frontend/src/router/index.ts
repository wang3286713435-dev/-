import { createRouter, createWebHistory } from 'vue-router';

import ActivateView from '@/views/ActivateView.vue';
import LaunchView from '@/views/LaunchView.vue';
import LoginView from '@/views/LoginView.vue';
import ProjectLobbyView from '@/views/ProjectLobbyView.vue';
import ProjectMessagesView from '@/views/ProjectMessagesView.vue';
import ProjectOverviewView from '@/views/ProjectOverviewView.vue';
import ProjectPendingFeatureView from '@/views/ProjectPendingFeatureView.vue';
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
    projectMessagesView: ProjectMessagesView,
    pendingFeatureView: ProjectPendingFeatureView,
    weComEntryView: WeComEntryView,
    weComErrorView: WeComErrorView
  }, {
    weComEnabled: import.meta.env.VITE_ENABLE_WECOM === 'true',
    externalMembersEnabled:
      import.meta.env.VITE_ENABLE_EXTERNAL_MEMBERS === 'true'
  }),
  scrollBehavior: () => ({ top: 0 })
});
